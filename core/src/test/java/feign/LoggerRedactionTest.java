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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LoggerRedactionTest {

  private static final String CONFIG_KEY = "TestApi#testMethod()";

  private final RecordingLogger logger = new RecordingLogger();

  interface Api {
    @RequestLine("GET /user?page={page}&api_key={key}")
    @Headers("Authorization: {token}")
    String user(@Param("page") int page, @Param("key") String key, @Param("token") String token);
  }

  @Test
  void nothingRedactedByDefault() throws Exception {
    logger.logRequest(
        CONFIG_KEY, Level.HEADERS, request("http://x/?api_key=k", "Authorization", "Bearer t"));
    logger.logAndRebufferResponse(
        CONFIG_KEY, Level.HEADERS, response("Set-Cookie", "session=s"), 1);

    assertThat(logger.messages)
        .contains(
            "---> GET http://x/?api_key=k HTTP/1.1",
            "Authorization: Bearer t",
            "set-cookie: session=s");
  }

  @Test
  void redactsEveryValueOfANamedRequestHeader() {
    logger
        .setRedactedHeaders("authorization", "X-Api-Key")
        .logRequest(
            CONFIG_KEY,
            Level.HEADERS,
            request(
                "http://x/", "Authorization", "Bearer t", "x-api-key", "k1", "x-api-key", "k2"));

    assertThat(logger.messages)
        .containsExactly(
            "---> GET http://x/ HTTP/1.1",
            "Authorization: <redacted>",
            "x-api-key: <redacted>",
            "x-api-key: <redacted>",
            "---> END HTTP (0-byte body)");
  }

  @Test
  void redactsResponseHeaderInLogOnly() throws Exception {
    Response rebuffered =
        logger
            .setRedactedHeaders("Set-Cookie")
            .logAndRebufferResponse(
                CONFIG_KEY,
                Level.HEADERS,
                response("Set-Cookie", "session=s", "Content-Type", "text/plain"),
                1);

    assertThat(logger.messages)
        .contains("set-cookie: <redacted>", "content-type: text/plain")
        .noneMatch(message -> message.contains("session=s"));
    assertThat(rebuffered.headers().get("Set-Cookie")).containsExactly("session=s");
  }

  @Test
  void headerFilterStillOmitsRedactedHeader() {
    RecordingLogger filtering =
        new RecordingLogger() {
          @Override
          protected boolean shouldLogRequestHeader(String header) {
            return !"Cookie".equalsIgnoreCase(header);
          }
        };
    filtering
        .setRedactedHeaders("Cookie", "Authorization")
        .logRequest(
            CONFIG_KEY,
            Level.HEADERS,
            request("http://x/", "Cookie", "c=1", "Authorization", "Bearer t"));

    assertThat(filtering.messages)
        .contains("Authorization: <redacted>")
        .noneMatch(message -> message.startsWith("Cookie"));
  }

  @ParameterizedTest
  @CsvSource({
    "http://x/p, http://x/p",
    "http://x/p?, http://x/p?",
    "http://x/p?a=1&b=2, http://x/p?a=1&b=2",
    "http://x/p?api_key=k, http://x/p?api_key=<redacted>",
    "http://x/p?a=1&api_key=k&b=2, http://x/p?a=1&api_key=<redacted>&b=2",
    "http://x/p?api_key=k&api_key=l, http://x/p?api_key=<redacted>&api_key=<redacted>",
    "http://x/p?API_KEY=k, http://x/p?API_KEY=<redacted>",
    "http://x/p?api%5Fkey=k, http://x/p?api%5Fkey=<redacted>",
    "http://x/p?api_key=k=l==, http://x/p?api_key=<redacted>",
    "http://x/p?api_key=, http://x/p?api_key=<redacted>",
    "http://x/p?api_key&a=1, http://x/p?api_key&a=1",
    "http://x/p?my_api_key=k, http://x/p?my_api_key=k",
    "http://x/p?a=api_key, http://x/p?a=api_key",
    "http://x/p?%zz=1&api_key=k&, http://x/p?%zz=1&api_key=<redacted>&",
    "http://x/p?&&api_key=k, http://x/p?&&api_key=<redacted>",
    "http://x/p?r=http://y/?api_key=k, http://x/p?r=http://y/?api_key=k",
    "http://x/p?api_key=k#a&api_key=f, http://x/p?api_key=<redacted>#a&api_key=f",
    "http://x/p?token%5B%5D=k, http://x/p?token%5B%5D=<redacted>"
  })
  void redactsNamedQueryParameters(String url, String logged) {
    logger
        .setRedactedQueryParameters("api_key", "token[]")
        .logRequest(CONFIG_KEY, Level.BASIC, request(url));

    assertThat(logger.messages).containsExactly("---> GET " + logged + " HTTP/1.1");
  }

  @Test
  void laterCallReplacesNames() {
    logger.setRedactedHeaders("Cookie").setRedactedHeaders("Authorization");
    logger.setRedactedQueryParameters("a").setRedactedQueryParameters();
    logger.logRequest(
        CONFIG_KEY,
        Level.HEADERS,
        request("http://x/?a=1", "Cookie", "c=1", "Authorization", "Bearer t"));

    assertThat(logger.messages)
        .contains("---> GET http://x/?a=1 HTTP/1.1", "Cookie: c=1", "Authorization: <redacted>");
  }

  @Test
  void rejectsNullNames() {
    assertThatThrownBy(() -> logger.setRedactedHeaders("Cookie", null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> logger.setRedactedQueryParameters((String) null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void serverStillReceivesRedactedValues() throws Exception {
    try (MockWebServer server = new MockWebServer()) {
      server.enqueue(new MockResponse().setBody("ok"));
      Api api =
          Feign.builder()
              .logger(
                  logger.setRedactedHeaders("Authorization").setRedactedQueryParameters("api_key"))
              .logLevel(Level.FULL)
              .target(Api.class, server.url("").toString());

      assertThat(api.user(2, "k3y", "Bearer t0ken")).isEqualTo("ok");

      RecordedRequest received = server.takeRequest();
      assertThat(received.getPath()).isEqualTo("/user?page=2&api_key=k3y");
      assertThat(received.getHeader("Authorization")).isEqualTo("Bearer t0ken");
    }
    assertThat(logger.messages)
        .contains("Authorization: <redacted>")
        .anyMatch(message -> message.contains("/user?page=2&api_key=<redacted> HTTP/1.1"))
        .noneMatch(message -> message.contains("k3y") || message.contains("t0ken"));
  }

  private static Request request(String url, String... headers) {
    return Request.create(
        HttpMethod.GET, url, headers(headers), null, StandardCharsets.UTF_8, null);
  }

  private static Response response(String... headers) {
    return Response.builder()
        .status(200)
        .request(request("http://x/"))
        .headers(headers(headers))
        .body("body", StandardCharsets.UTF_8)
        .build();
  }

  private static Map<String, Collection<String>> headers(String... namesAndValues) {
    Map<String, Collection<String>> headers = new LinkedHashMap<>();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      headers
          .computeIfAbsent(namesAndValues[i], name -> new ArrayList<>())
          .add(namesAndValues[i + 1]);
    }
    return headers;
  }

  private static class RecordingLogger extends Logger {

    final List<String> messages = new ArrayList<>();

    @Override
    protected void log(String configKey, String format, Object... args) {
      messages.add(format.formatted(args));
    }
  }
}
