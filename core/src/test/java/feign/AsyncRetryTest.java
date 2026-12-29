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

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AsyncRetryTest {

  interface Api {
    @RequestLine("GET /")
    CompletableFuture<String> get();
  }

  private final List<CompletableFuture<Response>> clientCalls = new CopyOnWriteArrayList<>();

  private final AsyncClient<Void> pendingClient =
      (request, options, requestContext) -> {
        CompletableFuture<Response> call = new CompletableFuture<>();
        clientCalls.add(call);
        return call;
      };

  private Api createApiWithRetryPolicy(RetryPolicy retryPolicy) {
    return AsyncFeign.<Void>builder()
        .client(pendingClient)
        .retryPolicy(retryPolicy)
        .target(Api.class, "http://localhost:0");
  }

  @Test
  void cancelDuringRetryDecisionStopsTheRetryChain() throws Exception {
    CountDownLatch retryDecisionStarted = new CountDownLatch(1);
    CountDownLatch outerCancelled = new CountDownLatch(1);
    Api api =
        createApiWithRetryPolicy(context -> {
          retryDecisionStarted.countDown();
          awaitUninterruptibly(outerCancelled);
          return Optional.of(Duration.ZERO);
        });

    CompletableFuture<String> cancelledGetFuture = api.get();
    Thread firstCallFailure =
        new Thread(() -> clientCalls.getFirst().completeExceptionally(new IOException("first")));
    firstCallFailure.start();
    assertThat(retryDecisionStarted.await(5, TimeUnit.SECONDS)).isTrue();

    cancelledGetFuture.cancel(true);
    outerCancelled.countDown();
    firstCallFailure.join(TimeUnit.SECONDS.toMillis(5));

    assertThat(cancelledGetFuture).isCancelled();
    assertThat(clientCalls).hasSize(1);
  }

  @Test
  void cancelAfterRetryStartedStopsTheRetryChain() {
    Api api = createApiWithRetryPolicy(context -> Optional.of(Duration.ZERO));

    CompletableFuture<String> result = api.get();
    clientCalls.getFirst().completeExceptionally(new IOException("first"));
    assertThat(clientCalls).hasSize(2);

    result.cancel(true);
    clientCalls.get(1).completeExceptionally(new IOException("second"));

    assertThat(result).isCancelled();
    assertThat(clientCalls).hasSize(2);
  }

  @Test
  void cancelReachesTheClientCallInFlight() {
    Api api = createApiWithRetryPolicy(context -> Optional.of(Duration.ZERO));

    CompletableFuture<String> result = api.get();
    result.cancel(true);

    assertThat(clientCalls).hasSize(1);
    assertThat(clientCalls.getFirst()).isCancelled();
  }

  @Test
  void delayDoesNotBlockTheCompletingThread() throws Exception {
    Api api = createApiWithRetryPolicy(context -> Optional.of(Duration.ofMillis(500)));

    CompletableFuture<String> result = api.get();
    long start = System.nanoTime();
    clientCalls.getFirst().completeExceptionally(new IOException("first"));

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(250));
    assertThat(clientCalls).hasSize(1);
    awaitExactClientCallCount(2);
    result.cancel(true);
  }

  @Test
  void cancelDuringDelaySkipsTheNextAttempt() throws Exception {
    Api api = createApiWithRetryPolicy(context -> Optional.of(Duration.ofMillis(100)));

    CompletableFuture<String> result = api.get();
    clientCalls.getFirst().completeExceptionally(new IOException("first"));
    result.cancel(true);
    Thread.sleep(400);

    assertThat(result).isCancelled();
    assertThat(clientCalls).hasSize(1);
  }

  @Test
  void zeroDelayRetriesOfSynchronousFailuresDoNotGrowTheStack() {
    int attempts = 10_000;
    int[] clientCallCount = {0};
    Api api =
        AsyncFeign.<Void>builder()
            .client((request, options, requestContext) -> {
              clientCallCount[0]++;
              return CompletableFuture.failedFuture(new IOException("refused"));
            })
            .retryPolicy(context ->
                context.attempt() < attempts ? Optional.of(Duration.ZERO) : Optional.empty())
            .target(Api.class, "http://localhost:0");

    assertThat(api.get())
        .failsWithin(Duration.ofSeconds(30))
        .withThrowableOfType(ExecutionException.class)
        .withCauseInstanceOf(RetryableException.class);
    assertThat(clientCallCount[0]).isEqualTo(attempts);
  }

  private void awaitExactClientCallCount(int expectedCallCount) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (clientCalls.size() < expectedCallCount && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(clientCalls).hasSize(expectedCallCount);
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
