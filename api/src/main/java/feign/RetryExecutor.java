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

import static feign.FeignException.errorExecuting;
import static feign.Util.checkNotNull;
import static feign.Util.ensureClosed;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Runs the attempts of one method according to a {@link RetryPolicy}, blocking between attempts for
 * synchronous calls and scheduling the next attempt for asynchronous ones.
 */
final class RetryExecutor {

  private static final BiConsumer<Duration, Runnable> JDK_SCHEDULER =
      (delay, task) ->
          CompletableFuture.delayedExecutor(delay.toNanos(), TimeUnit.NANOSECONDS).execute(task);

  /** One attempt, which records the request it sends and the response it receives. */
  interface Attempt<R> {
    R run(Exchange exchange) throws Throwable;
  }

  static final class Exchange {
    volatile Request request;
    volatile Response response;
  }

  private final RetryPolicy policy;
  private final MethodMetadata metadata;
  private final Logger logger;
  private final Logger.Level logLevel;
  private final BiConsumer<Duration, Runnable> scheduler;

  RetryExecutor(
      RetryPolicy policy,
      MethodMetadata metadata,
      Logger logger,
      Logger.Level logLevel,
      BiConsumer<Duration, Runnable> scheduler) {
    this.policy = checkNotNull(policy, "retryPolicy");
    this.metadata = checkNotNull(metadata, "metadata");
    this.logger = checkNotNull(logger, "logger");
    this.logLevel = checkNotNull(logLevel, "logLevel");
    this.scheduler = checkNotNull(scheduler, "scheduler");
  }

  static RetryExecutor forMethod(MethodHandlerConfiguration configuration) {
    return new RetryExecutor(
        configuration.getRetryPolicy(),
        configuration.getMetadata(),
        configuration.getLogger(),
        configuration.getLogLevel(),
        JDK_SCHEDULER);
  }

  Object executeBlocking(Attempt<Object> attempt) throws Throwable {
    long startNanos = System.nanoTime();
    for (int attemptNumber = 1; ; attemptNumber++) {
      Exchange exchange = new Exchange();
      try {
        return attempt.run(exchange);
      } catch (Exception failure) {
        Optional<Duration> delay = findRetryDelay(attemptNumber, startNanos, exchange, failure);
        if (delay.isEmpty()) {
          throw finalFailure(failure, exchange);
        }
        closeResponseAndLogRetry(exchange);
        try {
          sleep(delay.get());
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          Throwable finalFailure = finalFailure(failure, exchange);
          finalFailure.addSuppressed(interrupted);
          throw finalFailure;
        }
      }
    }
  }

  private static void sleep(Duration delay) throws InterruptedException {
    if (Thread.currentThread().isInterrupted()) {
      throw new InterruptedException();
    }
    TimeUnit.NANOSECONDS.sleep(delay.toNanos());
  }

  /**
   * Runs the attempts without blocking: a delay schedules the next attempt instead of waiting for
   * it. The first attempt runs on the calling thread. If it throws an exception before returning a
   * future, that exception propagates directly.
   */
  CompletableFuture<Object> executeAsync(Attempt<CompletableFuture<Object>> attempt)
      throws Throwable {
    AsyncRetryInvocation invocation = new AsyncRetryInvocation(attempt);
    Exchange exchange = new Exchange();
    invocation.retryOrCompleteWhenAttemptEnds(1, exchange, attempt.run(exchange));
    return invocation.retriedFuture;
  }

  /**
   * The attempts of one asynchronous invocation. Every retry goes through the scheduler, so retries
   * without delay do not nest on the stack.
   */
  private final class AsyncRetryInvocation {
    private final Attempt<CompletableFuture<Object>> attempt;
    private final long startNanos = System.nanoTime();
    private final RetryingFuture<Object> retriedFuture = new RetryingFuture<>();

    private AsyncRetryInvocation(Attempt<CompletableFuture<Object>> attempt) {
      this.attempt = attempt;
    }

    private void runAttempt(int attemptNumber) {
      if (retriedFuture.isDone()) {
        return;
      }
      Exchange exchange = new Exchange();
      CompletableFuture<Object> inFlightAttempt;
      try {
        inFlightAttempt = attempt.run(exchange);
      } catch (Throwable failure) {
        inFlightAttempt = CompletableFuture.failedFuture(failure);
      }
      retryOrCompleteWhenAttemptEnds(attemptNumber, exchange, inFlightAttempt);
    }

