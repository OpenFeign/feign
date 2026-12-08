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
package feign.graphql;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.Headers;
import feign.jackson.jr.JacksonJrCodec;
import feign.json.JsonCodec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Graphql decoding and encoding with the JSON-java and Jackson Jr codecs alone. */
class GraphqlCodecTest {

  @Headers("Content-Type: application/json")
  interface JsonApi {

    @GraphqlQuery("query getUser($id: String!) {" + " getUser(id: $id) { id name } }")
    Map<String, Object> getUser(String id);

    @GraphqlQuery("query dashboard { books { id title } reviews { id rating } }")
    Map<String, Object> dashboard();

    @GraphqlQuery("query getUserJson($id: String!) {" + " getUser(id: $id) { id name } }")
    String getUserJson(String id);

    @GraphqlQuery("query version { version }")
    String version();

    @GraphqlQuery("query count { count }")
    String count();

    @GraphqlQuery("query raw { raw { id name } }")
    JSONObject raw();

    @GraphqlQuery("query rawObject { raw { id name } }")
    Object rawObject();

    @GraphqlQuery(
        "mutation createUser($input: CreateUserInput!) {"
            + " createUser(input: $input) { id name } }")
    JSONObject createUser(Map<String, Object> input);
  }

  @Headers("Content-Type: application/json")
  interface JacksonJrApi {

    @GraphqlQuery("query getUser($id: String!) {" + " getUser(id: $id) { id name } }")
    User getUser(String id);

    @GraphqlQuery("query getUserAsMap($id: String!) {" + " getUser(id: $id) { id name } }")
    Map<String, Object> getUserAsMap(String id);

    @GraphqlQuery(
        "mutation createUser($input: CreateUserInput!) {"
            + " createUser(input: $input) { id name } }")
    User createUser(User input);

    class User {

      private String id;
      private String name;

      public String getId() {
        return id;
      }

      public void setId(String id) {
        this.id = id;
      }

      public String getName() {
        return name;
      }

      public void setName(String name) {
        this.name = name;
      }
    }
  }

  private final MockWebServer server = new MockWebServer();

  @BeforeEach
  void setUp() throws Exception {
    server.start();
  }

  @AfterEach
  void tearDown() throws Exception {
    server.close();
  }

  private JsonApi jsonApi() {
    return Feign.builder()
        .addCapability(new GraphqlCapability(new JsonCodec()))
        .target(JsonApi.class, server.url("/graphql").toString());
  }

  private JacksonJrApi jacksonJrApi() {
    return Feign.builder()
        .addCapability(new GraphqlCapability(new JacksonJrCodec()))
        .target(JacksonJrApi.class, server.url("/graphql").toString());
  }

  @Test
  void jsonCodecDecodesMap() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"getUser\":{\"id\":\"1\",\"name\":\"Bob\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    Map<String, Object> user = jsonApi().getUser("1");

    assertThat(user).containsEntry("id", "1").containsEntry("name", "Bob");

    var recorded = server.takeRequest();
    var body = new JSONObject(recorded.getBody().utf8());
    assertThat(body.get("query"))
        .isEqualTo("query getUser($id: String!) { getUser(id: $id) { id name } }");
    assertThat(body.getJSONObject("variables").get("id")).isEqualTo("1");
  }

  @Test
  void jsonCodecDecodesMultipleRootFieldsIntoMap() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body(
                "{\"data\":{\"books\":[{\"id\":\"1\",\"title\":\"Dune\"}],"
                    + "\"reviews\":[{\"id\":\"9\",\"rating\":5}]}}")
            .addHeader("Content-Type", "application/json")
            .build());

    Map<String, Object> dashboard = jsonApi().dashboard();

    assertThat(dashboard.keySet()).containsExactlyInAnyOrder("books", "reviews");
    assertThat((Map<String, Object>) ((List<?>) dashboard.get("books")).get(0))
        .containsEntry("title", "Dune");
  }

  @Test
  void jsonCodecBindsObjectResultToJSONString() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"getUser\":{\"id\":\"1\",\"name\":\"Bob\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    String json = jsonApi().getUserJson("1");

    assertThat(new JSONObject(json).similar(new JSONObject().put("id", "1").put("name", "Bob")))
        .isTrue();
  }

  @Test
  void jsonCodecBindsScalarResultToString() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"version\":\"1.2.0\"}}")
            .addHeader("Content-Type", "application/json")
            .build());

    assertThat(jsonApi().version()).isEqualTo("1.2.0");
  }

  @Test
  void jsonCodecBindsNonStringScalarToString() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"count\":42}}")
            .addHeader("Content-Type", "application/json")
            .build());

    assertThat(jsonApi().count()).isEqualTo("42");
  }

  @Test
  void jsonCodecDecodesJSONObject() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"raw\":{\"id\":\"1\",\"name\":\"Bob\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    JSONObject raw = jsonApi().raw();

    assertThat(raw.get("id")).isEqualTo("1");
    assertThat(raw.get("name")).isEqualTo("Bob");
  }

  @Test
  void jsonCodecDecodesObjectFallbackAsJSONObject() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"raw\":{\"id\":\"1\",\"name\":\"Bob\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    Object raw = jsonApi().rawObject();

    assertThat(raw).isInstanceOf(JSONObject.class);
    assertThat(((JSONObject) raw).get("id")).isEqualTo("1");
    assertThat(((JSONObject) raw).get("name")).isEqualTo("Bob");
  }

  @Test
  void jsonCodecEncodesMapVariables() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"createUser\":{\"id\":\"42\",\"name\":\"Alice\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    Map<String, Object> input = new LinkedHashMap<>();
    input.put("name", "Alice");
    input.put("email", "alice@example.com");

    JSONObject result = jsonApi().createUser(input);

    assertThat(result.get("id")).isEqualTo("42");

    var recorded = server.takeRequest();
    var body = new JSONObject(recorded.getBody().utf8());
    assertThat(body.get("query"))
        .isEqualTo(
            "mutation createUser($input: CreateUserInput!) { createUser(input: $input) { id name } }");
    assertThat(body.getJSONObject("variables").getJSONObject("input").get("name"))
        .isEqualTo("Alice");
  }

  @Test
  void jacksonJrCodecDecodesBean() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"getUser\":{\"id\":\"1\",\"name\":\"Bob\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    JacksonJrApi.User user = jacksonJrApi().getUser("1");

    assertThat(user.getId()).isEqualTo("1");
    assertThat(user.getName()).isEqualTo("Bob");
  }

  @Test
  void jacksonJrCodecDecodesMap() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"getUser\":{\"id\":\"1\",\"name\":\"Bob\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    Map<String, Object> user = jacksonJrApi().getUserAsMap("1");

    assertThat(user).containsEntry("id", "1").containsEntry("name", "Bob");
  }

  @Test
  void jacksonJrCodecEncodesBeanVariables() throws Exception {
    server.enqueue(
        new MockResponse.Builder()
            .body("{\"data\":{\"createUser\":{\"id\":\"42\",\"name\":\"Alice\"}}}")
            .addHeader("Content-Type", "application/json")
            .build());

    JacksonJrApi.User input = new JacksonJrApi.User();
    input.setName("Alice");

    JacksonJrApi.User result = jacksonJrApi().createUser(input);

    assertThat(result.getId()).isEqualTo("42");

    var recorded = server.takeRequest();
    var body = new JSONObject(recorded.getBody().utf8());
    assertThat(body.getJSONObject("variables").getJSONObject("input").get("name"))
        .isEqualTo("Alice");
  }
}
