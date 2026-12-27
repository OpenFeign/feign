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

import static feign.Util.UTF_8;
import static feign.assertj.MockWebServerAssertions.assertThat;
import static java.util.Collections.emptyList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.assertj.core.data.MapEntry.entry;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import feign.Feign.ResponseMappingDecoder;
import feign.QueryMap.MapEncoder;
import feign.Request.HttpMethod;
import feign.Target.HardCodedTarget;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import feign.codec.EncodeException;
import feign.codec.Encoder;
import feign.codec.ErrorDecoder;
import feign.core.codec.DefaultDecoder;
import feign.core.codec.DefaultEncoder;
import feign.core.codec.DefaultErrorDecoder;
import feign.core.codec.StringDecoder;
import feign.core.querymap.BeanQueryMapEncoder;
import feign.core.querymap.FieldQueryMapEncoder;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.SocketEffect;
import okio.Buffer;
import org.assertj.core.api.Assertions;
import org.assertj.core.data.MapEntry;
import org.assertj.core.util.Maps;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

@SuppressWarnings("deprecation")
public class FeignTest {

  private static final Long NON_RETRYABLE = null;
  public final MockWebServer server = new MockWebServer();

  @Test
  void iterableQueryParams() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.queryParams("user", Arrays.asList("apple", "pear"));

