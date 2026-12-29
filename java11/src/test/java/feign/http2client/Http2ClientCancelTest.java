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

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Request;
import feign.Response;
import feign.Util;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.time.Duration;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;

class Http2ClientCancelTest {

  @Test
  void closesTheResponseThatArrivesAfterCancel() throws Exception {
    CompletableFuture<InputStream> arrivedBody = new CompletableFuture<>();
    CountDownLatch callerCancelled = new CountDownLatch(1);
    Http2Client client =
        new Http2Client(new NonCancelableHttpClient()) {
          @Override
          protected Response toFeignResponse(
              Request request, HttpResponse<InputStream> httpResponse) {
            arrivedBody.complete(httpResponse.body());
            awaitUnchecked(callerCancelled);
            return super.toFeignResponse(request, httpResponse);
          }
        };
    try (MockWebServer server = new MockWebServer()) {
      server.enqueue(new MockResponse().setBody("late"));
      Request request =
          Request.create(
              Request.HttpMethod.GET,
              server.url("/").toString(),
              Collections.emptyMap(),
              null,
              Util.UTF_8);

      CompletableFuture<Response> result =
          client.execute(request, new Request.Options(), Optional.empty());
      InputStream body = arrivedBody.get(5, TimeUnit.SECONDS);
      result.cancel(true);
      callerCancelled.countDown();

      assertThatThrownBy(body::read).isInstanceOf(IOException.class).hasMessage("closed");
    }
  }

  private static void awaitUnchecked(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Cancelling the future of {@code sendAsync} aborts the exchange only since Java 16. */
  private static final class NonCancelableHttpClient extends HttpClient {

    private final HttpClient delegate =
        HttpClient.newBuilder()
            .followRedirects(Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest request, BodyHandler<T> responseBodyHandler) {
      CompletableFuture<HttpResponse<T>> plainFuture = new CompletableFuture<>();
      delegate
          .sendAsync(request, responseBodyHandler)
          .whenComplete((response, throwable) -> {
            if (throwable != null) {
              plainFuture.completeExceptionally(throwable);
            } else {
              plainFuture.complete(response);
            }
          });
      return plainFuture;
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest request,
        BodyHandler<T> responseBodyHandler,
        PushPromiseHandler<T> pushPromiseHandler) {
      throw new UnsupportedOperationException();
    }

    @Override
    public <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> responseBodyHandler) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
      return delegate.cookieHandler();
    }

    @Override
    public Optional<Duration> connectTimeout() {
      return delegate.connectTimeout();
    }

    @Override
    public Redirect followRedirects() {
      return delegate.followRedirects();
    }

    @Override
    public Optional<ProxySelector> proxy() {
      return delegate.proxy();
    }

    @Override
    public SSLContext sslContext() {
      return delegate.sslContext();
    }

    @Override
    public SSLParameters sslParameters() {
      return delegate.sslParameters();
    }

    @Override
    public Optional<Authenticator> authenticator() {
      return delegate.authenticator();
    }

    @Override
    public Version version() {
      return delegate.version();
    }

    @Override
    public Optional<Executor> executor() {
      return delegate.executor();
    }
  }
}
