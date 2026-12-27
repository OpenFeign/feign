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

import static feign.assertj.MockWebServerAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.core.DefaultClient;
import feign.core.codec.StringDecoder;
import java.io.IOException;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void shutDownExecutorAndCloseServer() {
    executor.shutdownNow();
    server.close();
  }

  private String getServerUrl() {
    return "http://localhost:" + server.getPort();
  }

  private AsyncClient createDefaultAsyncClient() {
    return new DefaultAsyncClient(new DefaultClient(null, null), executor);
  }

  private static MockResponse buildMockResponse(String responseBody) {
    return new MockResponse.Builder().body(responseBody).build();
  }

  @Test
  void completableFutureMethodRunsOnAsyncClient() throws Exception {
    CompletableFuture<Void> release = new CompletableFuture<>();
    List<String> threads = new CopyOnWriteArrayList<>();
    Client blockingClient =
        (request, options) -> {
          threads.add(Thread.currentThread().getName());
          release.join();
          return new DefaultClient(null, null).execute(request, options);
        };
    server.enqueue(buildMockResponse("async"));

    MixedApi api =
        Feign.builder()
            .asyncClient(new DefaultAsyncClient(blockingClient, executor))
            .target(MixedApi.class, getServerUrl());

    CompletableFuture<String> asyncBody = api.async();
    assertThat(asyncBody).isNotDone();
    release.complete(null);

    assertThat(asyncBody.get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(threads).containsExactly("feign-async-test");
    assertThat(server.takeRequest()).hasPath("/async");
  }

  @Test
  void syncMethodJoinsAsyncClientWhenNoBlockingClientConfigured() throws Exception {
    AtomicInteger asyncCalls = new AtomicInteger();
    AsyncClient pseudoAsyncClient = new AsyncClient.Pseudo(new DefaultClient(null, null));
    server.enqueue(buildMockResponse("sync"));
    server.enqueue(buildMockResponse("async"));

    MixedApi api =
        Feign.builder()
            .asyncClient((request, options) -> {
              asyncCalls.incrementAndGet();
              return pseudoAsyncClient.executeAsync(request, options);
            })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(asyncCalls).hasValue(2);
  }

  @Test
  void syncMethodRunsOnAsyncClientEvenWithBlockingClient() throws Exception {
    AtomicInteger blockingCalls = new AtomicInteger();
    AtomicInteger asyncCalls = new AtomicInteger();
    Client blockingClient =
        (request, options) -> {
          blockingCalls.incrementAndGet();
          return new DefaultClient(null, null).execute(request, options);
        };
    AsyncClient pseudoAsyncClient = new AsyncClient.Pseudo(new DefaultClient(null, null));
    server.enqueue(buildMockResponse("sync"));
    server.enqueue(buildMockResponse("async"));
    server.enqueue(buildMockResponse("ignored"));

    MixedApi api =
        Feign.builder()
            .client(blockingClient)
            .asyncClient((request, options) -> {
              asyncCalls.incrementAndGet();
              return pseudoAsyncClient.executeAsync(request, options);
            })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(api.asyncVoid().get(5, TimeUnit.SECONDS)).isNull();
    assertThat(blockingCalls).hasValue(0);
    assertThat(asyncCalls).hasValue(3);
  }

  @Test
  void asyncPathRetriesAndNotifiesLoggerAndListeners() throws Exception {
    server.enqueue(new MockResponse.Builder().code(503).build());
    server.enqueue(buildMockResponse("recovered"));
    List<String> events = new CopyOnWriteArrayList<>();
    List<String> logged = new CopyOnWriteArrayList<>();

    MixedApi api =
        Feign.builder()
            .retryPolicy(
                context -> context.attempt() < 2 ? Optional.of(Duration.ZERO) : Optional.empty())
            .errorDecoder((methodKey, response) ->
                new RetryableException(
                    response.status(),
                    "retry",
                    response.request().httpMethod(),
                    response.request()))
            .logger(
                new Logger() {
                  @Override
                  protected void log(String configKey, String format, Object... args) {
                    logged.add(String.format(format, args));
                  }
                })
            .logLevel(Logger.Level.BASIC)
            .exchangeListener(
                new ExchangeListener() {
                  @Override
                  public void onRequest(String configKey, Request request) {
                    events.add("request " + configKey);
                  }

                  @Override
                  public Response onResponse(String configKey, Response response, long elapsed) {
                    events.add("response " + response.status());
                    return response;
                  }

                  @Override
                  public void onRetry(String configKey) {
                    events.add("retry " + configKey);
                  }
                })
            .asyncClient(createDefaultAsyncClient())
            .target(MixedApi.class, getServerUrl());

    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("recovered");
    assertThat(server.getRequestCount()).isEqualTo(2);
    assertThat(events)
        .containsExactly(
            "request MixedApi#async()",
            "response 503",
            "retry MixedApi#async()",
            "request MixedApi#async()",
            "response 200");
    assertThat(logged).hasSize(5);
    assertThat(logged.get(0)).isEqualTo("---> GET " + getServerUrl() + "/async HTTP/1.1");
    assertThat(logged.get(1)).startsWith("<--- HTTP/1.1 503");
    assertThat(logged.get(2)).isEqualTo("---> RETRYING");
    assertThat(logged.get(3)).isEqualTo(logged.get(0));
    assertThat(logged.get(4)).startsWith("<--- HTTP/1.1 200");
  }

  @Test
  void asyncPathCompletesExceptionallyWithDecodedError() {
    server.enqueue(new MockResponse.Builder().code(400).body("bad").build());

    MixedApi api =
        Feign.builder()
            .errorDecoder((methodKey, response) -> new IllegalStateException(methodKey))
            .asyncClient(createDefaultAsyncClient())
            .target(MixedApi.class, getServerUrl());

    CompletableFuture<String> failingFuture = api.async();

    assertThatThrownBy(() -> failingFuture.get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .cause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("MixedApi#async()");
  }

  @Test
  void asyncPathAppliesInterceptors() throws Exception {
    List<Object> methodResults = new CopyOnWriteArrayList<>();
    List<String> responseBodies = new CopyOnWriteArrayList<>();
    server.enqueue(buildMockResponse("intercepted"));

    MixedApi api =
        Feign.builder()
            .requestInterceptor(template -> template.header("X-Test", "yes"))
            .responseInterceptor((context, chain) -> {
              Object decoded = chain.next(context);
              responseBodies.add((String) decoded);
              return decoded;
            })
            .methodInterceptor((invocation, chain) -> {
              Object interceptedReturnValue = chain.next(invocation);
              methodResults.add(interceptedReturnValue);
              return interceptedReturnValue;
            })
            .asyncClient(createDefaultAsyncClient())
            .target(MixedApi.class, getServerUrl());

    CompletableFuture<String> interceptedFuture = api.async();

    assertThat(interceptedFuture.get(5, TimeUnit.SECONDS)).isEqualTo("intercepted");
    assertThat(methodResults).containsExactly(interceptedFuture);
    assertThat(responseBodies).containsExactly("intercepted");
    assertThat(server.takeRequest().getHeaders().get("X-Test")).isEqualTo("yes");
  }

  @Test
  void withoutAsyncClientCompletableFutureIsDecodedSynchronously() throws Exception {
    List<Type> decodedTypes = new CopyOnWriteArrayList<>();
    server.enqueue(buildMockResponse("decoded"));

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
    assertThat(Types.getRawType(decodedTypes.getFirst())).isEqualTo(CompletableFuture.class);
  }

  @Test
  void capabilityEnrichesAsyncClient() throws Exception {
    AtomicInteger enrichedCalls = new AtomicInteger();
    server.enqueue(buildMockResponse("enriched"));

    MixedApi api =
        Feign.builder()
            .asyncClient(createDefaultAsyncClient())
            .addCapability(
                new Capability() {
                  @Override
                  public AsyncClient enrich(AsyncClient client) {
                    return (request, options) -> {
                      enrichedCalls.incrementAndGet();
                      return client.executeAsync(request, options);
                    };
                  }
                })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("enriched");
    assertThat(enrichedCalls).hasValue(1);
  }

  @Test
  void capabilityIsNotAskedToEnrichAMissingAsyncClient() throws Exception {
    List<AsyncClient> enriched = new CopyOnWriteArrayList<>();
    server.enqueue(buildMockResponse("sync"));

    MixedApi api =
        Feign.builder()
            .addCapability(
                new Capability() {
                  @Override
                  public AsyncClient enrich(AsyncClient client) {
                    enriched.add(client);
                    return client;
                  }
                })
            .target(MixedApi.class, getServerUrl());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(enriched).isEmpty();
  }

  @Test
  void methodInfoResolverDecidesTheDecodedType() throws Exception {
    List<Type> decodedTypes = new CopyOnWriteArrayList<>();
    server.enqueue(buildMockResponse("42"));

    MixedApi api =
        Feign.builder()
            .asyncClient(createDefaultAsyncClient())
            .methodInfoResolver((targetType, method) -> new MethodInfo(Integer.class, true) {})
            .decoder((response, type) -> {
              decodedTypes.add(type);
              return Integer.valueOf((String) new StringDecoder().decode(response, String.class));
            })
            .target(MixedApi.class, getServerUrl());

    assertThat((Object) api.async().get(5, TimeUnit.SECONDS)).isEqualTo(42);
    assertThat(decodedTypes).containsExactly(Integer.class);
  }

  private static AsyncClient optionsCapturingAsyncClient(List<Request.Options> received) {
    return (request, options) -> {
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
  void perCallOptionsArgumentWinsOverBuilderOptions() throws Exception {
    Request.Options options = new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    Request.Options perCall =
        new Request.Options(2, TimeUnit.MILLISECONDS, 2, TimeUnit.MILLISECONDS, true);
    List<Request.Options> received = new CopyOnWriteArrayList<>();

    MixedApi api =
        Feign.builder()
            .options(options)
            .asyncClient(optionsCapturingAsyncClient(received))
            .target(MixedApi.class, "http://localhost:0");

    assertThat(api.asyncWithOptionsArgument(perCall).get(5, TimeUnit.SECONDS)).isEqualTo("ok");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("ok");
    assertThat(api.sync()).isEqualTo("ok");
    assertThat(received).containsExactly(perCall, options, options);
  }
}
