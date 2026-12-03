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
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import feign.Request.HttpMethod;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RetryExecutorTest {

  private static final Request REQUEST = Request.create(HttpMethod.GET, "/", Map.of(), null, null);

  private final MethodMetadata metadata = new MethodMetadata().configKey("Api#get()");
  private final List<RetryContext> contexts = new ArrayList<>();

  private RetryExecutor createRetryExecutor(Optional<Duration> retryDelay) {
    return new RetryExecutor(
        context -> {
          contexts.add(context);
          return retryDelay;
        },
        metadata,
        new Logger.NoOpLogger(),
        Logger.Level.NONE,
        (delay, task) ->
            CompletableFuture.delayedExecutor(delay.toNanos(), TimeUnit.NANOSECONDS).execute(task));
  }

  @Test
  void retriesUntilSuccessAndClosesTheRetriedResponse() throws Throwable {
    CloseTrackingInputStream body = new CloseTrackingInputStream();
    Response unavailable =
        Response.builder().status(503).request(REQUEST).headers(Map.of()).body(body, 3).build();
    FeignException failure =
        new FeignException.FeignServerException(503, "unavailable", REQUEST, null, Map.of());
    int[] attempts = {0};

    Object executedResult =
        createRetryExecutor(Optional.of(Duration.ZERO))
            .executeBlocking(
                exchange -> {
                  exchange.request = REQUEST;
                  if (attempts[0]++ == 0) {
                    exchange.response = unavailable;
                    throw failure;
                  }
                  return "ok";
                });

    assertThat(executedResult).isEqualTo("ok");
    assertThat(body.closed).isTrue();
    assertThat(contexts).hasSize(1);
    RetryContext context = contexts.getFirst();
    assertThat(context.attempt()).isOne();
    assertThat(context.request()).isSameAs(REQUEST);
    assertThat(context.response()).containsSame(unavailable);
    assertThat(context.failure()).isSameAs(failure);
    assertThat(context.methodMetadata()).isSameAs(metadata);
    assertThat(context.elapsedSinceFirstAttempt()).isGreaterThanOrEqualTo(Duration.ZERO);
  }

  @Test
  void ioExceptionReachesThePolicyUnwrappedAndPropagatesWrapped() {
    IOException failure = new IOException("connection reset");

    RetryableException propagated =
        assertThatExceptionOfType(RetryableException.class)
            .isThrownBy(
                () ->
                    createRetryExecutor(Optional.empty())
                        .executeBlocking(
                            exchange -> {
                              exchange.request = REQUEST;
                              throw failure;
                            }))
            .actual();

    assertThat(propagated.getCause()).isSameAs(failure);
    assertThat(propagated.status()).isEqualTo(-1);
    assertThat(contexts.getFirst().failure()).isSameAs(failure);
    assertThat(contexts.getFirst().response()).isEmpty();
  }

  @Test
  void policyIsNotConsultedWhenTheBodyCannotBeSentAgain() {
    Request.Body body = outputStream -> outputStream.write(1);
    Request streamingRequest = Request.create(HttpMethod.POST, "/", Map.of(), body, null);
    IllegalStateException failure = new IllegalStateException();

    assertThatExceptionOfType(IllegalStateException.class)
        .isThrownBy(
            () ->
                createRetryExecutor(Optional.of(Duration.ZERO))
                    .executeBlocking(
                        exchange -> {
                          exchange.request = streamingRequest;
                          throw failure;
                        }));

    assertThat(contexts).isEmpty();
  }

  @Test
  void errorsAreNeverRetried() {
    assertThatExceptionOfType(AssertionError.class)
        .isThrownBy(
            () ->
                createRetryExecutor(Optional.of(Duration.ZERO))
                    .executeBlocking(
                        exchange -> {
                          exchange.request = REQUEST;
                          throw new AssertionError();
                        }));

    assertThat(contexts).isEmpty();
  }

  @Test
  void asyncErrorsAreNeverRetried() throws Throwable {
    AssertionError failure = new AssertionError();
    int[] attempts = {0};

    CompletableFuture<Object> executionFuture =
        createRetryExecutor(Optional.of(Duration.ZERO))
            .executeAsync(
                exchange -> {
                  exchange.request = REQUEST;
                  attempts[0]++;
                  return CompletableFuture.failedFuture(failure);
                });

    assertThat(executionFuture)
        .failsWithin(Duration.ofSeconds(1))
        .withThrowableOfType(ExecutionException.class)
        .havingCause()
        .isSameAs(failure);
    assertThat(attempts[0]).isOne();
    assertThat(contexts).isEmpty();
  }

  @Test
  void negativeDelayRetriesImmediately() throws Throwable {
    int[] attempts = {0};

    Object executedValue =
        createRetryExecutor(Optional.of(Duration.ofSeconds(-5)))
            .executeBlocking(
                exchange -> {
                  exchange.request = REQUEST;
                  if (attempts[0]++ == 0) {
                    throw new IOException();
                  }
                  return "ok";
                });

    assertThat(executedValue).isEqualTo("ok");
  }

  @Test
  void asyncPolicySeesTheCauseOfCompletionExceptions() throws Throwable {
    IOException failure = new IOException("connection reset");

    CompletableFuture<Object> executionFuture =
        createRetryExecutor(Optional.empty())
            .executeAsync(
                exchange -> {
                  exchange.request = REQUEST;
                  return CompletableFuture.failedFuture(new CompletionException(failure));
                });

    assertThat(executionFuture)
        .failsWithin(Duration.ofSeconds(1))
        .withThrowableOfType(ExecutionException.class)
        .havingCause()
        .isInstanceOf(RetryableException.class)
        .havingCause()
        .isSameAs(failure);
    assertThat(contexts.getFirst().failure()).isSameAs(failure);
  }

  @Test
  void asyncRetriesUntilSuccess() throws Throwable {
    int[] attempts = {0};

    CompletableFuture<Object> result =
        createRetryExecutor(Optional.of(Duration.ofMillis(10)))
            .executeAsync(
                exchange -> {
                  exchange.request = REQUEST;
                  if (attempts[0]++ < 2) {
                    return CompletableFuture.failedFuture(new IOException());
                  }
                  return CompletableFuture.completedFuture("ok");
                });

    assertThat(result).succeedsWithin(Duration.ofSeconds(5)).isEqualTo("ok");
    assertThat(contexts).extracting(RetryContext::attempt).containsExactly(1, 2);
  }

  @Test
  void asyncExceptionThrownByTheFirstAttemptPropagatesDirectly() {
    IllegalStateException failure = new IllegalStateException();

    assertThatExceptionOfType(IllegalStateException.class)
        .isThrownBy(
            () ->
                createRetryExecutor(Optional.of(Duration.ZERO))
                    .executeAsync(
                        exchange -> {
                          throw failure;
                        }));
  }

  private static final class CloseTrackingInputStream extends ByteArrayInputStream {
    boolean closed;

    CloseTrackingInputStream() {
      super(new byte[] {1, 2, 3});
    }

    @Override
    public void close() throws IOException {
      closed = true;
      super.close();
    }
  }
}
