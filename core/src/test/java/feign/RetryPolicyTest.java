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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import feign.Request.HttpMethod;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

  private static final Request REQUEST =
      Request.create(HttpMethod.GET, "/", Map.of(), Request.Body.empty(), null);
  private static final Request POST =
      Request.create(HttpMethod.POST, "/", Map.of(), Request.Body.create("payload"), null);
  private static final long NOW = 1_000_000L;

  record Context(
      int attempt,
      Request request,
      Optional<Response> response,
      Throwable failure,
      MethodMetadata methodMetadata,
      Duration elapsed)
      implements RetryContext {}

  private static RetryContext failedWith(int attempt, Throwable failure) {
    return new Context(attempt, REQUEST, Optional.empty(), failure, null, Duration.ZERO);
  }

  private static RetryContext responded(int attempt, int status, String retryAfter) {
    Map<String, Collection<String>> headers =
        retryAfter == null ? Map.of() : Map.of("Retry-After", List.of(retryAfter));
    Response response = Response.builder().status(status).request(REQUEST).headers(headers).build();
    return new Context(
        attempt,
        REQUEST,
        Optional.of(response),
        new FeignException.FeignServerException(status, "failed", REQUEST, null, headers),
        null,
        Duration.ZERO);
  }

  private static RetryPolicy.Builder builder() {
    return RetryPolicy.builder().clock(() -> NOW);
  }

  @Test
  void defaultsRetryIoExceptionsFiveTimesWithTheBackoffOfDefaultRetryer() {
    RetryPolicy policy = RetryPolicy.defaults();
    IOException failure = new SocketTimeoutException("read timed out");

    assertThat(policy.nextDelay(failedWith(1, failure))).contains(Duration.ofMillis(150));
    assertThat(policy.nextDelay(failedWith(2, failure))).contains(Duration.ofMillis(225));
    assertThat(policy.nextDelay(failedWith(3, failure))).contains(Duration.ofMillis(337));
    assertThat(policy.nextDelay(failedWith(4, failure))).contains(Duration.ofMillis(506));
    assertThat(policy.nextDelay(failedWith(5, failure))).isEmpty();
  }

  @Test
  void defaultsRetryErrorResponsesCarryingRetryAfter() {
    RetryPolicy policy = RetryPolicy.defaults();

    assertThat(policy.nextDelay(responded(1, 503, "0"))).contains(Duration.ZERO);
    assertThat(policy.nextDelay(responded(1, 503, null))).isEmpty();
  }

  @Test
  void defaultsDoNotRetryOtherFailures() {
    assertThat(RetryPolicy.defaults().nextDelay(failedWith(1, new IllegalStateException())))
        .isEmpty();
  }

  @Test
  void defaultsDoNotResendNonIdempotentRequestsThatMayHaveBeenProcessed() {
    RetryContext readTimeout =
        new Context(1, POST, Optional.empty(), new SocketTimeoutException(), null, Duration.ZERO);

    assertThat(RetryPolicy.defaults().nextDelay(readTimeout)).isEmpty();
  }

  @Test
  void defaultsResendAnyMethodWhenTheConnectionWasNeverEstablished() {
    RetryPolicy policy = RetryPolicy.defaults();

    for (IOException failure :
        List.of(
            new ConnectException(),
            new UnknownHostException(),
            new NoRouteToHostException(),
            new SSLHandshakeException("handshake failed"),
            new IOException("wrapped", new ConnectException()))) {
      RetryContext context = new Context(1, POST, Optional.empty(), failure, null, Duration.ZERO);
      assertThat(policy.nextDelay(context)).as(failure.toString()).isPresent();
    }
  }

  @Test
  void nonIdempotentRequestsAreStillRetriedWhenAsked() {
    RetryableException forced =
        new RetryableException(503, "again", HttpMethod.POST, (Long) null, POST);
    RetryContext context = new Context(1, POST, Optional.empty(), forced, null, Duration.ZERO);

    assertThat(RetryPolicy.defaults().nextDelay(context)).isPresent();
  }

  @Test
  void retryNonIdempotentAppliesConditionsToEveryMethod() {
    RetryContext readTimeout =
        new Context(1, POST, Optional.empty(), new SocketTimeoutException(), null, Duration.ZERO);

    assertThat(builder().retryOnException(IOException.class).build().nextDelay(readTimeout))
        .isEmpty();
    assertThat(
            builder()
                .retryOnException(IOException.class)
                .retryNonIdempotent(true)
                .build()
                .nextDelay(readTimeout))
        .isPresent();
  }

  @Test
  void retryOnStatusOnlyAppliesToIdempotentRequestsByDefault() {
    Response unavailable = Response.builder().status(503).request(POST).headers(Map.of()).build();
    RetryContext context =
        new Context(
            1,
            POST,
            Optional.of(unavailable),
            new FeignException.FeignServerException(503, "failed", POST, null, Map.of()),
            null,
            Duration.ZERO);

    assertThat(builder().retryOnStatus(503).build().nextDelay(context)).isEmpty();
    assertThat(builder().retryOnStatus(503).retryNonIdempotent(true).build().nextDelay(context))
        .isPresent();
  }

  @Test
  void backoffIsCappedAtMax() {
    RetryPolicy policy =
        builder()
            .maxAttempts(10)
            .backoff(Duration.ofMillis(100), Duration.ofMillis(300), 2)
            .retryOnException(IOException.class)
            .build();
    IOException failure = new IOException();

    assertThat(policy.nextDelay(failedWith(1, failure))).contains(Duration.ofMillis(100));
    assertThat(policy.nextDelay(failedWith(2, failure))).contains(Duration.ofMillis(200));
    assertThat(policy.nextDelay(failedWith(3, failure))).contains(Duration.ofMillis(300));
    assertThat(policy.nextDelay(failedWith(9, failure))).contains(Duration.ofMillis(300));
  }

  @Test
  void retryableExceptionIsAlwaysRetried() {
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, (Long) null, REQUEST);

    assertThat(builder().build().nextDelay(failedWith(1, failure)))
        .contains(Duration.ofMillis(150));
  }

  @Test
  void retryAfterOfRetryableExceptionIsCappedAtMaxBackoff() {
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, NOW + 5000, REQUEST);

    assertThat(builder().build().nextDelay(failedWith(1, failure))).contains(Duration.ofSeconds(1));
  }

  @Test
  void retryAfterInThePastRetriesImmediately() {
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, NOW - 5000, REQUEST);

    assertThat(builder().build().nextDelay(failedWith(1, failure))).contains(Duration.ZERO);
  }

  @Test
  void retryAfterHeaderInSecondsIsRespected() {
    RetryPolicy policy =
        builder()
            .respectRetryAfter(true)
            .backoff(Duration.ofMillis(10), Duration.ofSeconds(10), 2)
            .build();

    assertThat(policy.nextDelay(responded(1, 429, "2"))).contains(Duration.ofSeconds(2));
  }

  @Test
  void retryAfterHeaderDateIsRespectedAndPastDatesRetryImmediately() {
    RetryPolicy policy =
        builder()
            .respectRetryAfter(true)
            .backoff(Duration.ofMillis(10), Duration.ofSeconds(10), 2)
            .build();
    String inThreeSeconds = httpDate(NOW + 3000);
    String threeSecondsAgo = httpDate(NOW - 3000);

    assertThat(policy.nextDelay(responded(1, 503, inThreeSeconds))).contains(Duration.ofSeconds(3));
    assertThat(policy.nextDelay(responded(1, 503, threeSecondsAgo))).contains(Duration.ZERO);
  }

  @Test
  void unparseableRetryAfterHeaderFallsBackToConditions() {
    RetryPolicy policy = builder().respectRetryAfter(true).retryOnStatus(503).build();

    assertThat(policy.nextDelay(responded(1, 503, "soon"))).contains(Duration.ofMillis(150));
    assertThat(policy.nextDelay(responded(1, 500, "soon"))).isEmpty();
  }

  @Test
  void retryAfterHeaderIsIgnoredUnlessRespected() {
    assertThat(builder().build().nextDelay(responded(1, 503, "1"))).isEmpty();
  }

  @Test
  void retryAfterHeaderOnSuccessfulStatusIsIgnored() {
    RetryPolicy policy = builder().respectRetryAfter(true).build();

    assertThat(policy.nextDelay(responded(1, 200, "1"))).isEmpty();
  }

  @Test
  void retryOnStatusMatchesTheResponseStatus() {
    RetryPolicy policy = builder().retryOnStatus(429, 503).build();

    assertThat(policy.nextDelay(responded(1, 503, null))).contains(Duration.ofMillis(150));
    assertThat(policy.nextDelay(responded(1, 429, null))).contains(Duration.ofMillis(150));
    assertThat(policy.nextDelay(responded(1, 500, null))).isEmpty();
  }

  @Test
  void retryOnExceptionMatchesSubtypes() {
    RetryPolicy policy = builder().retryOnException(IOException.class).build();

    assertThat(policy.nextDelay(failedWith(1, new SocketTimeoutException()))).isPresent();
    assertThat(policy.nextDelay(failedWith(1, new IllegalStateException()))).isEmpty();
  }

  @Test
  void retryIfAddsACustomCondition() {
    RetryPolicy policy =
        builder().retryIf(context -> context.failure() instanceof IllegalStateException).build();

    assertThat(policy.nextDelay(failedWith(1, new IllegalStateException()))).isPresent();
    assertThat(policy.nextDelay(failedWith(1, new IllegalArgumentException()))).isEmpty();
  }

  @Test
  void maxAttemptsStopsEvenForcedRetries() {
    RetryPolicy policy = builder().maxAttempts(2).build();
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, (Long) null, REQUEST);

    assertThat(policy.nextDelay(failedWith(1, failure))).isPresent();
    assertThat(policy.nextDelay(failedWith(2, failure))).isEmpty();
  }

  @Test
  void neverDoesNotRetryEvenRetryableExceptions() {
    RetryableException failure = new RetryableException(503, "again", HttpMethod.GET, NOW, REQUEST);

    assertThat(RetryPolicy.never().nextDelay(failedWith(1, failure))).isEmpty();
  }

  @Test
  void builderRejectsInvalidSettings() {
    assertThatIllegalArgumentException().isThrownBy(() -> RetryPolicy.builder().maxAttempts(0));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> RetryPolicy.builder().backoff(Duration.ofMillis(-1), Duration.ofSeconds(1), 2));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> RetryPolicy.builder().backoff(Duration.ofSeconds(2), Duration.ofSeconds(1), 2));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> RetryPolicy.builder().backoff(Duration.ofMillis(1), Duration.ofSeconds(1), 0.5));
  }

  private static String httpDate(long epochMillis) {
    return DateTimeFormatter.RFC_1123_DATE_TIME.format(
        Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC));
  }
}
