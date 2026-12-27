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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Logger.Level;
import feign.Request.HttpMethod;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoggerStreamingTest {

  private static final String CONFIG_KEY = "TestApi#testMethod()";
  private static final int MAX_BODY_LOG_BYTES = 16;

  private final RecordingLogger recordingLogger = new RecordingLogger();
  private final Logger logger = recordingLogger.setMaxBodyLogBytes(MAX_BODY_LOG_BYTES);

  @Test
  void noneLevelLogsNothingAndReturnsSameResponse() throws IOException {
    Response response = buildTextResponse(200, "body");

    Response returnedResponse = logger.listenerAt(Level.NONE).onResponse(CONFIG_KEY, response, 10);
    logger.listenerAt(Level.NONE).onRequest(CONFIG_KEY, createPostRequest(null));

    assertThat(returnedResponse).isSameAs(response);
    assertThat(recordingLogger.messages).isEmpty();
  }

  @Test
  void basicLevelLogsStatusLineOnly() throws IOException {
    Response response = buildTextResponse(200, "body");

    Response result = logger.listenerAt(Level.BASIC).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recordingLogger.messages).containsExactly("<--- HTTP/1.1 200 OK (10ms)");
  }

  @Test
  void headersLevelLeavesStreamUnconsumed() throws IOException {
    String payload = "{\"message\":\"compressed payload\"}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(createPostRequest(null))
            .headers(
                Collections.singletonMap(
                    Util.CONTENT_ENCODING, Collections.singletonList(Util.ENCODING_GZIP)))
            .body(new GZIPInputStream(new ByteArrayInputStream(gzip(payload))), null)
            .build();

    Response result = logger.listenerAt(Level.HEADERS).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recordingLogger.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "content-encoding: gzip",
            "<--- END HTTP (unknown length)");
    assertThat(Util.toString(result.body().asReader(UTF_8))).isEqualTo(payload);
  }

  @Test
  void headersLevelLogsKnownLength() throws IOException {
    logger.listenerAt(Level.HEADERS).onResponse(CONFIG_KEY, buildTextResponse(200, "body"), 10);

    assertThat(recordingLogger.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "<--- END HTTP (4-byte body)");
  }

  @Test
  void fullLevelLogsRepeatableBodyWithoutWrapping() throws IOException {
    Response response = buildTextResponse(200, "body");

    Response result = logger.listenerAt(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recordingLogger.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "", "body", "<--- END HTTP (4-byte body)");
  }

  @Test
  void fullLevelTruncatesRepeatableBodyAtLimit() throws IOException {
    String body = "0123456789abcdefXYZ";

    logger.listenerAt(Level.FULL).onResponse(CONFIG_KEY, buildTextResponse(200, body), 10);

    assertThat(recordingLogger.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "",
            "0123456789abcdef",
            "<body truncated after 16 bytes>",
            "<--- END HTTP (19-byte body)");
  }

  @Test
  void fullLevelDoesNotBufferStreamingBody() throws IOException {
    byte[] payload = new byte[MAX_BODY_LOG_BYTES * 64];
    Arrays.fill(payload, (byte) 'a');
    CountingByteArrayInputStream source = new CountingByteArrayInputStream(payload);
    Response response = buildStreamingResponse(source);

    Response result = logger.listenerAt(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(source.bytesRead).isZero();
    assertThat(result.body().isRepeatable()).isFalse();
    assertThat(recordingLogger.messages).containsExactly("<--- HTTP/1.1 200 OK (10ms)");

    byte[] read;
    try (InputStream in = result.body().asInputStream()) {
      read = Util.toByteArray(in);
    }

    assertThat(read).isEqualTo(payload);
    assertThat(recordingLogger.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "",
            new String(payload, 0, MAX_BODY_LOG_BYTES, UTF_8),
            "<body truncated after 16 bytes>",
            "<--- END HTTP (1024-byte body)");
  }

  @Test
  void fullLevelLogsPartiallyReadStreamOnClose() throws IOException {
    Response loggedResponse =
        logger
            .listenerAt(Level.FULL)
            .onResponse(
                CONFIG_KEY, buildTrackedStreamingResponse("0123456789".getBytes(UTF_8)), 10);

    InputStream in = loggedResponse.body().asInputStream();
    assertThat(in.read(new byte[4])).isEqualTo(4);
    loggedResponse.close();

    assertThat(recordingLogger.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)", "", "0123", "<--- END HTTP (4 bytes read before close)");
  }

  @Test
  void fullLevelLogsStreamingBodyOnce() throws IOException {
    Response result =
        logger
            .listenerAt(Level.FULL)
            .onResponse(CONFIG_KEY, buildTrackedStreamingResponse("abc".getBytes(UTF_8)), 10);

    try (InputStream in = result.body().asInputStream()) {
      Util.toByteArray(in);
      assertThat(in.read()).isEqualTo(-1);
    }
    result.close();

    assertThat(recordingLogger.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "", "abc", "<--- END HTTP (3-byte body)");
  }

  @Test
  void noContentStatusSkipsBody() throws IOException {
    Response response = buildTextResponse(204, "ignored");

    Response result = logger.listenerAt(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recordingLogger.messages)
        .containsExactly("<--- HTTP/1.1 204 OK (10ms)", "<--- END HTTP (0-byte body)");
  }

  @Test
  void fullLevelLogsRepeatableRequestBodyUpToLimit() {
    logger
        .listenerAt(Level.FULL)
        .onRequest(CONFIG_KEY, createPostRequest(Request.Body.of("0123456789abcdefXYZ")));

    assertThat(recordingLogger.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "0123456789abcdef",
            "<body truncated after 16 bytes>",
            "---> END HTTP (19-byte body)");
  }

  @Test
  void fullLevelDoesNotConsumeStreamingRequestBody() {
    CountingByteArrayInputStream source = new CountingByteArrayInputStream(new byte[100]);

    logger
        .listenerAt(Level.FULL)
        .onRequest(CONFIG_KEY, createPostRequest(new Request.InputStreamBody(source)));

    assertThat(source.bytesRead).isZero();
    assertThat(recordingLogger.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "<streaming body, unknown length>",
            "---> END HTTP (unknown length)");
  }

  @Test
  void ioExceptionAtBasicLogsSummaryOnly() {
    logger.listenerAt(Level.BASIC).onIOException(CONFIG_KEY, new IOException("boom"), 5);

    assertThat(recordingLogger.messages).containsExactly("<--- ERROR IOException: boom (5ms)");
  }

  @Test
  void retryIsLogged() {
    logger.listenerAt(Level.BASIC).onRetry(CONFIG_KEY);

    assertThat(recordingLogger.messages).containsExactly("---> RETRYING");
  }

  @Test
  void truncatesOnUtf8CharacterBoundary() {
    String body = "0123456789abcde\u00e9\u00e9";

    logger.listenerAt(Level.FULL).onRequest(CONFIG_KEY, createPostRequest(Request.Body.of(body)));

    assertThat(recordingLogger.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "0123456789abcde",
            "<body truncated after 16 bytes>",
            "---> END HTTP (19-byte body)");
  }

  @Test
  void truncatesBeforeFourByteUtf8Sequence() {
    String body = "0123456789abcd\uD83D\uDE00";

    logger.listenerAt(Level.FULL).onRequest(CONFIG_KEY, createPostRequest(Request.Body.of(body)));

    assertThat(recordingLogger.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "0123456789abcd",
            "<body truncated after 16 bytes>",
            "---> END HTTP (18-byte body)");
  }

  @Test
  void negativeMaxBodyLogBytesRejected() {
    assertThatThrownBy(() -> new RecordingLogger().setMaxBodyLogBytes(-1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("maxBodyLogBytes must not be negative");
  }

  @Test
  void truncatesSingleByteCharsetOnCharacterBoundary() throws IOException {
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(createPostRequest(null))
            .headers(
                Collections.singletonMap(
                    Util.CONTENT_TYPE, Collections.singletonList("text/plain; charset=ISO-8859-1")))
            .body("0123456789abcde\u00e9XYZ".getBytes(StandardCharsets.ISO_8859_1))
            .build();

    logger.listenerAt(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(recordingLogger.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "content-type: text/plain; charset=ISO-8859-1",
            "",
            "0123456789abcde\u00e9",
            "<body truncated after 16 bytes>",
            "<--- END HTTP (19-byte body)");
  }

  @Test
  void responseBodyDecodedWithDeclaredCharset() throws IOException {
    logger
        .listenerAt(Level.FULL)
        .onResponse(
            CONFIG_KEY,
            buildResponse(
                "caf\u00e9", "text/plain; charset=ISO-8859-1", StandardCharsets.ISO_8859_1),
            10);

    assertThat(recordingLogger.messages).contains("caf\u00e9").doesNotContain("Binary data");
  }

  @Test
  void responseBodyCutOnCharBoundaryOfDeclaredCharset() throws IOException {
    recordingLogger.setMaxBodyLogBytes(3);

    logger
        .listenerAt(Level.FULL)
        .onResponse(
            CONFIG_KEY,
            buildResponse("abc", "text/plain; charset=UTF-16BE", StandardCharsets.UTF_16BE),
            10);

    assertThat(recordingLogger.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "content-type: text/plain; charset=UTF-16BE",
            "",
            "a",
            "<body truncated after 3 bytes>",
            "<--- END HTTP (6-byte body)");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "text/plain",
        "text/plain; charset=",
        "text/plain; charset=not a charset!",
        "text/plain; charset=x-unknown-99"
      })
  void responseBodyDecodedAsUtf8WithoutUsableCharset(String contentType) throws IOException {
    logger
        .listenerAt(Level.FULL)
        .onResponse(
            CONFIG_KEY, buildResponse("caf\u00e9", contentType, StandardCharsets.UTF_8), 10);

    assertThat(recordingLogger.messages).contains("caf\u00e9").doesNotContain("Binary data");
  }

  @Test
  void unlimitedBodyLogBytesDoesNotPreallocate() throws IOException {
    RecordingLogger unlimited = new RecordingLogger();
    unlimited.setMaxBodyLogBytes(Integer.MAX_VALUE);

    unlimited.listenerAt(Level.FULL).onResponse(CONFIG_KEY, buildTextResponse(200, "body"), 10);

    assertThat(unlimited.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "", "body", "<--- END HTTP (4-byte body)");
  }

  @Test
  void defaultOnResponseReturnsSameResponse() throws IOException {
    ExchangeListener listener = new ExchangeListener() {};
    Response response = buildTextResponse(200, "body");

    assertThat(listener.onResponse(CONFIG_KEY, response, 1)).isSameAs(response);
  }

  @Test
  void compositeExchangeListenerCallsEachListenerInOrderAndPassesReplacedResponseToNext()
      throws IOException {
    List<String> calls = new ArrayList<>();
    Response replacedResponse = buildTextResponse(201, "replaced");
    ExchangeListener first =
        new ExchangeListener() {
          @Override
          public Response onResponse(String configKey, Response response, long elapsedTime) {
            calls.add("first");
            return replacedResponse;
          }
        };
    ExchangeListener second =
        new ExchangeListener() {
          @Override
          public Response onResponse(String configKey, Response response, long elapsedTime) {
            calls.add("second saw " + response.status());
            return response;
          }
        };

    Response responseAfterChain =
        CompositeExchangeListener.combineIntoSingleListener(first, Arrays.asList(second))
            .onResponse(CONFIG_KEY, buildTextResponse(200, "body"), 1);

    assertThat(responseAfterChain).isSameAs(replacedResponse);
    assertThat(calls).containsExactly("first", "second saw 201");
  }

  private static Request createPostRequest(Request.Body body) {
    return Request.create(HttpMethod.POST, "/api", Collections.emptyMap(), body, null);
  }

  private static Response buildTextResponse(int status, String body) {
    return Response.builder()
        .status(status)
        .reason("OK")
        .request(createPostRequest(null))
        .headers(Collections.<String, Collection<String>>emptyMap())
        .body(body, UTF_8)
        .build();
  }

  private static Response buildResponse(String body, String contentType, Charset charset) {
    return Response.builder()
        .status(200)
        .reason("OK")
        .request(createPostRequest(null))
        .headers(
            Collections.singletonMap(Util.CONTENT_TYPE, Collections.singletonList(contentType)))
        .body(body.getBytes(charset))
        .build();
  }

  private static Response buildTrackedStreamingResponse(byte[] body) {
    return buildStreamingResponse(new CountingByteArrayInputStream(body));
  }

  private static Response buildStreamingResponse(InputStream body) {
    return Response.builder()
        .status(200)
        .reason("OK")
        .request(createPostRequest(null))
        .headers(Collections.<String, Collection<String>>emptyMap())
        .body(body, null)
        .build();
  }

  private static byte[] gzip(String text) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
      gzip.write(text.getBytes(UTF_8));
    }
    return out.toByteArray();
  }

  private static final class CountingByteArrayInputStream extends ByteArrayInputStream {
    private int bytesRead;

    CountingByteArrayInputStream(byte[] content) {
      super(content);
    }

    @Override
    public synchronized int read() {
      int b = super.read();
      if (b != -1) {
        bytesRead++;
      }
      return b;
    }

    @Override
    public synchronized int read(byte[] b, int off, int len) {
      int read = super.read(b, off, len);
      if (read > 0) {
        bytesRead += read;
      }
      return read;
    }
  }

  private static final class RecordingLogger extends Logger {
    private final List<String> messages = new ArrayList<>();

    @Override
    protected void log(String configKey, String format, Object... args) {
      messages.add(String.format(format, args));
    }
  }
}
