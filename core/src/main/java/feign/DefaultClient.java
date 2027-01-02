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
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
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

  private static final Set<String> LIVE_STREAM_TYPES =
      new HashSet<>(
          Arrays.asList(
              "text/event-stream",
              "application/x-ndjson",
              "application/ndjson",
              "application/jsonl",
              "application/stream+json",
              "application/json-seq",
              "multipart/x-mixed-replace"));
  private static final int MAX_DRAIN_BYTES = 64 * 1024;
  private static final int DRAIN_BUFFER_SIZE = 512;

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
    HttpURLConnection connection = convertAndSend(request, options);
    return convertResponse(connection, request);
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
    // A live stream may stay open and silent for a long time, so draining it would block close()
    // until more data or the read timeout. The only cost: when closed before its end, the
    // connection may not be reused, as was already the case before draining was added.
    if (stream != null && length == null && !this.isLiveStream(headers.get(CONTENT_TYPE))) {
      stream = new DrainOnCloseInputStream(stream);
    }
    boolean gzip = stream != null && this.isGzip(headers.get(CONTENT_ENCODING));
    boolean deflate = stream != null && !gzip && this.isDeflate(headers.get(CONTENT_ENCODING));
    // HEAD and 204 responses may declare an encoding but have no body, which neither decoder
    // accepts. GZIPInputStream reads the header when created, so check for a body first.
    if (gzip) {
      PushbackInputStream peekable = new PushbackInputStream(stream);
      int first = peekable.read();
      if (first < 0) {
        gzip = false;
        length = null;
      } else {
        peekable.unread(first);
      }
      stream = peekable;
    }
    if (gzip) {
      stream = new GZIPInputStream(stream);
      // the body is now decompressed, the Content-Length described the compressed bytes
      length = null;
    } else if (deflate) {
      // checks for an empty body on the first read, so that execute() does not wait for it
      stream = new EmptyAwareInflaterInputStream(stream);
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
    connection.setInstanceFollowRedirects(options.isFollowRedirects());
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

  /** Reads an empty body as empty, where InflaterInputStream would throw an EOFException. */
  private static final class EmptyAwareInflaterInputStream extends InflaterInputStream {

    private boolean checked;
    private boolean empty;

    EmptyAwareInflaterInputStream(InputStream in) {
      super(new PushbackInputStream(in));
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      if (!checked && length > 0) {
        PushbackInputStream peekable = (PushbackInputStream) in;
        int first = peekable.read();
        if (first < 0) {
          empty = true;
        } else {
          peekable.unread(first);
        }
        checked = true;
      }
      return empty ? -1 : super.read(buffer, offset, length);
    }

    @Override
    public int available() throws IOException {
      return empty ? 0 : super.available();
    }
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

  private boolean isLiveStream(Collection<String> contentTypeValues) {
    if (contentTypeValues == null) {
      return false;
    }
    for (String contentType : contentTypeValues) {
      String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
      if (LIVE_STREAM_TYPES.contains(mediaType)) {
        return true;
      }
    }
    return false;
  }

  private boolean isGzip(Collection<String> contentEncodingValues) {
    return contentEncodingValues != null
        && contentEncodingValues.stream().anyMatch(ENCODING_GZIP::equalsIgnoreCase);
  }

  private boolean isDeflate(Collection<String> contentEncodingValues) {
    return contentEncodingValues != null
        && contentEncodingValues.stream().anyMatch(ENCODING_DEFLATE::equalsIgnoreCase);
  }
}
