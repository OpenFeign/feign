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
package feign.micrometer;

import feign.Client;
import feign.Feign;
import feign.Param;
import feign.RequestLine;
import feign.Response;
import feign.Target.HardCodedTarget;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UrlTemplateFeignObservationConventionTest {

  private static final String URL_TEMPLATE =
      FeignObservationDocumentation.HttpClientTags.URL_TEMPLATE.asString();
  private static final String TEMPLATE = "/users/{id}?fields={fields}";

  interface TestClient {
    @RequestLine("GET /users/{id}?fields={fields}")
    String get(@Param("id") String id, @Param("fields") String fields);
  }

  private TestObservationRegistry observationRegistry;

  @BeforeEach
  void setUp() {
    this.observationRegistry = TestObservationRegistry.create();
  }

  private static Client okClient() {
    return (request, options) ->
        Response.builder()
            .status(200)
            .reason("OK")
            .request(request)
            .headers(Collections.emptyMap())
            .build();
  }

  private TestClient clientWith(MicrometerObservationCapability capability) {
    return Feign.builder()
        .client(okClient())
        .addCapability(capability)
        .target(new HardCodedTarget<>(TestClient.class, "http://localhost:8080"));
  }

  @Test
  void defaultConventionDoesNotEmitUrlTemplate() {
    clientWith(new MicrometerObservationCapability(observationRegistry)).get("42", "name");

    TestObservationRegistryAssert.assertThat(observationRegistry)
        .hasSingleObservationThat()
        .hasBeenStopped()
        .hasOnlyKeys("http.method", "http.url", "http.status_code", "clientName");
  }

  @Test
  void optInConventionEmitsUrlTemplateOnTopOfTheDefaultKeys() {
    clientWith(
            new MicrometerObservationCapability(
                observationRegistry, UrlTemplateFeignObservationConvention.INSTANCE))
        .get("42", "name");

    TestObservationRegistryAssert.assertThat(observationRegistry)
        .hasSingleObservationThat()
        .hasBeenStopped()
        .hasOnlyKeys("http.method", "http.url", URL_TEMPLATE, "http.status_code", "clientName")
        .hasLowCardinalityKeyValue("http.url", TEMPLATE)
        .hasLowCardinalityKeyValue(URL_TEMPLATE, TEMPLATE);
  }
}
