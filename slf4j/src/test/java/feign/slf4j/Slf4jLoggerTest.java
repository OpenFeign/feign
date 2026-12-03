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
package feign.slf4j;

import static org.assertj.core.api.Assertions.assertThat;

import feign.ExchangeListener;
import feign.Feign;
import feign.Logger;
import feign.Request;
import feign.Request.HttpMethod;
import feign.RequestTemplate;
import feign.Response;
import feign.Util;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.simple.RecordingSimpleLogger;

@SuppressWarnings("deprecation")
public class Slf4jLoggerTest {

  private static final String CONFIG_KEY = "someMethod()";
  private static final Request REQUEST =
      new RequestTemplate()
          .method(HttpMethod.GET)
          .target("http://api.example.com")
          .resolve(Collections.emptyMap())
          .request();
  private static final Response RESPONSE =
      Response.builder()
          .status(200)
          .reason("OK")
          .request(Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, null))
          .headers(Collections.<String, Collection<String>>emptyMap())
          .body(new byte[0])
          .build();
  public final RecordingSimpleLogger slf4j = new RecordingSimpleLogger();
  private Slf4jLogger logger;

  @Test
  void useFeignLoggerByDefault() throws Exception {
    slf4j.logLevel("debug");
    slf4j.expectMessages(
        "DEBUG feign.Logger - [someMethod] This is my message" + System.lineSeparator());

    logger = new Slf4jLogger();
    logger.log(CONFIG_KEY, "This is my message");
  }

  @Test
  void useLoggerByNameIfRequested() throws Exception {
    slf4j.logLevel("debug");
    slf4j.expectMessages(
        "DEBUG named.logger - [someMethod] This is my message" + System.lineSeparator());

    logger = new Slf4jLogger("named.logger");
    logger.log(CONFIG_KEY, "This is my message");
  }

  @Test
  void useLoggerByClassIfRequested() throws Exception {
    slf4j.logLevel("debug");
    slf4j.expectMessages(
        "DEBUG feign.Feign - [someMethod] This is my message" + System.lineSeparator());

    logger = new Slf4jLogger(Feign.class);
    logger.log(CONFIG_KEY, "This is my message");
  }

  @Test
  void useSpecifiedLoggerIfRequested() throws Exception {
    slf4j.logLevel("debug");
    slf4j.expectMessages(
        "DEBUG specified.logger - [someMethod] This is my message" + System.lineSeparator());

    logger = new Slf4jLogger(LoggerFactory.getLogger("specified.logger"));
    logger.log(CONFIG_KEY, "This is my message");
  }

  @Test
  void logOnlyIfDebugEnabled() throws Exception {
    slf4j.logLevel("info");

    logger = new Slf4jLogger();
    logger.log(CONFIG_KEY, "A message with %d formatting %s.", 2, "tokens");
    logger.listenerAt(Logger.Level.BASIC).onRequest(CONFIG_KEY, REQUEST);
    logger.listenerAt(Logger.Level.BASIC).onResponse(CONFIG_KEY, RESPONSE, 273);
  }

  @Test
  void logRequestsAndResponses() throws Exception {
    slf4j.logLevel("debug");
    slf4j.expectMessages(
        "DEBUG feign.Logger - [someMethod] A message with 2 formatting tokens."
            + System.lineSeparator()
            + "DEBUG feign.Logger - [someMethod] ---> GET http://api.example.com HTTP/1.1"
            + System.lineSeparator()
            + "DEBUG feign.Logger - [someMethod] <--- HTTP/1.1 200 OK (273ms)"
            + System.lineSeparator());

    logger = new Slf4jLogger();
    logger.log(CONFIG_KEY, "A message with %d formatting %s.", 2, "tokens");
    logger.listenerAt(Logger.Level.BASIC).onRequest(CONFIG_KEY, REQUEST);
    logger.listenerAt(Logger.Level.BASIC).onResponse(CONFIG_KEY, RESPONSE, 273);
  }

  @Test
  void rebuffersResponseBodyWhenLogLevelIsInfo() throws Exception {
    // given
    slf4j.logLevel("info");

    Response responseWithBody =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body("{\"error\":\"test\"}", Util.UTF_8)
            .build();
    logger = new Slf4jLogger();

    // when
    Response result =
        logger.listenerAt(Logger.Level.HEADERS).onResponse(CONFIG_KEY, responseWithBody, 273);

    // then
    String body1 = Util.toString(result.body().asReader(Util.UTF_8));
    String body2 = Util.toString(result.body().asReader(Util.UTF_8));
    assert body1.equals("{\"error\":\"test\"}") : "First read should return body content";
    assert body2.equals("{\"error\":\"test\"}") : "Second read should return same body content";
  }

  @Test
  void rebuffersResponseBodyWhenLogLevelIsFull() throws Exception {
    // given
    slf4j.logLevel("info");
    Response responseWithBody =
        Response.builder()
            .status(500)
            .reason("Internal Server Error")
            .request(Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body("{\"message\":\"error details\"}", Util.UTF_8)
            .build();
    logger = new Slf4jLogger();

    // when
    Response result =
        logger.listenerAt(Logger.Level.FULL).onResponse(CONFIG_KEY, responseWithBody, 100);

    // then
    byte[] bodyBytes = Util.toByteArray(result.body().asInputStream());
    assert new String(bodyBytes, Util.UTF_8).equals("{\"message\":\"error details\"}")
        : "Body should be readable after rebuffering";
  }

  @Test
  void responseBodyReadableMultipleTimes() throws Exception {
    // given
    slf4j.logLevel("info");
    String originalBody = "{\"data\":\"important information\",\"count\":42}";
    Response responseWithBody =
        Response.builder()
            .status(400)
            .reason("Bad Request")
            .request(
                Request.create(HttpMethod.POST, "/api/submit", Collections.emptyMap(), null, null))
            .headers(Collections.<String, Collection<String>>emptyMap())
            .body(originalBody, Util.UTF_8)
            .build();
    logger = new Slf4jLogger();

    // when
    Response result =
        logger.listenerAt(Logger.Level.HEADERS).onResponse(CONFIG_KEY, responseWithBody, 150);

    // then
    String read1 = Util.toString(result.body().asReader(Util.UTF_8));
    String read2 = Util.toString(result.body().asReader(Util.UTF_8));
    String read3 = Util.toString(result.body().asReader(Util.UTF_8));
    assert read1.equals(originalBody) : "First read should match original body";
    assert read2.equals(originalBody) : "Second read should match original body";
    assert read3.equals(originalBody) : "Third read should match original body";
  }

  @Test
  void doesNotLogWhenDebugDisabled() throws Exception {
    RecordingLogger recording = new RecordingLogger(false);
    logger = new Slf4jLogger(recording);
    Response streamingResponse = createStreamingErrorResponse("{\"error\":\"test\"}");

    ExchangeListener fullLevelListener = logger.listenerAt(Logger.Level.FULL);
    fullLevelListener.onRequest(CONFIG_KEY, REQUEST);
    Response result = fullLevelListener.onResponse(CONFIG_KEY, streamingResponse, 273);

    assertThat(result).isSameAs(streamingResponse);
    assertThat(recording.messages).isEmpty();
  }

  @Test
  void logsRequestAndResponseLinesAtBasicLevel() throws Exception {
    RecordingLogger recording = new RecordingLogger(true);
    logger = new Slf4jLogger(recording);

    ExchangeListener basicLevelListener = logger.listenerAt(Logger.Level.BASIC);
    basicLevelListener.onRequest(CONFIG_KEY, REQUEST);
    basicLevelListener.onResponse(CONFIG_KEY, RESPONSE, 273);

    assertThat(recording.messages)
        .containsExactly(
            "[someMethod] ---> GET http://api.example.com HTTP/1.1",
            "[someMethod] <--- HTTP/1.1 200 OK (273ms)");
  }

  @Test
  void logsStreamingBodyAtFullWithoutBufferingIt() throws Exception {
    RecordingLogger recording = new RecordingLogger(true);
    logger = new Slf4jLogger(recording);

    Response returnedResponse =
        logger
            .listenerAt(Logger.Level.FULL)
            .onResponse(CONFIG_KEY, createStreamingErrorResponse("{\"message\":\"details\"}"), 100);

    assertThat(returnedResponse.body().isRepeatable()).isFalse();
    assertThat(recording.messages).containsExactly("[someMethod] <--- HTTP/1.1 500 Error (100ms)");
    assertThat(Util.toString(returnedResponse.body().asReader(Util.UTF_8)))
        .isEqualTo("{\"message\":\"details\"}");
    assertThat(recording.messages)
        .containsExactly(
            "[someMethod] <--- HTTP/1.1 500 Error (100ms)",
            "[someMethod] ",
            "[someMethod] {\"message\":\"details\"}",
            "[someMethod] <--- END HTTP (21-byte body)");
  }

  private static Response createStreamingErrorResponse(String body) {
    return Response.builder()
        .status(500)
        .reason("Error")
        .request(Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, null))
        .headers(Collections.<String, Collection<String>>emptyMap())
        .body(new ByteArrayInputStream(body.getBytes(Util.UTF_8)), null)
        .build();
  }

  private static final class RecordingLogger extends LegacyAbstractLogger {
    private final boolean debug;
    private final List<String> messages = new ArrayList<>();

    RecordingLogger(boolean debug) {
      this.debug = debug;
      this.name = "recording";
    }

    @Override
    public boolean isTraceEnabled() {
      return false;
    }

    @Override
    public boolean isDebugEnabled() {
      return debug;
    }

    @Override
    public boolean isInfoEnabled() {
      return debug;
    }

    @Override
    public boolean isWarnEnabled() {
      return true;
    }

    @Override
    public boolean isErrorEnabled() {
      return true;
    }

    @Override
    protected String getFullyQualifiedCallerName() {
      return null;
    }

    @Override
    protected void handleNormalizedLoggingCall(
        Level level, Marker marker, String msg, Object[] arguments, Throwable throwable) {
      messages.add(msg);
    }
  }
}
