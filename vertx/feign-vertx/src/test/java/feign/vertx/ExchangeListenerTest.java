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
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import feign.ExchangeListener;
import feign.Request;
import feign.Response;
import feign.VertxFeign;
import feign.vertx.testcase.RawServiceAPI;
import io.vertx.core.Vertx;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxTestContext;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class ExchangeListenerTest extends AbstractFeignVertxTest {

  @Test
  void registeredListenerSeesRequestAndResponse(Vertx vertx, VertxTestContext testContext) {
    wireMock.stubFor(
        get(urlEqualTo("/icecream/flavors"))
            .willReturn(aResponse().withStatus(200).withBody("[]")));
    List<String> events = new CopyOnWriteArrayList<>();
    RawServiceAPI client =
        VertxFeign.builder()
            .exchangeListener(
                new ExchangeListener() {
                  @Override
                  public void onRequest(String configKey, Request request) {
                    events.add("request " + configKey);
                  }

                  @Override
                  public Response onResponse(
                      String configKey, Response response, long elapsedTime) {
                    events.add("response " + response.status());
                    return response;
                  }
                })
            .vertx(vertx)
            .webClient(WebClient.create(vertx))
            .target(RawServiceAPI.class, wireMock.baseUrl());

    client
        .getAvailableFlavors()
        .onComplete(
            testContext.succeeding(
                response ->
                    testContext.verify(
                        () -> {
                          assertThat(events)
                              .containsExactly(
                                  "request RawServiceAPI#getAvailableFlavors()", "response 200");
                          testContext.completeNow();
                        })));
  }
}
