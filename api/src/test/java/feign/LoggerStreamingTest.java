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

import feign.Logger.Level;
import feign.Request.HttpMethod;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class LoggerStreamingTest {

  private static final String CONFIG_KEY = "TestApi#testMethod()";
  private static final int LIMIT = 16;

  private final RecordingLogger recording = new RecordingLogger();
  private final Logger logger = recording.withMaxBodyLogBytes(LIMIT);

  @Test
  void noneLevelLogsNothingAndReturnsSameResponse() throws IOException {
    Response response = response(200, "body");

    Response result = logger.withLevel(Level.NONE).onResponse(CONFIG_KEY, response, 10);
    logger.withLevel(Level.NONE).onRequest(CONFIG_KEY, request(null));

    assertThat(result).isSameAs(response);
    assertThat(recording.messages).isEmpty();
  }

  @Test
  void basicLevelLogsStatusLineOnly() throws IOException {
    Response response = response(200, "body");

    Response result = logger.withLevel(Level.BASIC).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recording.messages).containsExactly("<--- HTTP/1.1 200 OK (10ms)");
  }

  @Test
  void headersLevelLeavesStreamUnconsumed() throws IOException {
    String payload = "{\"message\":\"compressed payload\"}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(request(null))
            .headers(
                Collections.singletonMap(
                    Util.CONTENT_ENCODING, Collections.singletonList(Util.ENCODING_GZIP)))
            .body(new GZIPInputStream(new ByteArrayInputStream(gzip(payload))), null)
            .build();

    Response result = logger.withLevel(Level.HEADERS).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recording.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "content-encoding: gzip",
            "<--- END HTTP (unknown length)");
    assertThat(Util.toString(result.body().asReader(UTF_8))).isEqualTo(payload);
  }

  @Test
  void headersLevelLogsKnownLength() throws IOException {
    logger.withLevel(Level.HEADERS).onResponse(CONFIG_KEY, response(200, "body"), 10);

    assertThat(recording.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "<--- END HTTP (4-byte body)");
  }

  @Test
  void fullLevelLogsRepeatableBodyWithoutWrapping() throws IOException {
    Response response = response(200, "body");

    Response result = logger.withLevel(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recording.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "", "body", "<--- END HTTP (4-byte body)");
  }

  @Test
  void fullLevelTruncatesRepeatableBodyAtLimit() throws IOException {
    String body = "0123456789abcdefXYZ";

    logger.withLevel(Level.FULL).onResponse(CONFIG_KEY, response(200, body), 10);

    assertThat(recording.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "",
            "0123456789abcdef",
            "<body truncated after 16 bytes>",
            "<--- END HTTP (19-byte body)");
  }

  @Test
  void fullLevelDoesNotBufferStreamingBody() throws IOException {
    byte[] payload = new byte[LIMIT * 64];
    Arrays.fill(payload, (byte) 'a');
    TrackingInputStream source = new TrackingInputStream(payload);
    Response response = streamingResponse(source);

    Response result = logger.withLevel(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(source.bytesRead).isZero();
    assertThat(result.body().isRepeatable()).isFalse();
    assertThat(recording.messages).containsExactly("<--- HTTP/1.1 200 OK (10ms)");

    byte[] read;
    try (InputStream in = result.body().asInputStream()) {
      read = Util.toByteArray(in);
    }

    assertThat(read).isEqualTo(payload);
    assertThat(recording.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)",
            "",
            new String(payload, 0, LIMIT, UTF_8),
            "<body truncated after 16 bytes>",
            "<--- END HTTP (1024-byte body)");
  }

  @Test
  void fullLevelLogsPartiallyReadStreamOnClose() throws IOException {
    Response result =
        logger
            .withLevel(Level.FULL)
            .onResponse(CONFIG_KEY, streamingResponse("0123456789".getBytes(UTF_8)), 10);

    InputStream in = result.body().asInputStream();
    assertThat(in.read(new byte[4])).isEqualTo(4);
    result.close();

    assertThat(recording.messages)
        .containsExactly(
            "<--- HTTP/1.1 200 OK (10ms)", "", "0123", "<--- END HTTP (4 bytes read before close)");
  }

  @Test
  void fullLevelLogsStreamingBodyOnce() throws IOException {
    Response result =
        logger
            .withLevel(Level.FULL)
            .onResponse(CONFIG_KEY, streamingResponse("abc".getBytes(UTF_8)), 10);

    try (InputStream in = result.body().asInputStream()) {
      Util.toByteArray(in);
      assertThat(in.read()).isEqualTo(-1);
    }
    result.close();

    assertThat(recording.messages)
        .containsExactly("<--- HTTP/1.1 200 OK (10ms)", "", "abc", "<--- END HTTP (3-byte body)");
  }

  @Test
  void noContentStatusSkipsBody() throws IOException {
    Response response = response(204, "ignored");

    Response result = logger.withLevel(Level.FULL).onResponse(CONFIG_KEY, response, 10);

    assertThat(result).isSameAs(response);
    assertThat(recording.messages)
        .containsExactly("<--- HTTP/1.1 204 OK (10ms)", "<--- END HTTP (0-byte body)");
  }

  @Test
  void fullLevelLogsRepeatableRequestBodyUpToLimit() {
    logger
        .withLevel(Level.FULL)
        .onRequest(CONFIG_KEY, request(Request.Body.of("0123456789abcdefXYZ")));

    assertThat(recording.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "0123456789abcdef",
            "<body truncated after 16 bytes>",
            "---> END HTTP (19-byte body)");
  }

  @Test
  void fullLevelDoesNotConsumeStreamingRequestBody() {
    TrackingInputStream source = new TrackingInputStream(new byte[100]);

    logger
        .withLevel(Level.FULL)
        .onRequest(CONFIG_KEY, request(new Request.InputStreamBody(source)));

    assertThat(source.bytesRead).isZero();
    assertThat(recording.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "<streaming body, unknown length>",
            "---> END HTTP (-1-byte body)");
  }

  @Test
  void ioExceptionAtBasicLogsSummaryOnly() {
    logger.withLevel(Level.BASIC).onIOException(CONFIG_KEY, new IOException("boom"), 5);

    assertThat(recording.messages).containsExactly("<--- ERROR IOException: boom (5ms)");
  }

  @Test
  void retryIsLogged() {
    logger.withLevel(Level.BASIC).onRetry(CONFIG_KEY);

    assertThat(recording.messages).containsExactly("---> RETRYING");
  }

  @Test
  void truncatesOnUtf8CharacterBoundary() {
    String body = "0123456789abcde\u00e9\u00e9";

    logger.withLevel(Level.FULL).onRequest(CONFIG_KEY, request(Request.Body.of(body)));

    assertThat(recording.messages)
        .containsExactly(
            "---> POST /api HTTP/1.1",
            "",
            "0123456789abcde",
            "<body truncated after 15 bytes>",
            "---> END HTTP (19-byte body)");
  }

  @Test
  void listenerEventsDefaultToNoOps() throws IOException {
    ExchangeListener listener = new ExchangeListener() {};
    Response response = response(200, "body");

    assertThat(listener.onResponse(CONFIG_KEY, response, 1)).isSameAs(response);
  }

  @Test
  void compositeCallsListenersInOrderAndChainsResponses() throws IOException {
    List<String> calls = new ArrayList<>();
    Response replaced = response(201, "replaced");
    ExchangeListener first =
        new ExchangeListener() {
          @Override
          public Response onResponse(String configKey, Response response, long elapsedTime) {
            calls.add("first");
            return replaced;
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

    Response result =
        ExchangeListeners.of(first, Arrays.asList(second))
            .onResponse(CONFIG_KEY, response(200, "body"), 1);

    assertThat(result).isSameAs(replaced);
    assertThat(calls).containsExactly("first", "second saw 201");
  }

  private static Request request(Request.Body body) {
    return Request.create(HttpMethod.POST, "/api", Collections.emptyMap(), body, null);
  }

  private static Response response(int status, String body) {
    return Response.builder()
        .status(status)
        .reason("OK")
        .request(request(null))
        .headers(Collections.<String, Collection<String>>emptyMap())
        .body(body, UTF_8)
        .build();
  }

  private static Response streamingResponse(byte[] body) {
    return streamingResponse(new TrackingInputStream(body));
  }

  private static Response streamingResponse(InputStream body) {
    return Response.builder()
        .status(200)
        .reason("OK")
        .request(request(null))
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

  private static final class TrackingInputStream extends ByteArrayInputStream {
    private int bytesRead;

    TrackingInputStream(byte[] data) {
      super(data);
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
