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
package feign.metrics5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import feign.Client;
import feign.Feign;
import feign.RequestLine;
import feign.Response;
import feign.Retryer;
import feign.Target.EmptyTarget;
import io.dropwizard.metrics5.MetricRegistry;
import java.net.URI;
import java.util.Collections;
import org.junit.jupiter.api.Test;

/**
 * An {@link EmptyTarget} has no url: {@code url()} throws an {@link UnsupportedOperationException}.
 * The metrics must not turn a successful call into a failure because of it.
 */
class Metrics5EmptyTargetTest {

  interface AbsoluteUrlClient {

    @RequestLine("GET")
    String get(URI uri);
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
    MetricRegistry registry = new MetricRegistry();
    AbsoluteUrlClient client =
        Feign.builder()
            .client(okClient())
            .retryer(Retryer.NEVER_RETRY)
            .addCapability(new Metrics5Capability(registry))
            .target(EmptyTarget.create(AbsoluteUrlClient.class));

    assertDoesNotThrow(() -> client.get(URI.create("http://absolute.example.com:9000/resource")));

    assertThat(
            registry.getNames().stream()
                .filter(name -> name.toString().startsWith("feign."))
                .findAny())
        .isPresent();
  }
}
