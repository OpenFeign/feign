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
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LiteralAfterResolveTest {

  private final MockWebServer server = new MockWebServer();

  @BeforeEach
  void setUp() throws IOException {
    server.start();
  }

  @AfterEach
  void tearDown() {
    server.close();
  }

  interface Api {
    @RequestLine("GET /")
    @Headers("X-User: {user}")
    void call(@Param("user") String user, @HeaderMap Map<String, Object> headers);
  }

  private RecordedRequest send(RequestInterceptor interceptor, String user, Map<String, Object> map)
      throws InterruptedException {
    return send(Feign.builder(), interceptor, user, map);
  }

  private RecordedRequest send(
      Feign.Builder builder, RequestInterceptor interceptor, String user, Map<String, Object> map)
      throws InterruptedException {
    server.enqueue(new MockResponse.Builder().build());
    builder
        .requestInterceptor(interceptor)
        .target(Api.class, server.url("/").toString())
        .call(user, map);
    return server.takeRequest();
  }

  private RecordedRequest sendQuery(Feign.Builder builder, String... values)
      throws InterruptedException {
    return send(
        builder, template -> template.query("fwd", values), "alice", Collections.emptyMap());
  }

  @Test
  void headersAddedAfterResolveAreLiterals() {
    RequestTemplate resolved =
        new RequestTemplate().method(HttpMethod.GET).uri("/").resolve(Collections.emptyMap());

    resolved.header("X-Fwd", "{x:(}", "{name}", "{}");

    assertThat(resolved.variables()).isEmpty();
    assertThat(resolved.headers().get("X-Fwd")).containsExactly("{x:(}", "{name}", "{}");
  }

  @Test
  void interceptorHeadersAreSentVerbatim() throws InterruptedException {
    RecordedRequest request =
        send(
            template -> {
              template.header("X-Regex", "{x:(}");
              template.header("X-Name", "{name}");
              template.header("X-Empty", "{}");
            },
            "alice",
            Collections.emptyMap());

    assertThat(request.getHeaders().get("X-Regex")).isEqualTo("{x:(}");
    assertThat(request.getHeaders().get("X-Name")).isEqualTo("{name}");
    assertThat(request.getHeaders().get("X-Empty")).isEqualTo("{}");
  }

  @Test
  void interceptorKeepsExpandedParamLiteral() throws InterruptedException {
    RecordedRequest request =
        send(template -> template.header("X-User", "bob"), "{}", Collections.emptyMap());

    assertThat(request.getHeaders().values("X-User")).containsExactly("{}", "bob");
  }

  @Test
  void headerMapKeepsExpandedParamLiteral() throws InterruptedException {
    RecordedRequest request =
        send(template -> {}, "{x:(}", Collections.singletonMap("X-User", "{name}"));

    assertThat(request.getHeaders().values("X-User")).containsExactly("{x:(}", "{name}");
  }

  @Test
  void interceptorQueriesStayTemplatesByDefault() throws InterruptedException {
    assertThat(sendQuery(Feign.builder(), "{name}").getTarget()).isEqualTo("/?fwd={name}");
  }

  @Test
  void interceptorQueriesAreLiteralsWhenOptedIn() throws InterruptedException {
    Feign.Builder builder = Feign.builder().literalQueriesAfterResolve(true);

    assertThat(sendQuery(builder, "{name}", "{x:(}", "{}", "a%20b").getTarget())
        .isEqualTo("/?fwd=%7Bname%7D&fwd=%7Bx:(%7D&fwd=%7B%7D&fwd=a%20b");
  }

  @Test
  void literalQueriesSurviveCopy() {
    RequestTemplate resolved =
        new RequestTemplate()
            .method(HttpMethod.GET)
            .uri("/")
            .resolve(Collections.emptyMap())
            .literalQueriesAfterResolve(true);

    RequestTemplate copy = RequestTemplate.from(resolved).query("fwd", "{name}");

    assertThat(copy.variables()).isEmpty();
    assertThat(copy.queries().get("fwd")).containsExactly("%7Bname%7D");
  }

  @Test
  void literalQueriesLeaveUnresolvedTemplatesAlone() {
    RequestTemplate template =
        new RequestTemplate()
            .method(HttpMethod.GET)
            .uri("/")
            .literalQueriesAfterResolve(true)
            .query("fwd", "{name}");

    assertThat(template.resolve(Collections.singletonMap("name", "bob")).url())
        .isEqualTo("/?fwd=bob");
  }
}
