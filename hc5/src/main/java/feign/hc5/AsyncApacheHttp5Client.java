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

import static feign.Util.enumForName;

import feign.AsyncClient;
import feign.Request;
import feign.Request.Options;
import feign.Response;
import feign.Util;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.apache.hc.client5.http.async.methods.SimpleHttpResponse;
import org.apache.hc.client5.http.async.methods.SimpleResponseConsumer;
import org.apache.hc.client5.http.config.Configurable;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.entity.DeflateCompressingEntity;
import org.apache.hc.client5.http.entity.GzipCompressingEntity;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.client5.http.impl.async.HttpAsyncClients;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.concurrent.FutureCallback;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder;
import org.apache.hc.core5.http.nio.support.classic.ClassicToAsyncRequestProducer;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.net.URIBuilder;
import org.apache.hc.core5.net.URLEncodedUtils;
import org.apache.hc.core5.util.Timeout;

/**
 * This module directs Feign's http requests to Apache's
 * <a href="https://hc.apache.org/httpcomponents-client-5.0.x/index.html">HttpClient 5</a>. Ex.
 *
 * <pre>
 * GitHub github = Feign.builder().client(new ApacheHttp5Client()).target(GitHub.class,
 * "https://api.github.com");
 */
/*
 */
public final class AsyncApacheHttp5Client implements AsyncClient, AutoCloseable {

  private static final String ACCEPT_HEADER_NAME = "Accept";

  /**
   * Dedicated default executor for the blocking body-writing bridge. Avoids starving the JVM-wide
   * {@link java.util.concurrent.ForkJoinPool#commonPool()} when a thread is pinned per in-flight
   * request.
   */
  private static final Executor DEFAULT_EXECUTOR =
      Executors.newCachedThreadPool(
          runnable -> {
            Thread thread = new Thread(runnable, "feign-hc5-async-body-writer");
            thread.setDaemon(true);
            return thread;
          });

  private final CloseableHttpAsyncClient client;

  private final Executor executor;

  private final Supplier<HttpClientContext> contextSupplier;

  private volatile UnaryOperator<FutureCallback<SimpleHttpResponse>> futureCallbackFactory;

  public AsyncApacheHttp5Client() {
    this(createStartedClient());
  }

  public AsyncApacheHttp5Client(CloseableHttpAsyncClient client) {
    this(client, DEFAULT_EXECUTOR);
  }

  public AsyncApacheHttp5Client(CloseableHttpAsyncClient client, Executor executor) {
    this(client, executor, HttpClientContext::new);
  }

  /**
   * @param contextSupplier called once per request. Return a new {@link HttpClientContext} each
   *     time, since the client writes per-request settings into it. To keep cookies across
   *     requests, put a shared {@code CookieStore} into each new context.
   */
  public AsyncApacheHttp5Client(
      CloseableHttpAsyncClient client, Supplier<HttpClientContext> contextSupplier) {
    this(client, DEFAULT_EXECUTOR, contextSupplier);
  }

  /**
   * @param contextSupplier see {@link #AsyncApacheHttp5Client(CloseableHttpAsyncClient, Supplier)}
   */
  public AsyncApacheHttp5Client(
      CloseableHttpAsyncClient client,
      Executor executor,
      Supplier<HttpClientContext> contextSupplier) {
    this.client = Objects.requireNonNull(client, "client must not be null");
    this.executor = Objects.requireNonNull(executor, "executor must not be null");
    this.contextSupplier =
        Objects.requireNonNull(contextSupplier, "contextSupplier must not be null");
  }

  private static CloseableHttpAsyncClient createStartedClient() {
    final CloseableHttpAsyncClient client = HttpAsyncClients.custom().build();
    client.start();
    return client;
  }

  /**
   * Returns the factory currently used to decorate the {@link FutureCallback} created for each
   * request, or {@code null} if the default, undecorated callback is used.
   */
  public UnaryOperator<FutureCallback<SimpleHttpResponse>> getFutureCallbackFactory() {
    return futureCallbackFactory;
  }

