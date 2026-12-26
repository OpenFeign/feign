/*
 * Copyright © 2012 The Feign Authors (feign@commonhaus.dev)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package feign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.codec.StringDecoder;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FeignBuilderAsyncClientTest {

  private final MockWebServer server = new MockWebServer();
  private final ExecutorService executor =
      Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "feign-async-test"));

  interface MixedApi {
    @RequestLine("GET /sync")
    String sync();

    @RequestLine("GET /async")
    CompletableFuture<String> async();

    @RequestLine("GET /async")
    CompletableFuture<Void> asyncVoid();

    @RequestLine("GET /argument")
    CompletableFuture<String> asyncWithOptionsArgument(Request.Options options);
  }

  @AfterEach
  void shutdownExecutorAndServer() throws Exception {
    executor.shutdownNow();
    server.shutdown();
  }

  private String getServerUrl() {
    return "http://localhost:" + server.getPort();
  }

  @Test
  void completableFutureMethodRunsOnAsyncClient() throws Exception {
    CompletableFuture<Void> clientGate = new CompletableFuture<>();
    List<String> clientThreadNames = new ArrayList<>();
    Client blockingClient =
        (request, options) -> {
          clientThreadNames.add(Thread.currentThread().getName());
          clientGate.join();
          return new DefaultClient(null, null).execute(request, options);
        };
    server.enqueue(new MockResponse().setBody("async"));

    MixedApi api =
        Feign.builder()
            .asyncClient(new DefaultAsyncClient<>(blockingClient, executor))
            .target(MixedApi.class, getServerUrl());

    CompletableFuture<String> asyncBodyFuture = api.async();
    assertThat(asyncBodyFuture).isNotDone();
    clientGate.complete(null);

    assertThat(asyncBodyFuture.get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(clientThreadNames).containsExactly("feign-async-test");
    assertThat(server.takeRequest().getPath()).isEqualTo("/async");
  }

  @Test
  void syncMethodJoinsAsyncClient() throws Exception {
    AtomicInteger asyncCalls = new AtomicInteger();
    AsyncClient.Pseudo<Object> pseudoAsyncClient =
        new AsyncClient.Pseudo<>(new DefaultClient(null, null));
    server.enqueue(new MockResponse().setBody("sync"));
    server.enqueue(new MockResponse().setBody("async"));

    MixedApi api =
        Feign.builder()
            .asyncClient((request, options, context) -> {
              asyncCalls.incrementAndGet();
              return pseudoAsyncClient.execute(request, options, context);
            })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(asyncCalls).hasValue(2);
  }

  @Test
  void asyncClientRunsEveryMethodWhenBlockingClientAlsoConfigured() throws Exception {
    AtomicInteger blockingCalls = new AtomicInteger();
    AtomicInteger asyncCalls = new AtomicInteger();
    Client blockingClient =
        (request, options) -> {
          blockingCalls.incrementAndGet();
          return new DefaultClient(null, null).execute(request, options);
        };
    AsyncClient.Pseudo<Object> pseudoAsyncClient =
        new AsyncClient.Pseudo<>(new DefaultClient(null, null));
    server.enqueue(new MockResponse().setBody("sync"));
    server.enqueue(new MockResponse().setBody("async"));
    server.enqueue(new MockResponse().setBody("ignored"));

    MixedApi api =
        Feign.builder()
            .client(blockingClient)
            .asyncClient((request, options, context) -> {
              asyncCalls.incrementAndGet();
              return pseudoAsyncClient.execute(request, options, context);
            })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(api.asyncVoid().get(5, TimeUnit.SECONDS)).isNull();
    assertThat(blockingCalls).hasValue(0);
    assertThat(asyncCalls).hasValue(3);
  }

  @Test
  void asyncPathRetriesWithConfiguredRetryer() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(503));
    server.enqueue(new MockResponse().setBody("recovered"));

    MixedApi api =
        Feign.builder()
            .retryer(new DefaultRetryer(1, 1, 2))
            .errorDecoder((methodKey, response) ->
                new RetryableException(
                    response.status(),
                    "retry",
                    response.request().httpMethod(),
                    response.request()))
            .asyncClient(new DefaultAsyncClient<>(new DefaultClient(null, null), executor))
            .target(MixedApi.class, getServerUrl());

    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("recovered");
    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void asyncPathCompletesExceptionallyWithDecodedError() {
    server.enqueue(new MockResponse().setResponseCode(400).setBody("bad"));

    MixedApi api =
        Feign.builder()
            .errorDecoder((methodKey, response) -> new IllegalStateException(methodKey))
            .asyncClient(new DefaultAsyncClient<>(new DefaultClient(null, null), executor))
            .target(MixedApi.class, getServerUrl());

    CompletableFuture<String> asyncFuture = api.async();

    assertThatThrownBy(() -> asyncFuture.get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .cause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("MixedApi#async()");
  }

  @Test
  void asyncPathAppliesInterceptors() throws Exception {
    List<Object> methodResults = new ArrayList<>();
    List<String> responseBodies = new ArrayList<>();
    server.enqueue(new MockResponse().setBody("intercepted"));

    MixedApi api =
        Feign.builder()
            .requestInterceptor(template -> template.header("X-Test", "yes"))
            .responseInterceptor((context, chain) -> {
              Object decoded = chain.next(context);
              responseBodies.add((String) decoded);
              return decoded;
            })
            .methodInterceptor((invocation, chain) -> {
              Object invocationResult = chain.next(invocation);
              methodResults.add(invocationResult);
              return invocationResult;
            })
            .asyncClient(new DefaultAsyncClient<>(new DefaultClient(null, null), executor))
            .target(MixedApi.class, getServerUrl());

    CompletableFuture<String> asyncResponse = api.async();

    assertThat(asyncResponse.get(5, TimeUnit.SECONDS)).isEqualTo("intercepted");
    assertThat(methodResults).containsExactly(asyncResponse);
    assertThat(responseBodies).containsExactly("intercepted");
    assertThat(server.takeRequest().getHeader("X-Test")).isEqualTo("yes");
  }

  @Test
  void withoutAsyncClientCompletableFutureIsDecodedSynchronously() throws Exception {
    List<Type> decodedTypes = new ArrayList<>();
    server.enqueue(new MockResponse().setBody("decoded"));

    MixedApi api =
        Feign.builder()
            .decoder((response, type) -> {
              decodedTypes.add(type);
              return CompletableFuture.completedFuture(
                  new StringDecoder().decode(response, String.class));
            })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.async().get()).isEqualTo("decoded");
    assertThat(decodedTypes).hasSize(1);
    assertThat(Types.getRawType(decodedTypes.get(0))).isEqualTo(CompletableFuture.class);
  }

  @Test
  void executeAsyncDelegatesToExecuteWithoutContext() throws Exception {
    List<Optional<String>> contexts = new ArrayList<>();
    Response response =
        Response.builder()
            .status(200)
            .request(
                Request.create(
                    Request.HttpMethod.GET,
                    getServerUrl(),
                    Collections.emptyMap(),
                    null,
                    Util.UTF_8,
                    null))
            .build();
    AsyncClient<String> client =
        (request, options, context) -> {
          contexts.add(context);
          return CompletableFuture.completedFuture(response);
        };

    assertThat(client.executeAsync(response.request(), new Request.Options()).get())
        .isSameAs(response);
    assertThat(contexts).containsExactly(Optional.empty());
  }

  private static AsyncClient<Object> optionsCapturingAsyncClient(List<Request.Options> received) {
    return (request, options, context) -> {
      received.add(options);
      return CompletableFuture.completedFuture(
          Response.builder()
              .status(200)
              .reason("OK")
              .request(request)
              .body("ok", Util.UTF_8)
              .build());
    };
  }

  @Test
  void asyncMethodResolvesPerMethodOptions() throws Exception {
    Request.Options options = new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    List<Request.Options> received = new ArrayList<>();

    MixedApi api =
        Feign.builder()
            .options(options)
            .asyncClient(optionsCapturingAsyncClient(received))
            .target(MixedApi.class, "http://localhost:0");

    options.setMethodOptions(
        "async", new Request.Options(1, TimeUnit.MILLISECONDS, 1, TimeUnit.MILLISECONDS, false));

    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("ok");
    assertThat(received).hasSize(1);
    assertThat(received.get(0).readTimeoutMillis()).isEqualTo(1);
    assertThat(received.get(0).connectTimeoutMillis()).isEqualTo(1);
    assertThat(received.get(0).isFollowRedirects()).isFalse();
  }

  @Test
  void syncMethodThroughAsyncClientResolvesPerMethodOptions() throws Exception {
    Request.Options options = new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    List<Request.Options> received = new ArrayList<>();

    MixedApi api =
        Feign.builder()
            .options(options)
            .asyncClient(optionsCapturingAsyncClient(received))
            .target(MixedApi.class, "http://localhost:0");

    options.setMethodOptions(
        "sync", new Request.Options(1, TimeUnit.MILLISECONDS, 1, TimeUnit.MILLISECONDS, true));

    assertThat(api.sync()).isEqualTo("ok");
    assertThat(received).hasSize(1);
    assertThat(received.get(0).readTimeoutMillis()).isEqualTo(1);
    assertThat(received.get(0).connectTimeoutMillis()).isEqualTo(1);
  }

  @Test
  void methodOptionsOfAnotherMethodDoNotLeak() throws Exception {
    Request.Options options = new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    List<Request.Options> received = new ArrayList<>();

    MixedApi api =
        Feign.builder()
            .options(options)
            .asyncClient(optionsCapturingAsyncClient(received))
            .target(MixedApi.class, "http://localhost:0");

    options.setMethodOptions(
        "async", new Request.Options(1, TimeUnit.MILLISECONDS, 1, TimeUnit.MILLISECONDS, false));

    assertThat(api.sync()).isEqualTo("ok");
    assertThat(received).hasSize(1);
    assertThat(received.get(0).readTimeoutMillis()).isEqualTo(60_000);
    assertThat(received.get(0).isFollowRedirects()).isTrue();
  }

  @Test
  void perCallOptionsArgumentWinsOverMethodOptions() throws Exception {
    Request.Options options = new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    Request.Options perCall =
        new Request.Options(2, TimeUnit.MILLISECONDS, 2, TimeUnit.MILLISECONDS, true);
    // the argument is used as it is; a method-options entry on it is not looked up
    perCall.setMethodOptions(
        "asyncWithOptionsArgument",
        new Request.Options(3, TimeUnit.MILLISECONDS, 3, TimeUnit.MILLISECONDS, false));
    List<Request.Options> received = new ArrayList<>();

    MixedApi api =
        Feign.builder()
            .options(options)
            .asyncClient(optionsCapturingAsyncClient(received))
            .target(MixedApi.class, "http://localhost:0");

    options.setMethodOptions(
        "asyncWithOptionsArgument",
        new Request.Options(1, TimeUnit.MILLISECONDS, 1, TimeUnit.MILLISECONDS, false));

    assertThat(api.asyncWithOptionsArgument(perCall).get(5, TimeUnit.SECONDS)).isEqualTo("ok");
    assertThat(received).hasSize(1);
    assertThat(received.get(0)).isSameAs(perCall);
  }
}
