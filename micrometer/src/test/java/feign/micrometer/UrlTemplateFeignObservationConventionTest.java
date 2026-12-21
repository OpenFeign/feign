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

import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.Param;
import feign.RequestLine;
import feign.Response;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import java.net.URI;
import org.junit.jupiter.api.Test;

class UrlTemplateFeignObservationConventionTest {

  interface TestClient {
    @RequestLine("GET /users/{id}?fields={fields}")
    void user(@Param("id") long id, @Param("fields") String fields);

    @RequestLine("GET")
    void absoluteUrl(URI uri);

    @RequestLine("GET")
    void root();
  }

  private final TestObservationRegistry registry = TestObservationRegistry.create();

  private final TestClient client =
      Feign.builder()
          .client((request, options) -> Response.builder().request(request).status(204).build())
          .addCapability(
              new MicrometerObservationCapability(
                  registry, UrlTemplateFeignObservationConvention.INSTANCE))
          .target(TestClient.class, "https://example.com");

  @Test
  void recordsOnlyTheDeclaredPathForTracingAndKeepsMetricTags() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    try {
      registry.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));

      client.user(42, "email");

      TestObservationRegistryAssert.assertThat(registry)
          .hasSingleObservationThat()
          .hasBeenStopped()
          .hasHighCardinalityKeyValue("url.template", "/users/{id}")
          .hasLowCardinalityKeyValue("http.url", "/users/{id}?fields={fields}");

      var id = meters.get("http.client.requests").timer().getId();
      assertThat(id.getTag("http.url")).isEqualTo("/users/{id}?fields={fields}");
      assertThat(id.getTag("url.template")).isNull();
    } finally {
      meters.close();
    }
  }

  @Test
  void usesRootForAnEmptyMethodPath() {
    client.root();

    TestObservationRegistryAssert.assertThat(registry)
        .hasSingleObservationThat()
        .hasHighCardinalityKeyValue("url.template", "/");
  }

  @Test
  void omitsTemplateWhenTheEntireUrlIsSuppliedAtRuntime() {
    client.absoluteUrl(URI.create("https://example.com/private/42"));

    TestObservationRegistryAssert.assertThat(registry)
        .hasSingleObservationThat()
        .doesNotHaveHighCardinalityKeyValueWithKey("url.template");
  }
}
