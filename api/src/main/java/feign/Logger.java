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

import static feign.Util.UTF_8;
import static feign.Util.decodeOrDefault;
import static feign.Util.valuesOrEmpty;
import static java.util.Objects.nonNull;

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;

/**
 * Simple logging abstraction for debug messages. Adapted from {@code retrofit.RestAdapter.Log}.
 *
 * <p>Request logging reflects the {@link Request} that Feign builds from the method invocation,
 * captured before it is handed to the {@link Client}. Depending on the {@link Client}
 * implementation, what is actually sent over the wire may differ from what is logged here; see
 * {@link DefaultClient} for a concrete example.
 *
 * <p>Bodies are never buffered. At {@link Level#FULL} a repeatable body is logged up to {@link
 * #withMaxBodyLogBytes(int) the body cap} straight away. A streamed response body is captured, up
 * to the same cap, while the caller reads it and is logged once it reaches end of stream or is
 * closed. A non-repeatable request body is reported by size only.
 */
public abstract class Logger {

  static final int DEFAULT_MAX_BODY_LOG_BYTES = 8192;

  private volatile int maxBodyLogBytes = DEFAULT_MAX_BODY_LOG_BYTES;

  protected static String methodTag(String configKey) {
    return '[' + configKey.substring(0, configKey.indexOf('(')) + "] ";
  }

  /**
   * Sets how many body bytes are logged per request or response at {@link Level#FULL}. Longer
   * bodies are truncated on a UTF-8 character boundary. Defaults to 8192.
   *
   * @return this logger
   */
  public Logger withMaxBodyLogBytes(int maxBodyLogBytes) {
    if (maxBodyLogBytes < 0) {
      throw new IllegalArgumentException("maxBodyLogBytes must not be negative");
    }
    this.maxBodyLogBytes = maxBodyLogBytes;
    return this;
  }

  /**
   * Returns the {@link ExchangeListener} that logs at {@code level}. Feign calls it on every
   * exchange; at {@link Level#NONE} it does nothing.
   */
  public ExchangeListener withLevel(Level level) {
    return new Leveled(Util.checkNotNull(level, "level"));
  }

  /**
   * Override to log requests and responses using your own implementation. Messages will be http
   * request and response text.
   *
   * @param configKey value of {@link Feign#configKey(Class, java.lang.reflect.Method)}
   * @param format {@link java.util.Formatter format string}
   * @param args arguments applied to {@code format}
   */
  protected abstract void log(String configKey, String format, Object... args);

  /**
   * Override to filter out request headers.
   *
   * @param header header name
   * @return true to log a request header
   */
  protected boolean shouldLogRequestHeader(String header) {
    return true;
  }

  /**
   * Override to filter out response headers.
   *
   * @param header header name
   * @return true to log a response header
   */
  protected boolean shouldLogResponseHeader(String header) {
    return true;
  }

  protected void logRequest(String configKey, Level logLevel, Request request) {
    String protocolVersion = resolveProtocolVersion(request.protocolVersion());
    log(configKey, "---> %s %s %s", request.httpMethod().name(), request.url(), protocolVersion);
    if (logLevel.atLeast(Level.HEADERS)) {

      for (String field : request.headers().keySet()) {
        if (shouldLogRequestHeader(field)) {
          for (String value : valuesOrEmpty(request.headers(), field)) {
            log(configKey, "%s: %s", field, value);
          }
        }
      }

      long bodyLength =
          request
              .body()
              .map(
                  body -> {
                    if (logLevel.atLeast(Level.FULL)) {
                      log(configKey, ""); // CRLF
                      logRequestBody(configKey, request, body);
                    }
                    return body.contentLength();
                  })
              .orElse(0L);
      log(configKey, "---> END HTTP (%s-byte body)", bodyLength);
    }
  }

  protected void logRetry(String configKey, Level logLevel) {
    log(configKey, "---> RETRYING");
  }

  /**
   * Logs the response.
   *
   * @deprecated Feign no longer rebuffers the response body. This hook is still invoked and
   *     delegates to {@link #logResponse(String, Level, Response, long)}; override that instead.
   */
  @Deprecated
  protected Response logAndRebufferResponse(
      String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
    return logResponse(configKey, logLevel, response, elapsedTime);
  }

