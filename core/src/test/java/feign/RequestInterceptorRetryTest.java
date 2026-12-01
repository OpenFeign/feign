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

import static feign.assertj.MockWebServerAssertions.assertThat;
import static org.assertj.core.data.MapEntry.entry;

import feign.Request.HttpMethod;
import feign.core.DefaultRetryer;
import feign.core.codec.StringDecoder;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Characterization tests for the interceptor and retry interaction documented on {@link
 * RequestInterceptor} and {@link Retryer}: each retry attempt re-runs the interceptors on the same
 * request template, so appended values accumulate across attempts unless the interceptor clears
 * them first.
 */
class RequestInterceptorRetryTest {

  private static final Long NO_RETRY_AFTER = null;

  public final MockWebServer server = new MockWebServer();

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void afterEachTest() throws IOException {
    server.close();
  }

  interface Api {

    @RequestLine("POST /")
    String post();
  }

  private Api api(RequestInterceptor interceptor) {
    return Feign.builder()
        .decoder(new StringDecoder())
        .retryer(new DefaultRetryer(1, 1, 2))
        .errorDecoder(
            (_, response) ->
                new RetryableException(
                    response.status(),
                    "retry",
                    HttpMethod.POST,
                    NO_RETRY_AFTER,
                    response.request()))
        .requestInterceptor(interceptor)
        .target(Api.class, "http://localhost:" + server.getPort());
  }

  @Test
  void interceptorAppendedValuesAccumulateAcrossRetryAttempts() throws Exception {
    server.enqueue(new MockResponse.Builder().code(500).body("boom").build());
    server.enqueue(new MockResponse.Builder().body("success!").build());
    AtomicInteger invocations = new AtomicInteger();

    String response =
        api(template -> template.header("X-Checksum", "c-" + invocations.incrementAndGet())).post();

    assertThat(response).isEqualTo("success!");
    assertThat(server.takeRequest())
        .hasHeaders(entry("X-Checksum", Collections.singletonList("c-1")));
    assertThat(server.takeRequest()).hasHeaders(entry("X-Checksum", Arrays.asList("c-1", "c-2")));
  }

  @Test
  void clearingValuesBeforeAppendingKeepsSingleValueAcrossRetryAttempts() throws Exception {
    server.enqueue(new MockResponse.Builder().code(500).body("boom").build());
    server.enqueue(new MockResponse.Builder().body("success!").build());
    AtomicInteger invocations = new AtomicInteger();

    String response =
        api(template -> {
              template.header("X-Checksum", Collections.emptyList());
              template.header("X-Checksum", "c-" + invocations.incrementAndGet());
            })
            .post();

    assertThat(response).isEqualTo("success!");
    assertThat(server.takeRequest())
        .hasHeaders(entry("X-Checksum", Collections.singletonList("c-1")));
    assertThat(server.takeRequest())
        .hasHeaders(entry("X-Checksum", Collections.singletonList("c-2")));
  }
}
