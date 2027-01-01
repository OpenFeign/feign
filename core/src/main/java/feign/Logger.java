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
import static feign.Util.checkNotNull;
import static feign.Util.ensureClosed;
import static feign.Util.valuesOrEmpty;
import static java.util.Objects.nonNull;

import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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
 */
public abstract class Logger {

  private static final String REDACTED = "<redacted>";

  private int maxBodyLogBytes = Integer.MAX_VALUE;
  private Set<String> redactedHeaders = Collections.emptySet();
  private Set<String> redactedQueryParameters = Collections.emptySet();

  protected static String methodTag(String configKey) {
    return '[' + configKey.substring(0, configKey.indexOf('(')) + "] ";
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

  /**
   * Caps how many body bytes are logged at {@link Level#FULL}. Bodies larger than {@code
   * maxBodyLogBytes} are logged as their longest prefix of at most {@code maxBodyLogBytes} bytes
   * that ends on a character boundary, followed by {@code ... (truncated, N bytes)}, where {@code
   * N} is the full body size. Only that prefix is decoded. Only the logged text is affected: the
   * response body is still fully rebuffered for the {@link feign.codec.Decoder}. Bodies are logged
   * in full by default.
   *
   * @param maxBodyLogBytes maximum number of body bytes to log, at least zero
   * @return this logger
   */
  public Logger setMaxBodyLogBytes(int maxBodyLogBytes) {
    if (maxBodyLogBytes < 0) {
      throw new IllegalArgumentException("maxBodyLogBytes must not be negative");
    }
    this.maxBodyLogBytes = maxBodyLogBytes;
    return this;
  }

  /**
   * Replaces the values of the named request and response headers with {@code <redacted>} in the
   * log, so that credentials are not written there while the log still shows that the header was
   * present. Names are matched case-insensitively. Only the logged text is affected. Headers left
   * out by {@link #shouldLogRequestHeader(String)} or {@link #shouldLogResponseHeader(String)} are
   * still left out. Calling this method again replaces the previous names. No header is redacted by
   * default.
   *
   * @param names header names, such as {@code Authorization}, {@code Cookie} or {@code Set-Cookie}
   * @return this logger
   */
  public Logger setRedactedHeaders(String... names) {
    this.redactedHeaders = caseInsensitiveSet(names);
    return this;
  }

  /**
   * Replaces the values of the named query parameters with {@code <redacted>} in the request URL,
   * which is logged from {@link Level#BASIC} on. Names are given decoded and matched
   * case-insensitively. Only the URL on the request line is covered: a URL in a header, in a body
   * or in the message of an exception is logged as it is. Calling this method again replaces the
   * previous names. No query parameter is redacted by default.
   *
   * @param names query parameter names, such as {@code api_key} or {@code access_token}
   * @return this logger
   */
  public Logger setRedactedQueryParameters(String... names) {
    this.redactedQueryParameters = caseInsensitiveSet(names);
    return this;
  }

  private static Set<String> caseInsensitiveSet(String... names) {
    Set<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    for (String name : names) {
      set.add(checkNotNull(name, "name"));
    }
    return set;
  }

  private String redactUrl(String url) {
    int queryStart = url.indexOf('?') + 1;
    if (redactedQueryParameters.isEmpty() || queryStart == 0) {
      return url;
    }
    int fragmentStart = url.indexOf('#', queryStart);
    int queryEnd = fragmentStart < 0 ? url.length() : fragmentStart;
    StringBuilder redacted = new StringBuilder(url.length()).append(url, 0, queryStart);
    for (int start = queryStart; start < queryEnd; ) {
      int separator = url.indexOf('&', start);
      int end = separator < 0 || separator > queryEnd ? queryEnd : separator;
      int equals = url.indexOf('=', start);
      if (equals >= 0
          && equals < end
          && redactedQueryParameters.contains(decodeQueryName(url.substring(start, equals)))) {
        redacted.append(url, start, equals + 1).append(REDACTED);
      } else {
        redacted.append(url, start, end);
      }
      if (end < queryEnd) {
        redacted.append('&');
      }
      start = end + 1;
    }
    return redacted.append(url, queryEnd, url.length()).toString();
  }

  private static String decodeQueryName(String name) {
    try {
      return URLDecoder.decode(name, UTF_8.name());
    } catch (IllegalArgumentException | UnsupportedEncodingException e) {
      return name;
    }
  }

  private void logHeader(String configKey, String field, String value) {
    log(configKey, "%s: %s", field, redactedHeaders.contains(field) ? REDACTED : value);
  }

  private String decodeBodyOrNull(byte[] body, Charset charset, CodingErrorAction onError) {
    int length = Math.min(body.length, maxBodyLogBytes);
    boolean truncated = length < body.length;
    CharsetDecoder decoder =
        charset.newDecoder().onMalformedInput(onError).onUnmappableCharacter(onError);
    CharBuffer loggedPrefix =
        CharBuffer.allocate((int) Math.ceil(length * (double) decoder.maxCharsPerByte()));
    if (decoder.decode(ByteBuffer.wrap(body, 0, length), loggedPrefix, !truncated).isError()
        || (!truncated && decoder.flush(loggedPrefix).isError())) {
      return null;
    }
    ((Buffer) loggedPrefix).flip();
    return truncated
        ? loggedPrefix + "... (truncated, " + body.length + " bytes)"
        : loggedPrefix.toString();
  }

  protected void logRequest(String configKey, Level logLevel, Request request) {
    String protocolVersion = resolveProtocolVersion(request.protocolVersion());
    log(
        configKey,
        "---> %s %s %s",
        request.httpMethod().name(),
        redactUrl(request.url()),
        protocolVersion);
    if (logLevel.atLeast(Level.HEADERS)) {

      for (String field : request.headers().keySet()) {
        if (shouldLogRequestHeader(field)) {
          for (String value : valuesOrEmpty(request.headers(), field)) {
            logHeader(configKey, field, value);
          }
        }
      }

      int bodyLength = 0;
      if (request.body() != null) {
        bodyLength = request.length();
        if (logLevel.atLeast(Level.FULL)) {
          String bodyText =
              request.charset() != null
                  ? decodeBodyOrNull(request.body(), request.charset(), CodingErrorAction.REPLACE)
                  : null;
          log(configKey, ""); // CRLF
          log(configKey, "%s", bodyText != null ? bodyText : "Binary data");
        }
      }
      log(configKey, "---> END HTTP (%s-byte body)", bodyLength);
    }
  }

  protected void logRetry(String configKey, Level logLevel) {
    log(configKey, "---> RETRYING");
  }

  /**
   * Logs the response and, when {@code logLevel} is at least {@link Level#HEADERS}, reads and
   * rebuffers the response body into memory so the byte length (and body, at {@link Level#FULL})
   * can be logged.
   *
   * <p>When rebuffering occurs (for any non-null body on a status other than 204 or 205), the
   * original {@link Response.Body} stream is fully read and closed, and a new {@link Response}
   * backed by the buffered {@code byte[]} is returned with the original headers intact. As a
   * result, streaming or compressed bodies (such as a {@code GZIPInputStream} or {@code
   * InflaterInputStream} wrapped by {@link DefaultClient}) are eagerly consumed and decompressed
   * before reaching the {@link feign.codec.Decoder}, while response headers such as {@code
   * Content-Encoding} remain unchanged. At {@link Level#NONE} and {@link Level#BASIC}, the response
   * body is not read or rebuffered.
   */
  protected Response logAndRebufferResponse(
      String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
    String protocolVersion = resolveProtocolVersion(response.protocolVersion());
    String reason =
        response.reason() != null && logLevel.atLeast(Level.BASIC) ? " " + response.reason() : "";
    int status = response.status();
    log(configKey, "<--- %s %s%s (%sms)", protocolVersion, status, reason, elapsedTime);
    if (logLevel.atLeast(Level.HEADERS)) {

      logResponseHeaders(configKey, response);

      int bodyLength = 0;
      if (response.body() != null && !(status == 204 || status == 205)) {
        // HTTP 204 No Content "...response MUST NOT include a message-body"
        // HTTP 205 Reset Content "...response MUST NOT include an entity"
        if (logLevel.atLeast(Level.FULL)) {
          log(configKey, ""); // CRLF
        }
        byte[] bodyData = rebufferBody(response);
        bodyLength = bodyData.length;
        if (logLevel.atLeast(Level.FULL) && bodyLength > 0) {
          String bodyText =
              decodeBodyOrNull(bodyData, response.charset(), CodingErrorAction.REPORT);
          log(configKey, "%s", bodyText != null ? bodyText : "Binary data");
        }
        log(configKey, "<--- END HTTP (%s-byte body)", bodyLength);
        return response.toBuilder().body(bodyData).build();
      } else {
        log(configKey, "<--- END HTTP (%s-byte body)", bodyLength);
      }
    }
    return response;
  }

  private void logResponseHeaders(String configKey, Response response) {
    for (String field : response.headers().keySet()) {
      if (shouldLogResponseHeader(field)) {
        for (String value : valuesOrEmpty(response.headers(), field)) {
          logHeader(configKey, field, value);
        }
      }
    }
  }

  private byte[] rebufferBody(Response response) throws IOException {
    byte[] bodyData = Util.toByteArray(response.body().asInputStream());
    ensureClosed(response.body());
    return bodyData;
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

  /** Controls the level of logging. */
  public enum Level {
    /** No logging. */
    NONE,
    /** Log only the request method and URL and the response status code and execution time. */
    BASIC,
    /**
     * Log the basic information along with request and response headers.
     *
     * <p>Note: logging at this level reads and rebuffers the response body into memory in order to
     * log its byte length (closing the original stream and re-wrapping it as a {@code byte[]}).
     */
    HEADERS,
    /**
     * Log the headers, body, and metadata for both requests and responses.
     *
     * <p>Note: logging at this level reads and rebuffers the response body into memory (closing the
     * original stream and re-wrapping it as a {@code byte[]}).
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

    @Override
    protected Response logAndRebufferResponse(
        String configKey, Level logLevel, Response response, long elapsedTime) throws IOException {
      return super.logAndRebufferResponse(configKey, logLevel, response, elapsedTime);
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