  /**
   * Sets a factory decorating the {@link FutureCallback} this client registers for each request
   * before handing it to the underlying {@link CloseableHttpAsyncClient}.
   *
   * <p>The callback is invoked on one of the HTTP client's internal I/O dispatch threads, where
   * thread-local state of the calling thread, such as SLF4J's MDC, is no longer available. The
   * factory is applied on the calling thread just before the request is dispatched, so it can
   * capture that state and return a callback wrapping the supplied one, which restores the context
   * before delegating. Ex.
   *
   * <pre>{@code
   * AsyncApacheHttp5Client client = new AsyncApacheHttp5Client();
   * client.setFutureCallbackFactory(
   *     delegate -> {
   *       Map<String, String> context = MDC.getCopyOfContextMap();
   *       return new FutureCallback<SimpleHttpResponse>() {
   *
   *         @Override
   *         public void completed(SimpleHttpResponse response) {
   *           MDC.setContextMap(context);
   *           try {
   *             delegate.completed(response);
   *           } finally {
   *             MDC.clear();
   *           }
   *         }
   *         // delegate failed() and cancelled() the same way
   *       };
   *     });
   * }</pre>
   *
   * <p>Defaults to the identity function, passing the callback through unchanged and preserving the
   * behavior of previous releases. Passing {@code null} restores the default.
   *
   * @param futureCallbackFactory the factory to apply to each callback, or {@code null} for none
   */
  public void setFutureCallbackFactory(
      UnaryOperator<FutureCallback<SimpleHttpResponse>> futureCallbackFactory) {
    this.futureCallbackFactory = futureCallbackFactory;
  }

  @Override
  public CompletableFuture<Response> executeAsync(Request request, Options options) {
    ClassicHttpRequest httpUriRequest;
    try {
      httpUriRequest = toClassicHttpRequest(request, options);
    } catch (final URISyntaxException e) {
      CompletableFuture<Response> failedFuture = new CompletableFuture<>();
      failedFuture.completeExceptionally(
          new IOException("URL '" + request.url() + "' couldn't be parsed into a URI", e));
      return failedFuture;
    }

    final CompletableFuture<Response> result = new CompletableFuture<>();
    final FutureCallback<SimpleHttpResponse> callback =
        decorateCallback(createCallback(request, result));
    final ClassicToAsyncRequestProducer requestProducer =
        new ClassicToAsyncRequestProducer(
            httpUriRequest, Timeout.of(options.connectTimeout(), options.connectTimeoutUnit()));

    client.execute(
        requestProducer,
        SimpleResponseConsumer.create(),
        configureTimeoutsAndRedirection(options, contextSupplier.get()),
        callback);

    executor.execute(
        () -> {
          try {
            requestProducer.blockWaiting().execute();
          } catch (IOException | InterruptedException e) {
            result.completeExceptionally(e);
          }
        });

    return result;
  }

  private FutureCallback<SimpleHttpResponse> createCallback(
      Request request, CompletableFuture<Response> result) {
    return new FutureCallback<SimpleHttpResponse>() {

      @Override
      public void completed(SimpleHttpResponse httpResponse) {
        result.complete(toFeignResponse(httpResponse, request));
      }

      @Override
      public void failed(Exception ex) {
        result.completeExceptionally(ex);
      }

      @Override
      public void cancelled() {
        result.cancel(false);
      }
    };
  }

  private FutureCallback<SimpleHttpResponse> decorateCallback(
      FutureCallback<SimpleHttpResponse> callback) {
    final UnaryOperator<FutureCallback<SimpleHttpResponse>> futureCallbackFactory =
        this.futureCallbackFactory;
    return futureCallbackFactory != null ? futureCallbackFactory.apply(callback) : callback;
  }

  protected HttpClientContext configureTimeoutsAndRedirection(
      Request.Options options, HttpClientContext context) {
    // per request timeouts
    final RequestConfig requestConfig =
        (client instanceof Configurable
                ? RequestConfig.copy(((Configurable) client).getConfig())
                : RequestConfig.custom())
            .setConnectTimeout(options.connectTimeout(), options.connectTimeoutUnit())
            .setResponseTimeout(options.readTimeout(), options.readTimeoutUnit())
            .setRedirectsEnabled(options.isFollowRedirects())
            .build();
    context.setRequestConfig(requestConfig);
    return context;
  }

