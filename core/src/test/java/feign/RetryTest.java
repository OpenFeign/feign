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

import feign.core.DefaultClient;
import feign.core.codec.StringDecoder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RetryTest {

  private static final AsyncClient ASYNC_CLIENT =
      new DefaultAsyncClient(new DefaultClient(null, null), Executors.newCachedThreadPool());

  interface Api {
    @RequestLine("POST /")
    String post(InputStream body);
  }

  interface AsyncApi {
    @RequestLine("POST /")
    CompletableFuture<String> post(InputStream body);

    @RequestLine("POST /")
    CompletableFuture<String> post(String body);
  }

  private final MockWebServer server = new MockWebServer();

  @BeforeEach
  void startServer() throws IOException {
    server.start();
    server.enqueue(new MockResponse.Builder().code(503).addHeader("Retry-After", "0").build());
    server.enqueue(new MockResponse.Builder().body("success!").build());
  }

  @AfterEach
  void stopServer() throws IOException {
    server.close();
  }

  @Test
  void nonRepeatableBodyIsNotRetried() {
    Api api =
        Feign.builder()
            .decoder(new StringDecoder())
            .retryPolicy(QuickRetry.attempts(2))
            .target(Api.class, server.url("/").toString());

    assertThatThrownBy(() -> api.post(streamOf("payload")))
        .isInstanceOf(RetryableException.class)
        .hasMessageContaining("503");
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  @Test
  void nonRepeatableBodyIsNotRetriedAsync() {
    AsyncApi api =
        Feign.builder()
            .asyncClient(ASYNC_CLIENT)
            .decoder(new StringDecoder())
            .retryPolicy(QuickRetry.attempts(2))
            .target(AsyncApi.class, server.url("/").toString());

    assertThatThrownBy(() -> api.post(streamOf("payload")).get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .cause()
        .isInstanceOf(RetryableException.class)
        .hasMessageContaining("503");
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  @Test
  void asyncBackoffDoesNotBlockTheCompletingThread() throws Exception {
    List<CompletableFuture<Response>> calls = new CopyOnWriteArrayList<>();
    AsyncClient client =
        (request, options) -> {
          CompletableFuture<Response> call = new CompletableFuture<>();
          calls.add(call);
          if (calls.size() > 1) {
            call.complete(
                Response.builder()
                    .status(200)
                    .headers(Collections.emptyMap())
                    .request(request)
                    .body("success!", UTF_8)
                    .build());
          }
          return call;
        };
    AsyncApi api =
        Feign.builder()
            .asyncClient(client)
            .decoder(new StringDecoder())
            .retryPolicy(
                RetryPolicy.builder()
                    .maxAttempts(2)
                    .backoff(Duration.ofSeconds(1), Duration.ofSeconds(1), 1)
                    .retryOnException(IOException.class)
                    .retryNonIdempotent(true)
                    .build())
            .target(AsyncApi.class, "http://localhost:0");
    ExecutorService completionThread = Executors.newSingleThreadExecutor();
    try {
      CompletableFuture<String> result = api.post("payload");
      completionThread.execute(
          () -> calls.getFirst().completeExceptionally(new IOException("first")));

      Future<?> otherTask = completionThread.submit(() -> {});

      assertThat(otherTask.get(500, TimeUnit.MILLISECONDS)).isNull();
      assertThat(calls).hasSize(1);
      assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("success!");
      assertThat(calls).hasSize(2);
    } finally {
      completionThread.shutdownNow();
    }
  }

  private static InputStream streamOf(String content) {
    return new ByteArrayInputStream(content.getBytes(UTF_8));
  }
}
