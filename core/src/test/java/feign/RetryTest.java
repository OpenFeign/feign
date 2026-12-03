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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.codec.DecodeException;
import feign.codec.StringDecoder;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;

@SuppressWarnings("deprecation")
class RetryTest {

  interface Api {
    @RequestLine("POST /")
    String post(String body) throws IOException;

    @RequestLine("POST /")
    String postWithoutBody();
  }

  interface AsyncApi {
    @RequestLine("POST /")
    CompletableFuture<String> post(String body);
  }

  private final AtomicInteger calls = new AtomicInteger();

  private final Client failingOnce =
      (request, options) -> {
        if (calls.incrementAndGet() == 1) {
          throw new IOException("refused");
        }
        return Response.builder()
            .status(200)
            .headers(Collections.emptyMap())
            .request(request)
            .body("success!", UTF_8)
            .build();
      };

  private final Client alwaysFailing =
      (request, options) -> {
        calls.incrementAndGet();
        throw new IOException("refused");
      };

  private static final class CountingRetryer implements Retryer {
    final AtomicInteger retries = new AtomicInteger();

    @Override
    public void continueOrPropagate(RetryableException e) {
      if (retries.incrementAndGet() > 2) {
        throw e;
      }
    }

    @Override
    public Retryer clone() {
      return this;
    }
  }

  @Test
  void withoutRetryPolicyTheRetryerAndPropagationPolicyAreUsed() {
    CountingRetryer retryer = new CountingRetryer();
    Api api =
        Feign.builder()
            .client(alwaysFailing)
            .retryer(retryer)
            .exceptionPropagationPolicy(ExceptionPropagationPolicy.UNWRAP)
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload"))
        .isInstanceOf(IOException.class)
        .hasMessage("refused");
    assertThat(retryer.retries).hasValue(3);
    assertThat(calls).hasValue(3);
  }

  @Test
  void withoutRetryPolicyTheDefaultRetryerResendsPosts() throws IOException {
    Api api =
        Feign.builder()
            .client(failingOnce)
            .decoder(new StringDecoder())
            .target(Api.class, "http://localhost:0");

    assertThat(api.post("payload")).isEqualTo("success!");
    assertThat(calls).hasValue(2);
  }

