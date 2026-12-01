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
package feign.okhttp;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.Request;
import feign.RequestLine;
import feign.Response;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Characterizes how {@link OkHttpClient} applies Feign {@link Request.Options} (including default
 * options) over the underlying {@link okhttp3.OkHttpClient} while preserving unrelated delegate
 * settings such as {@code writeTimeout}.
 */
class OkHttpClientOptionsTest {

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
  void defaultOptionsOverrideDelegateTimeoutsAndRedirectsWhilePreservingWriteTimeout()
      throws Exception {
    server.enqueue(
        new MockResponse.Builder().code(302).addHeader("Location", server.url("/final")).build());
    server.enqueue(new MockResponse.Builder().body("ok").build());

    AtomicInteger capturedConnectTimeout = new AtomicInteger();
    AtomicInteger capturedReadTimeout = new AtomicInteger();
    AtomicInteger capturedWriteTimeout = new AtomicInteger();

    okhttp3.OkHttpClient delegate =
        new okhttp3.OkHttpClient.Builder()
            .connectTimeout(3, SECONDS)
            .readTimeout(4, SECONDS)
            .writeTimeout(130, SECONDS)
            .followRedirects(false)
            .addInterceptor(
                chain -> {
                  capturedConnectTimeout.set(chain.connectTimeoutMillis());
                  capturedReadTimeout.set(chain.readTimeoutMillis());
                  capturedWriteTimeout.set(chain.writeTimeoutMillis());
                  return chain.proceed(chain.request());
                })
            .build();

    Api api =
        Feign.builder()
            .client(new OkHttpClient(delegate))
            .target(Api.class, server.url("/").toString());

    assertThat(api.get()).isEqualTo("ok");
    assertThat(capturedConnectTimeout.get()).isEqualTo(10_000);
    assertThat(capturedReadTimeout.get()).isEqualTo(60_000);
    assertThat(capturedWriteTimeout.get()).isEqualTo(130_000);
  }

  @Test
  void explicitOptionsOverrideDelegateTimeoutsAndRedirectsWhilePreservingWriteTimeout()
      throws Exception {
    server.enqueue(
        new MockResponse.Builder().code(302).addHeader("Location", server.url("/final")).build());

    AtomicInteger capturedConnectTimeout = new AtomicInteger();
    AtomicInteger capturedReadTimeout = new AtomicInteger();
    AtomicInteger capturedWriteTimeout = new AtomicInteger();

    okhttp3.OkHttpClient delegate =
        new okhttp3.OkHttpClient.Builder()
            .connectTimeout(3, SECONDS)
            .readTimeout(4, SECONDS)
            .writeTimeout(130, SECONDS)
            .followRedirects(true)
            .addInterceptor(
                chain -> {
                  capturedConnectTimeout.set(chain.connectTimeoutMillis());
                  capturedReadTimeout.set(chain.readTimeoutMillis());
                  capturedWriteTimeout.set(chain.writeTimeoutMillis());
                  return chain.proceed(chain.request());
                })
            .build();

    Api api =
        Feign.builder()
            .client(new OkHttpClient(delegate))
            .options(new Request.Options(2, SECONDS, 5, SECONDS, false))
            .target(Api.class, server.url("/").toString());

    try (Response response = api.getResponse()) {
      assertThat(response.status()).isEqualTo(302);
    }
    assertThat(capturedConnectTimeout.get()).isEqualTo(2_000);
    assertThat(capturedReadTimeout.get()).isEqualTo(5_000);
    assertThat(capturedWriteTimeout.get()).isEqualTo(130_000);
  }

  interface Api {

    @RequestLine("GET /")
    String get();

    @RequestLine("GET /")
    Response getResponse();
  }
}
