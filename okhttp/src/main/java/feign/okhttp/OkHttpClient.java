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

import static feign.Util.enumForName;

import feign.AsyncClient;
import feign.Client;
import feign.Request.ProtocolVersion;
import feign.Util;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;

/**
 * This module directs Feign's http requests to
 * <a href="http://square.github.io/okhttp/">OkHttp</a>, which enables SPDY and better network
 * control. Ex.
 *
 * <pre>
 * GitHub github = Feign.builder().client(new OkHttpClient()).target(GitHub.class,
 * "https://api.github.com");
 */
public final class OkHttpClient implements Client, AsyncClient<Object> {

  private final okhttp3.OkHttpClient delegate;

  public OkHttpClient() {
    this(new okhttp3.OkHttpClient());
  }

  /**
   * Creates an {@code OkHttpClient} backed by the supplied {@link okhttp3.OkHttpClient}.
   *
   * <p>On each request, if the delegate's {@code connectTimeoutMillis()}, {@code
   * readTimeoutMillis()}, or {@code followRedirects()} differs from Feign's {@link
   * feign.Request.Options}, a request-scoped client is derived from {@code delegate} with Feign's
   * {@code Options} values applied while preserving other delegate settings (such as {@code
   * writeTimeout} or interceptors). Because Feign always supplies a {@link feign.Request.Options}
   * instance (defaulting to 10 seconds connect timeout, 60 seconds read timeout, and {@code
   * followRedirects = true} when {@link feign.BaseBuilder#options(feign.Request.Options)} is not
   * called), configure connect timeout, read timeout, and redirect handling via {@link
   * feign.Request.Options} rather than on the underlying {@link okhttp3.OkHttpClient}.
   */
  public OkHttpClient(okhttp3.OkHttpClient delegate) {
    this.delegate = delegate;
  }

  static Request toOkHttpRequest(feign.Request input) {
    Request.Builder requestBuilder = new Request.Builder();
    requestBuilder.url(input.url());

    MediaType mediaType = null;
    boolean hasAcceptHeader = false;
    for (String field : input.headers().keySet()) {
      if (field.equalsIgnoreCase("Accept")) {
        hasAcceptHeader = true;
      }

      for (String value : input.headers().get(field)) {
        requestBuilder.addHeader(field, value);
        if (field.equalsIgnoreCase("Content-Type")) {
          mediaType = MediaType.parse(value);
        }
      }
    }
    // Some servers choke on the default accept string.
    if (!hasAcceptHeader) {
      requestBuilder.addHeader("Accept", "*/*");
    }

    RequestBody body = input.httpMethod().isWithBody() ? toRequestBody(input, mediaType) : null;
    requestBuilder.method(input.httpMethod().name(), body);
    return requestBuilder.build();
  }

  static RequestBody toRequestBody(feign.Request request, MediaType mediaType) {
    return request
        .body()
        .map(body -> toRequestBody(body, mediaType))
        .orElseGet(() -> RequestBody.create(new byte[0], mediaType));
  }

  static RequestBody toRequestBody(feign.Request.Body body, MediaType mediaType) {
    return new RequestBody() {
      @Override
      public MediaType contentType() {
        return mediaType;
      }

      @Override
      public long contentLength() {
        return body.contentLength();
      }

      @Override
      public boolean isOneShot() {
        return !body.isRepeatable();
      }

      @Override
      public void writeTo(BufferedSink sink) throws IOException {
        body.writeTo(sink.outputStream());
      }
    };
  }

  private static feign.Response toFeignResponse(Response response, feign.Request request)
      throws IOException {
    return feign.Response.builder()
        .protocolVersion(enumForName(ProtocolVersion.class, response.protocol().name()))
        .status(response.code())
        .reason(response.message())
        .request(request)
        .headers(toMap(response.headers()))
        .body(toBody(response.body()))
        .build();
  }

  private static Map<String, Collection<String>> toMap(Headers headers) {
    return (Map) headers.toMultimap();
  }

  private static feign.Response.Body toBody(final ResponseBody input) throws IOException {
    if (input == null || input.contentLength() == 0) {
      if (input != null) {
        input.close();
      }
      return null;
    }
    final Integer length =
        input.contentLength() >= 0 && input.contentLength() <= Integer.MAX_VALUE
            ? (int) input.contentLength()
            : null;

    return new feign.Response.Body() {

      @Override
      public void close() throws IOException {
        input.close();
      }

      @Override
      public Integer length() {
        return length;
      }

      @Override
      public boolean isRepeatable() {
        return false;
      }

      @Override
      public InputStream asInputStream() throws IOException {
        return input.byteStream();
      }

      @SuppressWarnings("deprecation")
      @Override
      public Reader asReader() throws IOException {
        return input.charStream();
      }

      @Override
      public Reader asReader(Charset charset) throws IOException {
        Util.checkNotNull(charset, "charset should not be null");
        return new InputStreamReader(asInputStream(), charset);
      }
    };
  }

  private okhttp3.OkHttpClient getClient(feign.Request.Options options) {
    okhttp3.OkHttpClient requestScoped;
    if (delegate.connectTimeoutMillis() != options.connectTimeoutMillis()
        || delegate.readTimeoutMillis() != options.readTimeoutMillis()
        || delegate.followRedirects() != options.isFollowRedirects()) {
      requestScoped =
          delegate
              .newBuilder()
              .connectTimeout(options.connectTimeoutMillis(), TimeUnit.MILLISECONDS)
              .readTimeout(options.readTimeoutMillis(), TimeUnit.MILLISECONDS)
              .followRedirects(options.isFollowRedirects())
              .build();
    } else {
      requestScoped = delegate;
    }
    return requestScoped;
  }

  @Override
  public feign.Response execute(feign.Request input, feign.Request.Options options)
      throws IOException {
    okhttp3.OkHttpClient requestScoped = getClient(options);
    Request request = toOkHttpRequest(input);
    Response response = requestScoped.newCall(request).execute();
    return toFeignResponse(response, input).toBuilder().request(input).build();
  }

  @Override
  public CompletableFuture<feign.Response> execute(
      feign.Request input, feign.Request.Options options, Optional<Object> requestContext) {
    okhttp3.OkHttpClient requestScoped = getClient(options);
    Request request = toOkHttpRequest(input);
    CompletableFuture<feign.Response> responseFuture = new CompletableFuture<>();
    requestScoped
        .newCall(request)
        .enqueue(
            new Callback() {
              @Override
              public void onFailure(Call call, IOException e) {
                responseFuture.completeExceptionally(e);
              }

              @Override
              public void onResponse(Call call, okhttp3.Response response) throws IOException {
                final feign.Response r =
                    toFeignResponse(response, input).toBuilder().request(input).build();
                responseFuture.complete(r);
              }
            });
    return responseFuture;
  }
}
