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

import feign.Client;
import feign.Feign;
import feign.Request;
import feign.Request.HttpMethod;
import feign.RequestLine;
import feign.RequestTemplate;
import feign.Response;
import feign.RetryPolicy;
import feign.Target.EmptyTarget;
import feign.Target.HardCodedTarget;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import java.net.URI;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link TargetHostAndPortFeignObservationConvention}, verifying:
 *
 * <ul>
 *   <li>the {@link DefaultFeignObservationConvention} (the default) never emits host/port;
 *   <li>the opt-in convention emits host and port when the target url has an explicit port;
 *   <li>the opt-in convention emits host and an {@code UNKNOWN} port when the target url has no
 *       explicit port;
 *   <li>an {@link EmptyTarget} (whose {@code url()} throws) never breaks the observation and simply
 *       omits host/port.
 * </ul>
 *
 * <p>No real network is used: the underlying {@link Client} is stubbed to return a canned 200
 * response.
 */
class TargetHostAndPortFeignObservationConventionTest {

  private static final String TARGET_HOST =
      FeignObservationDocumentation.HttpClientTags.TARGET_HOST.asString();
  private static final String TARGET_PORT =
      FeignObservationDocumentation.HttpClientTags.TARGET_PORT.asString();

  interface TestClient {
    @RequestLine("GET /")
    String get();
  }

  interface AbsoluteUrlClient {
    @RequestLine("GET")
    String get(URI uri);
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

  @Test
  void defaultConventionDoesNotEmitHostOrPort() {
    TestClient feignClient =
        Feign.builder()
            .client(okClient())
            .addCapability(new MicrometerObservationCapability(observationRegistry))
            .target(new HardCodedTarget<>(TestClient.class, "http://localhost:8080"));

    feignClient.get();

    TestObservationRegistryAssert.assertThat(observationRegistry)
        .hasSingleObservationThat()
        .hasBeenStopped()
        .doesNotHaveLowCardinalityKeyValueWithKey(TARGET_HOST)
        .doesNotHaveLowCardinalityKeyValueWithKey(TARGET_PORT);
  }

  @Test
  void optInConventionEmitsHostAndPortWhenPortIsPresent() {
    TestClient feignClient =
        Feign.builder()
            .client(okClient())
            .addCapability(
                new MicrometerObservationCapability(
                    observationRegistry, TargetHostAndPortFeignObservationConvention.INSTANCE))
            .target(new HardCodedTarget<>(TestClient.class, "http://example.com:8080"));

    feignClient.get();

    TestObservationRegistryAssert.assertThat(observationRegistry)
        .hasSingleObservationThat()
        .hasBeenStopped()
        .hasLowCardinalityKeyValue(TARGET_HOST, "example.com")
        .hasLowCardinalityKeyValue(TARGET_PORT, "8080");
  }

  @Test
  void optInConventionEmitsHostWithUnknownPortWhenPortIsAbsent() {
    TestClient feignClient =
        Feign.builder()
            .client(okClient())
            .addCapability(
                new MicrometerObservationCapability(
                    observationRegistry, TargetHostAndPortFeignObservationConvention.INSTANCE))
            .target(new HardCodedTarget<>(TestClient.class, "http://example.com"));

    feignClient.get();

    TestObservationRegistryAssert.assertThat(observationRegistry)
        .hasSingleObservationThat()
        .hasBeenStopped()
        .hasLowCardinalityKeyValue(TARGET_HOST, "example.com")
        .hasLowCardinalityKeyValue(
            TARGET_PORT, TargetHostAndPortFeignObservationConvention.UNKNOWN);
  }

  @Test
  void optInConventionIsSafeWithEmptyTarget() {
    AbsoluteUrlClient feignClient =
        Feign.builder()
            .client(okClient())
            .retryPolicy(RetryPolicy.never())
            .addCapability(
                new MicrometerObservationCapability(
                    observationRegistry, TargetHostAndPortFeignObservationConvention.INSTANCE))
            .target(EmptyTarget.create(AbsoluteUrlClient.class));

    // EmptyTarget.url() throws UnsupportedOperationException; the convention must swallow it and
    // simply omit host/port rather than break the observation.
    feignClient.get(URI.create("http://absolute.example.com:9000/resource"));

    TestObservationRegistryAssert.assertThat(observationRegistry)
        .hasSingleObservationThat()
        .hasBeenStopped()
        .doesNotHaveLowCardinalityKeyValueWithKey(TARGET_HOST)
        .doesNotHaveLowCardinalityKeyValueWithKey(TARGET_PORT);
  }

  @Test
  void optInConventionIsSafeWhenTargetUrlIsNotAValidUri() {
    // A target url with a raw space parses fine as a Feign Target but makes new URI(url) throw
    // URISyntaxException; the convention must swallow it and omit host/port.
    RequestTemplate captured = captureRequestTemplate();
    RequestTemplate requestTemplate =
        RequestTemplate.from(captured)
            .feignTarget(new HardCodedTarget<>(TestClient.class, "http://exa mple.com:8080"));
    FeignContext context = contextFor(requestTemplate);

    KeyValues keyValues =
        TargetHostAndPortFeignObservationConvention.INSTANCE.getLowCardinalityKeyValues(context);

    assertThat(keyValues.stream().map(kv -> kv.getKey())).doesNotContain(TARGET_HOST, TARGET_PORT);
  }

  @Test
  void optInConventionIsSafeWhenFeignTargetIsNull() {
    // A RequestTemplate not routed through RequestTemplateFactoryResolver (e.g. a hand-built one
    // from a custom Client or test double) has a null feignTarget(); neither the parent
    // client-name tag nor this convention may throw.
    RequestTemplate captured = captureRequestTemplate();
    RequestTemplate requestTemplate = RequestTemplate.from(captured).feignTarget(null);
    FeignContext context = contextFor(requestTemplate);

    KeyValues keyValues =
        TargetHostAndPortFeignObservationConvention.INSTANCE.getLowCardinalityKeyValues(context);

    assertThat(keyValues.stream().map(kv -> kv.getKey())).doesNotContain(TARGET_HOST, TARGET_PORT);
  }

  /** Drives a real Feign call to capture a fully-formed {@link RequestTemplate}. */
  private static RequestTemplate captureRequestTemplate() {
    AtomicReference<RequestTemplate> ref = new AtomicReference<>();
    Client capturing =
        (request, options) -> {
          ref.set(
              new RequestTemplate()
                  .methodMetadata(request.methodMetadata())
                  .feignTarget(request.feignTarget()));
          return Response.builder()
              .status(200)
              .reason("OK")
              .request(request)
              .headers(Collections.emptyMap())
              .build();
        };
    TestClient feignClient =
        Feign.builder()
            .client(capturing)
            .target(new HardCodedTarget<>(TestClient.class, "http://example.com:8080"));
    feignClient.get();
    return ref.get();
  }

  private static FeignContext contextFor(RequestTemplate requestTemplate) {
    Request request =
        Request.create(
            HttpMethod.GET, "http://localhost/", Collections.emptyMap(), null, requestTemplate);
    FeignContext context = new FeignContext(request);
    context.setResponse(
        Response.builder()
            .status(200)
            .reason("OK")
            .request(request)
            .headers(Collections.emptyMap())
            .build());
    return context;
  }
}
