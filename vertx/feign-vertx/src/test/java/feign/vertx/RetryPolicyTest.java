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
package feign.vertx;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static feign.vertx.TestUtils.MAPPER;
import static feign.vertx.testcase.domain.Flavor.FLAVORS_JSON;
import static org.assertj.core.api.Assertions.assertThat;

import feign.FeignException;
import feign.RetryPolicy;
import feign.VertxFeign;
import feign.jackson.JacksonDecoder;
import feign.vertx.testcase.IcecreamServiceApi;
import io.vertx.core.Vertx;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxTestContext;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RetryPolicyTest extends AbstractFeignVertxTest {

  private static IcecreamServiceApi createIcecreamApiRetryingOn503(Vertx vertx, int maxAttempts) {
    return VertxFeign.builder()
        .vertx(vertx)
        .webClient(WebClient.create(vertx))
        .decoder(new JacksonDecoder(MAPPER))
        .retryPolicy(
            RetryPolicy.builder()
                .maxAttempts(maxAttempts)
                .backoff(Duration.ofMillis(50), Duration.ofMillis(50), 1)
                .retryOnStatus(503)
                .build())
        .target(IcecreamServiceApi.class, wireMock.baseUrl());
  }

  @BeforeEach
  void resetWireMock() {
    wireMock.resetAll();
  }

  @Test
  void retriesConfiguredStatusUntilSuccess(Vertx vertx, VertxTestContext testContext) {
    wireMock.stubFor(
        get(urlEqualTo("/icecream/flavors"))
            .inScenario("retry-policy")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(503))
            .willSetStateTo("recovered"));
    wireMock.stubFor(
        get(urlEqualTo("/icecream/flavors"))
            .inScenario("retry-policy")
            .whenScenarioStateIs("recovered")
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(FLAVORS_JSON)));

    createIcecreamApiRetryingOn503(vertx, 3)
        .getAvailableFlavors()
        .onComplete(
            testContext.succeeding(
                flavors ->
                    testContext.verify(
                        () -> {
                          assertThat(flavors).isNotEmpty();
                          wireMock.verify(2, getRequestedFor(urlEqualTo("/icecream/flavors")));
                          testContext.completeNow();
                        })));
  }

  @Test
  void stopsAfterMaxAttempts(Vertx vertx, VertxTestContext testContext) {
    wireMock.stubFor(get(urlEqualTo("/icecream/flavors")).willReturn(aResponse().withStatus(503)));

    createIcecreamApiRetryingOn503(vertx, 2)
        .getAvailableFlavors()
        .onComplete(
            testContext.failing(
                failure ->
                    testContext.verify(
                        () -> {
                          assertThat(failure).isInstanceOf(FeignException.ServiceUnavailable.class);
                          wireMock.verify(2, getRequestedFor(urlEqualTo("/icecream/flavors")));
                          testContext.completeNow();
                        })));
  }

  @Test
  void doesNotRetryAnError(Vertx vertx, VertxTestContext testContext) {
    wireMock.stubFor(
        get(urlEqualTo("/icecream/flavors"))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(FLAVORS_JSON)));

    VertxFeign.builder()
        .vertx(vertx)
        .webClient(WebClient.create(vertx))
        .decoder(
            (response, type) -> {
              throw new LinkageError("fatal");
            })
        .retryPolicy(
            context -> context.attempt() < 3 ? Optional.of(Duration.ZERO) : Optional.empty())
        .target(IcecreamServiceApi.class, wireMock.baseUrl())
        .getAvailableFlavors()
        .onComplete(
            testContext.failing(
                failure ->
                    testContext.verify(
                        () -> {
                          assertThat(failure).isInstanceOf(LinkageError.class);
                          wireMock.verify(1, getRequestedFor(urlEqualTo("/icecream/flavors")));
                          testContext.completeNow();
                        })));
  }
}
