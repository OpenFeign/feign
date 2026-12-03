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

  record FixedRetryContext(
      int attempt,
      Request request,
      Optional<Response> response,
      Throwable failure,
      MethodMetadata methodMetadata,
      Duration elapsedSinceFirstAttempt)
      implements RetryContext {}

  private static RetryContext createFailureContext(int attempt, Throwable failure) {
    return new FixedRetryContext(attempt, REQUEST, Optional.empty(), failure, null, Duration.ZERO);
  }

  private static RetryContext createContextWithResponse(int attempt, int status) {
    Response response =
        Response.builder().status(status).request(REQUEST).headers(Map.of()).build();
    return new FixedRetryContext(
        attempt,
        REQUEST,
        Optional.of(response),
        new FeignException.FeignServerException(status, "failed", REQUEST, null, Map.of()),
        null,
        Duration.ZERO);
  }

  private static RetryPolicy.Builder createBuilderWithFixedClock() {
    return RetryPolicy.builder().currentTimeMillis(() -> NOW);
  }

  @Test
  void defaultsGiveUpOnIoExceptionsAtFifthAttemptWithRetryerDefaultBackoff() {
    RetryPolicy policy = RetryPolicy.newDefaultRetryPolicy();
    IOException failure = new SocketTimeoutException("read timed out");

    assertThat(policy.findRetryDelay(createFailureContext(1, failure)))
        .contains(Duration.ofMillis(150));
    assertThat(policy.findRetryDelay(createFailureContext(2, failure)))
        .contains(Duration.ofMillis(225));
    assertThat(policy.findRetryDelay(createFailureContext(3, failure)))
        .contains(Duration.ofMillis(337));
    assertThat(policy.findRetryDelay(createFailureContext(4, failure)))
        .contains(Duration.ofMillis(506));
    assertThat(policy.findRetryDelay(createFailureContext(5, failure))).isEmpty();
  }

  @Test
  void defaultsRetryErrorResponsesCarryingRetryAfter() {
    RetryPolicy policy = RetryPolicy.newDefaultRetryPolicy();
    RetryableException retryAfterNow =
        new RetryableException(503, "again", HttpMethod.GET, 0L, REQUEST);

    assertThat(policy.findRetryDelay(createFailureContext(1, retryAfterNow)))
        .contains(Duration.ZERO);
    assertThat(policy.findRetryDelay(createContextWithResponse(1, 503))).isEmpty();
  }

  @Test
  void defaultsDoNotRetryNonIoExceptions() {
    assertThat(
            RetryPolicy.newDefaultRetryPolicy()
                .findRetryDelay(createFailureContext(1, new IllegalStateException())))
        .isEmpty();
  }

  @Test
  void defaultsDoNotResendNonIdempotentRequestsThatMayHaveBeenProcessed() {
    RetryContext readTimeout =
        new FixedRetryContext(
            1, POST, Optional.empty(), new SocketTimeoutException(), null, Duration.ZERO);

    assertThat(RetryPolicy.newDefaultRetryPolicy().findRetryDelay(readTimeout)).isEmpty();
  }

  @Test
  void defaultsDoNotResendNonIdempotentRequestsWhoseConnectionFailed() {
    RetryPolicy policy = RetryPolicy.newDefaultRetryPolicy();

    for (IOException failure :
        List.of(
            new ConnectException(),
            new UnknownHostException(),
            new NoRouteToHostException(),
            new SSLHandshakeException("handshake failed"),
            new IOException("wrapped", new ConnectException()))) {
      RetryContext context =
          new FixedRetryContext(1, POST, Optional.empty(), failure, null, Duration.ZERO);
      assertThat(policy.findRetryDelay(context)).as(failure.toString()).isEmpty();
    }
  }

  @Test
  void defaultsDoNotResendNonIdempotentRequestWhoseDecodeFailedAfterAResponse() {
    Response ok = Response.builder().status(200).request(POST).headers(Map.of()).build();
    RetryContext decodeFailure =
        new FixedRetryContext(
            1,
            POST,
            Optional.of(ok),
            new IOException("decode failed", new ConnectException()),
            null,
            Duration.ZERO);

    assertThat(RetryPolicy.newDefaultRetryPolicy().findRetryDelay(decodeFailure)).isEmpty();
  }

  @Test
  void defaultsRetryRetryableExceptionOnNonIdempotentRequest() {
    RetryableException forced =
        new RetryableException(503, "again", HttpMethod.POST, (Long) null, POST);
    RetryContext context =
        new FixedRetryContext(1, POST, Optional.empty(), forced, null, Duration.ZERO);

    assertThat(RetryPolicy.newDefaultRetryPolicy().findRetryDelay(context)).isPresent();
  }

  @Test
  void retryNonIdempotentAppliesConditionsToEveryMethod() {
    RetryContext readTimeout =
        new FixedRetryContext(
            1, POST, Optional.empty(), new SocketTimeoutException(), null, Duration.ZERO);

    assertThat(
            createBuilderWithFixedClock()
                .retryOnException(IOException.class)
                .build()
                .findRetryDelay(readTimeout))
        .isEmpty();
    assertThat(
            createBuilderWithFixedClock()
                .retryOnException(IOException.class)
                .retryNonIdempotent(true)
                .build()
                .findRetryDelay(readTimeout))
        .isPresent();
  }

  @Test
  void retryOnStatusOnlyAppliesToIdempotentRequestsByDefault() {
    Response unavailable = Response.builder().status(503).request(POST).headers(Map.of()).build();
    RetryContext context =
        new FixedRetryContext(
            1,
            POST,
            Optional.of(unavailable),
            new FeignException.FeignServerException(503, "failed", POST, null, Map.of()),
            null,
            Duration.ZERO);

    assertThat(createBuilderWithFixedClock().retryOnStatus(503).build().findRetryDelay(context))
        .isEmpty();
    assertThat(
            createBuilderWithFixedClock()
                .retryOnStatus(503)
                .retryNonIdempotent(true)
                .build()
                .findRetryDelay(context))
        .isPresent();
  }

  @Test
  void backoffIsCappedAtMax() {
    RetryPolicy policy =
        createBuilderWithFixedClock()
            .maxAttempts(10)
            .backoff(Duration.ofMillis(100), Duration.ofMillis(300), 2)
            .retryOnException(IOException.class)
            .build();
    IOException failure = new IOException();

    assertThat(policy.findRetryDelay(createFailureContext(1, failure)))
        .contains(Duration.ofMillis(100));
    assertThat(policy.findRetryDelay(createFailureContext(2, failure)))
        .contains(Duration.ofMillis(200));
    assertThat(policy.findRetryDelay(createFailureContext(3, failure)))
        .contains(Duration.ofMillis(300));
    assertThat(policy.findRetryDelay(createFailureContext(9, failure)))
        .contains(Duration.ofMillis(300));
  }

  @Test
  void retryableExceptionIsAlwaysRetried() {
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, (Long) null, REQUEST);

    assertThat(
            createBuilderWithFixedClock().build().findRetryDelay(createFailureContext(1, failure)))
        .contains(Duration.ofMillis(150));
  }

  @Test
  void retryAfterOfRetryableExceptionIsCappedAtMaxBackoff() {
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, NOW + 5000, REQUEST);

    assertThat(
            createBuilderWithFixedClock().build().findRetryDelay(createFailureContext(1, failure)))
        .contains(Duration.ofSeconds(1));
  }

  @Test
  void retryAfterInThePastRetriesImmediately() {
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, NOW - 5000, REQUEST);

    assertThat(
            createBuilderWithFixedClock().build().findRetryDelay(createFailureContext(1, failure)))
        .contains(Duration.ZERO);
  }

  @Test
  void retryOnStatusMatchesTheResponseStatus() {
    RetryPolicy policy = createBuilderWithFixedClock().retryOnStatus(429, 503).build();

    assertThat(policy.findRetryDelay(createContextWithResponse(1, 503)))
        .contains(Duration.ofMillis(150));
    assertThat(policy.findRetryDelay(createContextWithResponse(1, 429)))
        .contains(Duration.ofMillis(150));
    assertThat(policy.findRetryDelay(createContextWithResponse(1, 500))).isEmpty();
  }

  @Test
  void retryOnExceptionMatchesSubtypes() {
    RetryPolicy policy = createBuilderWithFixedClock().retryOnException(IOException.class).build();

    assertThat(policy.findRetryDelay(createFailureContext(1, new SocketTimeoutException())))
        .isPresent();
    assertThat(policy.findRetryDelay(createFailureContext(1, new IllegalStateException())))
        .isEmpty();
  }

  @Test
  void retryIfAddsACustomCondition() {
    RetryPolicy policy =
        createBuilderWithFixedClock()
            .retryIf(context -> context.failure() instanceof IllegalStateException)
            .build();

    assertThat(policy.findRetryDelay(createFailureContext(1, new IllegalStateException())))
        .isPresent();
    assertThat(policy.findRetryDelay(createFailureContext(1, new IllegalArgumentException())))
        .isEmpty();
  }

  @Test
  void maxAttemptsStopsRetryingEvenRetryableExceptions() {
    RetryPolicy policy = createBuilderWithFixedClock().maxAttempts(2).build();
    RetryableException failure =
        new RetryableException(503, "again", HttpMethod.GET, (Long) null, REQUEST);

    assertThat(policy.findRetryDelay(createFailureContext(1, failure))).isPresent();
    assertThat(policy.findRetryDelay(createFailureContext(2, failure))).isEmpty();
  }

  @Test
  void neverPolicyStopsEvenRetryableExceptions() {
    RetryableException failure = new RetryableException(503, "again", HttpMethod.GET, NOW, REQUEST);

    assertThat(RetryPolicy.never().findRetryDelay(createFailureContext(1, failure))).isEmpty();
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
}
