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
package feign.httpclient;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Client;
import feign.Request;
import feign.Request.HttpMethod;
import feign.Response;
import feign.client.TrustingSSLSocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.apache.http.HttpHost;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.impl.client.BasicCookieStore;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.cookie.BasicClientCookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ApacheHttpClientRedirectCredentialsTest {

  private static final String AUTHORIZATION = "Bearer feign-token";
  private static final String COOKIE = "session=feign-session";
  private static final String PROXY_AUTHORIZATION = "Basic ZmVpZ246cHJveHk=";

  private final Origin first = new Origin();
  private final Origin second = new Origin();

  @BeforeEach
  void setUp() throws IOException {
    first.start();
    second.start();
  }

  @AfterEach
  void tearDown() throws IOException {
    first.server.close();
    second.server.close();
  }

  @ParameterizedTest
  @ValueSource(ints = {302, 307})
  void dropsCredentialsWhenRedirectChangesHost(int status) throws IOException {
    first.redirect("/start", status, "http://127.0.0.1:" + first.port() + "/target");

    try (Response response = get(new ApacheHttpClient(), first.url("localhost", "/start"))) {
      assertThat(response.status()).isEqualTo(200);
    }

    RecordedRequest target = first.only("/target");
    assertThat(target.getHeaders().get("Host")).isEqualTo("127.0.0.1:" + first.port());
    assertNoCredentials(target);
  }

  @ParameterizedTest
  @ValueSource(ints = {302, 307})
  void dropsCredentialsWhenRedirectChangesPort(int status) throws IOException {
    first.redirect("/start", status, second.url("localhost", "/target"));

    try (Response response = get(new ApacheHttpClient(), first.url("localhost", "/start"))) {
      assertThat(response.status()).isEqualTo(200);
    }

    assertCredentials(first.only("/start"));
    assertNoCredentials(second.only("/target"));
  }

  @Test
  void dropsCredentialsWhenRedirectChangesScheme() throws IOException {
    MockWebServer secure = new MockWebServer();
    secure.useHttps(TrustingSSLSocketFactory.get("localhost"));
    secure.enqueue(
        new MockResponse.Builder()
            .code(302)
            .addHeader("Location", second.url("localhost", "/target"))
            .build());
    secure.start(InetAddress.getByName("127.0.0.1"), 0);

    try (CloseableHttpClient httpClient =
        HttpClientBuilder.create()
            .setSSLSocketFactory(
                new SSLConnectionSocketFactory(
                    TrustingSSLSocketFactory.get(), NoopHostnameVerifier.INSTANCE))
            .build()) {
      try (Response response =
          get(
              new ApacheHttpClient(httpClient),
              "https://localhost:" + secure.getPort() + "/start")) {
        assertThat(response.status()).isEqualTo(200);
      }
    } finally {
      secure.close();
    }

    assertNoCredentials(second.only("/target"));
  }

  @Test
  void comparesSchemeHostAndEffectivePort() {
    HttpHost origin = new HttpHost("api.example.com", -1, "https");

    assertThat(
            OriginBoundCredentialsContext.sameOrigin(
                origin, new HttpHost("API.example.com", 443, "HTTPS")))
        .isTrue();
    assertThat(
            OriginBoundCredentialsContext.sameOrigin(
                origin, new HttpHost("api.example.com", 443, "http")))
        .isFalse();
    assertThat(
            OriginBoundCredentialsContext.sameOrigin(
                origin, new HttpHost("api.example.com", 8443, "https")))
        .isFalse();
    assertThat(
            OriginBoundCredentialsContext.sameOrigin(
                origin, new HttpHost("example.com", 443, "https")))
        .isFalse();
  }

  @ParameterizedTest
  @ValueSource(ints = {302, 307})
  void keepsCredentialsOnSameOriginRedirect(int status) throws IOException {
    first.redirect("/start", status, "/relative");
    first.redirect("/relative", status, "http://LOCALHOST:" + first.port() + "/target");

    try (Response response = get(new ApacheHttpClient(), first.url("localhost", "/start"))) {
      assertThat(response.status()).isEqualTo(200);
    }

    assertCredentials(first.only("/relative"));
    assertCredentials(first.only("/target"));
  }

  @ParameterizedTest
  @ValueSource(ints = {302, 307})
  void credentialsStayDroppedWhenTheChainReturnsToTheFirstOrigin(int status) throws IOException {
    first.redirect("/start", status, second.url("localhost", "/hop"));
    second.redirect("/hop", status, first.url("localhost", "/target"));

    try (Response response = get(new ApacheHttpClient(), first.url("localhost", "/start"))) {
      assertThat(response.status()).isEqualTo(200);
    }

    assertCredentials(first.only("/start"));
    assertNoCredentials(second.only("/hop"));
    assertNoCredentials(first.only("/target"));
  }

  @Test
  void returnsTheRedirectWhenRedirectsAreDisabled() throws IOException {
    first.redirect("/start", 302, second.url("localhost", "/target"));

    Request.Options options =
        new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, false);
    try (Response response =
        new ApacheHttpClient().execute(request(first.url("localhost", "/start")), options)) {
      assertThat(response.status()).isEqualTo(302);
    }

    assertCredentials(first.only("/start"));
    assertThat(second.requests).isEmpty();
  }

  @Test
  void sendsTheCookiesOfTheClientCookieStoreToTheNewOrigin() throws IOException {
    first.redirect("/start", 302, "http://127.0.0.1:" + first.port() + "/target");
    BasicClientCookie stored = new BasicClientCookie("stored", "by-client");
    stored.setDomain("127.0.0.1");
    stored.setPath("/");
    BasicCookieStore cookieStore = new BasicCookieStore();
    cookieStore.addCookie(stored);

    try (CloseableHttpClient httpClient =
        HttpClientBuilder.create().setDefaultCookieStore(cookieStore).build()) {
      try (Response response =
          get(new ApacheHttpClient(httpClient), first.url("localhost", "/start"))) {
        assertThat(response.status()).isEqualTo(200);
      }
    }

    assertThat(first.only("/target").getHeaders().values("Cookie"))
        .containsExactly("stored=by-client");
  }

  @Test
  void answersAChallengeOfTheNewOriginWithTheClientCredentialsProvider() throws IOException {
    first.redirect("/start", 302, second.url("localhost", "/target"));
    second.challenge("/target");
    BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
    credentialsProvider.setCredentials(
        new AuthScope("localhost", second.port()),
        new UsernamePasswordCredentials("client", "secret"));

    try (CloseableHttpClient httpClient =
        HttpClientBuilder.create().setDefaultCredentialsProvider(credentialsProvider).build()) {
      try (Response response =
          get(new ApacheHttpClient(httpClient), first.url("localhost", "/start"))) {
        assertThat(response.status()).isEqualTo(200);
      }
    }

    assertThat(second.all("/target"))
        .extracting(request -> request.getHeaders().get("Authorization"))
        .containsExactly(null, "Basic Y2xpZW50OnNlY3JldA==");
  }

  private static Response get(Client client, String url) throws IOException {
    return client.execute(request(url), new Request.Options());
  }

  private static Request request(String url) {
    Map<String, Collection<String>> headers = new LinkedHashMap<>();
    headers.put("Authorization", Collections.singletonList(AUTHORIZATION));
    headers.put("Cookie", Collections.singletonList(COOKIE));
    headers.put("Proxy-Authorization", Collections.singletonList(PROXY_AUTHORIZATION));
    headers.put("X-Trace", Collections.singletonList("kept"));
    return Request.create(HttpMethod.GET, url, headers, (Request.Body) null, null);
  }

  private static void assertCredentials(RecordedRequest request) {
    assertThat(request.getHeaders().get("Authorization")).isEqualTo(AUTHORIZATION);
    assertThat(request.getHeaders().get("Cookie")).isEqualTo(COOKIE);
    assertThat(request.getHeaders().get("Proxy-Authorization")).isEqualTo(PROXY_AUTHORIZATION);
    assertThat(request.getHeaders().get("X-Trace")).isEqualTo("kept");
  }

  private static void assertNoCredentials(RecordedRequest request) {
    assertThat(request.getHeaders().get("Authorization")).isNull();
    assertThat(request.getHeaders().get("Cookie")).isNull();
    assertThat(request.getHeaders().get("Proxy-Authorization")).isNull();
    assertThat(request.getHeaders().get("X-Trace")).isEqualTo("kept");
  }

  private static final class Origin extends Dispatcher {

    private final MockWebServer server = new MockWebServer();
    private final Map<String, MockResponse> responses = new ConcurrentHashMap<>();
    private final Map<String, Boolean> challenged = new ConcurrentHashMap<>();
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

    void start() throws IOException {
      server.setDispatcher(this);
      server.start(InetAddress.getByName("127.0.0.1"), 0);
    }

    int port() {
      return server.getPort();
    }

    String url(String host, String path) {
      return "http://" + host + ":" + port() + path;
    }

    void redirect(String path, int status, String location) {
      responses.put(
          path, new MockResponse.Builder().code(status).addHeader("Location", location).build());
    }

    void challenge(String path) {
      challenged.put(path, Boolean.TRUE);
    }

    RecordedRequest only(String path) {
      List<RecordedRequest> matching = all(path);
      assertThat(matching).hasSize(1);
      return matching.get(0);
    }

    List<RecordedRequest> all(String path) {
      List<RecordedRequest> matching = new CopyOnWriteArrayList<>();
      for (RecordedRequest request : requests) {
        if (path.equals(request.getTarget())) {
          matching.add(request);
        }
      }
      return matching;
    }

    @Override
    public MockResponse dispatch(RecordedRequest request) {
      requests.add(request);
      String path = request.getTarget();
      if (challenged.containsKey(path) && request.getHeaders().get("Authorization") == null) {
        return new MockResponse.Builder()
            .code(401)
            .addHeader("WWW-Authenticate", "Basic realm=\"test\"")
            .build();
      }
      MockResponse response = responses.get(path);
      return response != null ? response : new MockResponse.Builder().body("ok").build();
    }
  }
}
