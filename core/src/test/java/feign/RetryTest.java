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
package feign;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.core.codec.StringDecoder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RetryTest {

  interface Api {
    @RequestLine("POST /")
    String post(InputStream body);

    @RequestLine("POST /")
    String post();
  }

  private final MockWebServer server = new MockWebServer();

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void stopServer() throws IOException {
    server.close();
  }

  @Test
  void nonRepeatableBodyIsNotRetried() {
    server.enqueue(new MockResponse.Builder().code(503).addHeader("Retry-After", "0").build());
    server.enqueue(new MockResponse.Builder().body("success!").build());
    Api api =
        Feign.builder()
            .decoder(new StringDecoder())
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .target(Api.class, server.url("/").toString());

    assertThatThrownBy(() -> api.post(createInputStream("payload")))
        .isInstanceOf(RetryableException.class)
        .hasMessageContaining("503");
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  @Test
  void postRedirectedToAClosedPortReachesTheOriginOnce() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }
    server.enqueue(
        new MockResponse.Builder()
            .code(303)
            .addHeader("Location", "http://127.0.0.1:" + closedPort + "/")
            .build());
    server.enqueue(new MockResponse.Builder().body("processed twice").build());
    Api api =
        Feign.builder()
            .decoder(new StringDecoder())
            .retryPolicy(RetryPolicy.newDefaultRetryPolicy())
            .target(Api.class, server.url("/").toString());

    assertThatThrownBy(api::post).hasRootCauseInstanceOf(ConnectException.class);
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  private static InputStream createInputStream(String content) {
    return new ByteArrayInputStream(content.getBytes(UTF_8));
  }
}
