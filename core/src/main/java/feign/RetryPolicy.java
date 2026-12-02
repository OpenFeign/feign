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

import static feign.Util.checkArgument;
import static feign.Util.checkNotNull;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Decides whether a failed attempt is retried and how long to wait before the next one.
 *
 * <p>A policy is consulted every time an attempt fails: the {@link Client} raised an {@link
 * IOException}, or handling the response raised an exception, typically the one returned by the
 * {@link feign.codec.ErrorDecoder}. Successful attempts are never retried.
 *
 * <p>One instance serves every invocation of every method of a client, concurrently, so
 * implementations must be stateless and thread-safe. Everything known about the current invocation
 * is in the {@link RetryContext}.
 *
 * <pre>
 * Feign.builder()
 *     .retryPolicy(
 *         RetryPolicy.builder()
 *             .maxAttempts(3)
 *             .backoff(Duration.ofMillis(200), Duration.ofSeconds(2), 2)
 *             .retryOnStatus(429, 503)
 *             .retryOnException(IOException.class)
 *             .respectRetryAfter(true)
 *             .build())
 * </pre>
 *
 * <p>When retries are exhausted, the last failure is propagated. An {@link IOException} is
 * propagated wrapped in a {@link RetryableException}.
 *
 * <p>When a request is retried, the request building chain is re-run: {@link RequestInterceptor}s
 * are applied again to the same {@link RequestTemplate} instance. Values appended by an interceptor
 * are therefore carried over from the previous attempt; an interceptor that computes per-attempt
 * values should clear them first.
 *
 * <p>Retry policies are opt-in in Feign 13: they apply only once set with {@link
 * BaseBuilder#retryPolicy(RetryPolicy)}, and then replace the {@link Retryer} and {@link
 * ExceptionPropagationPolicy}. Feign 14 makes them the only retry mechanism.
 *
 * @since 13.20
 */
@FunctionalInterface
public interface RetryPolicy {

  /**
   * Returns how long to wait before the next attempt, or empty to stop and propagate the failure.
   */
  Optional<Duration> nextDelay(RetryContext context);

  /** A policy that never retries. */
  static RetryPolicy never() {
    return context -> Optional.empty();
  }

  /**
   * The policy Feign 14 uses when none is configured: up to 5 attempts, retrying {@link
   * RetryableException}s, error responses carrying a {@code Retry-After} header, and {@link
   * IOException}s of idempotent requests or of connections that were never established. Waits
   * 150ms, 225ms, 337ms and 506ms between attempts, or as long as {@code Retry-After} asks, up to
   * one second.
   *
   * <p>In Feign 13 this is not the default: without {@link BaseBuilder#retryPolicy(RetryPolicy)}
   * the {@link Retryer} is used, and its default also retries {@link IOException}s of
   * non-idempotent requests such as {@code POST}. To keep that behaviour use {@code
   * builder().retryOnException(IOException.class).respectRetryAfter(true).retryNonIdempotent(true)}.
   */
  static RetryPolicy defaults() {
    return builder().retryOnException(IOException.class).respectRetryAfter(true).build();
  }

  static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a policy that retries when any of its conditions matches, up to {@link #maxAttempts
   * maxAttempts}. A {@link RetryableException} is always retried, as it is how an {@link
   * feign.codec.ErrorDecoder} asks for a retry.
   *
   * <p>{@link #retryOnException} and {@link #retryOnStatus} only apply to requests that can safely
   * be sent twice: idempotent methods ({@code GET}, {@code HEAD}, {@code PUT}, {@code DELETE},
   * {@code OPTIONS}, {@code TRACE}), or any method when the connection was never established
   * ({@link java.net.ConnectException}, {@link java.net.UnknownHostException}, {@link
   * java.net.NoRouteToHostException}, {@link javax.net.ssl.SSLHandshakeException}). Use {@link
   * #retryNonIdempotent} to lift this restriction.
   */
  final class Builder {

    private int maxAttempts = 5;
    private Duration initialBackoff = Duration.ofMillis(150);
    private Duration maxBackoff = Duration.ofSeconds(1);
    private double multiplier = 1.5;
    private final Set<Integer> statuses = new HashSet<>();
    private final List<Class<? extends Throwable>> exceptions = new ArrayList<>();
    private final List<Predicate<RetryContext>> conditions = new ArrayList<>();
    private boolean respectRetryAfter;
    private boolean retryNonIdempotent;
    private LongSupplier clock = System::currentTimeMillis;

    Builder() {}

    /** Total number of attempts, the first one included. Defaults to {@code 5}. */
    public Builder maxAttempts(int maxAttempts) {
      checkArgument(maxAttempts >= 1, "maxAttempts must be at least 1, was %s", maxAttempts);
      this.maxAttempts = maxAttempts;
      return this;
    }

    /**
     * Waits {@code initial} after the first failed attempt, then multiplies the wait by {@code
     * multiplier} after every further failure, never waiting longer than {@code max}. {@code
     * Retry-After} delays are also capped at {@code max}. Defaults to 150ms, 1s and 1.5.
     */
    public Builder backoff(Duration initial, Duration max, double multiplier) {
      checkNotNull(initial, "initial");
      checkNotNull(max, "max");
      checkArgument(!initial.isNegative(), "initial must not be negative, was %s", initial);
      checkArgument(max.compareTo(initial) >= 0, "max must not be less than initial, was %s", max);
      checkArgument(multiplier >= 1, "multiplier must be at least 1, was %s", multiplier);
      this.initialBackoff = initial;
      this.maxBackoff = max;
      this.multiplier = multiplier;
      return this;
    }

    /** Retries when the failed attempt received a response with one of these statuses. */
    public Builder retryOnStatus(int... statuses) {
      for (int status : statuses) {
        this.statuses.add(status);
      }
      return this;
    }

    /** Retries when the attempt failed with an instance of one of these types. */
    @SafeVarargs
    public final Builder retryOnException(Class<? extends Throwable>... types) {
      for (Class<? extends Throwable> type : types) {
        this.exceptions.add(checkNotNull(type, "type"));
      }
      return this;
    }

    /** Retries when {@code condition} matches the failed attempt. */
    public Builder retryIf(Predicate<RetryContext> condition) {
      this.conditions.add(checkNotNull(condition, "condition"));
      return this;
    }

    /**
     * When {@code true}, an error response carrying a {@code Retry-After} header is retried, after
     * the delay the header asks for. A date in the past retries immediately.
     */
    public Builder respectRetryAfter(boolean respectRetryAfter) {
      this.respectRetryAfter = respectRetryAfter;
      return this;
    }

    /**
     * When {@code true}, {@link #retryOnException} and {@link #retryOnStatus} also apply to
     * non-idempotent requests such as {@code POST}, which the server may then process twice.
     * Defaults to {@code false}.
     */
    public Builder retryNonIdempotent(boolean retryNonIdempotent) {
      this.retryNonIdempotent = retryNonIdempotent;
      return this;
    }

    Builder clock(LongSupplier clock) {
      this.clock = clock;
      return this;
    }

    public RetryPolicy build() {
      return new BackoffRetryPolicy(
          maxAttempts,
          initialBackoff,
          maxBackoff,
          multiplier,
          Collections.unmodifiableSet(new HashSet<>(statuses)),
          Collections.unmodifiableList(new ArrayList<>(exceptions)),
          Collections.unmodifiableList(new ArrayList<>(conditions)),
          respectRetryAfter,
          retryNonIdempotent,
          clock);
    }
  }
}
