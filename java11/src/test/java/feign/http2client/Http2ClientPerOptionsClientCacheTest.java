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
package feign.http2client;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Request.Options;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class Http2ClientPerOptionsClientCacheTest {

  @Test
  void concurrentGetOrCreateClientBuildsOneHttpClientSharedByAllCallers() throws Exception {
    final int callerCount = 16;
    final int rounds = 10;
    final Options customTimeoutOptions =
        new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, true);
    final ExecutorService executor = Executors.newFixedThreadPool(callerCount);
    try {
      for (int round = 0; round < rounds; round++) {
        final Http2Client http2Client = new Http2Client();
        final CountDownLatch callersReadyLatch = new CountDownLatch(callerCount);
        final CountDownLatch startGate = new CountDownLatch(1);
        final List<Future<HttpClient>> futures = new ArrayList<>(callerCount);

        for (int i = 0; i < callerCount; i++) {
          futures.add(
              executor.submit(() -> {
                callersReadyLatch.countDown();
                assertThat(startGate.await(10, TimeUnit.SECONDS)).isTrue();
                return http2Client.getOrCreateClient(customTimeoutOptions);
              }));
        }

        assertThat(callersReadyLatch.await(10, TimeUnit.SECONDS)).isTrue();
        startGate.countDown();

        final Set<HttpClient> returnedClients = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Future<HttpClient> future : futures) {
          returnedClients.add(future.get(10, TimeUnit.SECONDS));
        }

        assertThat(returnedClients)
            .as("round %d should return the same HttpClient instance to all callers", round)
            .hasSize(1);
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void sharesDefaultClientAndBuildsOneCachedClientPerTimeoutAndRedirectSetting() {
    final HttpClient wrapped =
        HttpClient.newBuilder()
            .followRedirects(Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    final Http2Client http2Client = new Http2Client(wrapped);

    final Options defaultOptions = new Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    assertThat(http2Client.getOrCreateClient(defaultOptions)).isSameAs(wrapped);

    final Options customTimeoutOptions =
        new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, true);
    final HttpClient customTimeoutClient = http2Client.getOrCreateClient(customTimeoutOptions);
    final HttpClient repeatedLookupCustomTimeoutClient =
        http2Client.getOrCreateClient(customTimeoutOptions);
    assertThat(customTimeoutClient).isNotSameAs(wrapped);
    assertThat(repeatedLookupCustomTimeoutClient).isSameAs(customTimeoutClient);

    final Options noRedirectOptions = new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, false);
    final HttpClient noRedirectClient = http2Client.getOrCreateClient(noRedirectOptions);
    assertThat(noRedirectClient).isNotSameAs(customTimeoutClient);
    assertThat(noRedirectClient.followRedirects()).isEqualTo(Redirect.NEVER);
  }
}
