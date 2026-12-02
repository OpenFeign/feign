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
package feign.http2client.test;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.RequestLine;
import feign.http2client.Http2Client;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FeignBuilderHttp2ClientAsyncTest {

  private final MockWebServer server = new MockWebServer();

  interface MixedApi {
    @RequestLine("GET /sync")
    String sync();

    @RequestLine("GET /async")
    CompletableFuture<String> async();
  }

  @AfterEach
  void shutdown() throws Exception {
    server.shutdown();
  }

  @Test
  void feignBuilderUsesSameClientForSyncAndAsyncMethods() throws Exception {
    server.enqueue(new MockResponse().setBody("sync"));
    server.enqueue(new MockResponse().setBody("async"));
    Http2Client client = new Http2Client();

    MixedApi api =
        Feign.builder()
            .client(client)
            .asyncClient(client)
            .target(MixedApi.class, "http://localhost:" + server.getPort());

    assertThat(api.sync()).isEqualTo("sync");
    assertThat(api.async().get(5, TimeUnit.SECONDS)).isEqualTo("async");
    assertThat(server.getRequestCount()).isEqualTo(2);
  }
}
