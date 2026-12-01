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

import feign.Request.HttpMethod;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class LoggerRebufferTest {

  private static final String CONFIG_KEY = "TestApi#testMethod()";

  private static class TestLogger extends Logger {
    @Override
    protected void log(String configKey, String format, Object... args) {}
  }

  @Test
  void headersLevelRebuffersResponseBody() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    String originalBody = "{\"status\":\"error\",\"message\":\"Not found\"}";
    Response response =
        Response.builder()
            .status(404)
            .reason("Not Found")
            .request(
                Request.create(HttpMethod.GET, "/api/resource", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(originalBody, Util.UTF_8)
            .build();

    // when
    Response result =
        logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.HEADERS, response, 100);

    // then
    String read1 = Util.toString(result.body().asReader(Util.UTF_8));
    String read2 = Util.toString(result.body().asReader(Util.UTF_8));
    assertThat(read1).as("First read should return original body").isEqualTo(originalBody);
    assertThat(read2)
        .as("Second read should return same body (rebuffered)")
        .isEqualTo(originalBody);
  }

  @Test
  void basicLevelDoesNotRebufferResponseBody() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    String originalBody = "{\"status\":\"ok\"}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(
                Request.create(HttpMethod.GET, "/api/resource", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(originalBody, Util.UTF_8)
            .build();

    // when
    Response result = logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.BASIC, response, 100);

    // then
    String read1 = Util.toString(result.body().asReader(Util.UTF_8));
    assertThat(read1).as("First read should return original body").isEqualTo(originalBody);
  }

  @Test
  void fullLevelRebuffersResponseBody() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    String originalBody = "{\"data\":{\"id\":123,\"name\":\"test\"}}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(
                Request.create(HttpMethod.POST, "/api/create", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(originalBody, Util.UTF_8)
            .build();

    // when
    Response result = logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.FULL, response, 50);

    // then
    String read1 = Util.toString(result.body().asReader(Util.UTF_8));
    String read2 = Util.toString(result.body().asReader(Util.UTF_8));
    String read3 = Util.toString(result.body().asReader(Util.UTF_8));
    assertThat(read1).as("First read should return original body").isEqualTo(originalBody);
    assertThat(read2).as("Second read should return same body").isEqualTo(originalBody);
    assertThat(read3).as("Third read should return same body").isEqualTo(originalBody);
  }

  @Test
  void noneLevelDoesNotRebufferResponseBody() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    String originalBody = "{\"result\":\"success\"}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(
                Request.create(HttpMethod.GET, "/api/status", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(originalBody, Util.UTF_8)
            .build();

    // When
    Response result = logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.NONE, response, 100);

    // then
    String read1 = Util.toString(result.body().asReader(Util.UTF_8));
    assertThat(read1).as("Body should be readable").isEqualTo(originalBody);
  }

  @Test
  void http204DoesNotRebufferEvenAtHeadersLevel() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    Response response =
        Response.builder()
            .status(204)
            .reason("No Content")
            .request(
                Request.create(
                    HttpMethod.DELETE, "/api/resource/1", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body("should be ignored", Util.UTF_8)
            .build();

    // when
    Response result =
        logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.HEADERS, response, 100);

    // then
    assertThat(result.body()).as("Response body object should exist").isNotNull();
  }

  @Test
  void http205DoesNotRebufferEvenAtHeadersLevel() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    Response response =
        Response.builder()
            .status(205)
            .reason("Reset Content")
            .request(
                Request.create(HttpMethod.POST, "/api/form", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body("should be ignored", Util.UTF_8)
            .build();

    // when
    Response result =
        logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.HEADERS, response, 100);

    // then
    assertThat(result.body()).as("Response body object should exist").isNotNull();
  }

  @Test
  void nullBodyHandledCorrectlyAtHeadersLevel() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(
                Request.create(
                    HttpMethod.HEAD, "/api/resource", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body((byte[]) null)
            .build();

    // when
    Response result =
        logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.HEADERS, response, 100);

    // then
    assertThat(result.body()).as("Body should remain null").isNull();
  }

  @Test
  void headersLevelDecompressesAndRebuffersGzipStreamWhilePreservingHeader() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    String payload = "{\"message\":\"compressed payload\"}";
    byte[] gzipped = gzip(payload);
    Map<String, Collection<String>> headers =
        Collections.singletonMap(
            Util.CONTENT_ENCODING, Collections.singletonList(Util.ENCODING_GZIP));
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(
                Request.create(HttpMethod.GET, "/api/gzip", Collections.emptyMap(), null, null))
            .headers(headers)
            .body(new GZIPInputStream(new ByteArrayInputStream(gzipped)), null)
            .build();

    assertThat(response.body().isRepeatable())
        .as("Original GZIP stream body is not repeatable")
        .isFalse();

    // when
    Response result =
        logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.HEADERS, response, 100);

    // then
    assertThat(result.body().isRepeatable())
        .as("Rebuffered body should be repeatable byte[]")
        .isTrue();
    assertThat(result.headers().get(Util.CONTENT_ENCODING))
        .as("Content-Encoding header is preserved on the rebuffered response")
        .containsExactly(Util.ENCODING_GZIP);
    assertThat(Util.toString(result.body().asReader(Util.UTF_8))).isEqualTo(payload);
    assertThat(Util.toString(result.body().asReader(Util.UTF_8))).isEqualTo(payload);
  }

  @Test
  void basicLevelLeavesGzipStreamUnconsumed() throws Exception {
    // given
    TestLogger logger = new TestLogger();
    String payload = "{\"message\":\"compressed payload\"}";
    byte[] gzipped = gzip(payload);
    Map<String, Collection<String>> headers =
        Collections.singletonMap(
            Util.CONTENT_ENCODING, Collections.singletonList(Util.ENCODING_GZIP));
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(
                Request.create(HttpMethod.GET, "/api/gzip", Collections.emptyMap(), null, null))
            .headers(headers)
            .body(new GZIPInputStream(new ByteArrayInputStream(gzipped)), null)
            .build();

    // when
    Response result = logger.logAndRebufferResponse(CONFIG_KEY, Logger.Level.BASIC, response, 100);

    // then
    assertThat(result)
        .as("BASIC level should return the original response unchanged")
        .isSameAs(response);
    assertThat(result.body().isRepeatable())
        .as("Original stream body should remain unbuffered")
        .isFalse();
    assertThat(Util.toString(result.body().asReader(Util.UTF_8))).isEqualTo(payload);
  }

  private static byte[] gzip(String text) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
      gzip.write(text.getBytes(Util.UTF_8));
    }
    return out.toByteArray();
  }
}
