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

import static feign.ExceptionPropagationPolicy.UNWRAP;
import static feign.Util.UTF_8;
import static feign.assertj.MockWebServerAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatExceptionOfType;
import static org.assertj.core.data.MapEntry.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import feign.Feign.ResponseMappingDecoder;
import feign.Request.HttpMethod;
import feign.Target.HardCodedTarget;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import feign.codec.DefaultDecoder;
import feign.codec.DefaultEncoder;
import feign.codec.DefaultErrorDecoder;
import feign.codec.EncodeException;
import feign.codec.Encoder;
import feign.codec.ErrorDecoder;
import feign.codec.StringDecoder;
import feign.querymap.BeanQueryMapEncoder;
import feign.querymap.FieldQueryMapEncoder;
import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URI;
import java.time.Clock;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

public class AsyncFeignTest {

  private static final Long NON_RETRYABLE = null;
  public final MockWebServer server = new MockWebServer();

  @Test
  void iterableQueryParams() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    api.queryParams("user", Arrays.asList("apple", "pear"));

    assertThat(server.takeRequest()).hasPath("/?1=user&2=apple&2=pear");
  }

  @Test
  void postTemplateParamsResolve() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    api.login("netflix", "denominator", "password");

    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\": \"netflix\", \"user_name\": \"denominator\", \"password\":"
                + " \"password\"}");
  }

  @Test
  void usesProvidedExecutorService() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    ExecutorService executorService = spy(Executors.newCachedThreadPool());
    try {
      TestInterfaceAsync api =
          AsyncFeign.<Void>builder()
              .decoder(new DefaultDecoder())
              .executorService(executorService)
              .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

      String result = api.post().join();

      assertThat(result).isEqualTo("foo");
      verify(executorService, atLeastOnce()).submit(any(Runnable.class));
    } finally {
      executorService.shutdownNow();
    }
  }

  @Test
  void defaultExecutorServiceStillExecutesRequests() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        AsyncFeign.<Void>builder()
            .decoder(new DefaultDecoder())
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    assertThat(api.post().join()).isEqualTo("foo");
  }

  @Test
  void postFormParams() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.form("netflix", "denominator", "password");

    assertThat(server.takeRequest())
        .hasBody(
            "{\"customer_name\":\"netflix\",\"user_name\":\"denominator\",\"password\":\"password\"}");

    checkCFCompletedSoon(cf);
  }

  @Test
  void postBodyParam() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.body(Arrays.asList("netflix", "denominator", "password"));

    assertThat(server.takeRequest())
        .hasHeaders(entry("Content-Length", Collections.singletonList("32")))
        .hasBody("[netflix, denominator, password]");

    checkCFCompletedSoon(cf);
  }

  /**
   * The type of a parameter value may not be the desired type to encode as. Prefer the interface
   * type.
   */
  @Test
  void bodyTypeCorrespondsWithParameterType() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    final AtomicReference<Type> encodedType = new AtomicReference<>();
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .encoder(
                new DefaultEncoder() {
                  @Override
                  public void encode(Object object, Type bodyType, RequestTemplate template) {
                    encodedType.set(bodyType);
                  }
                })
            .target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.body(Arrays.asList("netflix", "denominator", "password"));

    server.takeRequest();

    assertThat(encodedType.get()).isEqualTo(new TypeToken<List<String>>() {}.getType());

    checkCFCompletedSoon(cf);
  }

  @Test
  void postGZIPEncodedBodyParam() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.gzipBody(Arrays.asList("netflix", "denominator", "password"));

    assertThat(server.takeRequest())
        .hasNoHeaderNamed("Content-Length")
        .hasGzippedBody("[netflix, denominator, password]".getBytes(UTF_8));

    checkCFCompletedSoon(cf);
  }

  @Test
  void postDeflateEncodedBodyParam() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.deflateBody(Arrays.asList("netflix", "denominator", "password"));

    assertThat(server.takeRequest())
        .hasNoHeaderNamed("Content-Length")
        .hasDeflatedBody("[netflix, denominator, password]".getBytes(UTF_8));

    checkCFCompletedSoon(cf);
  }

  @Test
  void singleInterceptor() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .requestInterceptor(new ForwardedForInterceptor())
            .target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.post();

    assertThat(server.takeRequest())
        .hasHeaders(entry("X-Forwarded-For", Collections.singletonList("origin.host.com")));

    checkCFCompletedSoon(cf);
  }

  @Test
  void multipleInterceptor() throws Exception {
    server.enqueue(new MockResponse().setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .requestInterceptor(new ForwardedForInterceptor())
            .requestInterceptor(new UserAgentInterceptor())
            .target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.post();

    assertThat(server.takeRequest())
        .hasHeaders(
            entry("X-Forwarded-For", Collections.singletonList("origin.host.com")),
            entry("User-Agent", Collections.singletonList("Feign")));

    checkCFCompletedSoon(cf);
  }

  @Test
  void customExpander() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.expand(new TestClock(1234l) {});

    assertThat(server.takeRequest()).hasPath("/?clock=1234");

    checkCFCompletedSoon(cf);
  }

  @Test
  void customExpanderListParam() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf =
        api.expandList(Arrays.asList(new TestClock(1234l), new TestClock(12345l)));

    assertThat(server.takeRequest()).hasPath("/?clock=1234&clock=12345");

    checkCFCompletedSoon(cf);
  }

  @Test
  void customExpanderNullParam() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.expandList(Arrays.asList(new TestClock(1234l), null));

    assertThat(server.takeRequest()).hasPath("/?clock=1234");

    checkCFCompletedSoon(cf);
  }

  @Test
  void headerMap() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Content-Type", "myContent");
    headerMap.put("Custom-Header", "fooValue");
    CompletableFuture<?> cf = api.headerMap(headerMap);

    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Content-Type", Arrays.asList("myContent")),
            entry("Custom-Header", Arrays.asList("fooValue")));

    checkCFCompletedSoon(cf);
  }

  @Test
  void headerMapWithHeaderAnnotations() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> headerMap = new LinkedHashMap<>();
    headerMap.put("Custom-Header", "fooValue");
    api.headerMapWithHeaderAnnotations(headerMap);

    // header map should be additive for headers provided by annotations
    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Content-Encoding", Arrays.asList("deflate")),
            entry("Custom-Header", Arrays.asList("fooValue")));

    server.enqueue(new MockResponse());
    headerMap.put("Content-Encoding", "overrideFromMap");

    CompletableFuture<?> cf = api.headerMapWithHeaderAnnotations(headerMap);

    /*
     * @HeaderMap map values no longer override @Header parameters. This caused confusion as it is
     * valid to have more than one value for a header.
     */
    assertThat(server.takeRequest())
        .hasHeaders(
            entry("Content-Encoding", Arrays.asList("deflate", "overrideFromMap")),
            entry("Custom-Header", Arrays.asList("fooValue")));

    checkCFCompletedSoon(cf);
  }

  @Test
  void queryMap() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", "alice");
    queryMap.put("fooKey", "fooValue");
    CompletableFuture<?> cf = api.queryMap(queryMap);

    assertThat(server.takeRequest()).hasPath("/?name=alice&fooKey=fooValue");

    checkCFCompletedSoon(cf);
  }

  @Test
  void queryMapIterableValuesExpanded() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", Arrays.asList("Alice", "Bob"));
    queryMap.put("fooKey", "fooValue");
    queryMap.put("emptyListKey", new ArrayList<>());
    queryMap.put("emptyStringKey", ""); // empty values are ignored.
    CompletableFuture<?> cf = api.queryMap(queryMap);

    assertThat(server.takeRequest())
        .hasPath("/?name=Alice&name=Bob&fooKey=fooValue&emptyStringKey");

    checkCFCompletedSoon(cf);
  }

  @Test
  void queryMapWithQueryParams() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse());
    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("fooKey", "fooValue");
    api.queryMapWithQueryParams("alice", queryMap);
    // query map should be expanded after built-in parameters
    assertThat(server.takeRequest()).hasPath("/?name=alice&fooKey=fooValue");

    server.enqueue(new MockResponse());
    queryMap = new LinkedHashMap<>();
    queryMap.put("name", "bob");
    api.queryMapWithQueryParams("alice", queryMap);
    // queries are additive
    assertThat(server.takeRequest()).hasPath("/?name=alice&name=bob");

    server.enqueue(new MockResponse());
    queryMap = new LinkedHashMap<>();
    queryMap.put("name", null);
    api.queryMapWithQueryParams("alice", queryMap);
    // null value for a query map key removes query parameter
    assertThat(server.takeRequest()).hasPath("/?name=alice");
  }

  @Test
  void queryMapValueStartingWithBrace() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    server.enqueue(new MockResponse());
    Map<String, Object> queryMap = new LinkedHashMap<>();
    queryMap.put("name", "{alice");
    api.queryMap(queryMap);
    assertThat(server.takeRequest()).hasPath("/?name=%7Balice");

    server.enqueue(new MockResponse());
    queryMap = new LinkedHashMap<>();
    queryMap.put("{name", "alice");
    api.queryMap(queryMap);
    assertThat(server.takeRequest()).hasPath("/?%7Bname=alice");

    server.enqueue(new MockResponse());
    queryMap = new LinkedHashMap<>();
    queryMap.put("name", "%7Balice");
    api.queryMapEncoded(queryMap);
    assertThat(server.takeRequest()).hasPath("/?name=%7Balice");

    server.enqueue(new MockResponse());
    queryMap = new LinkedHashMap<>();
    queryMap.put("%7Bname", "%7Balice");
    api.queryMapEncoded(queryMap);
    assertThat(server.takeRequest()).hasPath("/?%7Bname=%7Balice");
  }

  @Test
  void queryMapPojoWithFullParams() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CustomPojo customPojo = new CustomPojo("Name", 3);

    server.enqueue(new MockResponse());
    CompletableFuture<?> cf = api.queryMapPojo(customPojo);
    assertThat(server.takeRequest()).hasQueryParams(Arrays.asList("name=Name", "number=3"));
    checkCFCompletedSoon(cf);
  }

  @Test
  void queryMapPojoWithPartialParams() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CustomPojo customPojo = new CustomPojo("Name", null);

    server.enqueue(new MockResponse());
    CompletableFuture<?> cf = api.queryMapPojo(customPojo);
    assertThat(server.takeRequest()).hasPath("/?name=Name");

    checkCFCompletedSoon(cf);
  }

  @Test
  void queryMapPojoWithEmptyParams() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CustomPojo customPojo = new CustomPojo(null, null);

    server.enqueue(new MockResponse());
    api.queryMapPojo(customPojo);
    assertThat(server.takeRequest()).hasPath("/");
  }

  @Test
  void configKeyFormatsAsExpected() throws Exception {
    assertThat(
            Feign.configKey(
                TestInterfaceAsync.class, TestInterfaceAsync.class.getDeclaredMethod("post")))
        .isEqualTo("TestInterfaceAsync#post()");
    assertThat(
            Feign.configKey(
                TestInterfaceAsync.class,
                TestInterfaceAsync.class.getDeclaredMethod(
                    "uriParam", String.class, URI.class, String.class)))
        .isEqualTo("TestInterfaceAsync#uriParam(String,URI,String)");
  }

  @Test
  void configKeyUsesChildType() throws Exception {
    assertThat(Feign.configKey(List.class, Iterable.class.getDeclaredMethod("iterator")))
        .isEqualTo("List#iterator()");
  }

  private <T> T unwrap(CompletableFuture<T> cf) throws Throwable {
    try {
      return cf.get(1, TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      throw e.getCause();
    }
  }

  @Test
  void canOverrideErrorDecoder() throws Throwable {
    server.enqueue(new MockResponse().setResponseCode(400).setBody("foo"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .errorDecoder(new IllegalArgumentExceptionOn400())
            .target("http://localhost:" + server.getPort());

    Throwable exception = assertThrows(IllegalArgumentException.class, () -> unwrap(api.post()));
    assertThat(exception.getMessage()).contains("bad zone name");
  }

  @Test
  void overrideTypeSpecificDecoder() throws Throwable {
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .decoder((_, _) -> "fail")
            .target("http://localhost:" + server.getPort());

    assertThat(unwrap(api.post())).isEqualTo("fail");
  }

  /** when you must parse a 2xx status to determine if the operation succeeded or not. */
  @Test
  void retryableExceptionInDecoder() throws Exception {
    server.enqueue(new MockResponse().setBody("retry!"));
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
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

    assertThat(api.post().get()).isEqualTo("success!");
    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void doesntRetryAfterResponseIsSent() throws Throwable {
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .decoder((_, _) -> {
              throw new IOException("timeout");
            })
            .target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.post();
    server.takeRequest();
    Throwable exception = assertThrows(FeignException.class, () -> unwrap(cf));
    assertThat(exception.getMessage()).contains("timeout reading POST http://");
  }

  @Test
  void throwsFeignExceptionIncludingBody() throws Throwable {
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        AsyncFeign.builder()
            .decoder((_, _) -> {
              throw new IOException("timeout");
            })
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.body("Request body");
    server.takeRequest();
    try {
      unwrap(cf);
    } catch (FeignException e) {
      assertThat(e.getMessage())
          .contains("timeout reading POST http://localhost:" + server.getPort() + "/");
      // After #2618 the FeignException carries the response body, not the request body.
      assertThat(e.contentUTF8()).isEqualTo("success!");
      return;
    }
    fail("");
  }

  @Test
  void throwsFeignExceptionWithoutBody() {
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        AsyncFeign.builder()
            .decoder((_, _) -> {
              throw new IOException("timeout");
            })
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    try {
      api.noContent();
    } catch (FeignException e) {
      assertThat(e.getMessage())
          .isEqualTo("timeout reading POST http://localhost:" + server.getPort() + "/");
      assertThat(e.contentUTF8()).isEqualTo("");
    }
  }

  @Test
  void ensureRetryerClonesItself() throws Throwable {
    server.enqueue(new MockResponse().setResponseCode(503).setBody("foo 1"));
    server.enqueue(new MockResponse().setResponseCode(200).setBody("foo 2"));
    server.enqueue(new MockResponse().setResponseCode(503).setBody("foo 3"));
    server.enqueue(new MockResponse().setResponseCode(200).setBody("foo 4"));

    MockRetryer retryer = new MockRetryer();

    TestInterfaceAsync api =
        AsyncFeign.builder()
            .retryer(retryer)
            .errorDecoder((_, response) ->
                new RetryableException(
                    response.status(),
                    "play it again sam!",
                    HttpMethod.POST,
                    NON_RETRYABLE,
                    response.request()))
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    unwrap(api.post());
    unwrap(api.post()); // if retryer instance was reused, this statement will throw an exception
    assertThat(server.getRequestCount()).isEqualTo(4);
  }

  @Test
  void throwsOriginalExceptionAfterFailedRetries() throws Throwable {
    server.enqueue(new MockResponse().setResponseCode(503).setBody("foo 1"));
    server.enqueue(new MockResponse().setResponseCode(503).setBody("foo 2"));

    final String message = "the innerest";

    TestInterfaceAsync api =
        AsyncFeign.builder()
            .exceptionPropagationPolicy(UNWRAP)
            .retryer(new DefaultRetryer(1, 1, 2))
            .errorDecoder((_, response) ->
                new RetryableException(
                    response.status(),
                    "play it again sam!",
                    HttpMethod.POST,
                    new TestInterfaceException(message),
                    NON_RETRYABLE,
                    response.request()))
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    Throwable exception = assertThrows(TestInterfaceException.class, () -> unwrap(api.post()));
    assertThat(exception.getMessage()).contains(message);
  }

  @Test
  void throwsRetryableExceptionIfNoUnderlyingCause() throws Throwable {
    server.enqueue(new MockResponse().setResponseCode(503).setBody("foo 1"));
    server.enqueue(new MockResponse().setResponseCode(503).setBody("foo 2"));

    String message = "play it again sam!";

    TestInterfaceAsync api =
        AsyncFeign.builder()
            .exceptionPropagationPolicy(UNWRAP)
            .retryer(new DefaultRetryer(1, 1, 2))
            .errorDecoder((_, response) ->
                new RetryableException(
                    response.status(), message, HttpMethod.POST, NON_RETRYABLE, response.request()))
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    Throwable exception = assertThrows(RetryableException.class, () -> unwrap(api.post()));
    assertThat(exception.getMessage()).contains(message);
  }

  @Test
  void interceptorFailureOnRetryCompletesTheFuture() throws Throwable {
    IllegalStateException failure = new IllegalStateException("no token");
    AtomicInteger attempts = new AtomicInteger();

    TestInterfaceAsync api =
        AsyncFeign.<Void>builder()
            .client((_, _, _) -> CompletableFuture.failedFuture(new IOException("first attempt")))
            .retryer(new DefaultRetryer(1, 1, 3))
            .requestInterceptor(_ -> {
              if (attempts.incrementAndGet() == 2) {
                throw failure;
              }
            })
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    assertThat(api.post())
        .failsWithin(5, TimeUnit.SECONDS)
        .withThrowableOfType(ExecutionException.class)
        .withCause(failure);
  }

  @Test
  void retryerFailureCompletesTheFuture() throws Throwable {
    IllegalStateException failure = new IllegalStateException("broken retryer");
    Retryer retryer =
        new DefaultRetryer() {
          @Override
          public void continueOrPropagate(RetryableException e) {
            throw failure;
          }

          @Override
          public Retryer clone() {
            return this;
          }
        };

    TestInterfaceAsync api =
        AsyncFeign.<Void>builder()
            .client((_, _, _) -> CompletableFuture.failedFuture(new IOException("first attempt")))
            .retryer(retryer)
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    assertThat(api.post())
        .failsWithin(5, TimeUnit.SECONDS)
        .withThrowableOfType(ExecutionException.class)
        .withCause(failure);
  }

  @SuppressWarnings("deprecation")
  @Test
  void whenReturnTypeIsResponseNoErrorHandling() throws Throwable {
    Map<String, Collection<String>> headers = new LinkedHashMap<>();
    headers.put("Location", Arrays.asList("http://bar.com"));
    final Response response =
        Response.builder()
            .status(302)
            .reason("Found")
            .headers(headers)
            .request(Request.create(HttpMethod.GET, "/", Collections.emptyMap(), null, Util.UTF_8))
            .body(new byte[0])
            .build();

    ExecutorService execs = Executors.newSingleThreadExecutor();

    // fake client as Client.Default follows redirects.
    TestInterfaceAsync api =
        AsyncFeign.<Void>builder()
            .client(new DefaultAsyncClient<>((_, _) -> response, execs))
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    assertThat(unwrap(api.response()).headers())
        .hasEntrySatisfying(
            "Location",
            value -> {
              assertThat(value).contains("http://bar.com");
            });

    execs.shutdown();
  }

  /**
   * A request that never leaves the JVM: every {@link Client} used below ignores it, so no
   * connection is attempted and no server needs to be running.
   */
  private static Request unusedRequest() {
    return Request.create(
        HttpMethod.GET, "http://localhost/", Collections.emptyMap(), null, Util.UTF_8);
  }

  /**
   * The default async adapter must complete the future for any throwable the sync {@link Client}
   * escapes with, not only {@link Exception}s. A JVM {@link Error} (here a plain AssertionError,
   * not a real {@code OutOfMemoryError}) currently escapes the {@code catch (Exception)} in {@link
   * DefaultAsyncClient} and is stored only in the future task returned by the executor, which
   * nobody reads, so the future handed back to the caller is never completed. The bounded {@code
   * get(1, TimeUnit.SECONDS)} keeps this deterministic: before the fix this test fails with {@link
   * java.util.concurrent.TimeoutException} instead of hanging the build.
   */
  @Test
  void defaultAsyncClientCompletesExceptionallyOnNonExceptionThrowable() throws Exception {
    final AssertionError failure = new AssertionError("client failed");
    final ExecutorService execs = Executors.newSingleThreadExecutor();
    try {
      final AsyncClient<Void> client =
          new DefaultAsyncClient<Void>(
              (request, options) -> {
                throw failure;
              },
              execs);

      final CompletableFuture<Response> future =
          client.execute(unusedRequest(), new Request.Options(), Optional.empty());

      final ExecutionException thrown =
          assertThrows(ExecutionException.class, () -> future.get(1, TimeUnit.SECONDS));
      assertThat(thrown.getCause()).isSameAs(failure);
    } finally {
      execs.shutdownNow();
    }
  }

  /**
   * Same expectation through the public {@link AsyncFeign} proxy and {@link TestInterfaceAsync}.
   */
  @Test
  void asyncFeignCompletesExceptionallyOnNonExceptionThrowable() throws Exception {
    final AssertionError failure = new AssertionError("client failed");
    final ExecutorService execs = Executors.newSingleThreadExecutor();
    try {
      final TestInterfaceAsync api =
          AsyncFeign.<Void>builder()
              .client(
                  new DefaultAsyncClient<Void>(
                      (request, options) -> {
                        throw failure;
                      },
                      execs))
              .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

      final ExecutionException thrown =
          assertThrows(ExecutionException.class, () -> api.post().get(1, TimeUnit.SECONDS));
      assertThat(thrown.getCause()).isSameAs(failure);
    } finally {
      execs.shutdownNow();
    }
  }

  /** Control: the already-working {@code Exception} half of the adapter catch must not change. */
  @Test
  void defaultAsyncClientCompletesExceptionallyOnRuntimeException() throws Exception {
    final IllegalStateException failure = new IllegalStateException("client failed");
    final ExecutorService execs = Executors.newSingleThreadExecutor();
    try {
      final AsyncClient<Void> client =
          new DefaultAsyncClient<Void>(
              (request, options) -> {
                throw failure;
              },
              execs);

      final CompletableFuture<Response> future =
          client.execute(unusedRequest(), new Request.Options(), Optional.empty());

      final ExecutionException thrown =
          assertThrows(ExecutionException.class, () -> future.get(1, TimeUnit.SECONDS));
      assertThat(thrown.getCause()).isSameAs(failure);
    } finally {
      execs.shutdownNow();
    }
  }

  /** Control: a checked {@link IOException} keeps completing the future exceptionally as before. */
  @Test
  void defaultAsyncClientCompletesExceptionallyOnIOException() throws Exception {
    final IOException failure = new IOException("client failed");
    final ExecutorService execs = Executors.newSingleThreadExecutor();
    try {
      final AsyncClient<Void> client =
          new DefaultAsyncClient<Void>(
              (request, options) -> {
                throw failure;
              },
              execs);

      final CompletableFuture<Response> future =
          client.execute(unusedRequest(), new Request.Options(), Optional.empty());

      final ExecutionException thrown =
          assertThrows(ExecutionException.class, () -> future.get(1, TimeUnit.SECONDS));
      assertThat(thrown.getCause()).isSameAs(failure);
    } finally {
      execs.shutdownNow();
    }
  }

  /** Control: the happy path still hands the client's response straight back through the future. */
  @Test
  void defaultAsyncClientCompletesWithTheClientResponse() throws Exception {
    final Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .request(unusedRequest())
            .body(new byte[0])
            .build();
    final ExecutorService execs = Executors.newSingleThreadExecutor();
    try {
      final AsyncClient<Void> client =
          new DefaultAsyncClient<Void>((request, options) -> response, execs);

      final CompletableFuture<Response> future =
          client.execute(unusedRequest(), new Request.Options(), Optional.empty());

      assertThat(future.get(1, TimeUnit.SECONDS)).isSameAs(response);
    } finally {
      execs.shutdownNow();
    }
  }

  @Disabled("FIXME random test failures when building on ubuntu, need to investigate further")
  // @ParameterizedTest
  // @ValueSource(ints = {1, 5, 10, 100, 1000})
  public void cancelRetry(final int expectedTryCount) throws Throwable {
    // Arrange
    final CompletableFuture<Boolean> maximumTryCompleted = new CompletableFuture<>();
    final AtomicInteger actualTryCount = new AtomicInteger();
    final AtomicBoolean isCancelled = new AtomicBoolean(true);

    final int RUNNING_TIME_MILLIS = 100;
    final ExecutorService execs = Executors.newSingleThreadExecutor();
    final AsyncClient<Void> clientMock =
        (_, _, _) ->
            CompletableFuture.supplyAsync(
                () -> {
                  final int tryCount = actualTryCount.addAndGet(1);
                  if (tryCount < expectedTryCount) {
                    throw new CompletionException(new IOException());
                  }

                  if (tryCount > expectedTryCount) {
                    isCancelled.set(false);
                    throw new CompletionException(new IOException());
                  }

                  maximumTryCompleted.complete(true);
                  try {
                    Thread.sleep(RUNNING_TIME_MILLIS);
                    throw new IOException();
                  } catch (Throwable e) {
                    throw new CompletionException(e);
                  }
                },
                execs);
    final TestInterfaceAsync sut =
        AsyncFeign.<Void>builder()
            .client(clientMock)
            .retryer(new DefaultRetryer(0, Long.MAX_VALUE, expectedTryCount * 2))
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    // Act
    final CompletableFuture<String> actual = sut.post();
    maximumTryCompleted.join();
    actual.cancel(true);
    Thread.sleep(RUNNING_TIME_MILLIS * 5);

    // Assert
    assertThat(actualTryCount.get()).isEqualTo(expectedTryCount);
    assertThat(isCancelled.get()).isTrue();
    execs.shutdown();
  }

  private static class MockRetryer implements Retryer {

    boolean tripped;

    @Override
    public void continueOrPropagate(RetryableException e) {
      if (tripped) {
        throw new RuntimeException("retryer instance should never be reused");
      }
      tripped = true;
      return;
    }

    @Override
    public Retryer clone() {
      return new MockRetryer();
    }
  }

  @Test
  void okIfDecodeRootCauseHasNoMessage() throws Throwable {
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .decoder((_, _) -> {
              throw new RuntimeException();
            })
            .target("http://localhost:" + server.getPort());

    assertThrows(DecodeException.class, () -> unwrap(api.post()));
  }

  @Test
  void decodingExceptionGetWrappedInDismiss404Mode() throws Throwable {
    server.enqueue(new MockResponse().setResponseCode(404));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .dismiss404()
            .decoder((response, _) -> {
              assertEquals(404, response.status());
              throw new NoSuchElementException();
            })
            .target("http://localhost:" + server.getPort());

    DecodeException exception = assertThrows(DecodeException.class, () -> unwrap(api.post()));
    assertThat(exception).hasCauseInstanceOf(NoSuchElementException.class);
  }

  @Test
  void decodingDoesNotSwallow404ErrorsInDismiss404Mode() throws Throwable {
    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> {
          server.enqueue(new MockResponse().setResponseCode(404));

          TestInterfaceAsync api =
              new TestInterfaceAsyncBuilder()
                  .dismiss404()
                  .errorDecoder(new IllegalArgumentExceptionOn404())
                  .target("http://localhost:" + server.getPort());

          CompletableFuture<Void> cf = api.queryMap(Collections.<String, Object>emptyMap());
          server.takeRequest();
          unwrap(cf);
        });
  }

  @Test
  void okIfEncodeRootCauseHasNoMessage() throws Throwable {
    server.enqueue(new MockResponse().setBody("success!"));

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .encoder((_, _, _) -> {
              throw new RuntimeException();
            })
            .target("http://localhost:" + server.getPort());

    assertThrows(EncodeException.class, () -> unwrap(api.body(Arrays.asList("foo"))));
  }

  @Test
  void equalsHashCodeAndToStringWork() {
    Target<TestInterfaceAsync> t1 =
        new HardCodedTarget<>(TestInterfaceAsync.class, "http://localhost:8080");
    Target<TestInterfaceAsync> t2 =
        new HardCodedTarget<>(TestInterfaceAsync.class, "http://localhost:8888");
    Target<OtherTestInterfaceAsync> t3 =
        new HardCodedTarget<>(OtherTestInterfaceAsync.class, "http://localhost:8080");
    TestInterfaceAsync i1 = AsyncFeign.builder().target(t1);
    TestInterfaceAsync i2 = AsyncFeign.builder().target(t1);
    TestInterfaceAsync i3 = AsyncFeign.builder().target(t2);
    OtherTestInterfaceAsync i4 = AsyncFeign.builder().target(t3);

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

    assertThat(t1.hashCode()).isEqualTo(i1.hashCode());

    assertThat(t1.toString()).isEqualTo(i1.toString());
  }

  @SuppressWarnings("resource")
  @Test
  void decodeLogicSupportsByteArray() throws Throwable {
    byte[] expectedResponse = {12, 34, 56};
    server.enqueue(new MockResponse().setBody(new Buffer().write(expectedResponse)));

    OtherTestInterfaceAsync api =
        AsyncFeign.builder()
            .target(OtherTestInterfaceAsync.class, "http://localhost:" + server.getPort());

    assertThat(unwrap(api.binaryResponseBody())).containsExactly(expectedResponse);
  }

  @Test
  void encodeLogicSupportsByteArray() throws Exception {
    byte[] expectedRequest = {12, 34, 56};
    server.enqueue(new MockResponse());

    OtherTestInterfaceAsync api =
        AsyncFeign.builder()
            .target(OtherTestInterfaceAsync.class, "http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.binaryRequestBody(expectedRequest);

    assertThat(server.takeRequest()).hasBody(expectedRequest);

    checkCFCompletedSoon(cf);
  }

  @Test
  void encodedQueryParam() throws Exception {
    server.enqueue(new MockResponse());

    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder().target("http://localhost:" + server.getPort());

    CompletableFuture<?> cf = api.encodedQueryParam("5.2FSi+");

    assertThat(server.takeRequest()).hasPath("/?trim=5.2FSi%2B");

    checkCFCompletedSoon(cf);
  }

  private void checkCFCompletedSoon(CompletableFuture<?> cf) {
    try {
      unwrap(cf);
    } catch (RuntimeException e) {
      throw e;
    } catch (Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Test
  void responseMapperIsAppliedBeforeDelegate() throws IOException {
    ResponseMappingDecoder decoder =
        new ResponseMappingDecoder(upperCaseResponseMapper(), new StringDecoder());
    String output = (String) decoder.decode(responseWithText("response"), String.class);

    assertThat(output).isEqualTo("RESPONSE");
  }

  private ResponseMapper upperCaseResponseMapper() {
    return (response, _) -> {
      try {
        return response.toBuilder()
            .body(Util.toString(response.body().asReader()).toUpperCase().getBytes())
            .build();
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    };
  }

  @SuppressWarnings("deprecation")
  private Response responseWithText(String text) {
    return Response.builder()
        .body(text, Util.UTF_8)
        .status(200)
        .request(Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, Util.UTF_8))
        .headers(new HashMap<>())
        .build();
  }

  @Test
  void mapAndDecodeExecutesMapFunction() throws Throwable {
    server.enqueue(new MockResponse().setBody("response!"));

    TestInterfaceAsync api =
        AsyncFeign.builder()
            .mapAndDecode(upperCaseResponseMapper(), new StringDecoder())
            .target(TestInterfaceAsync.class, "http://localhost:" + server.getPort());

    assertThat(unwrap(api.post())).isEqualTo("RESPONSE!");
  }

  @Test
  void beanQueryMapEncoderWithPrivateGetterIgnored() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .queryMapEndcoder(new BeanQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    PropertyPojo.ChildPojoClass propertyPojo = new PropertyPojo.ChildPojoClass();
    propertyPojo.setPrivateGetterProperty("privateGetterProperty");
    propertyPojo.setName("Name");
    propertyPojo.setNumber(1);

    server.enqueue(new MockResponse());
    CompletableFuture<?> cf = api.queryMapPropertyPojo(propertyPojo);
    assertThat(server.takeRequest()).hasQueryParams(Arrays.asList("name=Name", "number=1"));
    checkCFCompletedSoon(cf);
  }

  @Test
  void queryMap_with_child_pojo() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .queryMapEndcoder(new FieldQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    ChildPojo childPojo = new ChildPojo();
    childPojo.setChildPrivateProperty("first");
    childPojo.setParentProtectedProperty("second");
    childPojo.setParentPublicProperty("third");

    server.enqueue(new MockResponse());
    CompletableFuture<?> cf = api.queryMapPropertyInheritence(childPojo);
    assertThat(server.takeRequest())
        .hasQueryParams(
            "parentPublicProperty=third",
            "parentProtectedProperty=second",
            "childPrivateProperty=first");
    checkCFCompletedSoon(cf);
  }

  @Test
  void beanQueryMapEncoderWithNullValueIgnored() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .queryMapEndcoder(new BeanQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    PropertyPojo.ChildPojoClass propertyPojo = new PropertyPojo.ChildPojoClass();
    propertyPojo.setName(null);
    propertyPojo.setNumber(1);

    server.enqueue(new MockResponse());
    CompletableFuture<?> cf = api.queryMapPropertyPojo(propertyPojo);

    assertThat(server.takeRequest()).hasQueryParams("number=1");

    checkCFCompletedSoon(cf);
  }

  @Test
  void beanQueryMapEncoderWithEmptyParams() throws Exception {
    TestInterfaceAsync api =
        new TestInterfaceAsyncBuilder()
            .queryMapEndcoder(new BeanQueryMapEncoder())
            .target("http://localhost:" + server.getPort());

    PropertyPojo.ChildPojoClass propertyPojo = new PropertyPojo.ChildPojoClass();

    server.enqueue(new MockResponse());
    CompletableFuture<?> cf = api.queryMapPropertyPojo(propertyPojo);
    assertThat(server.takeRequest()).hasQueryParams("/");

    checkCFCompletedSoon(cf);
  }

  interface TestInterfaceAsync {

    @RequestLine("POST /")
    CompletableFuture<Response> response();

    @RequestLine("POST /")
    CompletableFuture<String> post() throws TestInterfaceException;

    @RequestLine("POST /")
    @Body(
        "%7B\"customer_name\": \"{customer_name}\", \"user_name\": \"{user_name}\", \"password\":"
            + " \"{password}\"%7D")
    CompletableFuture<Void> login(
        @Param("customer_name") String customer,
        @Param("user_name") String user,
        @Param("password") String password);

    @RequestLine("POST /")
    CompletableFuture<Void> body(List<String> contents);

    @RequestLine("POST /")
    CompletableFuture<String> body(String content);

    @RequestLine("POST /")
    CompletableFuture<String> noContent();

    @RequestLine("POST /")
    @Headers("Content-Encoding: gzip")
    CompletableFuture<Void> gzipBody(List<String> contents);

    @RequestLine("POST /")
    @Headers("Content-Encoding: deflate")
    CompletableFuture<Void> deflateBody(List<String> contents);

    @RequestLine("POST /")
    CompletableFuture<Void> form(
        @Param("customer_name") String customer,
        @Param("user_name") String user,
        @Param("password") String password);

    @RequestLine("GET /{1}/{2}")
    CompletableFuture<Response> uriParam(
        @Param("1") String one, URI endpoint, @Param("2") String two);

    @RequestLine("GET /?1={1}&2={2}")
    CompletableFuture<Response> queryParams(
        @Param("1") String one, @Param("2") Iterable<String> twos);

    @RequestLine("POST /?clock={clock}")
    CompletableFuture<Void> expand(
        @Param(value = "clock", expander = ClockToMillis.class) Clock clock);

    @RequestLine("GET /?clock={clock}")
    CompletableFuture<Void> expandList(
        @Param(value = "clock", expander = ClockToMillis.class) List<Clock> clocks);

    @RequestLine("GET /?clock={clock}")
    CompletableFuture<Void> expandArray(
        @Param(value = "clock", expander = ClockToMillis.class) Clock[] clocks);

    @RequestLine("GET /")
    CompletableFuture<Void> headerMap(@HeaderMap Map<String, Object> headerMap);

    @RequestLine("GET /")
    @Headers("Content-Encoding: deflate")
    CompletableFuture<Void> headerMapWithHeaderAnnotations(
        @HeaderMap Map<String, Object> headerMap);

    @RequestLine("GET /")
    CompletableFuture<Void> queryMap(@QueryMap Map<String, Object> queryMap);

    @RequestLine("GET /")
    CompletableFuture<Void> queryMapEncoded(@QueryMap(encoded = true) Map<String, Object> queryMap);

    @RequestLine("GET /?name={name}")
    CompletableFuture<Void> queryMapWithQueryParams(
        @Param("name") String name, @QueryMap Map<String, Object> queryMap);

    @RequestLine("GET /?trim={trim}")
    CompletableFuture<Void> encodedQueryParam(@Param(value = "trim", encoded = true) String trim);

    @RequestLine("GET /")
    CompletableFuture<Void> queryMapPojo(@QueryMap CustomPojo object);

    @RequestLine("GET /")
    CompletableFuture<Void> queryMapPropertyPojo(@QueryMap PropertyPojo object);

    @RequestLine("GET /")
    CompletableFuture<Void> queryMapPropertyInheritence(@QueryMap ChildPojo object);

    class ClockToMillis implements Param.Expander {

      @Override
      public String expand(Object value) {
        return String.valueOf(((Clock) value).millis());
      }
    }
  }

  class TestInterfaceException extends Exception {
    private static final long serialVersionUID = 1L;

    TestInterfaceException(String message) {
      super(message);
    }
  }

  interface OtherTestInterfaceAsync {

    @RequestLine("POST /")
    CompletableFuture<String> post();

    @RequestLine("POST /")
    CompletableFuture<byte[]> binaryResponseBody();

    @RequestLine("POST /")
    CompletableFuture<Void> binaryRequestBody(byte[] contents);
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

  static final class TestInterfaceAsyncBuilder {

    private final AsyncFeign.AsyncBuilder<Void> delegate =
        AsyncFeign.<Void>builder()
            .decoder(new DefaultDecoder())
            .encoder((object, _, template) -> {
              if (object instanceof Map) {
                template.body(new Gson().toJson(object));
              } else {
                template.body(object.toString());
              }
            });

    TestInterfaceAsyncBuilder requestInterceptor(RequestInterceptor requestInterceptor) {
      delegate.requestInterceptor(requestInterceptor);
      return this;
    }

    TestInterfaceAsyncBuilder encoder(Encoder encoder) {
      delegate.encoder(encoder);
      return this;
    }

    TestInterfaceAsyncBuilder decoder(Decoder decoder) {
      delegate.decoder(decoder);
      return this;
    }

    TestInterfaceAsyncBuilder errorDecoder(ErrorDecoder errorDecoder) {
      delegate.errorDecoder(errorDecoder);
      return this;
    }

    TestInterfaceAsyncBuilder dismiss404() {
      delegate.dismiss404();
      return this;
    }

    TestInterfaceAsyncBuilder queryMapEndcoder(QueryMapEncoder queryMapEncoder) {
      delegate.queryMapEncoder(queryMapEncoder);
      return this;
    }

    TestInterfaceAsync target(String url) {
      return delegate.target(TestInterfaceAsync.class, url);
    }
  }

  /*
   * ==== new tests not related to standard Feign begin here ====
   */

  @Test
  void nonInterface() {
    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> {
          AsyncFeign.builder().target(NonInterface.class, "http://localhost");
        });
  }

  @Test
  void extendedCFReturnType() {
    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> {
          AsyncFeign.builder().target(ExtendedCFApi.class, "http://localhost");
        });
  }

  @Test
  void lowerWildReturnType() {
    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> {
          AsyncFeign.builder().target(LowerWildApi.class, "http://localhost");
        });
  }

  @Test
  void upperWildReturnType() {
    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> {
          AsyncFeign.builder().target(UpperWildApi.class, "http://localhost");
        });
  }

  @Test
  void rWildReturnType() {
    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> {
          AsyncFeign.builder().target(WildApi.class, "http://localhost");
        });
  }

  @Test
  void methodScopedOptionsAreResolvedForAsyncMethods() throws Exception {
    interface LocalApi {
      @RequestLine("GET /")
      CompletableFuture<String> get();
    }
    Request.Options options = new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    List<Request.Options> received = new ArrayList<>();
    AsyncClient<Void> capturingClient =
        (request, requestOptions, requestContext) -> {
          received.add(requestOptions);
          return CompletableFuture.completedFuture(
              Response.builder()
                  .status(200)
                  .reason("OK")
                  .request(request)
                  .body("ok", UTF_8)
                  .build());
        };

    LocalApi api =
        AsyncFeign.<Void>builder()
            .options(options)
            .client(capturingClient)
            .target(LocalApi.class, "http://localhost:0");

    options.setMethodOptions(
        "get", new Request.Options(1, TimeUnit.MILLISECONDS, 1, TimeUnit.MILLISECONDS, false));

    assertThat(api.get().get(5, TimeUnit.SECONDS)).isEqualTo("ok");
    assertThat(received).hasSize(1);
    assertThat(received.get(0).readTimeoutMillis()).isEqualTo(1);
    assertThat(received.get(0).isFollowRedirects()).isFalse();
  }

  static final class ExtendedCF<T> extends CompletableFuture<T> {}

  abstract static class NonInterface {
    @RequestLine("GET /")
    abstract CompletableFuture<Void> x();
  }

  static interface NonCFApi {
    @RequestLine("GET /")
    void x();
  }

  static interface ExtendedCFApi {
    @RequestLine("GET /")
    ExtendedCF<Void> x();
  }

  static interface LowerWildApi {
    @RequestLine("GET /")
    CompletableFuture<? extends Object> x();
  }

  static interface UpperWildApi {
    @RequestLine("GET /")
    CompletableFuture<? super Object> x();
  }

  static interface WildApi {
    @RequestLine("GET /")
    CompletableFuture<?> x();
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

  @AfterEach
  void afterEachTest() throws IOException {
    server.close();
  }
}
