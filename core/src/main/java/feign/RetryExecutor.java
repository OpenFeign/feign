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
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs the attempts of one method according to a {@link RetryPolicy}, blocking between attempts for
 * synchronous calls and scheduling the next attempt for asynchronous ones.
 */
final class RetryExecutor {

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

  RetryExecutor(RetryPolicy policy, MethodMetadata metadata, Logger logger, Logger.Level logLevel) {
    this.policy = checkNotNull(policy, "retryPolicy");
    this.metadata = checkNotNull(metadata, "metadata");
    this.logger = checkNotNull(logger, "logger");
    this.logLevel = checkNotNull(logLevel, "logLevel");
  }

  Object execute(Attempt<Object> attempt) throws Throwable {
    long start = System.nanoTime();
    for (int number = 1; ; number++) {
      Exchange exchange = new Exchange();
      try {
        return attempt.run(exchange);
      } catch (Exception failure) {
        Optional<Duration> delay = nextDelay(number, start, exchange, failure);
        if (!delay.isPresent()) {
          throw propagate(failure, exchange);
        }
        prepareRetry(exchange);
        try {
          sleep(delay.get());
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          Throwable propagated = propagate(failure, exchange);
          propagated.addSuppressed(interrupted);
          throw propagated;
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
   * Runs the attempts without blocking: a delay schedules the next attempt rather than waiting for
   * it. The first attempt runs on the calling thread, and an exception it throws before returning a
   * future propagates directly.
   */
  CompletableFuture<Object> executeAsync(Attempt<CompletableFuture<Object>> attempt)
      throws Throwable {
    AsyncRun run = new AsyncRun(attempt);
    Exchange exchange = new Exchange();
    run.whenAttemptCompletes(exchange, attempt.run(exchange));
    return run.result;
  }

  /**
   * The attempts of one asynchronous invocation. Attempts are run from a drain loop, so attempts
   * that fail synchronously and are retried without delay iterate instead of nesting on the stack.
   */
  private final class AsyncRun {
    private final Attempt<CompletableFuture<Object>> attempt;
    private final long start = System.nanoTime();
    private final RetryingFuture<Object> result = new RetryingFuture<>();
    private final AtomicInteger pendingRuns = new AtomicInteger();
    private volatile int number = 1;

    private AsyncRun(Attempt<CompletableFuture<Object>> attempt) {
      this.attempt = attempt;
    }

    private void runNext() {
      if (pendingRuns.getAndIncrement() != 0) {
        return;
      }
      do {
        if (!result.isDone()) {
          Exchange exchange = new Exchange();
          CompletableFuture<Object> inFlight;
          try {
            inFlight = attempt.run(exchange);
          } catch (Throwable failure) {
            inFlight = new CompletableFuture<>();
            inFlight.completeExceptionally(failure);
          }
          whenAttemptCompletes(exchange, inFlight);
        }
      } while (pendingRuns.decrementAndGet() != 0);
    }

    private void whenAttemptCompletes(Exchange exchange, CompletableFuture<Object> inFlight) {
      result.track(inFlight);
      int current = number;
      inFlight.whenComplete(
          (value, error) -> {
            if (error == null) {
              result.complete(value);
              return;
            }
            try {
              Throwable failure = unwrap(error);
              Optional<Duration> delay =
                  result.isDone() ? Optional.empty() : nextDelay(current, start, exchange, failure);
              if (!delay.isPresent()) {
                closeResponse(exchange);
                result.completeExceptionally(propagate(failure, exchange));
                return;
              }
              prepareRetry(exchange);
              number = current + 1;
              if (delay.get().isZero()) {
                runNext();
              } else {
                schedule(delay.get(), this::runNext);
              }
            } catch (Throwable unexpected) {
              result.completeExceptionally(unexpected);
            }
          });
    }
  }

  /**
   * Asks the policy for the delay before the next attempt. Empty when no request was sent or the
   * policy gives up.
   */
  Optional<Duration> nextDelay(int attempt, long startNanos, Exchange exchange, Throwable failure) {
    Request request = exchange.request;
    if (request == null) {
      return Optional.empty();
    }
    Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
    Optional<Duration> delay =
        policy.nextDelay(
            new Context(attempt, request, exchange.response, failure, metadata, elapsed));
    return checkNotNull(delay, "nextDelay result of %s", policy)
        .map(value -> value.isNegative() ? Duration.ZERO : value);
  }

  /** Runs {@code task} on the common pool once {@code delay} has elapsed. */
  static void schedule(Duration delay, Runnable task) {
    Scheduler.INSTANCE.schedule(
        () -> ForkJoinPool.commonPool().execute(task), delay.toNanos(), TimeUnit.NANOSECONDS);
  }

  private static final class Scheduler {
    static final ScheduledExecutorService INSTANCE =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "feign-retry-scheduler");
              thread.setDaemon(true);
              return thread;
            });
  }

  /** Closes the failed attempt's response and logs the retry. */
  void prepareRetry(Exchange exchange) {
    closeResponse(exchange);
    if (logLevel != Logger.Level.NONE) {
      logger.logRetry(metadata.configKey(), logLevel);
    }
  }

  /** The exception surfaced to the caller once retries stop. */
  static Throwable propagate(Throwable failure, Exchange exchange) {
    if (failure instanceof IOException && exchange.request != null) {
      return errorExecuting(exchange.request, (IOException) failure);
    }
    return failure;
  }

  private static void closeResponse(Exchange exchange) {
    Response response = exchange.response;
    if (response != null && response.body() != null) {
      ensureClosed(response.body());
    }
  }

  private static Throwable unwrap(Throwable error) {
    while ((error instanceof CompletionException || error instanceof ExecutionException)
        && error.getCause() != null) {
      error = error.getCause();
    }
    return error;
  }

  /** Forwards cancellation to the attempt in flight, so cancelling stops the retry chain. */
  static final class RetryingFuture<T> extends CompletableFuture<T> {
    private volatile CompletableFuture<?> inFlight;

    void track(CompletableFuture<?> attempt) {
      inFlight = attempt;
      if (isCancelled()) {
        attempt.cancel(true);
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

  private static final class Context implements RetryContext {
    private final int attempt;
    private final Request request;
    private final Response response;
    private final Throwable failure;
    private final MethodMetadata methodMetadata;
    private final Duration elapsed;

    private Context(
        int attempt,
        Request request,
        Response response,
        Throwable failure,
        MethodMetadata methodMetadata,
        Duration elapsed) {
      this.attempt = attempt;
      this.request = request;
      this.response = response;
      this.failure = failure;
      this.methodMetadata = methodMetadata;
      this.elapsed = elapsed;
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
    public Duration elapsed() {
      return elapsed;
    }
  }
}
