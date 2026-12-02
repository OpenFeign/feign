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

class LoggerBodyLengthTest {

  private static final String CONFIG_KEY = "TestApi#testMethod()";

  private final RecordingLogger logger = new RecordingLogger();

  @Test
  void requestBodyLoggedInFullByDefault() {
    String body = "a".repeat(10_000);

    logger.logRequest(CONFIG_KEY, Level.FULL, request(body));

    assertThat(logger.messages).contains(body).contains("---> END HTTP (10000-byte body)");
  }

  @Test
  void requestBodyTruncated() {
    logger.withMaxBodyLogBytes(5).logRequest(CONFIG_KEY, Level.FULL, request("0123456789"));

    assertThat(logger.messages)
        .contains("01234... (truncated, 10 bytes)")
        .contains("---> END HTTP (10-byte body)");
  }

  @Test
  void requestBodyAtLimitNotTruncated() {
    logger.withMaxBodyLogBytes(10).logRequest(CONFIG_KEY, Level.FULL, request("0123456789"));

    assertThat(logger.messages).contains("0123456789");
  }

  @Test
  void requestBodyNotCutInsideMultibyteSequence() {
    logger.withMaxBodyLogBytes(5).logRequest(CONFIG_KEY, Level.FULL, request("ééééé"));

    assertThat(logger.messages).contains("éé... (truncated, 10 bytes)");
  }

  @Test
  void requestBodyNotCutInsideFourByteSequence() {
    logger.withMaxBodyLogBytes(3).logRequest(CONFIG_KEY, Level.FULL, request("a😀b"));

    assertThat(logger.messages).contains("a... (truncated, 6 bytes)");
  }

  @Test
  void requestBodyCutOnCharBoundaryOfDeclaredCharset() {
    logger
        .withMaxBodyLogBytes(3)
        .logRequest(CONFIG_KEY, Level.FULL, request("abc", StandardCharsets.UTF_16BE));

    assertThat(logger.messages).contains("a... (truncated, 6 bytes)");
  }

  @Test
  void responseBodyLoggedInFullByDefault() throws Exception {
    String body = "b".repeat(10_000);

    logger.logAndRebufferResponse(CONFIG_KEY, Level.FULL, response(body), 1);

    assertThat(logger.messages).contains(body).contains("<--- END HTTP (10000-byte body)");
  }

  @Test
  void responseBodyTruncatedButFullyRebuffered() throws Exception {
    String body = "b".repeat(10_240);

    Response result =
        logger
            .withMaxBodyLogBytes(4)
            .logAndRebufferResponse(CONFIG_KEY, Level.FULL, response(body), 1);

    assertThat(logger.messages)
        .contains("bbbb... (truncated, 10240 bytes)")
        .contains("<--- END HTTP (10240-byte body)");
    assertThat(Util.toString(result.body().asReader(Util.UTF_8))).isEqualTo(body);
  }

  @Test
  void truncatedMultibyteResponseBodyNotTreatedAsBinary() throws Exception {
    logger
        .withMaxBodyLogBytes(5)
        .logAndRebufferResponse(CONFIG_KEY, Level.FULL, response("ééééé"), 1);

    assertThat(logger.messages).contains("éé... (truncated, 10 bytes)");
  }

  @Test
  void truncatedBinaryResponseBodyLoggedAsBinary() throws Exception {
    Response response =
        Response.builder()
            .status(200)
            .request(request(null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(new byte[] {(byte) 0xff, (byte) 0xfe, (byte) 0xfd})
            .build();

    logger.withMaxBodyLogBytes(2).logAndRebufferResponse(CONFIG_KEY, Level.FULL, response, 1);

    assertThat(logger.messages).contains("Binary data");
  }

  @Test
  void negativeMaxBodyLogBytesRejected() {
    assertThatThrownBy(() -> logger.withMaxBodyLogBytes(-1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Request request(String body) {
    return request(body, StandardCharsets.UTF_8);
  }

  private static Request request(String body, Charset charset) {
    return Request.create(
        HttpMethod.POST,
        "/api",
        Collections.<String, Collection<String>>emptyMap(),
        body != null ? body.getBytes(charset) : null,
        charset);
  }

  private static Response response(String body) {
    return Response.builder()
        .status(200)
        .request(request(null))
        .headers(Collections.<String, Collection<String>>emptyMap())
        .body(body, Util.UTF_8)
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
