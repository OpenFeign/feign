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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class DefaultClientRedirectTest {

  private static class FakeConnection extends HttpURLConnection {
    private final int status;
    private final String location;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    FakeConnection(URL url, int status, String location) {
      super(url);
      this.status = status;
      this.location = location;
    }

    @Override
    public int getResponseCode() {
      return status;
    }

    @Override
    public String getResponseMessage() {
      return status == 302 ? "Found" : "OK";
    }

    @Override
    public String getHeaderField(String name) {
      return "Location".equalsIgnoreCase(name) ? location : null;
    }

    @Override
    public Map<String, List<String>> getHeaderFields() {
      Map<String, List<String>> headers = new HashMap<>();
      if (location != null) {
        headers.put("Location", Collections.singletonList(location));
      }
      headers.put("Content-Length", Collections.singletonList("2"));
      return headers;
    }

    @Override
    public int getContentLength() {
      return 2;
    }

    @Override
    public InputStream getInputStream() {
      return new ByteArrayInputStream("ok".getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public OutputStream getOutputStream() {
      return output;
    }

    @Override
    public void connect() {}

    @Override
    public void disconnect() {}

    @Override
    public boolean usingProxy() {
      return false;
    }
  }

  private static class ScriptedClient extends DefaultClient {
    private final Queue<int[]> statuses = new ArrayDeque<>();
    private final Queue<String> locations = new ArrayDeque<>();
    private final List<FakeConnection> connections = new ArrayList<>();

    ScriptedClient() {
      super(null, null);
    }

    void script(int status, String location) {
      statuses.add(new int[] {status});
      locations.add(location == null ? "" : location);
    }

    @Override
    public HttpURLConnection getConnection(URL url) {
      String location = locations.poll();
      FakeConnection connection =
          new FakeConnection(url, statuses.poll()[0], location.isEmpty() ? null : location);
      connections.add(connection);
      return connection;
    }
  }

  private static Map<String, Collection<String>> headers(String... namesAndValues) {
    Map<String, Collection<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (int i = 0; i < namesAndValues.length; i += 2) {
      headers.put(namesAndValues[i], Collections.singletonList(namesAndValues[i + 1]));
    }
    return headers;
  }

  private static Request request(Request.HttpMethod method, String url, byte[] body) {
    return Request.create(
        method,
        url,
        headers(
            "Authorization", "Bearer secret",
            "Cookie", "session=secret",
            "X-Api-Key", "secret",
            "X-Custom", "keep-me"),
        body,
        StandardCharsets.UTF_8,
        null);
  }

  @Test
  void credentialHeadersAreNotForwardedToAnotherOrigin() throws IOException {
    ScriptedClient client = new ScriptedClient();
    client.script(302, "http://other.example.net:8080/target");
    client.script(200, null);

    Response response =
        client.execute(
            request(Request.HttpMethod.GET, "http://api.example.com/start", null),
            new Request.Options());

    assertThat(response.status()).isEqualTo(200);
    assertThat(client.connections).hasSize(2);
    assertThat(client.connections.get(0).getInstanceFollowRedirects()).isFalse();
    Map<String, List<String>> redirected = client.connections.get(1).getRequestProperties();
    assertThat(redirected).doesNotContainKeys("Authorization", "Cookie", "X-Api-Key");
    assertThat(redirected).containsKey("X-Custom");
  }

  @Test
  void credentialHeadersAreKeptOnSameOriginRedirect() throws IOException {
    ScriptedClient client = new ScriptedClient();
    client.script(302, "/next");
    client.script(200, null);

    Response response =
        client.execute(
            request(Request.HttpMethod.GET, "http://api.example.com/start", null),
            new Request.Options());

    assertThat(response.status()).isEqualTo(200);
    assertThat(client.connections).hasSize(2);
    assertThat(client.connections.get(1).getURL().toString())
        .isEqualTo("http://api.example.com/next");
    assertThat(client.connections.get(1).getRequestProperties())
        .containsKeys("Authorization", "Cookie", "X-Api-Key", "X-Custom");
  }

  @Test
  void postRedirectBecomesGetWithoutBody() throws IOException {
    ScriptedClient client = new ScriptedClient();
    client.script(302, "http://other.example.net/target");
    client.script(200, null);

    Response response =
        client.execute(
            request(
                Request.HttpMethod.POST,
                "http://api.example.com/submit",
                "{\"a\":1}".getBytes(StandardCharsets.UTF_8)),
            new Request.Options());

    assertThat(response.status()).isEqualTo(200);
    FakeConnection redirected = client.connections.get(1);
    assertThat(redirected.getRequestMethod()).isEqualTo("GET");
    assertThat(redirected.output.size()).isZero();
    assertThat(redirected.getRequestProperties()).doesNotContainKey("Authorization");
  }

  @Test
  void redirectIsReturnedWhenFollowRedirectsIsFalse() throws IOException {
    ScriptedClient client = new ScriptedClient();
    client.script(302, "http://other.example.net/target");

    Response response =
        client.execute(
            request(Request.HttpMethod.GET, "http://api.example.com/start", null),
            new Request.Options(1000, 1000, false));

    assertThat(response.status()).isEqualTo(302);
    assertThat(client.connections).hasSize(1);
  }

  @Test
  void redirectToAnotherProtocolIsNotFollowed() throws IOException {
    ScriptedClient client = new ScriptedClient();
    client.script(302, "http://api.example.com/next");

    Response response =
        client.execute(
            request(Request.HttpMethod.GET, "https://api.example.com/start", null),
            new Request.Options());

    assertThat(response.status()).isEqualTo(302);
    assertThat(client.connections).hasSize(1);
  }
}
