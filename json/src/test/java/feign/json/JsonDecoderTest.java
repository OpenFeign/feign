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
package feign.json;

import static feign.Util.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import feign.Request;
import feign.Response;
import feign.codec.DecodeException;
import java.io.IOException;
import java.lang.reflect.Type;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class JsonDecoderTest {

  private static JSONArray jsonArray;
  private static JSONObject jsonObject;
  private static Request request;

  @BeforeAll
  static void setUpClass() {
    jsonObject = new JSONObject();
    jsonObject.put("a", "b");
    jsonObject.put("c", 1);
    jsonArray = new JSONArray();
    jsonArray.put(jsonObject);
    jsonArray.put(123);
    request =
        Request.create(
            Request.HttpMethod.GET,
            "/qwerty",
            Collections.emptyMap(),
            Request.Body.of("xyz"),
            null);
  }

  @Test
  void decodesArray() throws Exception {
    String json = "[{\"a\":\"b\",\"c\":1},123]";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    assertThat(jsonArray.similar(new JsonDecoder().decode(response, JSONArray.class))).isTrue();
  }

  @Test
  void decodesObject() throws Exception {
    String json = "{\"a\":\"b\",\"c\":1}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    assertThat(jsonObject.similar(new JsonDecoder().decode(response, JSONObject.class))).isTrue();
  }

  @Test
  void decodesString() throws Exception {
    String json = "qwerty";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    assertThat(new JsonDecoder().decode(response, String.class)).isEqualTo("qwerty");
  }

  @Test
  void notFoundDecodesToEmpty() throws Exception {
    Response response =
        Response.builder()
            .status(404)
            .reason("Not found")
            .headers(Collections.emptyMap())
            .request(request)
            .build();
    assertThat(((JSONObject) new JsonDecoder().decode(response, JSONObject.class)).isEmpty())
        .isTrue();
  }

  @Test
  void nullBodyDecodesToEmpty() throws Exception {
    Response response =
        Response.builder()
            .status(204)
            .reason("OK")
            .headers(Collections.emptyMap())
            .request(request)
            .build();
    assertThat(((JSONObject) new JsonDecoder().decode(response, JSONObject.class)).isEmpty())
        .isTrue();
  }

  @Test
  void nullBodyDecodesToNullString() throws Exception {
    Response response =
        Response.builder()
            .status(204)
            .reason("OK")
            .headers(Collections.emptyMap())
            .request(request)
            .build();
    assertThat(new JsonDecoder().decode(response, String.class)).isNull();
  }

  @Test
  void emptyBodyDecodesToEmpty() throws Exception {
    Response response =
        Response.builder()
            .status(204)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body("", UTF_8)
            .request(request)
            .build();
    assertThat(((JSONObject) new JsonDecoder().decode(response, JSONObject.class)).isEmpty())
        .isTrue();
  }

  @Test
  void unknownTypeThrowsDecodeException() throws Exception {
    String json = "[{\"a\":\"b\",\"c\":1},123]";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    Exception exception =
        assertThatExceptionOfType(DecodeException.class)
            .isThrownBy(() -> new JsonDecoder().decode(response, Clock.class))
            .actual();
    assertThat(exception.getMessage())
        .isEqualTo("class java.time.Clock is not a type supported by this decoder.");
  }

  @Test
  void badJsonThrowsWrappedJSONException() throws Exception {
    String json = "{\"a\":\"b\",\"c\":1}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    Exception exception =
        assertThatExceptionOfType(DecodeException.class)
            .isThrownBy(() -> new JsonDecoder().decode(response, JSONArray.class))
            .actual();
    assertThat(exception.getMessage())
        .isEqualTo("A JSONArray text must start with '[' at 1 [character 2 line 1]");
    assertThat(exception.getCause() instanceof JSONException).isTrue();
  }

  @Test
  void causedByCommonException() throws Exception {
    Response.Body body = mock(Response.Body.class);
    when(body.asReader(any()))
        .thenThrow(new JSONException("test exception", new Exception("test cause exception")));
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(body)
            .request(request)
            .build();
    Exception exception =
        assertThatExceptionOfType(DecodeException.class)
            .isThrownBy(() -> new JsonDecoder().decode(response, JSONArray.class))
            .actual();
    assertThat(exception.getMessage()).isEqualTo("test exception");
  }

  @Test
  void causedByIOException() throws Exception {
    Response.Body body = mock(Response.Body.class);
    when(body.asReader(any()))
        .thenThrow(new JSONException("test exception", new IOException("test cause exception")));
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(body)
            .request(request)
            .build();
    Exception exception =
        assertThatExceptionOfType(IOException.class)
            .isThrownBy(() -> new JsonDecoder().decode(response, JSONArray.class))
            .actual();
    assertThat(exception.getMessage()).isEqualTo("test cause exception");
  }

  @Test
  void checkedException() throws Exception {
    Response.Body body = mock(Response.Body.class);
    when(body.asReader(any())).thenThrow(new IOException("test exception"));
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(body)
            .request(request)
            .build();
    Exception exception =
        assertThatExceptionOfType(IOException.class)
            .isThrownBy(() -> new JsonDecoder().decode(response, JSONArray.class))
            .actual();
    assertThat(exception.getMessage()).isEqualTo("test exception");
  }

  @Test
  void decodesExtendedArray() throws Exception {
    String json = "[{\"a\":\"b\",\"c\":1},123]";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    assertThat(jsonArray.similar(new JsonDecoder().decode(response, ExtendedJSONArray.class)))
        .isTrue();
  }

  @Test
  void decodeExtendedObject() throws Exception {
    String json = "{\"a\":\"b\",\"c\":1}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    assertThat(jsonObject.similar(new JsonDecoder().decode(response, ExtendedJSONObject.class)))
        .isTrue();
  }

  @Test
  void decodesParameterizedMap() throws Exception {
    String json = "{\"a\":\"b\",\"c\":1}";
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body(json, UTF_8)
            .request(request)
            .build();
    assertThat(new JsonDecoder().decode(response, genericType("stringObjectMap")))
        .isEqualTo(jsonObject.toMap());
    assertThat(new JsonDecoder().decode(response, genericType("wildcardMap")))
        .isEqualTo(jsonObject.toMap());
  }

  @Test
  void notFoundDecodesParameterizedMapToNull() throws Exception {
    Response response =
        Response.builder()
            .status(404)
            .reason("Not found")
            .headers(Collections.emptyMap())
            .request(request)
            .build();
    assertThat(new JsonDecoder().decode(response, genericType("stringObjectMap"))).isNull();
  }

  @Test
  void unsupportedParameterizedTypeThrowsDecodeException() throws Exception {
    Type listType = genericType("stringList");
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body("[\"a\"]", UTF_8)
            .request(request)
            .build();
    Exception exception =
        assertThrows(DecodeException.class, () -> new JsonDecoder().decode(response, listType));
    assertThat(exception.getMessage())
        .isEqualTo("java.util.List<java.lang.String> is not a type supported by this decoder.");

    Response notFound =
        Response.builder()
            .status(404)
            .reason("Not found")
            .headers(Collections.emptyMap())
            .request(request)
            .build();
    assertThrows(DecodeException.class, () -> new JsonDecoder().decode(notFound, listType));
  }

  @Test
  void mapWithNonObjectValuesIsNotSupported() throws Exception {
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .body("{\"a\":\"b\"}", UTF_8)
            .request(request)
            .build();
    assertThrows(
        DecodeException.class,
        () -> new JsonDecoder().decode(response, genericType("stringIntegerMap")));
  }

  @Test
  void convertsToJSONObject() throws IOException {
    assertThat(jsonObject.similar(new JsonDecoder().convert(jsonObject.toMap(), JSONObject.class)))
        .isTrue();
  }

  @Test
  void convertsToMap() throws IOException {
    assertThat(new JsonDecoder().convert(jsonObject.toMap(), Map.class))
        .isEqualTo(jsonObject.toMap());
  }

  @Test
  void convertsToParameterizedMap() throws Exception {
    assertThat(new JsonDecoder().convert(jsonObject.toMap(), genericType("stringObjectMap")))
        .isEqualTo(jsonObject.toMap());
  }

  @Test
  void convertsToJSONString() throws IOException {
    Object converted = new JsonDecoder().convert(jsonObject.toMap(), String.class);
    assertThat(converted).isInstanceOf(String.class);
    assertThat(jsonObject.similar(new JSONObject((String) converted))).isTrue();
  }

  @Test
  void convertsListToJSONArray() throws IOException {
    JSONArray expected = new JSONArray();
    expected.put(jsonObject);
    List<Map<String, Object>> list = List.of(jsonObject.toMap());
    assertThat(expected.similar(new JsonDecoder().convert(list, JSONArray.class))).isTrue();
  }

  @Test
  void convertsMapToOtherTypeFallsBackToJSONObject() throws IOException {
    Object converted = new JsonDecoder().convert(jsonObject.toMap(), Object.class);
    assertThat(converted).isInstanceOf(JSONObject.class);
    assertThat(jsonObject.similar(converted)).isTrue();
  }

  @Test
  void convertsStringToItself() throws IOException {
    assertThat(new JsonDecoder().convert("qwerty", String.class)).isEqualTo("qwerty");
  }

  @Test
  void convertsScalarToString() throws IOException {
    assertThat(new JsonDecoder().convert(42, String.class)).isEqualTo("42");
    assertThat(new JsonDecoder().convert(true, String.class)).isEqualTo("true");
  }

  @Test
  void unsupportedConvertTypeThrowsIOException() throws IOException {
    Exception exception =
        assertThrows(IOException.class, () -> new JsonDecoder().convert(42, Clock.class));
    assertThat(exception.getMessage())
        .isEqualTo("class java.time.Clock is not a type supported by this decoder.");
  }

  private static Map<String, Object> stringObjectMap;
  private static Map<String, ?> wildcardMap;
  private static Map<String, Integer> stringIntegerMap;
  private static List<String> stringList;

  private static Type genericType(String fieldName) throws NoSuchFieldException {
    return JsonDecoderTest.class.getDeclaredField(fieldName).getGenericType();
  }

  static class ExtendedJSONArray extends JSONArray {}

  static class ExtendedJSONObject extends JSONObject {}
}
