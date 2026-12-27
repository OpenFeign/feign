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

import static feign.Util.CONTENT_ENCODING;
import static feign.Util.ENCODING_DEFLATE;
import static feign.Util.ENCODING_GZIP;
import static feign.Util.ensureClosed;
import static feign.Util.enumForName;

import feign.AsyncClient;
import feign.Client;
import feign.Request;
import feign.Request.Options;
import feign.Request.ProtocolVersion;
import feign.Response;
import feign.Util;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.lang.ref.SoftReference;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpClient.Version;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpRequest.Builder;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import javax.net.ssl.SSLSession;

public class Http2Client implements Client, AsyncClient {

  /**
   * Dedicated default executor for the blocking body-writing bridge. Avoids starving the JVM-wide
   * {@link java.util.concurrent.ForkJoinPool#commonPool()} when a thread is pinned per in-flight
   * request.
   */
  private static final Executor DEFAULT_EXECUTOR =
      Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "feign-http2-body-writer");
        thread.setDaemon(true);
        return thread;
      });

  private final HttpClient client;

  private final Executor executor;

  /**
   * Whether {@link #execute(Request, Options)} reads the head of the response body before
   * returning, see {@link #Http2Client(HttpClient, boolean)}. Off by default.
   */
  private final boolean bufferResponseHead;

  private final Map<Integer, SoftReference<HttpClient>> clients = new ConcurrentHashMap<>();

  private volatile ScheduledExecutorService readTimeoutScheduler;

  // TODO: make this configurable, together with InvocationContext.MAX_RESPONSE_BUFFER_SIZE in
  // core, which shares the same hardcoded 8KB bound (likely 14.x work).
  /**
   * Maximum number of response body bytes read eagerly, mirroring the size bound feign core uses
   * when it buffers response bodies ({@code InvocationContext.MAX_RESPONSE_BUFFER_SIZE}).
   */
  private static final int MAX_RESPONSE_HEAD_SIZE = 8192;

  /**
   * Creates the new Http2Client using following defaults:
   *
   * <ul>
   *   <li>Connect Timeout: 10 seconds, as {@link Request.Options#Options()} uses
   *   <li>Follow 3xx redirects, except from https to http ({@link Redirect#NORMAL})
   *   <li>HTTP 2
   * </ul>
   *
   * @see Request.Options#Options()
   */
  public Http2Client() {
    this(
        HttpClient.newBuilder()
            .followRedirects(Redirect.NORMAL)
            .version(Version.HTTP_2)
            .connectTimeout(Duration.ofMillis(10000))
            .build());
  }

  public Http2Client(HttpClient client) {
    this(client, DEFAULT_EXECUTOR);
  }

  public Http2Client(Options options) {
    this(options, DEFAULT_EXECUTOR);
  }

  public Http2Client(Options options, Executor executor) {
    this(newClientBuilder(options, Redirect.NORMAL).version(Version.HTTP_2).build(), executor);
  }

  public Http2Client(HttpClient client, Executor executor) {
    this(client, executor, false);
  }

  public Http2Client(HttpClient client, boolean bufferResponseHead) {
    this(client, DEFAULT_EXECUTOR, bufferResponseHead);
  }

  /**
   * Creates a new Http2Client.
   *
   * @param client the {@link HttpClient} to send requests with.
   * @param executor runs the blocking bridge that writes streaming request bodies.
   * @param bufferResponseHead whether {@link #execute(Request, Options)} reads the head of the
   *     response body (up to 8KB) before returning. This is off by default - {@code execute()}
   *     returns as soon as the response headers arrive and the body is streamed lazily - which
   *     streaming consumers such as SSE, long polling or chunked streams rely on. When enabled, a
   *     transport failure on a small response body (a malformed chunked transfer encoding, a
   *     truncation) surfaces as an {@link IOException} from {@link #execute(Request, Options)}, so
   *     feign classifies it as retryable instead of raising it while the body is read or decoded.
   *     Bodies larger than the buffered head keep streaming once it has been read.
   */
  public Http2Client(HttpClient client, Executor executor, boolean bufferResponseHead) {
    this.client = Util.checkNotNull(client, "HttpClient must not be null");
    this.executor = Util.checkNotNull(executor, "Executor must not be null");
    this.bufferResponseHead = bufferResponseHead;
  }

  @Override
  public Response execute(Request request, Options options) throws IOException {
    final HttpRequest httpRequest;
    try {
      httpRequest = newRequestBuilder(request, options).version(client.version()).build();
    } catch (URISyntaxException e) {
      throw new IOException("Invalid uri " + request.url(), e);
    }

    HttpClient clientForRequest = getOrCreateClient(options);
    HttpResponse<InputStream> httpResponse;
    try {
      httpResponse = clientForRequest.send(httpRequest, BodyHandlers.ofInputStream());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    }

    if (!bufferResponseHead) {
      return withReadTimeout(toFeignResponse(request, httpResponse), options);
    }
    return toFeignResponse(request, withBufferedHead(httpResponse, options));
  }

  @Override
  public CompletableFuture<Response> executeAsync(Request request, Options options) {
    HttpRequest httpRequest;
    try {
      httpRequest = newRequestBuilder(request, options).build();
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("Invalid uri " + request.url(), e);
    }

    HttpClient clientForRequest = getOrCreateClient(options);
    CompletableFuture<HttpResponse<InputStream>> future =
        clientForRequest.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
    return future.thenApply(
        httpResponse -> withReadTimeout(toFeignResponse(request, httpResponse), options));
  }

  protected Response toFeignResponse(Request request, HttpResponse<InputStream> httpResponse) {
    final OptionalLong length = httpResponse.headers().firstValueAsLong("Content-Length");
    Integer contentLength =
        length.isPresent() && length.getAsLong() >= 0 && length.getAsLong() <= Integer.MAX_VALUE
            ? (int) length.getAsLong()
            : null;

    InputStream body = httpResponse.body();

    if (httpResponse.headers().allValues(CONTENT_ENCODING).contains(ENCODING_GZIP)) {
      try {
        body = new GZIPInputStream(body);
        // the body is now decompressed, the Content-Length described the compressed bytes
        contentLength = null;
      } catch (IOException ignored) {
      }
    } else if (httpResponse.headers().allValues(CONTENT_ENCODING).contains(ENCODING_DEFLATE)) {
      body = new InflaterInputStream(body);
      contentLength = null;
    }

    return Response.builder()
        .protocolVersion(enumForName(ProtocolVersion.class, httpResponse.version()))
        .body(body, contentLength)
        .reason(httpResponse.headers().firstValue("Reason-Phrase").orElse(null))
        .request(request)
        .status(httpResponse.statusCode())
        .headers(castMapCollectType(httpResponse.headers().map()))
        .build();
  }

  Response withReadTimeout(Response response, Options options) {
    if (response.body() == null || options.readTimeout() <= 0) {
      return response;
    }
    final InputStream body;
    try {
      body = response.body().asInputStream();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return response.toBuilder()
        .body(
            new ReadTimeoutInputStream(
                body,
                readTimeoutScheduler(),
                options.readTimeoutUnit().toNanos(options.readTimeout())),
            response.body().length())
        .build();
  }

  /**
   * Reads the head (up to {@value #MAX_RESPONSE_HEAD_SIZE} bytes) of the raw response body and
   * returns a view of the response whose body yields those bytes, followed by whatever is left of
   * the stream. Transport level failures on small responses - eg a malformed chunked transfer
   * encoding - thereby surface as an IOException from {@link #execute(Request, Options)}.
   *
   * <p>Since the body is delivered with {@link BodyHandlers#ofInputStream()}, {@link
   * HttpClient#send} returns as soon as the headers arrive and the body is only read later. A
   * malformed or truncated body then fails during decoding, after {@link #execute(Request,
   * Options)} returned successfully; feign classifies such failures as {@code errorReading} instead
   * of the retryable {@code errorExecuting}, and with a {@link Response} return type the raw
   * IOException escapes the invocation entirely. Reading the head here restores the retryable
   * classification responses had when the client buffered the full body via {@code
   * BodyHandlers.ofByteArray()}.
   *
   * <p>This is opt-in, see {@link #Http2Client(HttpClient, boolean)}: {@link #execute(Request,
   * Options)} then blocks until the head is in, which does not suit responses that trickle out -
   * SSE, long polling and the like.
   *
   * <p>The read is applied to the raw, pre-decompression body: decompression failures are decoder
   * concerns and keep surfacing where they did before. Bodies larger than the buffer keep streaming
   * - the buffered head is re-attached in front of the remaining stream - preserving the memory
   * behavior that motivated the switch to {@code ofInputStream()}. The read timeout guards both the
   * eager read and the remaining stream, which is returned with the timeout wrapper already in
   * place.
   */
  private HttpResponse<InputStream> withBufferedHead(
      HttpResponse<InputStream> response, Options options) throws IOException {
    final InputStream stream = withReadTimeout(response.body(), options);
    if (stream == null) {
      return response;
    }
    final byte[] head;
    try {
      head = readAtMost(stream, MAX_RESPONSE_HEAD_SIZE + 1);
    } catch (IOException e) {
      ensureClosed(stream);
      throw e;
    }
    final InputStream body;
    if (head.length > MAX_RESPONSE_HEAD_SIZE) {
      // the body continues past the buffer: re-attach the head in front of the remaining stream
      body = new SequenceInputStream(new ByteArrayInputStream(head), stream);
    } else {
      // the whole body is in: nothing is left to stream, or to time out
      ensureClosed(stream);
      body = new ByteArrayInputStream(head);
    }
    // the response is wrapped rather than the body handed over separately, so that
    // toFeignResponse(Request, HttpResponse) stays the single place that builds the Response
    return new HttpResponse<InputStream>() {

      @Override
      public int statusCode() {
        return response.statusCode();
      }

      @Override
      public HttpRequest request() {
        return response.request();
      }

      @Override
      public Optional<HttpResponse<InputStream>> previousResponse() {
        return response.previousResponse();
      }

      @Override
      public HttpHeaders headers() {
        return response.headers();
      }

      @Override
      public InputStream body() {
        return body;
      }

      @Override
      public Optional<SSLSession> sslSession() {
        return response.sslSession();
      }

      @Override
      public URI uri() {
        return response.uri();
      }

      @Override
      public HttpClient.Version version() {
        return response.version();
      }
    };
  }

  private InputStream withReadTimeout(InputStream body, Options options) {
    if (body == null || options.readTimeout() <= 0) {
      return body;
    }
    return new ReadTimeoutInputStream(
        body, readTimeoutScheduler(), options.readTimeoutUnit().toNanos(options.readTimeout()));
  }

  private static byte[] readAtMost(InputStream stream, int limit) throws IOException {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final byte[] chunk = new byte[1024];
    int read;
    while (out.size() < limit
        && (read = stream.read(chunk, 0, Math.min(chunk.length, limit - out.size()))) != -1) {
      out.write(chunk, 0, read);
    }
    return out.toByteArray();
  }

  private ScheduledExecutorService readTimeoutScheduler() {
    ScheduledExecutorService scheduler = readTimeoutScheduler;
    if (scheduler == null) {
      synchronized (this) {
        scheduler = readTimeoutScheduler;
        if (scheduler == null) {
          final ScheduledThreadPoolExecutor executor =
              new ScheduledThreadPoolExecutor(
                  1,
                  runnable -> {
                    final Thread thread = new Thread(runnable, "feign-http2client-read-timeout");
                    thread.setDaemon(true);
                    return thread;
                  });
          executor.setKeepAliveTime(1, TimeUnit.MINUTES);
          executor.allowCoreThreadTimeOut(true);
          executor.setRemoveOnCancelPolicy(true);
          readTimeoutScheduler = scheduler = executor;
        }
      }
    }
    return scheduler;
  }

  private static final class ReadTimeoutInputStream extends FilterInputStream {

    private final ScheduledExecutorService scheduler;
    private final long timeoutNanos;
    private final AtomicBoolean armed = new AtomicBoolean();
    private volatile long readStartedNanos;
    private volatile boolean reading;
    private volatile boolean timedOut;
    private volatile boolean closed;
    private volatile ScheduledFuture<?> expiry;

    private ReadTimeoutInputStream(
        InputStream in, ScheduledExecutorService scheduler, long timeoutNanos) {
      super(in);
      this.scheduler = scheduler;
      this.timeoutNanos = timeoutNanos;
    }

    @Override
    public int read() throws IOException {
      beforeRead();
      try {
        return afterRead(in.read());
      } catch (IOException e) {
        throw translate(e);
      } finally {
        reading = false;
      }
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      beforeRead();
      try {
        return afterRead(in.read(b, off, len));
      } catch (IOException e) {
        throw translate(e);
      } finally {
        reading = false;
      }
    }

    @Override
    public long skip(long n) throws IOException {
      beforeRead();
      try {
        return in.skip(n);
      } catch (IOException e) {
        throw translate(e);
      } finally {
        reading = false;
      }
    }

    @Override
    public int available() throws IOException {
      checkTimedOut();
      return super.available();
    }

    @Override
    public synchronized void reset() throws IOException {
      checkTimedOut();
      super.reset();
    }

    @Override
    public void close() throws IOException {
      closed = true;
      cancelExpiry();
      super.close();
    }

    private void beforeRead() throws IOException {
      checkTimedOut();
      readStartedNanos = System.nanoTime();
      reading = true;
      if (armed.compareAndSet(false, true)) {
        expiry = scheduler.schedule(this::expire, timeoutNanos, TimeUnit.NANOSECONDS);
      }
    }

    private int afterRead(int result) {
      if (result == -1) {
        cancelExpiry();
      }
      return result;
    }

    private void expire() {
      armed.set(false);
      if (closed || !reading) {
        return;
      }
      final long idleNanos = System.nanoTime() - readStartedNanos;
      if (idleNanos >= timeoutNanos) {
        timedOut = true;
        try {
          in.close();
        } catch (IOException ignored) {
        }
      } else if (armed.compareAndSet(false, true)) {
        expiry = scheduler.schedule(this::expire, timeoutNanos - idleNanos, TimeUnit.NANOSECONDS);
      }
    }

    private void cancelExpiry() {
      final ScheduledFuture<?> current = expiry;
      if (current != null) {
        current.cancel(false);
      }
    }

    private void checkTimedOut() throws HttpTimeoutException {
      if (timedOut) {
        throw new HttpTimeoutException("response body read timed out");
      }
    }

    private IOException translate(IOException e) {
      if (!timedOut) {
        return e;
      }
      final HttpTimeoutException timeout = new HttpTimeoutException("response body read timed out");
      timeout.initCause(e);
      return timeout;
    }
  }

  HttpClient getOrCreateClient(Options options) {
    if (!doesClientConfigurationDiffer(options)) {
      return client;
    }

    final int clientKey = createClientKey(options);
    HttpClient requestScoped = findCachedClient(clientKey);
    if (requestScoped != null) {
      return requestScoped;
    }

    synchronized (clients) {
      requestScoped = findCachedClient(clientKey);
      if (requestScoped == null) {
        requestScoped = createClientCopyWithOptions(options);
        clients.put(clientKey, new SoftReference<>(requestScoped));
      }
    }
    return requestScoped;
  }

  private boolean doesClientConfigurationDiffer(Options options) {
    if ((client.followRedirects() != Redirect.NEVER) != options.isFollowRedirects()) {
      return true;
    }
    return client
        .connectTimeout()
        .map(timeout -> timeout.toMillis() != options.connectTimeoutMillis())
        .orElse(options.connectTimeoutMillis() != 0);
  }

  /**
   * Creates integer key that represents {@link Options} settings based on {@link
   * Http2Client#doesClientConfigurationDiffer(Options)} method
   *
   * @param options value
   * @return integer key
   */
  public int createClientKey(feign.Request.Options options) {
    int key = options.connectTimeoutMillis();
    if (options.isFollowRedirects()) {
      key |= 1 << 31; // connectTimeoutMillis always positive, so we can use first sign bit for
      // isFollowRedirects flag
    }
    return key;
  }

  private static java.net.http.HttpClient.Builder newClientBuilder(
      Options options, Redirect followPolicy) {
    final java.net.http.HttpClient.Builder builder =
        HttpClient.newBuilder()
            .followRedirects(options.isFollowRedirects() ? followPolicy : Redirect.NEVER);
    // Omitting the timeout means unbounded; the JDK still rejects negative values.
    if (options.connectTimeoutMillis() != 0) {
      builder.connectTimeout(Duration.ofMillis(options.connectTimeoutMillis()));
    }
    return builder;
  }

  private Builder newRequestBuilder(Request request, Options options) throws URISyntaxException {
    URI uri = new URI(request.url());

    final BodyPublisher body =
        request.body().map(this::createBodyPublisher).orElseGet(BodyPublishers::noBody);

    final Builder requestBuilder = HttpRequest.newBuilder().uri(uri).version(client.version());
    if (options.readTimeoutMillis() != 0) {
      requestBuilder.timeout(Duration.ofMillis(options.readTimeoutMillis()));
    }

    final Map<String, Collection<String>> headers = filterRestrictedHeaders(request.headers());
    if (!headers.isEmpty()) {
      requestBuilder.headers(asString(headers));
    }

    return requestBuilder.method(request.httpMethod().toString(), body);
  }

  private BodyPublisher createBodyPublisher(Request.Body body) {
    BodyPublisher publisher =
        BodyPublishers.ofInputStream(() -> {
          PropagatingPipedInputStream inputStream = new PropagatingPipedInputStream();
          try {
            PipedOutputStream outputStream = new PipedOutputStream(inputStream);
            executor.execute(() -> {
              try (outputStream) {
                body.writeTo(outputStream);
              } catch (IOException e) {
                inputStream.setException(e);
              }
            });
            return inputStream;
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        });
    return body.contentLength() > 0
        ? BodyPublishers.fromPublisher(publisher, body.contentLength())
        : publisher;
  }

  /**
   * There is a bunch o headers that the http2 client do not allow to be set.
   *
   * @see jdk.internal.net.http.common.Utils.DISALLOWED_HEADERS_SET
   */
  private static final Set<String> DISALLOWED_HEADERS_SET =
      disallowedHeaders(System.getProperty("jdk.httpclient.allowRestrictedHeaders"));

  /**
   * Builds the set of headers the underlying JDK HttpClient refuses to send. Mirrors {@code
   * jdk.internal.net.http.common.Utils#getDisallowedHeaders()}: headers listed (comma separated) in
   * the {@code jdk.httpclient.allowRestrictedHeaders} system property are removed from the set, so
   * that callers who opt in at the JDK level (e.g. to set {@code Host}) are not silently filtered
   * out here as well.
   */
  static Set<String> disallowedHeaders(String allowRestrictedHeaders) {
    // A case insensitive TreeSet of strings.
    final TreeSet<String> treeSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    treeSet.addAll(Set.of("connection", "content-length", "expect", "host", "upgrade"));
    if (allowRestrictedHeaders != null) {
      for (String header : allowRestrictedHeaders.split(",")) {
        treeSet.remove(header.trim());
      }
    }
    return Collections.unmodifiableSet(treeSet);
  }

  private Map<String, Collection<String>> filterRestrictedHeaders(
      Map<String, Collection<String>> headers) {
    final Map<String, Collection<String>> filteredHeaders =
        headers.keySet().stream()
            .filter(headerName -> !DISALLOWED_HEADERS_SET.contains(headerName))
            .collect(Collectors.toMap(Function.identity(), headers::get));

    if (filteredHeaders.keySet().stream().noneMatch("Accept"::equalsIgnoreCase)) {
      filteredHeaders.put("Accept", List.of("*/*"));
    }

    return filteredHeaders;
  }

  private Map<String, Collection<String>> castMapCollectType(Map<String, List<String>> map) {
    final Map<String, Collection<String>> result = new HashMap<>();
    map.forEach((key, value) -> result.put(key, new ArrayList<>(value)));
    return result;
  }

  private String[] asString(Map<String, Collection<String>> headers) {
    return headers.entrySet().stream()
        .flatMap(entry ->
            entry.getValue().stream()
                .map(value -> Arrays.asList(entry.getKey(), value))
                .flatMap(List::stream))
        .toArray(String[]::new);
  }

  private HttpClient createClientCopyWithOptions(Options options) {
    Redirect followPolicy =
        client.followRedirects() == Redirect.NEVER ? Redirect.NORMAL : client.followRedirects();
    HttpClient.Builder builder =
        newClientBuilder(options, followPolicy)
            .sslContext(client.sslContext())
            .sslParameters(client.sslParameters())
            .version(client.version());
    client.authenticator().ifPresent(builder::authenticator);
    client.cookieHandler().ifPresent(builder::cookieHandler);
    client.executor().ifPresent(builder::executor);
    client.proxy().ifPresent(builder::proxy);
    return builder.build();
  }

  private HttpClient findCachedClient(int clientKey) {
    SoftReference<HttpClient> requestScopedSoftReference = clients.get(clientKey);
    return requestScopedSoftReference == null ? null : requestScopedSoftReference.get();
  }

  /**
   * A {@link PipedInputStream} that allows a writer thread to record an {@link IOException} via
   * {@link #setException(IOException)} so subsequent reader calls throw an {@link IOException}
   * wrapping the original cause; used to propagate write failures from the body-writer thread to
   * the HTTP client reader.
   */
  private static class PropagatingPipedInputStream extends PipedInputStream {
    private final AtomicReference<IOException> exception = new AtomicReference<>();

    @Override
    public synchronized int read() throws IOException {
      checkException();
      int result = super.read();
      checkException();
      return result;
    }

    @Override
    public synchronized int read(byte[] b, int off, int len) throws IOException {
      checkException();
      int result = super.read(b, off, len);
      checkException();
      return result;
    }

    public void setException(IOException e) {
      exception.set(e);
    }

    private void checkException() throws IOException {
      IOException e = exception.get();
      if (e != null) {
        throw new IOException("Body write failed", e);
      }
    }
  }
}
