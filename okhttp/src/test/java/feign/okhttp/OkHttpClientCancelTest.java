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

import static org.assertj.core.api.Assertions.assertThat;

import feign.Request;
import feign.Response;
import feign.Util;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.ResponseBody;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import okio.BufferedSource;
import org.junit.jupiter.api.Test;

class OkHttpClientCancelTest {

  @Test
  void cancelAbortsTheCall() throws Exception {
    CountDownLatch callFinished = new CountDownLatch(1);
    okhttp3.OkHttpClient delegate = new okhttp3.OkHttpClient();
    delegate.dispatcher().setIdleCallback(callFinished::countDown);
    try (MockWebServer server = new MockWebServer()) {
      server.enqueue(new MockResponse().setHeadersDelay(30, TimeUnit.SECONDS));

      CompletableFuture<Response> result = execute(delegate, server);
      assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull();
      result.cancel(true);

      assertThat(callFinished.await(5, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void closesTheResponseThatArrivesAfterCancel() throws Exception {
    CompletableFuture<CompletableFuture<Response>> returnedFuture = new CompletableFuture<>();
    CountDownLatch bodyClosed = new CountDownLatch(1);
    // OkHttp no longer checks for a cancelled call once it hands over the response
    ResponseBody cancelsDuringHandover =
        new ResponseBody() {
          @Override
          public MediaType contentType() {
            return null;
          }

          @Override
          public long contentLength() {
            returnedFuture.join().cancel(true);
            return -1;
          }

          @Override
          public BufferedSource source() {
            return new Buffer();
          }

          @Override
          public void close() {
            bodyClosed.countDown();
          }
        };
    okhttp3.OkHttpClient delegate =
        new okhttp3.OkHttpClient.Builder()
            .addInterceptor(chain -> {
              try (okhttp3.Response response = chain.proceed(chain.request())) {
                return response.newBuilder().body(cancelsDuringHandover).build();
              }
            })
            .build();
    try (MockWebServer server = new MockWebServer()) {
      server.enqueue(new MockResponse());

      returnedFuture.complete(execute(delegate, server));

      assertThat(bodyClosed.await(5, TimeUnit.SECONDS)).isTrue();
    }
  }

  private static CompletableFuture<Response> execute(
      okhttp3.OkHttpClient delegate, MockWebServer server) {
    Request request =
        Request.create(
            Request.HttpMethod.GET,
            server.url("/").toString(),
            Collections.emptyMap(),
            null,
            Util.UTF_8);
    return new OkHttpClient(delegate).execute(request, new Request.Options(), Optional.empty());
  }
}