    private void retryOrCompleteWhenAttemptEnds(
        int attemptNumber, Exchange exchange, CompletableFuture<Object> inFlightAttempt) {
      retriedFuture.forwardCancellationTo(inFlightAttempt);
      inFlightAttempt.whenComplete(
          (value, error) -> {
            if (error == null) {
              retriedFuture.complete(value);
              return;
            }
            try {
              Throwable failure = stripCompletionWrappers(error);
              Optional<Duration> delay =
                  retriedFuture.isDone()
                      ? Optional.empty()
                      : findRetryDelay(attemptNumber, startNanos, exchange, failure);
              if (delay.isEmpty()) {
                retriedFuture.completeExceptionally(finalFailure(failure, exchange));
                return;
              }
              closeResponseAndLogRetry(exchange);
              scheduler.accept(delay.get(), () -> runAttempt(attemptNumber + 1));
            } catch (Throwable unexpected) {
              retriedFuture.completeExceptionally(unexpected);
            }
          });
    }
  }

  /**
   * Asks the policy for the delay before the next attempt. Empty when the failure is an {@link
   * Error}, the request body cannot be sent again or the policy gives up.
   */
  private Optional<Duration> findRetryDelay(
      int attemptNumber, long startNanos, Exchange exchange, Throwable failure) {
    Request request = exchange.request;
    if (failure instanceof Error
        || request == null
        || request.body().map(body -> !body.isRepeatable()).orElse(false)) {
      return Optional.empty();
    }
    Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
    Optional<Duration> delay =
        policy.findRetryDelay(
            new AttemptContext(
                attemptNumber, request, exchange.response, failure, metadata, elapsed));
    return checkNotNull(delay, "findRetryDelay result of %s", policy)
        .map(value -> value.isNegative() ? Duration.ZERO : value);
  }

  private void closeResponseAndLogRetry(Exchange exchange) {
    Response response = exchange.response;
    if (response != null && response.body() != null) {
      ensureClosed(response.body());
    }
    if (logLevel != Logger.Level.NONE) {
      logger.logRetry(metadata.configKey(), logLevel);
    }
  }

  private static Throwable finalFailure(Throwable failure, Exchange exchange) {
    if (failure instanceof IOException && exchange.request != null) {
      return errorExecuting(exchange.request, (IOException) failure);
    }
    return failure;
  }

  private static Throwable stripCompletionWrappers(Throwable asyncFailure) {
    while ((asyncFailure instanceof CompletionException
            || asyncFailure instanceof ExecutionException)
        && asyncFailure.getCause() != null) {
      asyncFailure = asyncFailure.getCause();
    }
    return asyncFailure;
  }

  /** Forwards cancellation to the attempt in flight, so cancelling stops the retry chain. */
  static final class RetryingFuture<T> extends CompletableFuture<T> {
    private volatile CompletableFuture<?> inFlight;

    void forwardCancellationTo(CompletableFuture<?> inFlightAttempt) {
      inFlight = inFlightAttempt;
      if (isCancelled()) {
        inFlightAttempt.cancel(true);
      }
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      boolean cancelled = super.cancel(mayInterruptIfRunning);
      CompletableFuture<?> attempt = inFlight;
      if (attempt != null) {
        attempt.cancel(mayInterruptIfRunning);
      }
      return cancelled;
    }
  }

  private static final class AttemptContext implements RetryContext {
    private final int attempt;
    private final Request request;
    private final Response response;
    private final Throwable failure;
    private final MethodMetadata methodMetadata;
    private final Duration elapsedSinceFirstAttempt;

    private AttemptContext(
        int attempt,
        Request request,
        Response response,
        Throwable failure,
        MethodMetadata methodMetadata,
        Duration elapsedSinceFirstAttempt) {
      this.attempt = attempt;
      this.request = request;
      this.response = response;
      this.failure = failure;
      this.methodMetadata = methodMetadata;
      this.elapsedSinceFirstAttempt = elapsedSinceFirstAttempt;
    }

    @Override
    public int attempt() {
      return attempt;
    }

    @Override
    public Request request() {
      return request;
    }

    @Override
    public Optional<Response> response() {
      return Optional.ofNullable(response);
    }

    @Override
    public Throwable failure() {
      return failure;
    }

    @Override
    public MethodMetadata methodMetadata() {
      return methodMetadata;
    }

    @Override
    public Duration elapsedSinceFirstAttempt() {
      return elapsedSinceFirstAttempt;
    }
  }
}
