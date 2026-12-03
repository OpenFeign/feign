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

import feign.Request.HttpMethod;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

final class DefaultRetryPolicy implements RetryPolicy {

  /** RFC 9110 section 9.2.2. */
  private static final Set<HttpMethod> IDEMPOTENT =
      EnumSet.of(
          HttpMethod.GET,
          HttpMethod.HEAD,
          HttpMethod.PUT,
          HttpMethod.DELETE,
          HttpMethod.OPTIONS,
          HttpMethod.TRACE);

  private final int maxAttempts;
  private final Duration initialBackoff;
  private final Duration maxBackoff;
  private final double multiplier;
  private final Set<Integer> retryableStatuses;
  private final List<Class<? extends Throwable>> retryableExceptionTypes;
  private final List<Predicate<RetryContext>> retryConditions;
  private final boolean retryNonIdempotent;
  private final LongSupplier currentTimeMillis;

  DefaultRetryPolicy(RetryPolicy.Builder builder) {
    this.maxAttempts = builder.maxAttempts;
    this.initialBackoff = builder.initialBackoff;
    this.maxBackoff = builder.maxBackoff;
    this.multiplier = builder.multiplier;
    this.retryableStatuses = Collections.unmodifiableSet(new HashSet<>(builder.retryableStatuses));
    this.retryableExceptionTypes =
        Collections.unmodifiableList(new ArrayList<>(builder.retryableExceptionTypes));
    this.retryConditions = Collections.unmodifiableList(new ArrayList<>(builder.retryConditions));
    this.retryNonIdempotent = builder.retryNonIdempotent;
    this.currentTimeMillis = builder.currentTimeMillis;
  }

  @Override
  public Optional<Duration> findRetryDelay(RetryContext context) {
    if (context.attempt() >= maxAttempts) {
      return Optional.empty();
    }
    Long retryAfterEpochMillis = findRetryAfterEpochMillis(context);
    if (retryAfterEpochMillis != null) {
      return Optional.of(
          limitToMaxBackoff(
              Duration.ofMillis(
                  Math.max(0, retryAfterEpochMillis - currentTimeMillis.getAsLong()))));
    }
    if (shouldRetry(context)) {
      return Optional.of(computeExponentialBackoffDelay(context.attempt()));
    }
    return Optional.empty();
  }

  private static Long findRetryAfterEpochMillis(RetryContext context) {
    Throwable failure = context.failure();
    return failure instanceof RetryableException
        ? ((RetryableException) failure).retryAfter()
        : null;
  }

  private boolean shouldRetry(RetryContext context) {
    Throwable failure = context.failure();
    if (failure instanceof RetryableException) {
      return true;
    }
    if (canResendRequest(context)) {
      for (Class<? extends Throwable> type : retryableExceptionTypes) {
        if (type.isInstance(failure)) {
          return true;
        }
      }
      if (context
          .response()
          .map(response -> retryableStatuses.contains(response.status()))
          .orElse(false)) {
        return true;
      }
    }
    for (Predicate<RetryContext> condition : retryConditions) {
      if (condition.test(context)) {
        return true;
      }
    }
    return false;
  }

  private boolean canResendRequest(RetryContext context) {
    return retryNonIdempotent || IDEMPOTENT.contains(context.request().httpMethod());
  }

  private Duration computeExponentialBackoffDelay(int attemptNumber) {
    double millis = initialBackoff.toMillis() * Math.pow(multiplier, attemptNumber - 1);
    return limitToMaxBackoff(Duration.ofMillis((long) millis));
  }

  private Duration limitToMaxBackoff(Duration delay) {
    return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
  }
}
