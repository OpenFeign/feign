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

import static feign.StandardEmptyQueryValueStrategy.DROP;
import static feign.StandardEmptyQueryValueStrategy.KEEP;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class EmptyQueryValueTest {

  interface Api {

    @RequestLine("GET /x?literal=")
    Response literal();

    @RequestLine("GET /x?flag")
    Response flag();

    @RequestLine("GET /x?param={param}")
    Response param(@Param("param") String param);

    @RequestLine("GET /x?param={param}")
    Response params(@Param("param") List<String> params);

    @RequestLine(value = "GET /x?param={param}", collectionFormat = CollectionFormat.CSV)
    Response csv(@Param("param") List<String> params);

    @RequestLine("GET /x")
    Response queryMap(@QueryMap Map<String, Object> parameters);

    @RequestLine("GET /x")
    Response plain();
  }

  interface AsyncApi {

    @RequestLine("GET /x?param={param}")
    CompletableFuture<Response> param(@Param("param") String param);
  }

  static class RecordingClient implements Client {

    String url;

    @Override
    public Response execute(Request request, Request.Options options) throws IOException {
      this.url = request.url();
      return Response.builder()
          .status(200)
          .reason("OK")
          .headers(Collections.emptyMap())
          .request(request)
          .body(new byte[0])
          .build();
    }
  }

  private final RecordingClient client = new RecordingClient();

  private Api legacy() {
    return Feign.builder().client(client).target(Api.class, "http://localhost");
  }

  private Api keeping() {
    return Feign.builder()
        .client(client)
        .emptyQueryValueStrategy(KEEP)
        .target(Api.class, "http://localhost");
  }

  private Api dropping() {
    return Feign.builder()
        .client(client)
        .emptyQueryValueStrategy(DROP)
        .target(Api.class, "http://localhost");
  }

  private static Map<String, Object> emptyEntry() {
    Map<String, Object> parameters = new LinkedHashMap<>();
    parameters.put("name", "alice");
    parameters.put("empty", "");
    return parameters;
  }

  @Test
  void droppingEmptyParametersPreservesInteriorCsvElements() {
    dropping().csv(Arrays.asList("a", "", "b"));

    assertThat(client.url).isEqualTo("http://localhost/x?param=a%2C%2Cb");
  }

  @Test
  void literalRendersBareByDefault() {
    legacy().literal();

    assertThat(client.url).isEqualTo("http://localhost/x?literal");
  }

  @Test
  void literalKeepsEqualsWhenEnabled() {
    keeping().literal();

    assertThat(client.url).isEqualTo("http://localhost/x?literal=");
  }

  @Test
  void paramRendersBareByDefault() {
    legacy().param("");

    assertThat(client.url).isEqualTo("http://localhost/x?param");
  }

  @Test
  void paramKeepsEqualsWhenEnabled() {
    keeping().param("");

    assertThat(client.url).isEqualTo("http://localhost/x?param=");
  }

  @Test
  void nullParamIsRemovedWhenEnabled() {
    keeping().param(null);

    assertThat(client.url).isEqualTo("http://localhost/x");
  }

  @Test
  void trailingEmptyParamValueIsKeptWhenEnabled() {
    keeping().params(Arrays.asList("a", ""));

    assertThat(client.url).isEqualTo("http://localhost/x?param=a&param=");
  }

  @Test
  void paramValuesThatAreAllEmptyAreKeptWhenEnabled() {
    keeping().params(Arrays.asList("", ""));

    assertThat(client.url).isEqualTo("http://localhost/x?param=&param=");
  }

  @Test
  void leadingAndInteriorEmptyParamValuesAreKeptWhenEnabled() {
    keeping().params(Arrays.asList("", "a", "", "b"));

    assertThat(client.url).isEqualTo("http://localhost/x?param=&param=a&param=&param=b");
  }

  @Test
  void trailingEmptyParamValueIsDroppedByDefault() {
    legacy().params(Arrays.asList("a", ""));

    assertThat(client.url).isEqualTo("http://localhost/x?param=a");
  }

  @Test
  void paramValuesThatAreAllEmptySendNoQueryByDefault() {
    legacy().params(Arrays.asList("", ""));

    assertThat(client.url).isEqualTo("http://localhost/x");
  }

  @Test
  void trailingEmptyParamValueIsRemovedWhenDropping() {
    dropping().params(Arrays.asList("a", ""));

    assertThat(client.url).isEqualTo("http://localhost/x?param=a");
  }

  @Test
  void valuelessFlagStaysBareWhenEnabled() {
    keeping().flag();

    assertThat(client.url).isEqualTo("http://localhost/x?flag");
  }

  @Test
  void queryMapRendersBareByDefault() {
    legacy().queryMap(emptyEntry());

    assertThat(client.url).isEqualTo("http://localhost/x?name=alice&empty");
  }

  @Test
  void queryMapKeepsEqualsWhenEnabled() {
    keeping().queryMap(emptyEntry());

    assertThat(client.url).isEqualTo("http://localhost/x?name=alice&empty=");
  }

  @Test
  void literalIsRemovedWhenDropping() {
    dropping().literal();

    assertThat(client.url).isEqualTo("http://localhost/x");
  }

  @Test
  void paramIsRemovedWhenDropping() {
    dropping().param("");

    assertThat(client.url).isEqualTo("http://localhost/x");
  }

  @Test
  void queryMapEntryIsRemovedWhenDropping() {
    dropping().queryMap(emptyEntry());

    assertThat(client.url).isEqualTo("http://localhost/x?name=alice");
  }

  @Test
  void valuelessFlagStaysBareWhenDropping() {
    dropping().flag();

    assertThat(client.url).isEqualTo("http://localhost/x?flag");
  }

  @Test
  void customStrategyDecidesPerParameter() {
    Feign.builder()
        .client(client)
        .emptyQueryValueStrategy((name, values) ->
            name.equals("empty") ? KEEP.apply(name, values) : DROP.apply(name, values))
        .target(Api.class, "http://localhost")
        .queryMap(emptyEntry());

    assertThat(client.url).isEqualTo("http://localhost/x?name=alice&empty=");
  }

  @Test
  void interceptorQueryKeepsEqualsWhenEnabled() {
    Feign.builder()
        .client(client)
        .emptyQueryValueStrategy(KEEP)
        .requestInterceptor(template -> template.query("added", ""))
        .target(Api.class, "http://localhost")
        .plain();

    assertThat(client.url).isEqualTo("http://localhost/x?added=");
  }

  @Test
  void asyncParamKeepsEqualsWhenEnabled() {
    AsyncFeign.builder()
        .client(new AsyncClient.Pseudo<>(client))
        .emptyQueryValueStrategy(KEEP)
        .target(AsyncApi.class, "http://localhost")
        .param("")
        .join();

    assertThat(client.url).isEqualTo("http://localhost/x?param=");
  }
}
