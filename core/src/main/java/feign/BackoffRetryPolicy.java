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

import static feign.Util.RETRY_AFTER;

import feign.Request.HttpMethod;
import feign.codec.ErrorDecoder.RetryAfterDecoder;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import javax.net.ssl.SSLHandshakeException;

final class BackoffRetryPolicy implements RetryPolicy {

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
  private final Set<Integer> statuses;
  private final List<Class<? extends Throwable>> exceptions;
  private final List<Predicate<RetryContext>> conditions;
  private final boolean respectRetryAfter;
  private final boolean retryNonIdempotent;
  private final LongSupplier clock;
  private final RetryAfterDecoder retryAfterDecoder;

  BackoffRetryPolicy(
      int maxAttempts,
      Duration initialBackoff,
      Duration maxBackoff,
      double multiplier,
      Set<Integer> statuses,
      List<Class<? extends Throwable>> exceptions,
      List<Predicate<RetryContext>> conditions,
      boolean respectRetryAfter,
      boolean retryNonIdempotent,
      LongSupplier clock) {
    this.maxAttempts = maxAttempts;
    this.initialBackoff = initialBackoff;
    this.maxBackoff = maxBackoff;
    this.multiplier = multiplier;
    this.statuses = statuses;
    this.exceptions = exceptions;
    this.conditions = conditions;
    this.respectRetryAfter = respectRetryAfter;
    this.retryNonIdempotent = retryNonIdempotent;
    this.clock = clock;
    this.retryAfterDecoder =
        new RetryAfterDecoder() {
          @Override
          protected long currentTimeMillis() {
            return clock.getAsLong();
          }
        };
  }

  @Override
  public Optional<Duration> nextDelay(RetryContext context) {
    if (context.attempt() >= maxAttempts) {
      return Optional.empty();
    }
    Long retryAfter = retryAfter(context);
    if (retryAfter != null) {
      return Optional.of(capped(Duration.ofMillis(Math.max(0, retryAfter - clock.getAsLong()))));
    }
    if (shouldRetry(context)) {
      return Optional.of(backoff(context.attempt()));
    }
    return Optional.empty();
  }

  private Long retryAfter(RetryContext context) {
    Throwable failure = context.failure();
    if (failure instanceof RetryableException
        && ((RetryableException) failure).retryAfter() != null) {
      return ((RetryableException) failure).retryAfter();
    }
    if (!respectRetryAfter) {
      return null;
    }
    return context
        .response()
        .filter(response -> response.status() >= 300)
        .map(response -> retryAfterDecoder.apply(firstOrNull(response.headers(), RETRY_AFTER)))
        .orElse(null);
  }

  private boolean shouldRetry(RetryContext context) {
    Throwable failure = context.failure();
    if (failure instanceof RetryableException) {
      return true;
    }
    if (mayResend(context)) {
      for (Class<? extends Throwable> type : exceptions) {
        if (type.isInstance(failure)) {
          return true;
        }
      }
      if (context.response().map(response -> statuses.contains(response.status())).orElse(false)) {
        return true;
      }
    }
    for (Predicate<RetryContext> condition : conditions) {
      if (condition.test(context)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether the request can be sent again although the server may have processed it: always for
   * idempotent methods (RFC 9110 section 9.2.2), and for any method when the connection was never
   * established.
   */
  private boolean mayResend(RetryContext context) {
    return retryNonIdempotent
        || IDEMPOTENT.contains(context.request().httpMethod())
        || neverConnected(context.failure());
  }

  private static boolean neverConnected(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConnectException
          || cause instanceof UnknownHostException
          || cause instanceof NoRouteToHostException
          || cause instanceof SSLHandshakeException) {
        return true;
      }
    }
    return false;
  }

  private Duration backoff(int attempt) {
    double millis = initialBackoff.toMillis() * Math.pow(multiplier, attempt - 1);
    return capped(Duration.ofMillis((long) Math.min(millis, maxBackoff.toMillis())));
  }

  private Duration capped(Duration delay) {
    return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
  }

  private static String firstOrNull(Map<String, Collection<String>> headers, String key) {
    Collection<String> values = headers.get(key);
    return values == null || values.isEmpty() ? null : values.iterator().next();
  }
}
