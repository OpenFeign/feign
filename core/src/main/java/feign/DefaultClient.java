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

import static feign.Util.ACCEPT_ENCODING;
import static feign.Util.CONTENT_ENCODING;
import static feign.Util.CONTENT_LENGTH;
import static feign.Util.CONTENT_TYPE;
import static feign.Util.ENCODING_DEFLATE;
import static feign.Util.ENCODING_GZIP;
import static java.lang.String.CASE_INSENSITIVE_ORDER;
import static java.lang.String.format;

import feign.Request.Options;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.URL;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.InflaterInputStream;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * {@link Client} backed by {@link HttpURLConnection}.
 *
 * <p>The request sent over the wire may differ from the {@link Request} reported by {@link Logger}.
 * The JDK treats some headers as restricted (for example {@code Host}, {@code Connection} and
 * {@code Content-Length}) and, unless the {@code sun.net.http.allowRestrictedHeaders} system
 * property is set, ignores the values supplied for them, so the value on the wire may differ from
 * the logged one. {@code Content-Length} is passed to {@link
 * HttpURLConnection#setFixedLengthStreamingMode(int)} or computed by the JDK. An <code>
 * Accept: *&#47;*</code> header is added when none is present, and a {@code Content-Encoding} of
 * {@code gzip} or {@code deflate} compresses the body after it is logged.
 */
public class DefaultClient implements Client {

  private static final int MAX_DRAIN_BYTES = 64 * 1024;
  private static final int DRAIN_BUFFER_SIZE = 512;
  private static final int MAX_REDIRECTS = 20;

  /**
   * Headers that carry credentials and must not be forwarded when a redirect changes the origin.
   * {@code HttpURLConnection} maintains every request header across a redirect, so redirect
   * handling is done here instead of delegating it to the JDK.
   */
  private static final Set<String> SENSITIVE_HEADERS =
      new HashSet<>(
          Arrays.asList(
              "authorization",
              "proxy-authorization",
              "cookie",
              "cookie2",
              "host",
              "x-api-key",
              "api-key",
              "x-auth-token",
              "x-authentication",
              "x-access-token"));

  private final SSLSocketFactory sslContextFactory;
  private final HostnameVerifier hostnameVerifier;

  /**
   * Disable the request body internal buffering for {@code HttpURLConnection}.
   *
   * @see HttpURLConnection#setFixedLengthStreamingMode(int)
   * @see HttpURLConnection#setFixedLengthStreamingMode(long)
   * @see HttpURLConnection#setChunkedStreamingMode(int)
   */
  private final boolean disableRequestBuffering;

  /**
   * Create a new client, which disable request buffering by default.
   *
   * @param sslContextFactory SSLSocketFactory for secure https URL connections.
   * @param hostnameVerifier the host name verifier.
   */
  public DefaultClient(SSLSocketFactory sslContextFactory, HostnameVerifier hostnameVerifier) {
    this.sslContextFactory = sslContextFactory;
    this.hostnameVerifier = hostnameVerifier;
    this.disableRequestBuffering = true;
  }

  /**
   * Create a new client.
   *
   * @param sslContextFactory SSLSocketFactory for secure https URL connections.
   * @param hostnameVerifier the host name verifier.
   * @param disableRequestBuffering Disable the request body internal buffering for {@code
   *     HttpURLConnection}.
   */
  public DefaultClient(
      SSLSocketFactory sslContextFactory,
      HostnameVerifier hostnameVerifier,
      boolean disableRequestBuffering) {
    super();
    this.sslContextFactory = sslContextFactory;
    this.hostnameVerifier = hostnameVerifier;
    this.disableRequestBuffering = disableRequestBuffering;
  }

  @Override
  public Response execute(Request request, Options options) throws IOException {
    Request current = request;
    for (int redirects = 0; ; redirects++) {
      HttpURLConnection connection = convertAndSend(current, options);
      if (!options.isFollowRedirects()) {
        return convertResponse(connection, current);
      }
      int status = connection.getResponseCode();
      String location = connection.getHeaderField("Location");
      if (!isRedirect(status) || location == null) {
        return convertResponse(connection, current);
      }
      URL currentUrl = new URL(current.url());
      URL nextUrl;
      try {
        nextUrl = new URL(currentUrl, location);
      } catch (MalformedURLException e) {
        return convertResponse(connection, current);
      }
      if (!currentUrl.getProtocol().equalsIgnoreCase(nextUrl.getProtocol())) {
        return convertResponse(connection, current);
      }
      if (redirects >= MAX_REDIRECTS) {
        throw new ProtocolException("Server redirected too many times (" + redirects + ")");
      }
      drainAndDisconnect(connection);
      current = redirectRequest(current, currentUrl, nextUrl, status);
    }
  }

  private static boolean isRedirect(int status) {
    return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
  }

  private static void drainAndDisconnect(HttpURLConnection connection) {
    try {
      InputStream stream = connection.getInputStream();
      if (stream != null) {
        byte[] buffer = new byte[DRAIN_BUFFER_SIZE];
        int drained = 0;
        int read;
        while (drained < MAX_DRAIN_BYTES && (read = stream.read(buffer)) != -1) {
          drained += read;
        }
        stream.close();
      }
    } catch (IOException ignored) { // NOPMD
      // the redirect response body is not needed
    } finally {
      connection.disconnect();
    }
  }

  private static Request redirectRequest(Request request, URL currentUrl, URL nextUrl, int status) {
    Request.HttpMethod method = request.httpMethod();
    boolean dropBody =
        (status == 303 && method != Request.HttpMethod.HEAD)
            || ((status == 301 || status == 302) && method == Request.HttpMethod.POST);
    if (dropBody) {
      method = Request.HttpMethod.GET;
    }
    boolean crossOrigin = !sameOrigin(currentUrl, nextUrl);
    Map<String, Collection<String>> headers = new TreeMap<>(CASE_INSENSITIVE_ORDER);
    for (Map.Entry<String, Collection<String>> header : request.headers().entrySet()) {
      String name = header.getKey().toLowerCase(Locale.ROOT);
      if (crossOrigin && SENSITIVE_HEADERS.contains(name)) {
        continue;
      }
      if (dropBody
          && (CONTENT_LENGTH.equalsIgnoreCase(name)
              || CONTENT_TYPE.equalsIgnoreCase(name)
              || CONTENT_ENCODING.equalsIgnoreCase(name)
              || "transfer-encoding".equals(name))) {
        continue;
      }
      headers.put(header.getKey(), header.getValue());
    }
    return Request.create(
        method,
        nextUrl.toString(),
        headers,
        dropBody ? null : request.body(),
        request.charset(),
        request.requestTemplate());
  }

  private static boolean sameOrigin(URL first, URL second) {
    return first.getProtocol().equalsIgnoreCase(second.getProtocol())
        && first.getHost().equalsIgnoreCase(second.getHost())
        && effectivePort(first) == effectivePort(second);
  }

  private static int effectivePort(URL url) {
    return url.getPort() != -1 ? url.getPort() : url.getDefaultPort();
  }

  Response convertResponse(HttpURLConnection connection, Request request) throws IOException {
    int status = connection.getResponseCode();
    String reason = connection.getResponseMessage();

    if (status < 0) {
      throw new IOException(
          format(
              "Invalid status(%s) executing %s %s",
              status, connection.getRequestMethod(), connection.getURL()));
    }

    Map<String, Collection<String>> headers = new TreeMap<>(CASE_INSENSITIVE_ORDER);
    for (Map.Entry<String, List<String>> field : connection.getHeaderFields().entrySet()) {
      // response message
      if (field.getKey() != null) {
        headers.put(field.getKey(), field.getValue());
      }
    }

    Integer length = connection.getContentLength();
    if (length < 0) {
      // -1 signals unknown or above Integer.MAX_VALUE; any other negative value is a malformed
      // header that HttpURLConnection surfaces verbatim
      length = null;
    }
    InputStream stream;
    if (status >= 400) {
      stream = connection.getErrorStream();
    } else {
      stream = connection.getInputStream();
    }
    if (stream != null && length == null) {
      stream = new DrainOnCloseInputStream(stream);
    }
    if (stream != null && this.isGzip(headers.get(CONTENT_ENCODING))) {
      stream = new GZIPInputStream(stream);
      // the body is now decompressed, the Content-Length described the compressed bytes
      length = null;
    } else if (stream != null && this.isDeflate(headers.get(CONTENT_ENCODING))) {
      stream = new InflaterInputStream(stream);
      length = null;
    }
    return Response.builder()
        .status(status)
        .reason(reason)
        .headers(headers)
        .request(request)
        .body(stream, length)
        .build();
  }

  public HttpURLConnection getConnection(final URL url) throws IOException {
    return (HttpURLConnection) url.openConnection();
  }

  HttpURLConnection convertAndSend(Request request, Options options) throws IOException {
    final URL url = new URL(request.url());
    final HttpURLConnection connection = this.getConnection(url);
    if (connection instanceof HttpsURLConnection) {
      HttpsURLConnection sslCon = (HttpsURLConnection) connection;
      if (sslContextFactory != null) {
        sslCon.setSSLSocketFactory(sslContextFactory);
      }
      if (hostnameVerifier != null) {
        sslCon.setHostnameVerifier(hostnameVerifier);
      }
    }
    connection.setConnectTimeout(options.connectTimeoutMillis());
    connection.setReadTimeout(options.readTimeoutMillis());
    connection.setAllowUserInteraction(false);
    // redirects are followed in execute() so credential headers can be dropped
    // when a redirect changes the origin
    connection.setInstanceFollowRedirects(false);
    connection.setRequestMethod(request.httpMethod().name());

    Collection<String> contentEncodingValues = request.headers().get(CONTENT_ENCODING);
    boolean gzipEncodedRequest = this.isGzip(contentEncodingValues);
    boolean deflateEncodedRequest = this.isDeflate(contentEncodingValues);

    boolean hasAcceptHeader = false;
    Integer contentLength = null;
    for (String field : request.headers().keySet()) {
      if (field.equalsIgnoreCase("Accept")) {
        hasAcceptHeader = true;
      }
      for (String value : request.headers().get(field)) {
        if (field.equalsIgnoreCase(CONTENT_LENGTH)) {
          if (!gzipEncodedRequest && !deflateEncodedRequest) {
            contentLength = Integer.valueOf(value);
          }
        }
        // Avoid add "Accept-encoding" twice or more when "compression" option is enabled
        else if (field.equals(ACCEPT_ENCODING)) {
          connection.addRequestProperty(field, String.join(", ", request.headers().get(field)));
          break;
        } else {
          connection.addRequestProperty(field, value);
        }
      }
    }
    // Some servers choke on the default accept string.
    if (!hasAcceptHeader) {
      connection.addRequestProperty("Accept", "*/*");
    }

    byte[] body = request.body();

    if (body != null && body.length > 0) {
      if (disableRequestBuffering) {
        if (contentLength != null) {
          connection.setFixedLengthStreamingMode(contentLength);
        } else {
          connection.setChunkedStreamingMode(8196);
        }
      }
      connection.setDoOutput(true);
      OutputStream out = connection.getOutputStream();
      if (gzipEncodedRequest) {
        out = new GZIPOutputStream(out);
      } else if (deflateEncodedRequest) {
        out = new DeflaterOutputStream(out);
      }
      try {
        out.write(body);
      } finally {
        try {
          out.close();
        } catch (IOException suppressed) { // NOPMD
        }
      }
    } else if (request.httpMethod().isWithBody()) {
      /*
       * Avoid calling connection.getOutputStream() for an empty body: HttpURLConnection defaults
       * the Content-Type to application/x-www-form-urlencoded as soon as an output stream (a
       * "poster") is created, even when zero bytes are written to it. Setting Content-Length
       * directly ensures internal retry logic still applies to such requests, without triggering
       * that default.
       * To use this Header, set 'sun.net.http.allowRestrictedHeaders' property true.
       */
      connection.addRequestProperty("Content-Length", "0");
    }

    return connection;
  }

  private static final class DrainOnCloseInputStream extends FilterInputStream {

    private boolean closed;

    DrainOnCloseInputStream(InputStream in) {
      super(in);
    }

    @Override
    public void close() throws IOException {
      if (closed) {
        return;
      }
      closed = true;
      try {
        drain();
      } catch (IOException ignored) { // NOPMD
      } finally {
        super.close();
      }
    }

    private void drain() throws IOException {
      if (in.read() == -1) {
        return;
      }
      byte[] buffer = new byte[DRAIN_BUFFER_SIZE];
      long drained = 1;
      int read;
      while (drained < MAX_DRAIN_BYTES && (read = in.read(buffer)) != -1) {
        drained += read;
      }
    }
  }

  private boolean isGzip(Collection<String> contentEncodingValues) {
    return contentEncodingValues != null
        && !contentEncodingValues.isEmpty()
        && contentEncodingValues.contains(ENCODING_GZIP);
  }

  private boolean isDeflate(Collection<String> contentEncodingValues) {
    return contentEncodingValues != null
        && !contentEncodingValues.isEmpty()
        && contentEncodingValues.contains(ENCODING_DEFLATE);
  }
}
