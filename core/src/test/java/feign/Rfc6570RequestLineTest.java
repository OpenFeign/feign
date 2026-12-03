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

import feign.codec.EncodeException;
import feign.template.Expressions;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class Rfc6570RequestLineTest {

  interface Api {

    @RequestLine("GET /files/{+path}")
    void reserved(@Param("path") String path);

    @RequestLine("GET /search{?q,r}")
    void query(@Param("q") String q, @Param("r") String r);

    @RequestLine("GET /items{/id}{?tags*}")
    void exploded(@Param("id") String id, @Param("tags") List<String> tags);

    @RequestLine("GET /search?fixed=yes{&q}")
    void continuation(@Param("q") String q);

    @RequestLine("GET /search{?q}")
    void withQueryMap(@Param("q") String q, @QueryMap Map<String, Object> extra);

    @RequestLine("GET {+path}")
    void leadingReserved(@Param("path") String path);

    @RequestLine("GET {+base}/items")
    void leadingReservedBase(@Param("base") String base);

    @RequestLine("GET {;a}")
    void matrixParameter(@Param("a") String a);
  }

  private final MockWebServer server = new MockWebServer();

  @BeforeEach
  void setUp() throws IOException {
    server.start();
  }

  @AfterEach
  void tearDown() throws IOException {
    System.clearProperty(Expressions.RFC6570_PROPERTY);
    server.close();
  }

  private Api enqueueResponseAndBuildApi() {
    server.enqueue(new MockResponse.Builder().build());
    return Feign.builder().target(Api.class, "http://localhost:" + server.getPort());
  }

  @Test
  void reservedExpansion() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().reserved("docs/read me.txt");

    assertThat(server.takeRequest().getTarget()).isEqualTo("/files/docs/read%20me.txt");
  }

  @Test
  void queryExpansion() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().query("a b", "c&d");

    assertThat(server.takeRequest().getTarget()).isEqualTo("/search?q=a%20b&r=c%26d");
  }

  @Test
  void undefinedQueryVariablesAreOmitted() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().query("a", null);

    assertThat(server.takeRequest().getTarget()).isEqualTo("/search?q=a");
  }

  @Test
  void pathSegmentAndExplodedQuery() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().exploded("42", Arrays.asList("x", "y"));

    assertThat(server.takeRequest().getTarget()).isEqualTo("/items/42?tags=x&tags=y");
  }

  @Test
  void queryContinuation() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().continuation("z");

    assertThat(server.takeRequest().getTarget()).isEqualTo("/search?fixed=yes&q=z");
  }

  @Test
  void queryExpansionFollowedByQueryMap() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().withQueryMap("a", Collections.singletonMap("page", 2));

    assertThat(server.takeRequest().getTarget()).isEqualTo("/search?q=a&page=2");
  }

  @Test
  void leadingReservedExpansionCannotChangeTheHost() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().leadingReserved(";@evil.example/x");

    assertThat(server.takeRequest().getTarget()).isEqualTo("/;@evil.example/x");
  }

  @Test
  void leadingReservedBaseCannotChangeTheHost() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    enqueueResponseAndBuildApi().leadingReservedBase(";@evil.example");

    assertThat(server.takeRequest().getTarget()).isEqualTo("/;@evil.example/items");
  }

  @Test
  void leadingPathStyleExpressionAttachesToTheLastTargetSegment() throws Exception {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    server.enqueue(new MockResponse.Builder().build());
    Api api = Feign.builder().target(Api.class, "http://localhost:" + server.getPort() + "/res");

    api.matrixParameter("1");

    assertThat(server.takeRequest().getTarget()).isEqualTo("/res;a=1");
  }

  @Test
  void operatorParametersAreNotTemplateVariablesByDefault() {
    Api api = enqueueResponseAndBuildApi();

    assertThatThrownBy(() -> api.query("a", "b"))
        .isInstanceOf(EncodeException.class)
        .hasMessageContaining("is not a type supported by this encoder");
  }
}