  /**
   * Logs the response without reading its body into memory. At {@link Level#HEADERS} the body
   * length is logged when known up front. At {@link Level#FULL} a repeatable body is logged at
   * once, and a streamed body is wrapped so that it is logged while the caller reads it, once it
   * reaches end of stream or is closed. Use the returned response in place of {@code response}.
   */
  protected Response logResponse(
      String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
    String protocolVersion = resolveProtocolVersion(response.protocolVersion());
    String reason = response.reason() != null ? " " + response.reason() : "";
    int status = response.status();
    log(configKey, "<--- %s %s%s (%sms)", protocolVersion, status, reason, elapsedTime);
    if (!logLevel.atLeast(Level.HEADERS)) {
      return response;
    }
    logResponseHeaders(configKey, response);

    Response.Body body = response.body();
    if (body == null || status == 204 || status == 205) {
      log(configKey, "<--- END HTTP (0-byte body)");
      return response;
    }
    if (!logLevel.atLeast(Level.FULL)) {
      Integer length = body.length();
      log(
          configKey,
          "<--- END HTTP (%s)",
          length == null ? "unknown length" : length + "-byte body");
      return response;
    }
    if (body.isRepeatable()) {
      BodyCapture capture = new BodyCapture(maxBodyLogBytes);
      try (InputStream in = body.asInputStream()) {
        capture.readFrom(in);
      }
      Integer length = body.length();
      logResponseBody(
          configKey, capture, length != null ? length : capture.total, true, response.charset());
      return response;
    }
    return response.toBuilder().body(new LoggingBody(configKey, body, response.charset())).build();
  }

  private void logResponseHeaders(String configKey, Response response) {
    for (String field : response.headers().keySet()) {
      if (shouldLogResponseHeader(field)) {
        for (String value : valuesOrEmpty(response.headers(), field)) {
          log(configKey, "%s: %s", field, value);
        }
      }
    }
  }

  private void logRequestBody(String configKey, Request request, Request.Body body) {
    if (!body.isRepeatable()) {
      long length = body.contentLength();
      log(configKey, "<streaming body, %s>", length < 0 ? "unknown length" : length + " bytes");
      return;
    }
    BodyCapture capture = new BodyCapture(maxBodyLogBytes);
    try {
      body.writeTo(capture);
    } catch (BodyCapture.LimitReached e) {
      capture.truncated = true;
    } catch (IOException e) {
      log(configKey, "<body not logged: %s>", e.getMessage());
      return;
    }
    logBodyText(configKey, capture, requestCharset(request));
  }

  private void logResponseBody(
      String configKey, BodyCapture capture, long total, boolean complete, Charset charset) {
    log(configKey, ""); // CRLF
    logBodyText(configKey, capture, charset);
    if (complete) {
      log(configKey, "<--- END HTTP (%s-byte body)", total);
    } else {
      log(configKey, "<--- END HTTP (%s bytes read before close)", total);
    }
  }

  private void logBodyText(String configKey, BodyCapture capture, Charset charset) {
    byte[] text = capture.text();
    if (text.length > 0) {
      log(configKey, "%s", decodeOrDefault(text, charset, "Binary data"));
    }
    if (capture.truncated) {
      log(configKey, "<body truncated after %s bytes>", text.length);
    }
  }

  private static Charset requestCharset(Request request) {
    for (String contentType : valuesOrEmpty(request.headers(), Util.CONTENT_TYPE)) {
      Charset charset = Util.charsetOfContentType(contentType);
      if (charset != null) {
        return charset;
      }
    }
    return UTF_8;
  }

  protected IOException logIOException(
      String configKey, Level logLevel, IOException ioe, long elapsedTime) {
    log(
        configKey,
        "<--- ERROR %s: %s (%sms)",
        ioe.getClass().getSimpleName(),
        ioe.getMessage(),
        elapsedTime);
    if (logLevel.atLeast(Level.FULL)) {
      StringWriter sw = new StringWriter();
      ioe.printStackTrace(new PrintWriter(sw));
      log(configKey, "%s", sw.toString());
      log(configKey, "<--- END ERROR");
    }
    return ioe;
  }

  protected static String resolveProtocolVersion(Request.ProtocolVersion protocolVersion) {
    if (nonNull(protocolVersion)) {
      return protocolVersion.toString();
    }
    return "UNKNOWN";
  }

  private final class Leveled implements ExchangeListener {

    private final Level level;

    Leveled(Level level) {
      this.level = level;
    }