    assertThat(server.takeRequest()).hasPath("/?1=user&2=apple&2=pear");
  }

  @Test
  void arrayQueryMapParams() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.queryMapWithArrayValues(Maps.newHashMap("1", new String[] {"apple", "pear"}));

    assertThat(server.takeRequest()).hasPath("/?1=apple&1=pear");
  }

  @Test
  void typedResponse() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    TypedResponse response = api.getWithTypedResponse();

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("foo");
    Assertions.assertThat(response.protocolVersion()).hasToString("HTTP/1.1");
    Assertions.assertThat(response.headers()).isNotNull();
    assertThat(response.request()).isNotNull();
  }

  @Test
  void postTemplateParamsResolve() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.login("netflix", "denominator", "password");

    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\": \"netflix\", \"user_name\": \"denominator\", \"password\":"
                + " \"password\"}");
  }

  @Test
  void postFormParams() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.form("netflix", "denominator", "password");

    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\":\"netflix\",\"user_name\":\"denominator\",\"password\":\"password\"}");
  }

  @Test
  void postBodyParam() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.body(Arrays.asList("netflix", "denominator", "password"));

    assertThat(server.takeRequest())
        .hasHeaders(entry("Content-Length", Collections.singletonList("32")))
        .hasBody("[netflix, denominator, password]");
  }

  /**
   * The type of a parameter value may not be the desired type to encode as. Prefer the interface
   * type.
   */
  @Test
  void bodyTypeCorrespondsWithParameterType() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    final AtomicReference<Type> encodedType = new AtomicReference<>();
    TestInterface api =
        new TestInterfaceBuilder()
            .encoder(
                new DefaultEncoder() {
                  @Override
                  public void encode(Object object, Type bodyType, RequestTemplate template) {
                    encodedType.set(bodyType);
                  }
                })
            .target("http://localhost:" + server.getPort());

    api.body(Arrays.asList("netflix", "denominator", "password"));

    server.takeRequest();

    assertThat(encodedType.get()).isEqualTo(new TypeToken<List<String>>() {}.getType());
  }

  @Test
  void postGZIPEncodedBodyParam() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.gzipBody(Arrays.asList("netflix", "denominator", "password"));

    assertThat(server.takeRequest())
        .hasNoHeaderNamed("Content-Length")
        .hasGzippedBody("[netflix, denominator, password]".getBytes(UTF_8));
  }

  @Test
  void postDeflateEncodedBodyParam() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.deflateBody(Arrays.asList("netflix", "denominator", "password"));

    assertThat(server.takeRequest())
        .hasNoHeaderNamed("Content-Length")
        .hasDeflatedBody("[netflix, denominator, password]".getBytes(UTF_8));
  }

  @Test
  void singleInterceptor() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .requestInterceptor(new ForwardedForInterceptor())
            .target("http://localhost:" + server.getPort());

    api.post();

    assertThat(server.takeRequest())
        .hasHeaders(entry("X-Forwarded-For", Collections.singletonList("origin.host.com")));
  }

  @Test
  void multipleInterceptor() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .requestInterceptor(new ForwardedForInterceptor())
            .requestInterceptor(new UserAgentInterceptor())
            .target("http://localhost:" + server.getPort());

    api.post();

    assertThat(server.takeRequest())
        .hasHeaders(
            entry("X-Forwarded-For", Collections.singletonList("origin.host.com")),
            entry("User-Agent", Collections.singletonList("Feign")));
  }

  @Test
  void customExpander() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.expand(new TestClock(1234L));

    assertThat(server.takeRequest()).hasPath("/?clock=1234");
  }

  @Test
  void customExpanderListParam() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.expandList(Arrays.asList(new TestClock(1234L), new TestClock(12345L)));

    assertThat(server.takeRequest()).hasPath("/?clock=1234&clock=12345");
  }

  @Test
  void customExpanderNullParam() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.expandList(Arrays.asList(new TestClock(1234l), null));

    assertThat(server.takeRequest()).hasPath("/?clock=1234");
  }

  @Test
  void headerMap() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Content-Type", "myContent");
    headerMap.put("Custom-Header", "fooValue");
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Content-Type", Arrays.asList("myContent")),
            entry("Custom-Header", Arrays.asList("fooValue")));
  }

  @Test
  void headerMapExpandsArrayValues() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    /* an array holds several values of one header, like a list does */
    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Custom-Header", new String[] {"fooValue", "barValue"});
    headerMap.put("X-Count", new int[] {1, 2});
    headerMap.put("X-List", Arrays.asList("a", "b"));
    headerMap.put("X-Scalar", "plain");
    headerMap.put("X-Empty", new String[0]);
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Custom-Header", Arrays.asList("fooValue", "barValue")),
            entry("X-Count", Arrays.asList("1", "2")),
            entry("X-List", Arrays.asList("a", "b")),
            entry("X-Scalar", Arrays.asList("plain")))
        .hasNoHeaderNamed("X-Empty");
  }

  @Test
  void headerMapWithJsonValueIsTreatedAsLiteral() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    String json = "{\"test\":[\"123:861\"]}";
    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Custom-Header", json);
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(entry("Custom-Header", Collections.singletonList(json)));
  }

  @Test
  void headerMapAcceptsLargeLiteralJson() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    String value = "{\"payload\":\"" + "a".repeat(10001) + "\"}";
    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Custom-Header", value);
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(entry("Custom-Header", Collections.singletonList(value)));
  }

  @Test
  void headerMapDoesNotStopAnnotatedHeaderExpansion() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.supportComplexHttpHeaders("value");

    assertThat(server.takeRequest())
        .hasHeaders(entry("Custom", Collections.singletonList("value")));
  }

  @Test
  void headerMapAcceptsLargeQuotedProfileMediaContentType() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    String value = "application/json; note=\"{" + "a".repeat(10001) + "}\"";
    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Content-Type", value);
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(entry("Content-Type", Collections.singletonList(value)));
  }

  @Test
  void headerMapContentTypeOnlyFirstValueSent() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Content-Type", Arrays.asList("application/json", "text/plain"));
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(entry("Content-Type", Collections.singletonList("application/json")));
  }

  @Test
  void headerMapContentTypeWithArrayOnlyFirstValueSent() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Content-Type", new String[] {"application/json", "text/plain"});
    api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(entry("Content-Type", Collections.singletonList("application/json")));
  }

  @Test
  void HeaderMapUserObject() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    HeaderMapUserObject headerMap = new HeaderMapUserObject();
    headerMap.setName("hello");
    headerMap.setGrade("5");
    api.HeaderMapUserObject(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(
            entry("name1", Collections.singletonList("hello")),
            entry("grade1", Collections.singletonList("5")));
  }

  @Test
  void headerMapWithHeaderAnnotations() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Custom-Header", "fooValue");
    api.headerMapWithHeaderAnnotations(headerMap);

    // header map should be additive for headers provided by annotations
    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Content-Encoding", Collections.singletonList("deflate")),
            entry("Custom-Header", Collections.singletonList("fooValue")));

    server.enqueue(new MockResponse.Builder().build());
    headerMap.put("Content-Encoding", "overrideFromMap");

    api.headerMapWithHeaderAnnotations(headerMap);

    /*
     * @HeaderMap map values no longer override @Header parameters. This caused confusion as it is
     * valid to have more than one value for a header.
     */
    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Content-Encoding", Arrays.asList("deflate", "overrideFromMap")),
            entry("Custom-Header", Collections.singletonList("fooValue")));
  }

  @Test
  void queryMap() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", "alice");
    queryMap.put("fooKey", "fooValue");
    api.queryMap(queryMap);

    assertThat(server.takeRequest()).hasPath("/?name=alice&fooKey=fooValue");
  }

  @Test
  void queryMapWithNull() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", "alice");
    queryMap.put("fooKey", null);
    api.queryMap(queryMap);

    assertThat(server.takeRequest()).hasPath("/?name=alice");
  }

  @Test
  void queryMapWithEmpty() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", "alice");
    queryMap.put("fooKey", "");
    api.queryMap(queryMap);

    assertThat(server.takeRequest()).hasPath("/?name=alice&fooKey");
  }

  @Test
  void queryMapIterableValuesExpanded() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", Arrays.asList("Alice", "Bob"));
    queryMap.put("fooKey", "fooValue");
    queryMap.put("emptyListKey", new ArrayList<>());
    queryMap.put("emptyStringKey", ""); // empty values are ignored.
    api.queryMap(queryMap);

    assertThat(server.takeRequest())
        .hasPath("/?name=Alice&name=Bob&fooKey=fooValue&emptyStringKey");
  }

  @Test
  void queryMapWithQueryParams() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());
    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("fooKey", "fooValue");
    api.queryMapWithQueryParams("alice", queryMap);
    // query map should be expanded after built-in parameters
    assertThat(server.takeRequest()).hasPath("/?name=alice&fooKey=fooValue");

    server.enqueue(new MockResponse.Builder().build());
    queryMap = new LinkedHashMap<>();
    queryMap.put("name", "bob");
    api.queryMapWithQueryParams("alice", queryMap);
    // queries are additive
    assertThat(server.takeRequest()).hasPath("/?name=alice&name=bob");

    server.enqueue(new MockResponse.Builder().build());
    queryMap = new LinkedHashMap<>();
    queryMap.put("name", null);
    api.queryMapWithQueryParams("alice", queryMap);
    // null value for a query map key removes query parameter
    assertThat(server.takeRequest()).hasPath("/?name=alice");
  }

  @Test
  void queryMapValueStartingWithBrace() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());
    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", "{alice");
    api.queryMap(queryMap);
    assertThat(server.takeRequest()).hasPath("/?name=%7Balice");

    server.enqueue(new MockResponse.Builder().build());
    queryMap = new LinkedHashMap<>();
    queryMap.put("{name", "alice");
    api.queryMap(queryMap);
    assertThat(server.takeRequest()).hasPath("/?%7Bname=alice");

    server.enqueue(new MockResponse.Builder().build());
    queryMap = new LinkedHashMap<>();
    queryMap.put("name", "%7Balice");
    api.queryMap(queryMap);
    assertThat(server.takeRequest()).hasPath("/?name=%7Balice");

    server.enqueue(new MockResponse.Builder().build());
    queryMap = new LinkedHashMap<>();
    queryMap.put("%7Bname", "%7Balice");
    api.queryMap(queryMap);
    assertThat(server.takeRequest()).hasPath("/?%7Bname=%7Balice");
  }

  @Test
  void queryMapPojoWithFullParams() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    CustomPojo customPojo = new CustomPojo("Name", 3);

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPojo(customPojo);
    assertThat(server.takeRequest()).hasQueryParams(Arrays.asList("name=Name", "number=3"));
  }

  @Test
  void queryMapPojoWithPartialParams() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    CustomPojo customPojo = new CustomPojo("Name", null);

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPojo(customPojo);
    assertThat(server.takeRequest()).hasPath("/?name=Name");
  }

  @Test
  void queryMapPojoWithEmptyParams() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    CustomPojo customPojo = new CustomPojo(null, null);

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPojo(customPojo);
    assertThat(server.takeRequest()).hasPath("/");
  }

  @Test
  void configKeyFormatsAsExpected() throws Exception {
    assertThat(Feign.configKey(TestInterface.class, TestInterface.class.getDeclaredMethod("post")))
        .isEqualTo("TestInterface#post()");
    assertThat(
            Feign.configKey(
                TestInterface.class,
                TestInterface.class.getDeclaredMethod(
                    "uriParam", String.class, URI.class, String.class)))
        .isEqualTo("TestInterface#uriParam(String,URI,String)");
  }

  @Test
  void configKeyUsesChildType() throws Exception {
    assertThat(Feign.configKey(List.class, Iterable.class.getDeclaredMethod("iterator")))
        .isEqualTo("List#iterator()");
  }

  @Test
  void canOverrideErrorDecoder() throws Exception {
    server.enqueue(new MockResponse.Builder().code(400).body("foo").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .errorDecoder(new IllegalArgumentExceptionOn400())
            .target("http://localhost:" + server.getPort());

    Throwable exception =
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> api.post())
            .actual();
    assertThat(exception.getMessage()).contains("bad zone name");
  }

  @Test
  void retriesLostConnectionBeforeRead() throws Exception {
    server.enqueue(
        new MockResponse.Builder().onRequestStart(new SocketEffect.CloseSocket()).build());
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.post();

    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void overrideTypeSpecificDecoder() throws Exception {
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .decoder((_, _) -> "fail")
            .target("http://localhost:" + server.getPort());

    assertThat("fail").isEqualTo(api.post());
  }

  /** when you must parse a 2xx status to determine if the operation succeeded or not. */
  @Test
  void retryableExceptionInDecoder() throws Exception {
    server.enqueue(new MockResponse.Builder().body("retry!").build());
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .decoder(
                new StringDecoder() {
                  @Override
                  public Object decode(Response response, Type type) throws IOException {
                    String string = super.decode(response, type).toString();
                    if ("retry!".equals(string)) {
                      throw new RetryableException(
                          response.status(),
                          string,
                          HttpMethod.POST,
                          NON_RETRYABLE,
                          response.request());
                    }
                    return string;
                  }
                })
            .target("http://localhost:" + server.getPort());

    assertThat("success!").isEqualTo(api.post());
    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void retriesOnSocketTimeoutException() throws Exception {
    int[] attempts = {0};

    TestInterface api =
        Feign.builder()
            .client((request, options) -> {
              if (attempts[0]++ == 0) {
                throw new SocketTimeoutException("Read timed out");
              }

              return Response.builder()
                  .status(200)
                  .reason("OK")
                  .request(request)
                  .headers(Collections.emptyMap())
                  .body("success!", Util.UTF_8)
                  .build();
            })
            .decoder(new StringDecoder())
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .target(TestInterface.class, "http://localhost");

    assertThat(api.post()).isEqualTo("success!");
    assertThat(attempts[0]).isEqualTo(2);
  }

  @Test
  void doesntRetryAfterResponseIsSent() throws Exception {
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .decoder((_, _) -> {
              throw new IOException("timeout");
            })
            .target("http://localhost:" + server.getPort());

    Throwable exception =
        assertThatExceptionOfType(FeignException.class).isThrownBy(() -> api.post()).actual();
    assertThat(exception.getMessage()).contains("timeout reading POST http://");
  }

  @Test
  void throwsFeignExceptionIncludingBody() {
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api =
        Feign.builder()
            .decoder((_, _) -> {
              throw new IOException("timeout");
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    try {
      api.body("Request body");
    } catch (FeignException e) {
      assertThat(e.getMessage())
          .isEqualTo("timeout reading POST http://localhost:" + server.getPort() + "/");
      assertThat(e.contentUTF8()).isEmpty();
    }
  }

  @Test
  void throwsFeignExceptionWithoutBody() {
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api =
        Feign.builder()
            .decoder((_, _) -> {
              throw new IOException("timeout");
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    try {
      api.noContent();
    } catch (FeignException e) {
      assertThat(e.getMessage())
          .isEqualTo("timeout reading POST http://localhost:" + server.getPort() + "/");
      assertThat(e.contentUTF8()).isEmpty();
    }
  }

  @Test
  void ioExceptionSurfacesWrappedInRetryableExceptionWhenRetriesStop() {
    int[] attempts = {0};
    TestInterface api =
        Feign.builder()
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .client((_, _) -> {
              attempts[0]++;
              throw new ProtocolException("missing Location header for redirect");
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    RetryableException exception =
        assertThatExceptionOfType(RetryableException.class)
            .isThrownBy(() -> api.postThrowsIOException())
            .actual();

    assertThat(exception.getMessage()).contains("missing Location header for redirect");
    assertThat(exception.getCause()).isInstanceOf(ProtocolException.class);
    assertThat(attempts[0]).isEqualTo(2);
  }

  @Test
  void defaultPolicyDoesNotResendPostAfterReadTimeout() {
    int[] attempts = {0};
    TestInterface api =
        Feign.builder()
            .client((_, _) -> {
              attempts[0]++;
              throw new SocketTimeoutException("Read timed out");
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    assertThatExceptionOfType(RetryableException.class).isThrownBy(api::post);
    assertThat(attempts[0]).isOne();
  }

  @Test
  void retryPolicyIsSharedAndAttemptsAreCountedPerInvocation() throws Exception {
    server.enqueue(new MockResponse.Builder().code(503).body("foo 1").build());
    server.enqueue(new MockResponse.Builder().code(200).body("foo 2").build());
    server.enqueue(new MockResponse.Builder().code(503).body("foo 3").build());
    server.enqueue(new MockResponse.Builder().code(200).body("foo 4").build());

    List<Integer> attempts = new ArrayList<>();
    TestInterface api =
        Feign.builder()
            .retryPolicy(context -> {
              attempts.add(context.attempt());
              return Optional.of(Duration.ZERO);
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    api.post();
    api.post();
    assertThat(server.getRequestCount()).isEqualTo(4);
    assertThat(attempts).containsExactly(1, 1);
  }

  @Test
  void retriesStatusWithoutErrorDecoderAndSurfacesStatusException() throws Exception {
    server.enqueue(new MockResponse.Builder().code(503).body("foo 1").build());
    server.enqueue(new MockResponse.Builder().code(503).body("foo 2").build());

    TestInterface api =
        Feign.builder()
            .retryPolicy(
                RetryPolicy.builder()
                    .maxAttempts(2)
                    .backoff(Duration.ZERO, Duration.ZERO, 1)
                    .retryOnStatus(503)
                    .retryNonIdempotent(true)
                    .build())
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    assertThatExceptionOfType(FeignException.ServiceUnavailable.class).isThrownBy(api::post);
    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void doesNotRetryWhenRequestBodyIsNotRepeatable() {
    int[] attempts = {0};
    TestInterface api =
        Feign.builder()
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(5))
            .requestInterceptor(template -> template.body(outputStream -> outputStream.write(1)))
            .client((_, _) -> {
              attempts[0]++;
              throw new IOException("connection reset");
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    assertThatExceptionOfType(RetryableException.class).isThrownBy(api::post);
    assertThat(attempts[0]).isOne();
  }

  @Test
  void interruptionDuringBackoffStopsRetryingAndKeepsInterruptFlag() {
    int[] attempts = {0};
    TestInterface api =
        Feign.builder()
            .retryPolicy(context -> Optional.of(Duration.ofMinutes(1)))
            .client((_, _) -> {
              attempts[0]++;
              throw new IOException("connection reset");
            })
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    Thread.currentThread().interrupt();
    try {
      RetryableException exception =
          assertThatExceptionOfType(RetryableException.class).isThrownBy(api::post).actual();
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
      assertThat(exception.getSuppressed()).hasOnlyElementsOfType(InterruptedException.class);
      assertThat(attempts[0]).isOne();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void throwsLastRetryableExceptionAfterFailedRetries() throws Exception {
    server.enqueue(new MockResponse.Builder().code(503).body("foo 1").build());
    server.enqueue(new MockResponse.Builder().code(503).body("foo 2").build());

    final String message = "the innerest";

    TestInterface api =
        Feign.builder()
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .errorDecoder((_, response) ->
                new RetryableException(
                    response.status(),
                    "play it again sam!",
                    HttpMethod.POST,
                    new TestInterfaceException(message),
                    NON_RETRYABLE,
                    response.request()))
            .target(TestInterface.class, "http://localhost:" + server.getPort());
    RetryableException exception =
        assertThatExceptionOfType(RetryableException.class).isThrownBy(() -> api.post()).actual();
    assertThat(exception.getCause()).isInstanceOf(TestInterfaceException.class);
    assertThat(exception.getCause().getMessage()).contains(message);
    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void throwsRetryableExceptionIfNoUnderlyingCause() throws Exception {
    server.enqueue(new MockResponse.Builder().code(503).body("foo 1").build());
    server.enqueue(new MockResponse.Builder().code(503).body("foo 2").build());

    String message = "play it again sam!";

    TestInterface api =
        Feign.builder()
            .retryPolicy(QuickRetry.newNoBackoffRetryPolicy(2))
            .errorDecoder((_, response) ->
                new RetryableException(
                    response.status(), message, HttpMethod.POST, NON_RETRYABLE, response.request()))
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    RetryableException exception =
        assertThatExceptionOfType(RetryableException.class).isThrownBy(() -> api.post()).actual();
    assertThat(exception.getMessage()).contains(message);
  }

  @Test
  void whenReturnTypeIsResponseNoErrorHandling() {
    Map<String, Collection<String>> headers = new LinkedHashMap<>();
    headers.put("Location", Collections.singletonList("http://bar.com"));
    final Response response =
        Response.builder()
            .status(302)
            .reason("Found")
            .headers(headers)
            .request(Request.create(HttpMethod.GET, "/", Collections.emptyMap(), null, null))
            .body(new byte[0])
            .build();

    // fake client as Client.Default follows redirects.
    TestInterface api =
        Feign.builder()
            .client((_, _) -> response)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    assertThat(api.response().headers())
        .hasEntrySatisfying(
            "Location",
            value -> {
              assertThat(value).contains("http://bar.com");
            });
  }

  @Test
  void okIfDecodeRootCauseHasNoMessage() throws Exception {
    server.enqueue(new MockResponse.Builder().body("success!").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .decoder((_, _) -> {
              throw new RuntimeException();
            })
            .target("http://localhost:" + server.getPort());

    assertThatThrownBy(() -> api.post()).isInstanceOf(DecodeException.class);
  }

  @Test
  void decodingExceptionGetWrappedInDismiss404Mode() throws Exception {
    server.enqueue(new MockResponse.Builder().code(404).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .dismiss404()
            .decoder((response, _) -> {
              Assertions.assertThat(response.status()).isEqualTo(404);
              throw new NoSuchElementException();
            })
            .target("http://localhost:" + server.getPort());
    DecodeException exception =
        assertThatExceptionOfType(DecodeException.class).isThrownBy(() -> api.post()).actual();
    assertThat(exception).hasCauseInstanceOf(NoSuchElementException.class);
  }

  @Test
  void decodingDoesNotSwallow404ErrorsInDismiss404Mode() throws Exception {
    assertThatThrownBy(
            () -> {
              server.enqueue(new MockResponse.Builder().code(404).build());

              TestInterface api =
                  new TestInterfaceBuilder()
                      .dismiss404()
                      .errorDecoder(new IllegalArgumentExceptionOn404())
                      .target("http://localhost:" + server.getPort());
              api.queryMap(Collections.<String, Object>emptyMap());
            })
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void okIfEncodeRootCauseHasNoMessage() throws Exception {
    server.enqueue(new MockResponse.Builder().body("success!").build());
    RuntimeException cause = new RuntimeException();

    TestInterface api =
        new TestInterfaceBuilder()
            .encoder((_, _, _) -> {
              throw cause;
            })
            .target("http://localhost:" + server.getPort());

    EncodeException exception =
        assertThrows(EncodeException.class, () -> api.body(Arrays.asList("foo")));
    assertThat(exception.getMessage()).isNull();
    assertThat(exception.getCause()).isSameAs(cause);
  }

  @Test
  void equalsHashCodeAndToStringWork() {
    Target<TestInterface> t1 = new HardCodedTarget<>(TestInterface.class, "http://localhost:8080");
    Target<TestInterface> t2 = new HardCodedTarget<>(TestInterface.class, "http://localhost:8888");
    Target<OtherTestInterface> t3 =
        new HardCodedTarget<>(OtherTestInterface.class, "http://localhost:8080");
    TestInterface i1 = Feign.builder().target(t1);
    TestInterface i2 = Feign.builder().target(t1);
    TestInterface i3 = Feign.builder().target(t2);
    OtherTestInterface i4 = Feign.builder().target(t3);

    assertThat(i1).isEqualTo(i2).isNotEqualTo(i3).isNotEqualTo(i4);

    assertThat(i1.hashCode())
        .isEqualTo(i2.hashCode())
        .isNotEqualTo(i3.hashCode())
        .isNotEqualTo(i4.hashCode());

    assertThat(i1.toString())
        .isEqualTo(i2.toString())
        .isNotEqualTo(i3.toString())
        .isNotEqualTo(i4.toString());

    assertThat(t1).isNotEqualTo(i1);

    Assertions.assertThat(t1).hasSameHashCodeAs(i1).hasToString(i1.toString());
  }

  @Test
  void decodeLogicSupportsByteArray() throws Exception {
    byte[] expectedResponse = {12, 34, 56};
    server.enqueue(new MockResponse.Builder().body(new Buffer().write(expectedResponse)).build());

    OtherTestInterface api =
        Feign.builder().target(OtherTestInterface.class, "http://localhost:" + server.getPort());

    assertThat(api.binaryResponseBody()).containsExactly(expectedResponse);
  }

  @Test
  void encodeLogicSupportsByteArray() throws Exception {
    byte[] expectedRequest = {12, 34, 56};
    server.enqueue(new MockResponse.Builder().build());

    OtherTestInterface api =
        Feign.builder().target(OtherTestInterface.class, "http://localhost:" + server.getPort());

    api.binaryRequestBody(expectedRequest);

    assertThat(server.takeRequest()).hasBody(expectedRequest);
  }

  @Test
  void encodedQueryParam() throws Exception {
    server.enqueue(new MockResponse.Builder().build());

    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    api.encodedQueryParam("5.2FSi+");

    assertThat(server.takeRequest()).hasPath("/?trim=5.2FSi%2B");
  }

  @Test
  void responseMapperIsAppliedBeforeDelegate() throws Exception {
    ResponseMappingDecoder decoder =
        new ResponseMappingDecoder(upperCaseResponseMapper(), new StringDecoder());
    String output = (String) decoder.decode(responseWithText("response"), String.class);

    assertThat(output).isEqualTo("RESPONSE");
  }

  private ResponseMapper upperCaseResponseMapper() {
    return (response, _) -> {
      try {
        return response.toBuilder()
            .body(Util.toString(response.body().asReader(UTF_8)).toUpperCase().getBytes())
            .build();
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    };
  }

  private Response responseWithText(String text) {
    return Response.builder()
        .body(text, Util.UTF_8)
        .status(200)
        .request(Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, null))
        .headers(new HashMap<>())
        .build();
  }

  @Test
  void mapAndDecodeExecutesMapFunction() throws Exception {
    server.enqueue(new MockResponse.Builder().body("response!").build());

    TestInterface api =
        new Feign.Builder()
            .mapAndDecode(upperCaseResponseMapper(), new StringDecoder())
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    assertThat("RESPONSE!").isEqualTo(api.post());
  }

  @Test
  void beanQueryMapEncoderWithPrivateGetterIgnored() throws Exception {
    TestInterface api =
        new TestInterfaceBuilder()
            .queryMapEncoder(new BeanQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    PropertyPojo.ChildPojoClass propertyPojo = new PropertyPojo.ChildPojoClass();
    propertyPojo.setPrivateGetterProperty("privateGetterProperty");
    propertyPojo.setName("Name");
    propertyPojo.setNumber(1);

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPropertyPojo(propertyPojo);
    assertThat(server.takeRequest()).hasQueryParams(Arrays.asList("name=Name", "number=1"));
  }

  @Test
  void queryMap_with_child_pojo() throws Exception {
    TestInterface api =
        new TestInterfaceBuilder()
            .queryMapEncoder(new FieldQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    ChildPojo childPojo = new ChildPojo();
    childPojo.setChildPrivateProperty("first");
    childPojo.setParentProtectedProperty("second");
    childPojo.setParentPublicProperty("third");
    childPojo.setParentPrivatePropertyAlteredByGetter("fourth");

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPropertyInheritence(childPojo);
    assertThat(server.takeRequest())
        .hasQueryParams(
            "parentPublicProperty=third",
            "parentProtectedProperty=second",
            "childPrivateProperty=first",
            "parentPrivatePropertyAlteredByGetter=fourth");
  }

  @Test
  void queryMap_with_child_pojo_altered_by_getter_while_using_overriding_encoder()
      throws Exception {
    TestInterface api =
        new TestInterfaceBuilder()
            .queryMapEncoder(new FieldQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    ChildPojo childPojo = new ChildPojo();
    childPojo.setChildPrivateProperty("first");
    childPojo.setParentProtectedProperty("second");
    childPojo.setParentPublicProperty("third");
    childPojo.setParentPrivatePropertyAlteredByGetter("fourth");

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPropertyInheritenceWithBeanMapEncoder(childPojo);
    assertThat(server.takeRequest())
        .hasQueryParams(
            "parentPublicProperty=third",
            "parentProtectedProperty=second",
            "childPrivateProperty=first",
            "parentPrivatePropertyAlteredByGetter=fourthFromGetter");
  }

  @Test
  void beanQueryMapEncoderWithNullValueIgnored() throws Exception {
    TestInterface api =
        new TestInterfaceBuilder()
            .queryMapEncoder(new BeanQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    PropertyPojo.ChildPojoClass propertyPojo = new PropertyPojo.ChildPojoClass();
    propertyPojo.setName(null);
    propertyPojo.setNumber(1);

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPropertyPojo(propertyPojo);
    assertThat(server.takeRequest()).hasQueryParams("number=1");
  }

  @Test
  void beanQueryMapEncoderWithEmptyParams() throws Exception {
    TestInterface api =
        new TestInterfaceBuilder()
            .queryMapEncoder(new BeanQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    PropertyPojo.ChildPojoClass propertyPojo = new PropertyPojo.ChildPojoClass();

    server.enqueue(new MockResponse.Builder().build());
    api.queryMapPropertyPojo(propertyPojo);
    assertThat(server.takeRequest()).hasQueryParams("/");
  }

  @Test
  void matrixParametersAreSupported() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());

    List<String> owners = new ArrayList<>();
    owners.add("Mark");
    owners.add("Jeff");
    owners.add("Susan");
    api.matrixParameters(owners);
    assertThat(server.takeRequest()).hasPath("/owners;owners=Mark;owners=Jeff;owners=Susan");
  }

  @Test
  void matrixParametersAlsoSupportMaps() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("account", "a");
    properties.put("name", "n");

    api.matrixParametersWithMap(properties);
    assertThat(server.takeRequest()).hasPath("/settings;account=a;name=n");
  }

  @Test
  void supportComplexHeaders() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());
    /* demonstrate that a complex header, like a JSON document, is supported */
    String complex = "{ \"object\": \"value\", \"second\": \"string\" }";

    api.supportComplexHttpHeaders(complex);
    assertThat(server.takeRequest())
        .hasHeaders(MapEntry.entry("custom", Collections.singletonList(complex)))
        .hasPath("/settings");
  }

  @Test
  void headerParameterKeepsEncodedSlashes() throws Exception {
    TestInterface api =
        Feign.builder()
            .decodeSlashInHeadersAndBody(false)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());
    /* the value is a header value here, not a uri template, so its %2F is sent as written */
    String url = "https://example.com/owners/a%2Fb/repositories";

    api.supportComplexHttpHeaders(url);
    assertThat(server.takeRequest())
        .hasHeaders(MapEntry.entry("custom", Collections.singletonList(url)))
        .hasPath("/settings");
  }

  @Test
  void headerParameterDecodesEncodedSlashesByDefault() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());

    api.supportComplexHttpHeaders("https://example.com/owners/a%2Fb/repositories");
    assertThat(server.takeRequest())
        .hasHeaders(
            MapEntry.entry(
                "custom", Collections.singletonList("https://example.com/owners/a/b/repositories")))
        .hasPath("/settings");
  }

  @Test
  void bodyParameterKeepsEncodedSlashesWhenAsked() throws Exception {
    TestInterface api =
        Feign.builder()
            .decodeSlashInHeadersAndBody(false)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());

    api.login("a%2Fb", "denominator", "password");
    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\": \"a%2Fb\", \"user_name\": \"denominator\", \"password\":"
                + " \"password\"}");
  }

  @Test
  void bodyParameterDecodesEncodedBracesByDefault() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());

    api.login("%7Bnetflix%7D", "denominator", "password");
    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\": \"{netflix}\", \"user_name\": \"denominator\", \"password\":"
                + " \"password\"}");
  }

  @Test
  void bodyParameterKeepsEncodedBracesWhenAsked() throws Exception {
    TestInterface api =
        Feign.builder()
            .decodeBracesInJsonBody(false)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    server.enqueue(new MockResponse.Builder().build());

    api.login("%7Bnetflix%7D", "denominator", "password");
    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\": \"%7Bnetflix%7D\", \"user_name\": \"denominator\", \"password\":"
                + " \"password\"}");
  }

  @Test
  void decodeVoid() throws Exception {
    Decoder mockDecoder = mock(Decoder.class);
    server.enqueue(new MockResponse.Builder().code(200).body("OK").build());

    TestInterface api =
        new TestInterfaceBuilder()
            .decodeVoid()
            .decoder(mockDecoder)
            .target("http://localhost:" + server.getPort());

    api.body(emptyList());
    verify(mockDecoder, times(1)).decode(ArgumentMatchers.any(), eq(void.class));
  }

  @Test
  void redirectionInterceptorString() throws Exception {
    String location = "https://redirect.example.com";
    server.enqueue(new MockResponse.Builder().code(302).setHeader("Location", location).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor(new RedirectionInterceptor())
            .target("http://localhost:" + server.getPort());

    assertThat(api.post())
        .as("RedirectionInterceptor did not extract the location header")
        .isEqualTo(location);
  }

  @Test
  void redirectionInterceptorCollection() throws Exception {
    String location = "https://redirect.example.com";
    Collection<String> locations = Collections.singleton("https://redirect.example.com");

    server.enqueue(new MockResponse.Builder().code(302).setHeader("Location", location).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor(new RedirectionInterceptor())
            .target("http://localhost:" + server.getPort());

    Collection<String> response = api.collection();
    Assertions.assertThat(response)
        .size()
        .as("RedirectionInterceptor did not extract the location header")
        .isEqualTo(locations.size());
    assertThat(response.contains(location))
        .as("RedirectionInterceptor did not extract the location header")
        .isTrue();
  }

  @Test
  void responseInterceptor400Error() throws Exception {
    String body = "BACK OFF!!";
    server.enqueue(new MockResponse.Builder().code(429).body(body).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor(new ErrorInterceptor())
            .target("http://localhost:" + server.getPort());
    assertThat(api.post())
        .as("ResponseInterceptor did not extract the response body")
        .isEqualTo(body);
  }

  @Test
  void responseInterceptor500Error() throws Exception {
    String body = "One moment, please.";
    server.enqueue(new MockResponse.Builder().code(503).body(body).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor(new ErrorInterceptor())
            .target("http://localhost:" + server.getPort());
    assertThat(api.post())
        .as("ResponseInterceptor did not extract the response body")
        .isEqualTo(body);
  }

  @Test
  void responseInterceptorSeesElapsedTime() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").build());

    AtomicReference<Long> elapsedTimeRef = new AtomicReference<>();
    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor((invocationContext, chain) -> {
              elapsedTimeRef.set(invocationContext.elapsedTime());
              return chain.next(invocationContext);
            })
            .target("http://localhost:" + server.getPort());

    assertThat(api.post()).isEqualTo("foo");
    assertThat(elapsedTimeRef.get())
        .as("ResponseInterceptor did not see the request elapsed time")
        .isNotNull()
        .isGreaterThanOrEqualTo(0L);
  }

  @Test
  void responseInterceptorChain() throws Exception {
    String location = "https://redirect.example.com";
    server.enqueue(new MockResponse.Builder().code(302).setHeader("Location", location).build());

    String body = "One moment, please.";
    server.enqueue(new MockResponse.Builder().code(503).body(body).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor(new RedirectionInterceptor())
            .responseInterceptor(new ErrorInterceptor())
            .target("http://localhost:" + server.getPort());

    assertThat(api.post())
        .as("RedirectionInterceptor did not extract the location header")
        .isEqualTo(location);
    assertThat(api.post())
        .as("ResponseInterceptor did not extract the response body")
        .isEqualTo(body);
  }

  @Test
  void responseInterceptorChainList() throws Exception {
    String location = "https://redirect.example.com";
    server.enqueue(new MockResponse.Builder().code(302).setHeader("Location", location).build());

    String body = "One moment, please.";
    server.enqueue(new MockResponse.Builder().code(503).body(body).build());

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptors(List.of(new RedirectionInterceptor(), new ErrorInterceptor()))
            .target("http://localhost:" + server.getPort());

    assertThat(api.post())
        .as("RedirectionInterceptor did not extract the location header")
        .isEqualTo(location);
    assertThat(api.post())
        .as("ResponseInterceptor did not extract the response body")
        .isEqualTo(body);
  }

  @Test
  void responseInterceptorChainOrder() throws Exception {
    String location = "https://redirect.example.com";
    String redirectBody = "Not the location";
    server.enqueue(
        new MockResponse.Builder()
            .code(302)
            .setHeader("Location", location)
            .body(redirectBody)
            .build());

    String body = "One moment, please.";
    server.enqueue(new MockResponse.Builder().code(503).body(body).build());

    // ErrorInterceptor WILL extract the body of redirects, so we re-order our
    // interceptors to
    // verify that chain ordering is maintained
    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptors(List.of(new ErrorInterceptor(), new RedirectionInterceptor()))
            .target("http://localhost:" + server.getPort());

    assertThat(api.post())
        .as("RedirectionInterceptor did not extract the redirect response body")
        .isEqualTo(redirectBody);
    assertThat(api.post())
        .as("ResponseInterceptor did not extract the response body")
        .isEqualTo(body);
  }

  @Test
  void callIgnoredMethod() throws Exception {
    TestInterface api = new TestInterfaceBuilder().target("http://localhost:" + server.getPort());

    try {
      api.ignore();
      fail("No exception thrown");
    } catch (Exception e) {
      assertThat(e.getClass()).isEqualTo(UnsupportedOperationException.class);
      assertThat(e.getMessage()).isEqualTo("Method \"ignore\" should not be called");
    }
  }

  @Test
  void voidMethodsCloseBodyWhenDoNotCloseAfterDecodeIsActive() throws Exception {

    server.enqueue(new MockResponse.Builder().body("foo").build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    TestInterface api =
        new TestInterfaceBuilder()
            .doNotCloseAfterDecode()
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    api.getWithVoidResponse();

    assertThat(responseCapture.isResponseBodyClosed()).isTrue();
  }

  @Test
  void voidMethodsCloseBodyWhenDoNotCloseAfterDecodeAndDecodeVoidIsActive() throws Exception {

    server.enqueue(new MockResponse.Builder().body("foo").build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    Decoder decoder = mock(Decoder.class);
    when(decoder.decode(any(), any())).thenReturn(new Object());

    TestInterface api =
        new TestInterfaceBuilder()
            .doNotCloseAfterDecode()
            .decodeVoid()
            .decoder(decoder)
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    api.getWithVoidResponse();

    assertThat(responseCapture.isResponseBodyClosed()).isTrue();
  }

  @Test
  void closableMethodsThatThrowExceptionClosesBody() throws Exception {

    server.enqueue(new MockResponse.Builder().body("foo").build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    Decoder decoder = mock(Decoder.class);
    when(decoder.decode(any(), any())).thenThrow(mock(DecodeException.class));

    TestInterface api =
        new TestInterfaceBuilder()
            .decoder(decoder)
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    assertThrows(DecodeException.class, () -> api.getWithCloseableResponse());

    assertThat(responseCapture.isResponseBodyClosed()).isTrue();
  }

  @Test
  void closableMethodsWithDecoderThatReturnsNullClosesBody() throws Exception {

    server.enqueue(new MockResponse.Builder().body("foo").build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    Decoder decoder = mock(Decoder.class);
    when(decoder.decode(any(), any())).thenReturn(null);

    TestInterface api =
        new TestInterfaceBuilder()
            .decoder(decoder)
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    InputStream out = api.getWithCloseableResponse();

    assertThat(out).isNull();

    assertThat(responseCapture.isResponseBodyClosed()).isTrue();
  }

  @Test
  void closeableMethodWithDismiss404ModeThatThrowsClosesBody() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").code(404).build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    TestInterface api =
        new TestInterfaceBuilder()
            .dismiss404()
            .decoder((response, _) -> {
              Assertions.assertThat(response.status()).isEqualTo(404);
              throw new NoSuchElementException();
            })
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    DecodeException exception =
        assertThatExceptionOfType(DecodeException.class).isThrownBy(() -> api.post()).actual();
    assertThat(exception).hasCauseInstanceOf(NoSuchElementException.class);

    assertThat(responseCapture.isResponseBodyClosed()).isTrue();
  }

  @Test
  void closeableMethodWithDismiss404ModeThatSucceedsDoesNotCloseBody() throws Exception {
    server.enqueue(new MockResponse.Builder().body("foo").code(404).build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    Decoder decoder = mock(Decoder.class);
    when(decoder.decode(any(), any())).thenReturn("Decoded!");

    TestInterface api =
        new TestInterfaceBuilder()
            .dismiss404()
            .decoder(decoder)
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    api.post();

    assertThat(responseCapture.isResponseBodyClosed()).isTrue();
  }

  @Test
  void closableMethodsDoNotCloseBody() throws Exception {

    server.enqueue(new MockResponse.Builder().body("foo").build());

    BodyCapturingResponseInterceptor responseCapture = new BodyCapturingResponseInterceptor();

    TestInterface api =
        new TestInterfaceBuilder()
            .responseInterceptor(responseCapture)
            .target("http://localhost:" + server.getPort());

    api.getWithCloseableResponse();

    assertThat(responseCapture.isResponseBodyClosed()).isFalse();
  }

  interface TestInterface {

    @RequestLine("POST /")
    Collection<String> collection();

    @RequestLine("POST /")
    Response response();

    @RequestLine("POST /")
    String post() throws TestInterfaceException;

    @RequestLine("POST /")
    String postThrowsProtocolException() throws ProtocolException;

    @RequestLine("POST /")
    String postThrowsIOException() throws IOException;

    @RequestLine("POST /")
    @Body(
        "%7B\"customer_name\": \"{customer_name}\", \"user_name\": \"{user_name}\", \"password\":"
            + " \"{password}\"%7D")
    void login(
        @Param("customer_name") String customer,
        @Param("user_name") String user,
        @Param("password") String password);

    @RequestLine("POST /")
    void body(List<String> contents);

    @RequestLine("POST /")
    String body(String content);

    @RequestLine("POST /")
    String noContent();

    @RequestLine("POST /")
    @Headers("Content-Encoding: gzip")
    void gzipBody(List<String> contents);

    @RequestLine("POST /")
    @Headers("Content-Encoding: deflate")
    void deflateBody(List<String> contents);

    @RequestLine("POST /")
    void form(
        @Param("customer_name") String customer,
        @Param("user_name") String user,
        @Param("password") String password);

    @RequestLine("GET /{1}/{2}")
    Response uriParam(@Param("1") String one, URI endpoint, @Param("2") String two);

    @RequestLine("GET /?1={1}&2={2}")
    Response queryParams(@Param("1") String one, @Param("2") Iterable<String> twos);

    @RequestLine("GET /")
    Response queryMapWithArrayValues(@QueryMap Map<String, String[]> twos);

    @RequestLine("GET /")
    TypedResponse<String> getWithTypedResponse();

    @RequestLine("POST /?clock={clock}")
    void expand(@Param(value = "clock", expander = ClockToMillis.class) Clock clock);

    @RequestLine("GET /?clock={clock}")
    void expandList(@Param(value = "clock", expander = ClockToMillis.class) List<Clock> clocks);

    @RequestLine("GET /?clock={clock}")
    void expandArray(@Param(value = "clock", expander = ClockToMillis.class) Clock[] clocks);

    @RequestLine("GET /")
    void headerMap(@HeaderMap Map<String, Object> headerMap);

    @RequestLine("GET /")
    void HeaderMapUserObject(@HeaderMap HeaderMapUserObject headerMap);

    @RequestLine("GET /")
    @Headers("Content-Encoding: deflate")
    void headerMapWithHeaderAnnotations(@HeaderMap Map<String, Object> headerMap);

    @RequestLine("GET /")
    void queryMap(@QueryMap Map<String, Object> queryMap);

    @RequestLine("GET /?name={name}")
    void queryMapWithQueryParams(
        @Param("name") String name, @QueryMap Map<String, Object> queryMap);

    @RequestLine("GET /?trim={trim}")
    void encodedQueryParam(@Param(value = "trim") String trim);

    @RequestLine("GET /")
    void queryMapPojo(@QueryMap CustomPojo object);

    @RequestLine("GET /")
    void queryMapPropertyPojo(@QueryMap PropertyPojo object);

    @RequestLine("GET /")
    void queryMapPropertyInheritenceWithBeanMapEncoder(
        @QueryMap(mapEncoder = MapEncoder.BEAN) ChildPojo object);

    @RequestLine("GET /")
    void queryMapPropertyInheritence(@QueryMap ChildPojo object);

    @RequestLine("GET /owners{;owners}")
    void matrixParameters(@Param("owners") List<String> owners);

    @RequestLine("GET /settings{;props}")
    void matrixParametersWithMap(@Param("props") Map<String, Object> owners);

    @RequestLine("GET /settings")
    @Headers("Custom: {complex}")
    void supportComplexHttpHeaders(@Param("complex") String complex);

    @FeignIgnore
    String ignore();

    @RequestLine("GET /")
    void getWithVoidResponse();

    @RequestLine("GET /")
    InputStream getWithCloseableResponse();

    class ClockToMillis implements Param.Expander {

      @Override
      public String expand(Object value) {
        return String.valueOf(((Clock) value).millis());
      }
    }
  }

  class HeaderMapUserObject {
    @Param("name1")
    private String name;

    @Param("grade1")
    private String grade;

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    public String getGrade() {
      return grade;
    }

    public void setGrade(String grade) {
      this.grade = grade;
    }
  }

  class TestInterfaceException extends Exception {

    TestInterfaceException(String message) {
      super(message);
    }
  }

  interface OtherTestInterface {

    @RequestLine("POST /")
    String post();

    @RequestLine("POST /")
    byte[] binaryResponseBody();

    @RequestLine("POST /")
    void binaryRequestBody(byte[] contents);
  }

  static class ForwardedForInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
      template.header("X-Forwarded-For", "origin.host.com");
    }
  }

  static class UserAgentInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
      template.header("User-Agent", "Feign");
    }
  }

  static class IllegalArgumentExceptionOn400 extends DefaultErrorDecoder {

    @Override
    public Exception decode(String methodKey, Response response) {
      if (response.status() == 400) {
        return new IllegalArgumentException("bad zone name");
      }
      return super.decode(methodKey, response);
    }
  }

  static class IllegalArgumentExceptionOn404 extends DefaultErrorDecoder {

    @Override
    public Exception decode(String methodKey, Response response) {
      if (response.status() == 404) {
        return new IllegalArgumentException("bad zone name");
      }
      return super.decode(methodKey, response);
    }
  }

  static final class TestInterfaceBuilder {

    private final Feign.Builder delegate =
        new Feign.Builder()
            .decoder(new DefaultDecoder())
            .encoder((object, _, template) -> {
              if (object instanceof Map) {
                template.body(Request.Body.of(new Gson().toJson(object)));
              } else {
                template.body(Request.Body.of(object.toString()));
              }
            });

    TestInterfaceBuilder requestInterceptor(RequestInterceptor requestInterceptor) {
      delegate.requestInterceptor(requestInterceptor);
      return this;
    }

    TestInterfaceBuilder responseInterceptor(ResponseInterceptor responseInterceptor) {
      delegate.responseInterceptor(responseInterceptor);
      return this;
    }

    TestInterfaceBuilder responseInterceptors(Iterable<ResponseInterceptor> responseInterceptors) {
      delegate.responseInterceptors(responseInterceptors);
      return this;
    }

    TestInterfaceBuilder encoder(Encoder encoder) {
      delegate.encoder(encoder);
      return this;
    }

    TestInterfaceBuilder decoder(Decoder decoder) {
      delegate.decoder(decoder);
      return this;
    }

    TestInterfaceBuilder errorDecoder(ErrorDecoder errorDecoder) {
      delegate.errorDecoder(errorDecoder);
      return this;
    }

    TestInterfaceBuilder dismiss404() {
      delegate.dismiss404();
      return this;
    }

    TestInterfaceBuilder decodeVoid() {
      delegate.decodeVoid();
      return this;
    }

    TestInterfaceBuilder doNotCloseAfterDecode() {
      delegate.doNotCloseAfterDecode();
      return this;
    }

    TestInterfaceBuilder queryMapEncoder(QueryMapEncoder queryMapEncoder) {
      delegate.queryMapEncoder(queryMapEncoder);
      return this;
    }

    TestInterface target(String url) {
      return delegate.target(TestInterface.class, url);
    }
  }

  class ErrorInterceptor implements ResponseInterceptor {
    @Override
    public Object intercept(InvocationContext invocationContext, Chain chain) throws Exception {
      Response response = invocationContext.response();
      if (300 <= response.status()) {
        if (String.class.equals(invocationContext.returnType())) {
          String body = Util.toString(response.body().asReader(Util.UTF_8));
          response.close();
          return body;
        }
      }
      return chain.next(invocationContext);
    }
  }

  class BodyCapturingResponseInterceptor implements ResponseInterceptor {
    private final AtomicReference<Response.Body> responseBodyRef = new AtomicReference<>();

    @Override
    public Object intercept(InvocationContext invocationContext, Chain chain) throws Exception {
      responseBodyRef.set(invocationContext.response().body());
      return chain.next(invocationContext);
    }

    public Response.Body getResponseBody() {
      return responseBodyRef.get();
    }

    public boolean isResponseBodyClosed() {
      try {
        getResponseBody().asInputStream().read();
        return false;
      } catch (IOException e) {
        // Note: we are unhappy about doing a text check on the exception message, but there is no
        // dedicated exception in the JRE for "stream closed".
        if (!e.getMessage().contains("closed"))
          throw new RuntimeException(
              "Unexpected exception message during body closed check (expected message to contain 'closed')",
              e);
        return true;
      }
    }
  }

  class TestClock extends Clock {

    private long millis;

    public TestClock(long millis) {
      this.millis = millis;
    }

    @Override
    public ZoneId getZone() {
      throw new UnsupportedOperationException("This operation is not supported.");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis);
    }
  }

  @BeforeEach
  void setUp() throws IOException {
    server.start();
  }

  @AfterEach
  void afterEachTest() throws IOException {
    server.close();
  }
}
