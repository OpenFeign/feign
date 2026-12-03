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
package feign.hc5;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.RequestLine;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.apache.hc.client5.http.cookie.BasicCookieStore;
import org.apache.hc.client5.http.cookie.CookieStore;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.client5.http.impl.async.HttpAsyncClients;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FeignBuilderAsyncApacheHttp5ClientTest {

  private final MockWebServer server = new MockWebServer();

  interface MixedApi {
    @RequestLine("GET /sync")
    String sync();

    @RequestLine("GET /async")
    CompletableFuture<String> async();
  }

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void closeServer() {
    server.close();
  }

  @Test
  void feignBuilderRunsSyncAndAsyncMethodsOnAsyncClient() throws Exception {
    server.enqueue(new MockResponse.Builder().body("sync").build());
    server.enqueue(new MockResponse.Builder().body("async").build());

    MixedApi api =
        Feign.builder()
            .asyncClient(new AsyncApacheHttp5Client())
            .target(MixedApi.class, "http://localhost:" + server.getPort());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(server.takeRequest().getTarget()).isEqualTo("/sync");
    assertThat(server.takeRequest().getTarget()).isEqualTo("/async");
  }

  @Test
  void contextSupplierKeepsCookiesAcrossRequests() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .addHeader("Set-Cookie", "session=abc; Path=/")
            .body("a")
            .build());
    server.enqueue(new MockResponse.Builder().body("b").build());
    CookieStore cookieStore = new BasicCookieStore();
    CloseableHttpAsyncClient apacheAsyncClient = HttpAsyncClients.createDefault();
    apacheAsyncClient.start();

    try (AsyncApacheHttp5Client feignAsyncClient =
        new AsyncApacheHttp5Client(
            apacheAsyncClient,
            () -> {
              HttpClientContext context = HttpClientContext.create();
              context.setCookieStore(cookieStore);
              return context;
            })) {
      MixedApi api =
          Feign.builder()
              .asyncClient(feignAsyncClient)
              .target(MixedApi.class, "http://localhost:" + server.getPort());

      api.async().get(5, TimeUnit.SECONDS);
      api.async().get(5, TimeUnit.SECONDS);
    }

    assertThat(server.takeRequest().getHeaders().get("Cookie")).isNull();
    assertThat(server.takeRequest().getHeaders().get("Cookie")).isEqualTo("session=abc");
  }
}
