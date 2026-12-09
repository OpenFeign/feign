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

import static feign.Util.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import feign.Request;
import feign.Request.HttpMethod;
import feign.Request.Options;
import feign.Response;
import feign.Util;
import java.io.IOException;
import java.net.http.HttpClient;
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
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests concurrent caching of request-scoped {@link HttpClient} instances in {@link Http2Client}.
 */
@Timeout(30)
class Http2ClientConcurrentCacheTest {

  private final MockWebServer server = new MockWebServer();

  @AfterEach
  void shutdown() throws IOException {
    server.close();
  }

  @Test
  void concurrentFirstCallsBuildSingleClient() throws Exception {
    final int threads = 16;
    final int rounds = 10;
    final Options customOptions = new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, true);
    final ExecutorService executor = Executors.newFixedThreadPool(threads);
    try {
      for (int round = 0; round < rounds; round++) {
        final AtomicInteger buildCount = new AtomicInteger();
        final Http2Client client = countingHttp2Client(buildCount);
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final List<Future<HttpClient>> futures = new ArrayList<>(threads);

        for (int i = 0; i < threads; i++) {
          futures.add(
              executor.submit(() -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return client.getOrCreateClient(customOptions);
              }));
        }

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        final Set<HttpClient> returnedClients = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Future<HttpClient> future : futures) {
          returnedClients.add(future.get(10, TimeUnit.SECONDS));
        }

        assertThat(buildCount.get())
            .as("round %d should build only one HttpClient", round)
            .isEqualTo(1);
        assertThat(returnedClients)
            .as("round %d should return the same HttpClient instance to all callers", round)
            .hasSize(1);
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void concurrentFirstRequestsThroughExecuteBuildSingleClient() throws Exception {
    final int threads = 8;
    for (int i = 0; i < threads; i++) {
      server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
    }

    final AtomicInteger buildCount = new AtomicInteger();
    final Http2Client client = countingHttp2Client(buildCount);
    final Options customOptions = new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, true);
    final String url = server.url("/concurrent").toString();

    final ExecutorService executor = Executors.newFixedThreadPool(threads);
    try {
      final CountDownLatch ready = new CountDownLatch(threads);
      final CountDownLatch start = new CountDownLatch(1);
      final List<Future<String>> futures = new ArrayList<>(threads);

      for (int i = 0; i < threads; i++) {
        futures.add(
            executor.submit(() -> {
              final Request request =
                  Request.create(
                      HttpMethod.GET, url, Collections.emptyMap(), Request.Body.empty(), null);
              ready.countDown();
              assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
              try (Response response = client.execute(request, customOptions)) {
                assertThat(response.status()).isEqualTo(200);
                return Util.toString(response.body().asReader(UTF_8));
              }
            }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();

      for (Future<String> future : futures) {
        assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo("ok");
      }

      assertThat(buildCount.get()).isEqualTo(1);
      assertThat(server.getRequestCount()).isEqualTo(threads);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void reusesCachedClientForSameOptionsAndSeparatesDistinctOptions() {
    final AtomicInteger buildCount = new AtomicInteger();
    final Http2Client client = countingHttp2Client(buildCount);

    final Options defaultOptions = new Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    final HttpClient defaultClient = client.getOrCreateClient(defaultOptions);
    assertThat(buildCount.get()).isZero();

    final Options customTimeoutOptions =
        new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, true);
    final HttpClient firstCustomClient = client.getOrCreateClient(customTimeoutOptions);
    final HttpClient secondCustomClient = client.getOrCreateClient(customTimeoutOptions);
    assertThat(firstCustomClient).isNotSameAs(defaultClient);
    assertThat(secondCustomClient).isSameAs(firstCustomClient);
    assertThat(buildCount.get()).isEqualTo(1);

    final Options noRedirectOptions = new Options(5, TimeUnit.SECONDS, 10, TimeUnit.SECONDS, false);
    final HttpClient noRedirectClient = client.getOrCreateClient(noRedirectOptions);
    assertThat(noRedirectClient).isNotSameAs(firstCustomClient);
    assertThat(buildCount.get()).isEqualTo(2);
  }

  private static Http2Client countingHttp2Client(AtomicInteger buildCount) {
    return new Http2Client() {
      @Override
      HttpClient buildRequestScopedClient(Options options) {
        buildCount.incrementAndGet();
        return super.buildRequestScopedClient(options);
      }
    };
  }
}
