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
package feign.httpclient;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.Request;
import feign.RequestLine;
import feign.Response;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.apache.http.HttpRequestInterceptor;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Characterizes how {@link ApacheHttpClient} applies Feign {@link Request.Options} (including
 * default options) over the underlying Apache {@link RequestConfig} while preserving unrelated
 * settings.
 */
class ApacheHttpClientOptionsTest {

  private final MockWebServer server = new MockWebServer();

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void tearDown() throws IOException {
    server.close();
  }

  @Test
  void defaultOptionsOverrideClientTimeoutsAndRedirectsWhilePreservingOtherSettings()
      throws Exception {
    server.enqueue(
        new MockResponse.Builder().code(302).addHeader("Location", server.url("/final")).build());
    server.enqueue(new MockResponse.Builder().body("ok").build());

    RequestConfig clientConfig =
        RequestConfig.custom()
            .setConnectTimeout(3_000)
            .setSocketTimeout(4_000)
            .setRedirectsEnabled(false)
            .setConnectionRequestTimeout(1_234)
            .setExpectContinueEnabled(true)
            .build();

    AtomicReference<RequestConfig> captured = new AtomicReference<>();
    try (CloseableHttpClient httpClient =
        HttpClientBuilder.create()
            .setDefaultRequestConfig(clientConfig)
            .addInterceptorLast(
                (HttpRequestInterceptor)
                    (req, ctx) -> captured.set(HttpClientContext.adapt(ctx).getRequestConfig()))
            .build()) {
      Api api =
          Feign.builder()
              .client(new ApacheHttpClient(httpClient))
              .target(Api.class, server.url("/").toString());

      assertThat(api.get()).isEqualTo("ok");
    }

    RequestConfig effective = captured.get();
    assertThat(effective).isNotNull();
    assertThat(effective.getConnectTimeout()).isEqualTo(10_000);
    assertThat(effective.getSocketTimeout()).isEqualTo(60_000);
    assertThat(effective.isRedirectsEnabled()).isTrue();
    assertThat(effective.getConnectionRequestTimeout()).isEqualTo(1_234);
    assertThat(effective.isExpectContinueEnabled()).isTrue();
  }

  @Test
  void explicitOptionsOverrideClientTimeoutsAndRedirectsWhilePreservingOtherSettings()
      throws Exception {
    server.enqueue(
        new MockResponse.Builder().code(302).addHeader("Location", server.url("/final")).build());

    RequestConfig clientConfig =
        RequestConfig.custom()
            .setConnectTimeout(3_000)
            .setSocketTimeout(4_000)
            .setRedirectsEnabled(true)
            .setConnectionRequestTimeout(1_234)
            .build();

    AtomicReference<RequestConfig> captured = new AtomicReference<>();
    try (CloseableHttpClient httpClient =
        HttpClientBuilder.create()
            .setDefaultRequestConfig(clientConfig)
            .addInterceptorLast(
                (HttpRequestInterceptor)
                    (req, ctx) -> captured.set(HttpClientContext.adapt(ctx).getRequestConfig()))
            .build()) {
      Api api =
          Feign.builder()
              .client(new ApacheHttpClient(httpClient))
              .options(new Request.Options(2, SECONDS, 5, SECONDS, false))
              .target(Api.class, server.url("/").toString());

      try (Response response = api.getResponse()) {
        assertThat(response.status()).isEqualTo(302);
      }
    }

    RequestConfig effective = captured.get();
    assertThat(effective).isNotNull();
    assertThat(effective.getConnectTimeout()).isEqualTo(2_000);
    assertThat(effective.getSocketTimeout()).isEqualTo(5_000);
    assertThat(effective.isRedirectsEnabled()).isFalse();
    assertThat(effective.getConnectionRequestTimeout()).isEqualTo(1_234);
  }

  interface Api {

    @RequestLine("GET /")
    String get();

    @RequestLine("GET /")
    Response getResponse();
  }
}
