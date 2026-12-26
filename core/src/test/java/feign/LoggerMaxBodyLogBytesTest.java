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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Logger.Level;
import feign.Request.HttpMethod;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoggerMaxBodyLogBytesTest {

  private static final String CONFIG_KEY = "TestApi#testMethod()";

  private final RecordingLogger logger = new RecordingLogger();

  @Test
  void requestBodyLoggedInFullByDefault() {
    String body = "a".repeat(10_000);

    logger.logRequest(CONFIG_KEY, Level.FULL, createPostRequest(body));

    assertThat(logger.messages).contains(body).contains("---> END HTTP (10000-byte body)");
  }

  @Test
  void requestBodyTruncated() {
    logger
        .setMaxBodyLogBytes(5)
        .logRequest(CONFIG_KEY, Level.FULL, createPostRequest("0123456789"));

    assertThat(logger.messages)
        .contains("01234... (truncated, 10 bytes)")
        .contains("---> END HTTP (10-byte body)");
  }

  @Test
  void requestBodyAtLimitNotTruncated() {
    logger
        .setMaxBodyLogBytes(10)
        .logRequest(CONFIG_KEY, Level.FULL, createPostRequest("0123456789"));

    assertThat(logger.messages).contains("0123456789");
  }

  @Test
  void requestBodyNotCutInsideMultibyteSequence() {
    logger.setMaxBodyLogBytes(5).logRequest(CONFIG_KEY, Level.FULL, createPostRequest("ééééé"));

    assertThat(logger.messages).contains("éé... (truncated, 10 bytes)");
  }

  @Test
  void requestBodyNotCutInsideFourByteSequence() {
    logger.setMaxBodyLogBytes(3).logRequest(CONFIG_KEY, Level.FULL, createPostRequest("a😀b"));

    assertThat(logger.messages).contains("a... (truncated, 6 bytes)");
  }

  @Test
  void requestBodyCutOnCharBoundaryOfDeclaredCharset() {
    logger
        .setMaxBodyLogBytes(3)
        .logRequest(CONFIG_KEY, Level.FULL, createPostRequest("abc", StandardCharsets.UTF_16BE));

    assertThat(logger.messages).contains("a... (truncated, 6 bytes)");
  }

  @Test
  void responseBodyLoggedInFullByDefault() throws Exception {
    String body = "b".repeat(10_000);

    logger.logAndRebufferResponse(CONFIG_KEY, Level.FULL, buildUtf8Response(body), 1);

    assertThat(logger.messages).contains(body).contains("<--- END HTTP (10000-byte body)");
  }

  @Test
  void responseBodyTruncatedButFullyRebuffered() throws Exception {
    String body = "b".repeat(10_240);

    Response rebufferedResponse =
        logger
            .setMaxBodyLogBytes(4)
            .logAndRebufferResponse(CONFIG_KEY, Level.FULL, buildUtf8Response(body), 1);

    assertThat(logger.messages)
        .contains("bbbb... (truncated, 10240 bytes)")
        .contains("<--- END HTTP (10240-byte body)");
    assertThat(Util.toString(rebufferedResponse.body().asReader(Util.UTF_8))).isEqualTo(body);
  }

  @Test
  void truncatedMultibyteResponseBodyNotTreatedAsBinary() throws Exception {
    logger
        .setMaxBodyLogBytes(5)
        .logAndRebufferResponse(CONFIG_KEY, Level.FULL, buildUtf8Response("ééééé"), 1);

    assertThat(logger.messages).contains("éé... (truncated, 10 bytes)");
  }

  @Test
  void truncatedBinaryResponseBodyLoggedAsBinary() throws Exception {
    Response response =
        Response.builder()
            .status(200)
            .request(createPostRequest(null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(new byte[] {(byte) 0xff, (byte) 0xfe, (byte) 0xfd})
            .build();

    logger.setMaxBodyLogBytes(2).logAndRebufferResponse(CONFIG_KEY, Level.FULL, response, 1);

    assertThat(logger.messages).contains("Binary data");
  }

  @Test
  void responseBodyDecodedWithDeclaredCharset() throws Exception {
    logger.logAndRebufferResponse(
        CONFIG_KEY,
        Level.FULL,
        buildResponse("café", "text/plain; charset=ISO-8859-1", StandardCharsets.ISO_8859_1),
        1);

    assertThat(logger.messages).contains("café").doesNotContain("Binary data");
  }

  @Test
  void responseBodyCutOnCharBoundaryOfDeclaredCharset() throws Exception {
    logger
        .setMaxBodyLogBytes(3)
        .logAndRebufferResponse(
            CONFIG_KEY,
            Level.FULL,
            buildResponse("abc", "text/plain; charset=UTF-16BE", StandardCharsets.UTF_16BE),
            1);

    assertThat(logger.messages).contains("a... (truncated, 6 bytes)");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "text/plain",
        "text/plain; charset=",
        "text/plain; charset=not a charset!",
        "text/plain; charset=x-unknown-99"
      })
  void responseBodyDecodedAsUtf8WithoutUsableCharset(String contentType) throws Exception {
    logger.logAndRebufferResponse(
        CONFIG_KEY, Level.FULL, buildResponse("café", contentType, StandardCharsets.UTF_8), 1);

    assertThat(logger.messages).contains("café").doesNotContain("Binary data");
  }

  @Test
  void negativeMaxBodyLogBytesRejected() {
    assertThatThrownBy(() -> logger.setMaxBodyLogBytes(-1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Request createPostRequest(String body) {
    return createPostRequest(body, StandardCharsets.UTF_8);
  }

  private static Request createPostRequest(String body, Charset charset) {
    return Request.create(
        HttpMethod.POST,
        "/api",
        Collections.<String, Collection<String>>emptyMap(),
        body != null ? body.getBytes(charset) : null,
        charset);
  }

  private static Response buildUtf8Response(String body) {
    return Response.builder()
        .status(200)
        .request(createPostRequest(null))
        .headers(Collections.<String, Collection<String>>emptyMap())
        .body(body, Util.UTF_8)
        .build();
  }

  private static Response buildResponse(String body, String contentType, Charset charset) {
    return Response.builder()
        .status(200)
        .request(createPostRequest(null))
        .headers(
            Collections.<String, Collection<String>>singletonMap(
                "Content-Type", Collections.singletonList(contentType)))
        .body(body.getBytes(charset))
        .build();
  }

  private static final class RecordingLogger extends Logger {

    private final List<String> messages = new ArrayList<>();

    @Override
    protected void log(String configKey, String format, Object... args) {
      messages.add(String.format(format, args));
    }
  }
}
