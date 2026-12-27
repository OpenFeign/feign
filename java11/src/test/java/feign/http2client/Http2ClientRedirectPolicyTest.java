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
package feign.http2client;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Request;
import feign.Request.HttpMethod;
import feign.Request.Options;
import feign.Response;
import feign.client.TrustingSSLSocketFactory;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class Http2ClientRedirectPolicyTest {

  private final MockWebServer secure = new MockWebServer();
  private final MockWebServer plain = new MockWebServer();

  @BeforeEach
  void setUp() throws Exception {
    secure.useHttps(TrustingSSLSocketFactory.get("localhost"));
    secure.start();
    plain.start();
  }

  @AfterEach
  void tearDown() {
    secure.close();
    plain.close();
  }

  @Test
  void defaultClientUsesNormalRedirectPolicy() {
    assertThat(new Http2Client().getOrCreateClient(new Options()).followRedirects())
        .isEqualTo(Redirect.NORMAL);
  }

  @Test
  void clientCreatedFromOptionsUsesNormalRedirectPolicy() {
    Options options = new Options();

    assertThat(new Http2Client(options).getOrCreateClient(options).followRedirects())
        .isEqualTo(Redirect.NORMAL);
  }

  @Test
  void doesNotFollowRedirectFromHttpsToHttp() throws Exception {
    secure.enqueue(redirectTo(plain.url("/target").toString()));
    Http2Client client = new Http2Client(trustingClient(Redirect.NEVER));

    try (Response response = client.execute(get(secure.url("/start").toString()), new Options())) {
      assertThat(response.status()).isEqualTo(302);
    }

    assertThat(plain.getRequestCount()).isZero();
  }

  @Test
  void doesNotFollowRedirectFromHttpsToHttpAsynchronously() throws Exception {
    secure.enqueue(redirectTo(plain.url("/target").toString()));
    Http2Client client = new Http2Client(trustingClient(Redirect.NEVER));

    try (Response response =
        client
            .executeAsync(get(secure.url("/start").toString()), new Options())
            .get(10, TimeUnit.SECONDS)) {
      assertThat(response.status()).isEqualTo(302);
    }

    assertThat(plain.getRequestCount()).isZero();
  }

  @Test
  void followsRedirectFromHttpToHttps() throws Exception {
    plain.enqueue(redirectTo(secure.url("/target").toString()));
    secure.enqueue(new MockResponse.Builder().body("ok").build());
    Http2Client client = new Http2Client(trustingClient(Redirect.NEVER));

    try (Response response = client.execute(get(plain.url("/start").toString()), new Options())) {
      assertThat(response.status()).isEqualTo(200);
    }

    assertThat(secure.takeRequest().getTarget()).isEqualTo("/target");
  }

  @Test
  void followsRedirectWithinTheSameScheme() throws Exception {
    plain.enqueue(redirectTo("/target"));
    plain.enqueue(new MockResponse.Builder().body("ok").build());

    try (Response response =
        new Http2Client().execute(get(plain.url("/start").toString()), new Options())) {
      assertThat(response.status()).isEqualTo(200);
    }

    assertThat(plain.getRequestCount()).isEqualTo(2);
  }

  @Test
  void keepsTheRedirectPolicyOfASuppliedClient() throws Exception {
    secure.enqueue(redirectTo(plain.url("/target").toString()));
    plain.enqueue(new MockResponse.Builder().body("ok").build());
    HttpClient always = trustingClient(Redirect.ALWAYS);
    Http2Client client = new Http2Client(always);
    Options sameTimeout = new Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);
    Options otherTimeout = new Options(5, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true);

    assertThat(client.getOrCreateClient(sameTimeout)).isSameAs(always);
    assertThat(client.getOrCreateClient(otherTimeout).followRedirects()).isEqualTo(Redirect.ALWAYS);
    try (Response response = client.execute(get(secure.url("/start").toString()), sameTimeout)) {
      assertThat(response.status()).isEqualTo(200);
    }
    assertThat(plain.getRequestCount()).isEqualTo(1);
  }

  @Test
  void usesASuppliedClientWithNormalRedirectPolicyAsIs() throws Exception {
    HttpClient normal = trustingClient(Redirect.NORMAL);
    Http2Client client = new Http2Client(normal);

    assertThat(
            client.getOrCreateClient(new Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true)))
        .isSameAs(normal);
  }

  @Test
  void doesNotFollowRedirectsWhenDisabled() throws Exception {
    plain.enqueue(redirectTo("/target"));
    Options noRedirects = new Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, false);

    try (Response response =
        new Http2Client().execute(get(plain.url("/start").toString()), noRedirects)) {
      assertThat(response.status()).isEqualTo(302);
    }

    assertThat(plain.getRequestCount()).isEqualTo(1);
  }

  private static MockResponse redirectTo(String location) {
    return new MockResponse.Builder().code(302).addHeader("Location", location).build();
  }

  private static Request get(String url) {
    return Request.create(HttpMethod.GET, url, Collections.emptyMap(), (Request.Body) null, null);
  }

  private static HttpClient trustingClient(Redirect redirect) throws Exception {
    SSLContext sslContext = SSLContext.getInstance("TLS");
    sslContext.init(null, new TrustManager[] {new TrustEverything()}, null);
    return HttpClient.newBuilder()
        .sslContext(sslContext)
        .followRedirects(redirect)
        .connectTimeout(Duration.ofSeconds(10))
        .build();
  }

  private static final class TrustEverything implements X509TrustManager {

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) {}

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) {}

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return new X509Certificate[0];
    }
  }
}
