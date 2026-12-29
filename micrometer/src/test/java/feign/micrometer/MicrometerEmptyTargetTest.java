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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import feign.Client;
import feign.Contract;
import feign.Feign;
import feign.MethodMetadata;
import feign.RequestLine;
import feign.Response;
import feign.Retryer;
import feign.Target.EmptyTarget;
import feign.Target.HardCodedTarget;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * An {@link EmptyTarget} has no url: {@code url()} throws an {@link UnsupportedOperationException}.
 * The observation conventions already handle that defensively (they simply omit the host and port
 * tags), the timers and counters must not crash on an EmptyTarget either.
 */
class MicrometerEmptyTargetTest {

  interface AbsoluteUrlClient {

    @RequestLine("GET")
    String get(URI uri);
  }

  private SimpleMeterRegistry registry;

  @BeforeEach
  void setUp() {
    registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, new MockClock());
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
  void successfulCallWithEmptyTargetIsNotMaskedByMetrics() {
    AbsoluteUrlClient client =
        Feign.builder()
            .client(okClient())
            .retryer(Retryer.NEVER_RETRY)
            .addCapability(new MicrometerCapability(registry))
            .target(EmptyTarget.create(AbsoluteUrlClient.class));

    assertDoesNotThrow(() -> client.get(URI.create("http://absolute.example.com:9000/resource")));

    // the metrics are still recorded, they simply carry no host tag
    List<Meter> feignMeters =
        registry.getMeters().stream()
            .filter(meter -> meter.getId().getName().startsWith("feign."))
            .toList();
    assertThat(feignMeters).isNotEmpty();
    assertThat(feignMeters).allSatisfy(meter -> assertThat(meter.getId().getTag("host")).isNull());
  }

  @Test
  void tagResolverSupportsEmptyTarget() {
    FeignMetricTagResolver resolver = new FeignMetricTagResolver();
    List<MethodMetadata> metadata =
        new Contract.Default().parseAndValidateMetadata(AbsoluteUrlClient.class);
    EmptyTarget<AbsoluteUrlClient> target = EmptyTarget.create(AbsoluteUrlClient.class);

    Tags tags = assertDoesNotThrow(() -> resolver.tag(metadata.get(0), target));

    assertThat(tags.stream().filter(tag -> tag.getKey().equals("host")).findAny()).isEmpty();
    assertThat(tags.stream().filter(tag -> tag.getKey().equals("client")).findAny()).isPresent();
  }

  /** Pin: targets that do have an url keep their host tag. */
  @Test
  void hardCodedTargetHostIsStillExtracted() {
    FeignMetricTagResolver resolver = new FeignMetricTagResolver();
    List<MethodMetadata> metadata =
        new Contract.Default().parseAndValidateMetadata(AbsoluteUrlClient.class);

    Tags tags =
        resolver.tag(
            metadata.get(0),
            new HardCodedTarget<>(AbsoluteUrlClient.class, "http://example.com:8080/api"));

    assertThat(tags.stream().filter(tag -> tag.getKey().equals("host")).findAny().get().getValue())
        .isEqualTo("example.com");
  }

  /** Pin: an unparseable target url keeps the first twenty characters fallback. */
  @Test
  void invalidTargetUrlStillFallsBackToFirstTwentyCharacters() {
    FeignMetricTagResolver resolver = new FeignMetricTagResolver();
    List<MethodMetadata> metadata =
        new Contract.Default().parseAndValidateMetadata(AbsoluteUrlClient.class);

    Tags tags =
        resolver.tag(
            metadata.get(0), new HardCodedTarget<>(AbsoluteUrlClient.class, "http://exa mple.com"));

    assertThat(tags.stream().filter(tag -> tag.getKey().equals("host")).findAny().get().getValue())
        .isEqualTo("http://exa mple.com");
  }
}