    @Override
    public void onRequest(String configKey, Request request) {
      if (level != Level.NONE) {
        logRequest(configKey, level, request);
      }
    }

    @SuppressWarnings("deprecation")
    @Override
    public Response onResponse(String configKey, Response response, long elapsedTime)
        throws IOException {
      if (level == Level.NONE) {
        return response;
      }
      return logAndRebufferResponse(configKey, level, response, elapsedTime);
    }

    @Override
    public void onRetry(String configKey) {
      if (level != Level.NONE) {
        logRetry(configKey, level);
      }
    }

    @Override
    public void onIOException(String configKey, IOException e, long elapsedTime) {
      if (level != Level.NONE) {
        logIOException(configKey, level, e, elapsedTime);
      }
    }
  }

  private static final class BodyCapture extends OutputStream {

    private final byte[] data;
    private int length;
    private long total;
    private boolean truncated;

    BodyCapture(int limit) {
      this.data = new byte[limit];
    }

    void readFrom(InputStream in) throws IOException {
      byte[] buffer = new byte[Math.max(Math.min(data.length, 8192), 1)];
      int read;
      while (length < data.length && (read = in.read(buffer, 0, buffer.length)) != -1) {
        capture(buffer, 0, read);
      }
      if (!truncated && in.read() != -1) {
        truncated = true;
      }
    }

    void capture(byte[] b, int off, int len) {
      total += len;
      int copied = Math.min(len, data.length - length);
      System.arraycopy(b, off, data, length, copied);
      length += copied;
      if (copied < len) {
        truncated = true;
      }
    }

    @Override
    public void write(int b) throws IOException {
      write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      capture(b, off, len);
      if (truncated) {
        throw new LimitReached();
      }
    }

    byte[] text() {
      return Arrays.copyOf(data, truncated ? utf8Boundary() : length);
    }

    private int utf8Boundary() {
      int start = length - 1;
      while (start > 0 && length - start < 4 && (data[start] & 0xC0) == 0x80) {
        start--;
      }
      if (start < 0) {
        return 0;
      }
      int lead = data[start] & 0xFF;
      int charLength = lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
      return charLength > length - start ? start : length;
    }

    private static final class LimitReached extends IOException {
      LimitReached() {
        super("body log limit reached");
      }

      @Override
      public synchronized Throwable fillInStackTrace() {
        return this;
      }
    }
  }

  private final class LoggingBody implements Response.Body {

    private final String configKey;
    private final Response.Body delegate;
    private final Charset charset;
    private final BodyCapture capture = new BodyCapture(maxBodyLogBytes);
    private InputStream stream;
    private boolean logged;

    LoggingBody(String configKey, Response.Body delegate, Charset charset) {
      this.configKey = configKey;
      this.delegate = delegate;
      this.charset = charset;
    }

    @Override
    public Integer length() {
      return delegate.length();
    }

    @Override
    public boolean isRepeatable() {
      return false;
    }

    @Override
    public synchronized InputStream asInputStream() throws IOException {
      if (stream == null) {
        stream = new TeeInputStream(delegate.asInputStream());
      }
      return stream;
    }

    @Override
    public Reader asReader(Charset charset) throws IOException {
      return new InputStreamReader(asInputStream(), charset);
    }

    @Override
    public void close() throws IOException {
      try {
        delegate.close();
      } finally {
        finish(false);
      }
    }

    synchronized void finish(boolean complete) {
      if (!logged) {
        logged = true;
        logResponseBody(configKey, capture, capture.total, complete, charset);
      }
    }

    private final class TeeInputStream extends FilterInputStream {

      TeeInputStream(InputStream in) {
        super(in);
      }

      @Override
      public int read() throws IOException {
        int b = super.read();
        if (b == -1) {
          finish(true);
        } else {
          capture.capture(new byte[] {(byte) b}, 0, 1);
        }
        return b;
      }

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        int read = super.read(b, off, len);
        if (read == -1) {
          finish(true);
        } else {
          capture.capture(b, off, read);
        }
        return read;
      }

      @Override
      public long skip(long n) throws IOException {
        long skipped = super.skip(n);
        capture.total += skipped;
        return skipped;
      }

      @Override
      public boolean markSupported() {
        return false;
      }

