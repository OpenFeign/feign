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

import feign.Request;
import feign.Response;
import feign.Util;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.apache.hc.client5.http.async.methods.SimpleHttpResponse;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.client5.http.impl.async.HttpAsyncClients;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManager;
import org.apache.hc.core5.concurrent.FutureCallback;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AsyncApacheHttp5ClientCancelTest {

  private final MockWebServer server = new MockWebServer();
  private final PoolingAsyncClientConnectionManager connectionManager =
      new PoolingAsyncClientConnectionManager();
  private AsyncApacheHttp5Client client;

  @BeforeEach
  void startClient() {
    CloseableHttpAsyncClient httpClient =
        HttpAsyncClients.custom().setConnectionManager(connectionManager).build();
    httpClient.start();
    client = new AsyncApacheHttp5Client(httpClient);
  }

  @AfterEach
  void stopClientAndServer() throws Exception {
    client.close();
    server.shutdown();
  }

  @Test
  void cancelReleasesTheConnection() throws Exception {
    server.enqueue(new MockResponse().setHeadersDelay(30, TimeUnit.SECONDS));

    CompletableFuture<Response> result = execute();
    assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull();
    assertThat(leasedConnections()).isEqualTo(1);
    result.cancel(true);

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (leasedConnections() > 0 && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(leasedConnections()).isZero();
  }

  @Test
  void cancelNotifiesTheDecoratedCallbackOnce() throws Exception {
    List<String> notifications = new CopyOnWriteArrayList<>();
    client.setFutureCallbackFactory(delegate -> recording(notifications, delegate));
    server.enqueue(new MockResponse().setHeadersDelay(30, TimeUnit.SECONDS));

    CompletableFuture<Response> result = execute();
    assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull();
    result.cancel(true);
    // closing the client ends every exchange, so no notification can follow
    client.close();

    assertThat(notifications).containsExactly("cancelled");
    assertThat(result).isCancelled();
  }

  @Test
  void completedExchangeKeepsItsConnectionReusable() throws Exception {
    // the second request has to wait for the connection of the first
    connectionManager.setDefaultMaxPerRoute(1);
    server.enqueue(new MockResponse().setBody("first"));
    server.enqueue(new MockResponse().setBody("second"));

    execute().get(5, TimeUnit.SECONDS);
    execute().get(5, TimeUnit.SECONDS);

    assertThat(server.takeRequest().getSequenceNumber()).isZero();
    assertThat(server.takeRequest().getSequenceNumber()).isEqualTo(1);
  }

  private int leasedConnections() {
    return connectionManager.getTotalStats().getLeased();
  }

  private CompletableFuture<Response> execute() {
    Request request =
        Request.create(
            Request.HttpMethod.GET,
            server.url("/").toString(),
            Collections.emptyMap(),
            null,
            Util.UTF_8);
    return client.execute(request, new Request.Options(), Optional.empty());
  }

  private static FutureCallback<SimpleHttpResponse> recording(
      List<String> notifications, FutureCallback<SimpleHttpResponse> delegate) {
    return new FutureCallback<SimpleHttpResponse>() {
      @Override
      public void completed(SimpleHttpResponse response) {
        notifications.add("completed");
        delegate.completed(response);
      }

      @Override
      public void failed(Exception ex) {
        notifications.add("failed");
        delegate.failed(ex);
      }

      @Override
      public void cancelled() {
        notifications.add("cancelled");
        delegate.cancelled();
      }
    };
  }
}
