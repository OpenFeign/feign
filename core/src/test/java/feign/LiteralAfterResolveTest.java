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
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LiteralAfterResolveTest {

  private final MockWebServer server = new MockWebServer();

  @AfterEach
  void tearDown() throws IOException {
    server.shutdown();
  }

  interface Api {
    @RequestLine("GET /")
    @Headers("X-User: {user}")
    void call(@Param("user") String user, @HeaderMap Map<String, Object> headers);
  }

  private RecordedRequest send(RequestInterceptor interceptor, String user, Map<String, Object> map)
      throws InterruptedException {
    server.enqueue(new MockResponse());
    Feign.builder()
        .requestInterceptor(interceptor)
        .target(Api.class, server.url("/").toString())
        .call(user, map);
    return server.takeRequest();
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

    assertThat(request.getHeader("X-Regex")).isEqualTo("{x:(}");
    assertThat(request.getHeader("X-Name")).isEqualTo("{name}");
    assertThat(request.getHeader("X-Empty")).isEqualTo("{}");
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
}
