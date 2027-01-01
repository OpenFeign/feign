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
package feign.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Client;
import feign.Feign;
import feign.FeignException;
import feign.HeaderMap;
import feign.Headers;
import feign.Param;
import feign.RequestLine;
import feign.Response;
import feign.TypedResponse;
import feign.Util;
import feign.codec.Decoder;
import feign.optionals.OptionalDecoder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HttpCacheInterceptorTest {

  private final MockWebServer server = new MockWebServer();
  private final InMemoryHttpCacheStore store = new InMemoryHttpCacheStore();

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  interface Api {
    @RequestLine("GET /things/{id}")
    String fetch(@Param("id") String id);

    @RequestLine("GET /things/{id}")
    Response fetchResponse(@Param("id") String id);

    @RequestLine("GET /things/{id}")
    TypedResponse<InputStream> fetchTypedInputStream(@Param("id") String id);

    @RequestLine("GET /things/{id}")
    Optional<Stream<String>> fetchOptionalStream(@Param("id") String id);

    @RequestLine("GET /things/{id}")
    TypedResponse<String> fetchTypedString(@Param("id") String id);

    @RequestLine("GET /things")
    @Headers("Accept-Language: {language}")
    String fetchIn(@Param("language") String language);

    @RequestLine("GET /things")
    String fetchWith(@HeaderMap Map<String, Object> headers);

    @RequestLine("POST /things")
    String create(String body);

    @RequestLine("QUERY /things")
    String query(String body);
  }

  private Api api() {
    return api(new HttpCacheInterceptor(store));
  }

  private Api sharedCacheApi() {
    return api(new HttpCacheInterceptor(store).sharedCache(true));
  }

  private Api api(HttpCacheInterceptor interceptor) {
    return Feign.builder()
        .methodInterceptor(interceptor)
        .target(Api.class, "http://localhost:" + server.getPort());
  }

  private Api api(Decoder decoder) {
    return Feign.builder()
        .decoder(decoder)
        .methodInterceptor(new HttpCacheInterceptor(store))
        .target(Api.class, "http://localhost:" + server.getPort());
  }

  private static byte[] bodyOf(Response response) throws IOException {
    return Util.toByteArray(response.body().asInputStream());
  }

  @Test
  void firstCallStoresEntryWhenETagPresent() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));

    String result = api().fetch("42");

    assertThat(result).isEqualTo("payload-1");
    assertThat(store.size()).isEqualTo(1);
    RecordedRequest first = server.takeRequest();
    assertThat(first.getHeader("If-None-Match")).isNull();
  }

  @Test
  void notModifiedReturnsCachedValueAndSendsConditionalHeader() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = api();
    String first = api.fetch("42");
    String second = api.fetch("42");

    assertThat(first).isEqualTo("payload-1");
    assertThat(second).isEqualTo("payload-1");
    server.takeRequest(); // first
    RecordedRequest revalidation = server.takeRequest();
    assertThat(revalidation.getHeader("If-None-Match")).isEqualTo("\"v1\"");
  }

  @Test
  void freshTwoHundredReplacesCachedEntry() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setHeader("ETag", "\"v2\"").setBody("payload-2"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = api();
    String first = api.fetch("42");
    String second = api.fetch("42");
    String third = api.fetch("42");

    assertThat(first).isEqualTo("payload-1");
    assertThat(second).isEqualTo("payload-2");
    assertThat(third).isEqualTo("payload-2");
    server.takeRequest();
    server.takeRequest();
    RecordedRequest third304 = server.takeRequest();
    assertThat(third304.getHeader("If-None-Match")).isEqualTo("\"v2\"");
  }

  @Test
  void responseReturnTypeBypassesCache() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));

    Api api = api();
    try (Response first = api.fetchResponse("42");
        Response second = api.fetchResponse("42")) {
      assertThat(second.status()).isEqualTo(200);
      assertThat(Util.toString(second.body().asReader(Util.UTF_8))).isEqualTo("payload-1");
    }

    assertThat(store.size()).isZero();
    server.takeRequest(); // first
    assertThat(server.takeRequest().getHeader("If-None-Match")).isNull();
  }

  @Test
  void readOnceValueInsideTypedResponseBypassesCache() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));

    Api api = api((response, type) -> new ByteArrayInputStream(bodyOf(response)));
    api.fetchTypedInputStream("42").body().readAllBytes();

    assertThat(api.fetchTypedInputStream("42").body()).hasContent("payload-1");
    assertThat(store.size()).isZero();
    server.takeRequest();
    assertThat(server.takeRequest().getHeader("If-None-Match")).isNull();
  }

  @Test
  void readOnceValueInsideOptionalBypassesCache() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));

    Api api =
        api(
            new OptionalDecoder(
                (response, type) -> Stream.of(new String(bodyOf(response), Util.UTF_8))));
    api.fetchOptionalStream("42").get().toList();

    assertThat(api.fetchOptionalStream("42").get()).containsExactly("payload-1");
    assertThat(store.size()).isZero();
    server.takeRequest();
    assertThat(server.takeRequest().getHeader("If-None-Match")).isNull();
  }

  @Test
  void typedResponseWithReusableBodyIsCached() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = api();
    api.fetchTypedString("42");

    assertThat(api.fetchTypedString("42").body()).isEqualTo("payload-1");
    server.takeRequest();
    assertThat(server.takeRequest().getHeader("If-None-Match")).isEqualTo("\"v1\"");
  }

  @Test
  void responseWithoutValidatorsIsNotStored() throws Exception {
    server.enqueue(new MockResponse().setBody("payload"));

    api().fetch("42");

    assertThat(store.size()).isZero();
  }

  @Test
  void postRequestsBypassCache() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload"));

    api().create("body");

    assertThat(store.size()).isZero();
    RecordedRequest recorded = server.takeRequest();
    assertThat(recorded.getHeader("If-None-Match")).isNull();
  }

  @Test
  void queryRequestsParticipateInCache() {
    AtomicInteger calls = new AtomicInteger();
    Client client =
        (request, options) -> {
          calls.incrementAndGet();
          if (request.headers().containsKey("If-None-Match")) {
            return Response.builder()
                .status(304)
                .headers(Collections.emptyMap())
                .request(request)
                .build();
          }
          String body = request.body() != null ? new String(request.body(), Util.UTF_8) : "";
          Map<String, Collection<String>> headers = new HashMap<>();
          headers.put("ETag", Collections.singletonList("\"" + body + "\""));
          return Response.builder()
              .status(200)
              .headers(headers)
              .body("result-" + body, Util.UTF_8)
              .request(request)
              .build();
        };

    Api api =
        Feign.builder()
            .client(client)
            .methodInterceptor(new HttpCacheInterceptor(store))
            .target(Api.class, "http://localhost:0");

    String first = api.query("q1");
    String second = api.query("q2");
    String third = api.query("q1");

    assertThat(first).isEqualTo("result-q1");
    assertThat(second).isEqualTo("result-q2");
    assertThat(third).isEqualTo("result-q1");
    assertThat(calls.get()).isEqualTo(3);
    assertThat(store.size()).isEqualTo(2);
  }

  @Test
  void noStoreCacheControlPreventsStorage() throws Exception {
    server.enqueue(
        new MockResponse()
            .setHeader("ETag", "\"v1\"")
            .setHeader("Cache-Control", "no-store")
            .setBody("payload"));

    api().fetch("42");

    assertThat(store.size()).isZero();
  }

  @Test
  void privateCacheControlIsStoredByDefault() throws Exception {
    server.enqueue(
        new MockResponse()
            .setHeader("ETag", "\"v1\"")
            .setHeader("Cache-Control", "private, max-age=60")
            .setBody("payload"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = api();
    assertThat(api.fetch("42")).isEqualTo("payload");
    assertThat(api.fetch("42")).isEqualTo("payload");

    assertThat(store.size()).isEqualTo(1);
    server.takeRequest();
    assertThat(server.takeRequest().getHeader("If-None-Match")).isEqualTo("\"v1\"");
  }

  @Test
  void privateCacheControlPreventsStorageInSharedCache() throws Exception {
    server.enqueue(
        new MockResponse()
            .setHeader("ETag", "\"v1\"")
            .setHeader("Cache-Control", "max-age=60, private")
            .setBody("payload"));

    sharedCacheApi().fetch("42");

    assertThat(store.size()).isZero();
  }

  @Test
  void privateFieldCacheControlPreventsStorageInSharedCache() throws Exception {
    server.enqueue(
        new MockResponse()
            .setHeader("ETag", "\"v1\"")
            .setHeader("Cache-Control", "private=\"Set-Cookie\", max-age=60")
            .setBody("payload"));

    sharedCacheApi().fetch("42");

    assertThat(store.size()).isZero();
  }

  @Test
  void varyAsteriskPreventsStorage() throws Exception {
    server.enqueue(
        new MockResponse()
            .setHeader("ETag", "\"v1\"")
            .setHeader("Vary", "Accept-Encoding, *")
            .setBody("payload"));

    api().fetch("42");

    assertThat(store.size()).isZero();
  }

  @Test
  void privateResponseIsNotRevalidatedForASecondCaller() throws Exception {
    server.enqueue(
        new MockResponse()
            .setHeader("ETag", "\"v1\"")
            .setHeader("Cache-Control", "private")
            .setBody("caller-a-data"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = sharedCacheApi();
    assertThat(api.fetch("42")).isEqualTo("caller-a-data");
    assertThatThrownBy(() -> api.fetch("42")).isInstanceOf(FeignException.class);

    server.takeRequest(); // caller a
    RecordedRequest second = server.takeRequest();
    assertThat(second.getHeader("If-None-Match")).isNull();
  }

  @Test
  void serverErrorPropagatesAndDoesNotEvictExistingEntry() throws Exception {
    server.enqueue(new MockResponse().setHeader("ETag", "\"v1\"").setBody("payload-1"));
    server.enqueue(new MockResponse().setResponseCode(500).setBody("nope"));

    Api api = api();
    String first = api.fetch("42");
    assertThatThrownBy(() -> api.fetch("42")).isInstanceOf(FeignException.class);

    assertThat(first).isEqualTo("payload-1");
    assertThat(store.size()).isEqualTo(1);
  }

  @Test
  void lastModifiedRevalidationSendsIfModifiedSince() throws Exception {
    String lastModified = "Wed, 21 Oct 2020 07:28:00 GMT";
    server.enqueue(new MockResponse().setHeader("Last-Modified", lastModified).setBody("payload"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = api();
    api.fetch("42");
    String second = api.fetch("42");

    assertThat(second).isEqualTo("payload");
    server.takeRequest();
    RecordedRequest revalidation = server.takeRequest();
    assertThat(revalidation.getHeader("If-Modified-Since")).isEqualTo(lastModified);
  }

  /** An origin whose ETag is a resource version, so it is the same for every representation. */
  private static MockResponse versioned(String vary, String body) {
    return new MockResponse().setHeader("ETag", "\"v1\"").setHeader("Vary", vary).setBody(body);
  }

  @Test
  void queryBodiesWithEqualHashCodesDoNotShareAnEntry() {
    assertThat(Arrays.hashCode("Aa".getBytes(Util.UTF_8)))
        .isEqualTo(Arrays.hashCode("BB".getBytes(Util.UTF_8)));
    Client client =
        (request, options) -> {
          Response.Builder response = Response.builder().request(request);
          if (request.headers().containsKey("If-None-Match")) {
            return response.status(304).headers(Collections.emptyMap()).build();
          }
          return response
              .status(200)
              .headers(Collections.singletonMap("ETag", Collections.singletonList("\"v1\"")))
              .body("for-" + new String(request.body(), Util.UTF_8), Util.UTF_8)
              .build();
        };

    Api api =
        Feign.builder()
            .client(client)
            .methodInterceptor(new HttpCacheInterceptor(store))
            .target(Api.class, "http://localhost:0");

    assertThat(api.query("Aa")).isEqualTo("for-Aa");
    assertThat(api.query("BB")).isEqualTo("for-BB");
    assertThat(store.size()).isEqualTo(2);
  }

  @Test
  void sharedCacheRefetchesWhenInterceptorHeaderNamedByVaryDiffers() throws Exception {
    server.enqueue(versioned("Authorization", "alice-data"));
    server.enqueue(new MockResponse().setResponseCode(304));
    server.enqueue(versioned("Authorization", "bob-data"));
    server.enqueue(new MockResponse().setResponseCode(304));

    AtomicReference<String> user = new AtomicReference<>("alice");
    Api api =
        Feign.builder()
            .methodInterceptor(new HttpCacheInterceptor(store).sharedCache(true))
            .requestInterceptor(template -> template.header("Authorization", user.get()))
            .target(Api.class, "http://localhost:" + server.getPort());
    assertThat(api.fetch("42")).isEqualTo("alice-data");
    user.set("bob");
    assertThat(api.fetch("42")).isEqualTo("bob-data");
    assertThat(api.fetch("42")).isEqualTo("bob-data");

    server.takeRequest(); // alice
    assertThat(server.takeRequest().getHeader("If-None-Match")).isEqualTo("\"v1\"");
    RecordedRequest refetch = server.takeRequest();
    assertThat(refetch.getHeader("If-None-Match")).isNull();
    assertThat(refetch.getHeaders().values("Authorization")).containsExactly("bob");
    assertThat(server.takeRequest().getHeader("If-None-Match")).isEqualTo("\"v1\"");
    assertThat(server.getRequestCount()).isEqualTo(4);
  }

  @Test
  void sharedCacheRefetchSendsOnlyTheHeadersOfTheNewAttempt() throws Exception {
    server.enqueue(versioned("Authorization", "first"));
    server.enqueue(new MockResponse().setResponseCode(304));
    server.enqueue(versioned("Authorization", "second"));

    AtomicInteger token = new AtomicInteger();
    Api api =
        Feign.builder()
            .methodInterceptor(new HttpCacheInterceptor(store).sharedCache(true))
            .requestInterceptor(
                template -> template.header("Authorization", "token-" + token.incrementAndGet()))
            .target(Api.class, "http://localhost:" + server.getPort());
    assertThat(api.fetch("42")).isEqualTo("first");
    assertThat(api.fetch("42")).isEqualTo("second");

    server.takeRequest();
    assertThat(server.takeRequest().getHeaders().values("Authorization"))
        .containsExactly("token-2");
    RecordedRequest refetch = server.takeRequest();
    assertThat(refetch.getHeader("If-None-Match")).isNull();
    assertThat(refetch.getHeaders().values("Authorization")).containsExactly("token-3");
  }

  @Test
  void sharedCacheRefetchesWhenMethodHeaderNamedByVaryDiffers() throws Exception {
    server.enqueue(versioned("Accept-Encoding, accept-language", "hello"));
    server.enqueue(new MockResponse().setResponseCode(304));
    server.enqueue(versioned("Accept-Encoding, accept-language", "bonjour"));

    Api api = sharedCacheApi();
    assertThat(api.fetchIn("en")).isEqualTo("hello");
    assertThat(api.fetchIn("fr")).isEqualTo("bonjour");
  }

  @Test
  void sharedCacheReusesEntryWhenHeadersNamedByVaryAreUnchanged() throws Exception {
    server.enqueue(versioned("Accept-Language, Origin", "hello"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = sharedCacheApi();
    assertThat(api.fetchIn("en")).isEqualTo("hello");
    assertThat(api.fetchIn("en")).isEqualTo("hello");

    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void sharedCacheRefetchesWhenHeaderNamedByVaryWasMissing() throws Exception {
    server.enqueue(versioned("X-Tenant", "no-tenant"));
    server.enqueue(new MockResponse().setResponseCode(304));
    server.enqueue(versioned("X-Tenant", "tenant-a"));

    Api api = sharedCacheApi();
    assertThat(api.fetchWith(Collections.emptyMap())).isEqualTo("no-tenant");
    assertThat(api.fetchWith(Collections.singletonMap("X-Tenant", "a"))).isEqualTo("tenant-a");
  }

  @Test
  void sharedCacheStoresOnlyADigestOfHeadersNamedByVary() {
    server.enqueue(versioned("X-Tenant", "payload"));
    HttpCacheInterceptor interceptor =
        new HttpCacheInterceptor(store).sharedCache(true).key(invocation -> "key");

    api(interceptor).fetchWith(Collections.singletonMap("X-Tenant", "secret"));

    assertThat(store.get("key").vary()).isEqualTo("x-tenant");
    assertThat(store.get("key").varyDigest()).matches("[0-9a-f]{64}");
  }

  @Test
  void varyIsNotMatchedByDefault() throws Exception {
    server.enqueue(versioned("Accept-Language", "hello"));
    server.enqueue(new MockResponse().setResponseCode(304));

    Api api = api();
    assertThat(api.fetchIn("en")).isEqualTo("hello");
    assertThat(api.fetchIn("fr")).isEqualTo("hello");

    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void sharedCacheReusesEntryWithoutVaryInformation() throws Exception {
    HttpCacheInterceptor interceptor =
        new HttpCacheInterceptor(store).sharedCache(true).key(invocation -> "key");
    store.put("key", new CachedEntry("stored", "\"v1\"", null, Instant.now()));
    server.enqueue(new MockResponse().setResponseCode(304));

    assertThat(api(interceptor).fetchIn("en")).isEqualTo("stored");

    assertThat(server.takeRequest().getHeader("If-None-Match")).isEqualTo("\"v1\"");
  }
}