  @Test
  void retryPolicyReplacesTheRetryerAndPropagationPolicy() {
    Api api =
        Feign.builder()
            .client(alwaysFailing)
            .retryer(
                new Retryer() {
                  @Override
                  public void continueOrPropagate(RetryableException e) {
                    throw new AssertionError("retryer must not be used");
                  }

                  @Override
                  public Retryer clone() {
                    return this;
                  }
                })
            .exceptionPropagationPolicy(ExceptionPropagationPolicy.UNWRAP)
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(3))
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload"))
        .isInstanceOf(RetryableException.class)
        .hasCauseInstanceOf(IOException.class);
    assertThat(calls).hasValue(3);
  }

  @Test
  void retryPolicyDefaultsDoNotResendPostsAfterAnIOException() {
    Api api =
        Feign.builder()
            .client(failingOnce)
            .decoder(new StringDecoder())
            .retryPolicy(RetryPolicy.newDefaultRetryPolicy())
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload")).isInstanceOf(RetryableException.class);
    assertThat(calls).hasValue(1);
  }

  @Test
  void retryPolicyDefaultsDoNotResendAPostWhoseRedirectCannotConnect() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }
    try (MockWebServer origin = new MockWebServer()) {
      origin.enqueue(
          new MockResponse()
              .setResponseCode(303)
              .addHeader("Location", "http://127.0.0.1:" + closedPort + "/"));
      Api api =
          Feign.builder()
              .decoder(new StringDecoder())
              .retryPolicy(RetryPolicy.newDefaultRetryPolicy())
              .target(Api.class, origin.url("/").toString());

      assertThatThrownBy(api::postWithoutBody).isInstanceOf(RetryableException.class);
      assertThat(origin.getRequestCount()).isOne();
    }
  }

  @Test
  void postWhoseDecodeFailsAfterAResponseIsNotResent() {
    Api api =
        Feign.builder()
            .client(
                (request, options) -> {
                  calls.incrementAndGet();
                  return Response.builder()
                      .status(200)
                      .headers(Collections.emptyMap())
                      .request(request)
                      .body("success!", UTF_8)
                      .build();
                })
            .decoder(
                (response, type) -> {
                  throw new IllegalStateException(new ConnectException("from the decoder"));
                })
            .retryPolicy(
                RetryPolicy.builder()
                    .backoff(Duration.ZERO, Duration.ZERO, 1)
                    .retryOnException(DecodeException.class)
                    .build())
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload")).isInstanceOf(DecodeException.class);
    assertThat(calls).hasValue(1);
  }

  @Test
  void builderWithAnAsyncClientUsesTheRetryPolicy() throws IOException {
    Api api =
        Feign.builder()
            .asyncClient(new AsyncClient.Pseudo<>(failingOnce))
            .decoder(new StringDecoder())
            .retryer(Retryer.NEVER_RETRY)
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .target(Api.class, "http://localhost:0");

    assertThat(api.post("payload")).isEqualTo("success!");
    assertThat(calls).hasValue(2);
  }

  @Test
  void asyncBuilderUsesTheRetryPolicy() throws Exception {
    AsyncApi api =
        AsyncFeign.builder()
            .client(new AsyncClient.Pseudo<>(failingOnce))
            .decoder(new StringDecoder())
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .target(AsyncApi.class, "http://localhost:0");

    assertThat(api.post("payload").get(5, TimeUnit.SECONDS)).isEqualTo("success!");
    assertThat(calls).hasValue(2);
  }

  @Test
  void retryPolicyDoesNotRetryAnErrorFromASyncClient() {
    Api api =
        Feign.builder()
            .client(
                (request, options) -> {
                  calls.incrementAndGet();
                  throw new LinkageError("fatal");
                })
            .retryPolicy(retryingAnyFailureUpTo(3))
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload"))
        .isInstanceOf(LinkageError.class)
        .hasMessage("fatal");
    assertThat(calls).hasValue(1);
  }

  @Test
  void retryPolicyDoesNotRetryAnErrorFromAnAsyncClientBehindASyncApi() {
    Api api =
        Feign.builder()
            .asyncClient(failingWithError())
            .retryPolicy(retryingAnyFailureUpTo(3))
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload"))
        .isInstanceOf(LinkageError.class)
        .hasMessage("fatal");
    assertThat(calls).hasValue(1);
  }

  @Test
  void retryPolicyDoesNotRetryAnErrorFromAnAsyncClient() {
    AsyncApi api =
        AsyncFeign.<Void>builder()
            .client(failingWithError())
            .retryPolicy(retryingAnyFailureUpTo(3))
            .target(AsyncApi.class, "http://localhost:0");

    assertThat(api.post("payload"))
        .failsWithin(Duration.ofSeconds(5))
        .withThrowableOfType(ExecutionException.class)
        .withCauseInstanceOf(LinkageError.class);
    assertThat(calls).hasValue(1);
  }

  private static RetryPolicy retryingAnyFailureUpTo(int maxAttempts) {
    return context ->
        context.attempt() < maxAttempts ? Optional.of(Duration.ZERO) : Optional.empty();
  }

  private AsyncClient<Void> failingWithError() {
    return (request, options, requestContext) -> {
      calls.incrementAndGet();
      CompletableFuture<Response> call = new CompletableFuture<>();
      call.completeExceptionally(new LinkageError("fatal"));
      return call;
    };
  }

  @Test
  void capabilityEnrichesTheRetryPolicyOnlyWhenConfigured() {
    List<RetryPolicy> enriched = new CopyOnWriteArrayList<>();
    Capability capability =
        new Capability() {
          @Override
          public RetryPolicy enrich(RetryPolicy retryPolicy) {
            enriched.add(retryPolicy);
            return context -> Optional.empty();
          }
        };

    Feign.builder().addCapability(capability).target(Api.class, "http://localhost:0");
    assertThat(enriched).isEmpty();

    Api api =
        Feign.builder()
            .client(alwaysFailing)
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(3))
            .addCapability(capability)
            .target(Api.class, "http://localhost:0");

    assertThatThrownBy(() -> api.post("payload")).isInstanceOf(RetryableException.class);
    assertThat(enriched).hasSize(1);
    assertThat(calls).hasValue(1);
  }

  @Test
  void asyncBackoffDoesNotBlockTheCompletingThread() throws Exception {
    List<CompletableFuture<Response>> pending = new CopyOnWriteArrayList<>();
    AsyncClient<Void> client =
        (request, options, requestContext) -> {
          CompletableFuture<Response> call = new CompletableFuture<>();
          pending.add(call);
          if (pending.size() > 1) {
            call.complete(
                Response.builder()
                    .status(200)
                    .headers(Collections.emptyMap())
                    .request(request)
                    .body("success!", UTF_8)
                    .build());
          }
          return call;
        };
    AsyncApi api =
        AsyncFeign.<Void>builder()
            .client(client)
            .decoder(new StringDecoder())
            .retryPolicy(
                RetryPolicy.builder()
                    .maxAttempts(2)
                    .backoff(Duration.ofSeconds(1), Duration.ofSeconds(1), 1)
                    .retryOnException(IOException.class)
                    .retryNonIdempotent(true)
                    .build())
            .target(AsyncApi.class, "http://localhost:0");
    ExecutorService completionThread = Executors.newSingleThreadExecutor();
    try {
      CompletableFuture<String> retriedPostResponse = api.post("payload");
      completionThread.execute(
          () -> pending.getFirst().completeExceptionally(new IOException("first")));

      Future<?> otherTask = completionThread.submit(() -> {});

      assertThat(otherTask.get(500, TimeUnit.MILLISECONDS)).isNull();
      assertThat(pending).hasSize(1);
      assertThat(retriedPostResponse.get(5, TimeUnit.SECONDS)).isEqualTo("success!");
      assertThat(pending).hasSize(2);
    } finally {
      completionThread.shutdownNow();
    }
  }
}