  ClassicHttpRequest toClassicHttpRequest(Request request, Request.Options options)
      throws URISyntaxException {
    final ClassicRequestBuilder requestBuilder =
        ClassicRequestBuilder.create(request.httpMethod().name());

    final URI uri = new URIBuilder(request.url()).build();

    requestBuilder.setUri(uri.getScheme() + "://" + uri.getAuthority() + uri.getRawPath());

    // request query params
    final List<NameValuePair> queryParams = URLEncodedUtils.parse(uri, requestBuilder.getCharset());
    for (final NameValuePair queryParam : queryParams) {
      requestBuilder.addParameter(queryParam);
    }

    // request headers
    boolean hasAcceptHeader = false;
    boolean isGzip = false;
    boolean isDeflate = false;
    for (final Map.Entry<String, Collection<String>> headerEntry : request.headers().entrySet()) {
      final String headerName = headerEntry.getKey();
      if (headerName.equalsIgnoreCase(ACCEPT_HEADER_NAME)) {
        hasAcceptHeader = true;
      }

      if (headerName.equalsIgnoreCase(Util.CONTENT_LENGTH)) {
        // The 'Content-Length' header is always set by the Apache client and it
        // doesn't like us to set it as well.
        continue;
      }
      if (headerName.equalsIgnoreCase(Util.CONTENT_ENCODING)) {
        isGzip = headerEntry.getValue().stream().anyMatch(Util.ENCODING_GZIP::equalsIgnoreCase);
        isDeflate =
            headerEntry.getValue().stream().anyMatch(Util.ENCODING_DEFLATE::equalsIgnoreCase);
      }
      for (final String headerValue : headerEntry.getValue()) {
        requestBuilder.addHeader(headerName, headerValue);
      }
    }
    // some servers choke on the default accept string, so we'll set it to anything
    if (!hasAcceptHeader) {
      requestBuilder.addHeader(ACCEPT_HEADER_NAME, "*/*");
    }

    // request body
    if (request.body().isPresent()) {
      HttpEntity entity = new FeignBodyEntity(request.body().get(), getContentType(request));
      if (isGzip) {
        entity = new GzipCompressingEntity(entity);
      } else if (isDeflate) {
        entity = new DeflateCompressingEntity(entity);
      }
      requestBuilder.setEntity(entity);
    } else {
      requestBuilder.setEntity(new ByteArrayEntity(new byte[0], null));
    }

    return requestBuilder.build();
  }

  private ContentType getContentType(Request request) {
    ContentType contentType = null;
    for (final Map.Entry<String, Collection<String>> entry : request.headers().entrySet()) {
      if (entry.getKey().equalsIgnoreCase("Content-Type")) {
        final Collection<String> values = entry.getValue();
        if (values != null && !values.isEmpty()) {
          contentType = ContentType.parse(values.iterator().next());
          break;
        }
      }
    }
    return contentType;
  }

  Response toFeignResponse(SimpleHttpResponse httpResponse, Request request) {
    final int statusCode = httpResponse.getCode();

    final String reason = httpResponse.getReasonPhrase();

    final Map<String, Collection<String>> headers = new HashMap<String, Collection<String>>();
    for (final Header header : httpResponse.getHeaders()) {
      final String name = header.getName();
      final String value = header.getValue();

      Collection<String> headerValues = headers.get(name);
      if (headerValues == null) {
        headerValues = new ArrayList<String>();
        headers.put(name, headerValues);
      }
      headerValues.add(value);
    }

    return Response.builder()
        .protocolVersion(
            enumForName(Request.ProtocolVersion.class, httpResponse.getVersion().format()))
        .status(statusCode)
        .reason(reason)
        .headers(headers)
        .request(request)
        .body(httpResponse.getBodyBytes())
        .build();
  }

  @Override
  public void close() throws Exception {
    client.close(CloseMode.GRACEFUL);
  }
}