      @Override
      public void close() throws IOException {
        try {
          super.close();
        } finally {
          finish(false);
        }
      }
    }
  }

  /** Controls the level of logging. */
  public enum Level {
    /** No logging. */
    NONE,
    /** Log only the request method and URL and the response status code and execution time. */
    BASIC,
    /**
     * Log the basic information along with request and response headers, and the body length when
     * it is known up front.
     */
    HEADERS,
    /**
     * Log the headers, body, and metadata for both requests and responses. Bodies are capped by
     * {@link Logger#withMaxBodyLogBytes(int)}; a streamed response body is logged once it is fully
     * read or closed.
     */
    FULL;

    /** Returns {@code true} if this level is at least as verbose as {@code other}. */
    public boolean atLeast(Level other) {
      return ordinal() >= other.ordinal();
    }
  }

  /** Logs to System.err. */
  public static class ErrorLogger extends Logger {
    @Override
    protected void log(String configKey, String format, Object... args) {
      System.err.printf(methodTag(configKey) + format + "%n", args);
    }
  }

  /** Logs to the category {@link Logger} at {@link java.util.logging.Level#FINE}, if loggable. */
  public static class JavaLogger extends Logger implements Closeable {

    final java.util.logging.Logger logger;
    private final List<Handler> handlers = new ArrayList<>();

    /**
     * @deprecated Use {@link #JavaLogger(String)} or {@link #JavaLogger(Class)} instead.
     *     <p>This constructor can be used to create just one logger. Example = {@code
     *     Logger.JavaLogger().appendToFile("logs/first.log")}
     *     <p>If you create multiple loggers for multiple clients and provide different files to
     *     write log - you'll have unexpected behavior - all clients will write same log to each
     *     file.
     *     <p>That's why this constructor will be removed in future.
     */
    @Deprecated
    public JavaLogger() {
      logger = java.util.logging.Logger.getLogger(Logger.class.getName());
    }

    /**
     * Constructor for JavaLogger class
     *
     * @param loggerName a name for the logger. This should be a dot-separated name and should
     *     normally be based on the package name or class name of the subsystem, such as java.net or
     *     javax.swing
     */
    public JavaLogger(String loggerName) {
      logger = java.util.logging.Logger.getLogger(loggerName);
    }

    /**
     * Constructor for JavaLogger class
     *
     * @param clazz the returned logger will be named after clazz
     */
    public JavaLogger(Class<?> clazz) {
      logger = java.util.logging.Logger.getLogger(clazz.getName());
    }

    @Override
    protected void logRequest(String configKey, Level logLevel, Request request) {
      if (logger.isLoggable(java.util.logging.Level.FINE)) {
        super.logRequest(configKey, logLevel, request);
      }
    }

    @Deprecated
    @Override
    protected Response logAndRebufferResponse(
        String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
      return super.logAndRebufferResponse(configKey, logLevel, response, elapsedTime);
    }

    @Override
    protected Response logResponse(
        String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
      if (logger.isLoggable(java.util.logging.Level.FINE)) {
        return super.logResponse(configKey, logLevel, response, elapsedTime);
      }
      return response;
    }

    @Override
    protected void log(String configKey, String format, Object... args) {
      if (logger.isLoggable(java.util.logging.Level.FINE)) {
        logger.fine(String.format(methodTag(configKey) + format, args));
      }
    }

    /**
     * Helper that configures java.util.logging to sanely log messages at FINE level without
     * additional formatting.
     */
    public JavaLogger appendToFile(String logfile) {
      logger.setLevel(java.util.logging.Level.FINE);
      try {
        FileHandler handler = new FileHandler(logfile, true);
        handler.setFormatter(
            new SimpleFormatter() {
              @Override
              public String format(LogRecord record) {
                return String.format("%s%n", record.getMessage()); // NOPMD
              }
            });
        logger.addHandler(handler);
        handlers.add(handler);
      } catch (IOException e) {
        throw new IllegalStateException("Could not add file handler.", e);
      }
      return this;
    }

    @Override
    public void close() {
      for (Handler handler : handlers) {
        logger.removeHandler(handler);
        handler.close();
      }
      handlers.clear();
    }
  }

  public static class NoOpLogger extends Logger {

    @Override
    protected void logRequest(String configKey, Level logLevel, Request request) {}

    @Override
    protected Response logAndRebufferResponse(
        String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
      return response;
    }

    @Override
    protected void log(String configKey, String format, Object... args) {}
  }
}
