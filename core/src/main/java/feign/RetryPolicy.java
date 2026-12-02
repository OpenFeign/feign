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

import feign.codec.ErrorDecoder;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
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
 * {@link ErrorDecoder}. Successful attempts are never retried.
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
 *             .build())
 * </pre>
 *
 * <p>Retries re-apply {@link RequestInterceptor}s to the same {@link RequestTemplate}.
 *
 * <p>In Feign 13, retry policies are optional. You turn them on with {@link
 * BaseBuilder#retryPolicy(RetryPolicy)}, and they then replace the {@link Retryer} and {@link
 * ExceptionPropagationPolicy}. In Feign 14, they are the only way to retry.
 *
 * @since 13.20
 */
@FunctionalInterface
public interface RetryPolicy {

  /**
   * Returns how long to wait before the next attempt, or empty to stop and propagate the failure.
   */
  Optional<Duration> findRetryDelay(RetryContext context);

  /** A policy that never retries. */
  static RetryPolicy never() {
    return context -> Optional.empty();
  }

  /**
   * The policy Feign 14 uses if you do not set one. It tries up to 5 times and retries {@link
   * RetryableException}s, which the default {@link ErrorDecoder} returns for error responses with a
   * {@code Retry-After} header, and {@link IOException}s of idempotent requests. It waits 150ms,
   * 225ms, 337ms and 506ms between tries, or as long as {@code Retry-After} asks, but no more than
   * one second.
   *
   * <p>In Feign 13 the default is different: without {@link BaseBuilder#retryPolicy(RetryPolicy)}
   * Feign uses the {@link Retryer}, whose default also retries {@link IOException}s of
   * non-idempotent requests such as {@code POST}. To keep this old behaviour use {@code
   * builder().retryOnException(IOException.class).retryNonIdempotent(true)}.
   */
  static RetryPolicy newDefaultRetryPolicy() {
    return builder().retryOnException(IOException.class).build();
  }

  static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a policy that retries if any condition is met, up to {@link #maxAttempts maxAttempts}. A
   * {@link RetryableException} always causes a retry, because that is how an {@link ErrorDecoder}
   * signals a retry.
   *
   * <p>{@link #retryOnException} and {@link #retryOnStatus} only work for idempotent requests. A
   * non-idempotent request such as {@code POST} is resent only with {@link #retryNonIdempotent
   * retryNonIdempotent(true)}.
   */
  final class Builder {

    int maxAttempts = 5;
    Duration initialBackoff = Duration.ofMillis(150);
    Duration maxBackoff = Duration.ofSeconds(1);
    double multiplier = 1.5;
    final Set<Integer> retryableStatuses = new HashSet<>();
    final List<Class<? extends Throwable>> retryableExceptionTypes = new ArrayList<>();
    final List<Predicate<RetryContext>> retryConditions = new ArrayList<>();
    boolean retryNonIdempotent;
    LongSupplier currentTimeMillis = System::currentTimeMillis;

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
        this.retryableStatuses.add(status);
      }
      return this;
    }

    /** Retries when the attempt failed with an instance of one of these types. */
    @SafeVarargs
    public final Builder retryOnException(Class<? extends Throwable>... types) {
      for (Class<? extends Throwable> type : types) {
        this.retryableExceptionTypes.add(checkNotNull(type, "type"));
      }
      return this;
    }

    /** Retries when {@code condition} matches the failed attempt. */
    public Builder retryIf(Predicate<RetryContext> condition) {
      this.retryConditions.add(checkNotNull(condition, "condition"));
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

    Builder currentTimeMillis(LongSupplier currentTimeMillis) {
      this.currentTimeMillis = currentTimeMillis;
      return this;
    }

    public RetryPolicy build() {
      return new DefaultRetryPolicy(this);
    }
  }
}
