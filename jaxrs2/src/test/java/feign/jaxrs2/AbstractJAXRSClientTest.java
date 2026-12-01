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
package feign.jaxrs2;

import static feign.Util.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import feign.Headers;
import feign.RequestLine;
import feign.Response;
import feign.Util;
import feign.assertj.MockWebServerAssertions;
import feign.client.AbstractClientTest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import mockwebserver3.MockResponse;
import org.assertj.core.data.MapEntry;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

public abstract class AbstractJAXRSClientTest extends AbstractClientTest {

  @Test
  @Disabled("The JAX-RS client's HttpURLConnection connector does not support PATCH")
  @Override
  public void patch() {}

  @Test
  @Disabled("The JAX-RS client requires an entity for PATCH")
  @Override
  public void noResponseBodyForPatch() {}

  @Test
  @Disabled("The JAX-RS client's HttpURLConnection connector does not support QUERY")
  @Override
  public void query() {}

  @Test
  @Disabled("The JAX-RS client requires an entity for PUT")
  @Override
  public void noResponseBodyForPut() {}

  @Test
  @Disabled("The JAX-RS client does not decompress gzip")
  @Override
  public void canSupportGzip() {}

  @Test
  @Disabled("The JAX-RS client does not decompress gzip")
  @Override
  public void canSupportGzipOnError() {}

  @Test
  @Disabled("The JAX-RS client does not decompress deflate")
  @Override
  public void canSupportDeflate() {}

  @Test
  @Disabled("The JAX-RS client does not decompress deflate")
  @Override
  public void canSupportDeflateOnError() {}

  @Test
  @Disabled("Relies on gzip decompression, which the JAX-RS client does not do")
  @Override
  public void canExceptCaseInsensitiveHeader() {}

  @Override
  @Test
  public void reasonPhraseIsOptional() throws IOException, InterruptedException {
    server.enqueue(new MockResponse.Builder().status("HTTP/1.1 " + 200).build());

    final TestInterface api =
        newBuilder().target(TestInterface.class, "http://localhost:" + server.getPort());

    final Response response = api.post("foo");

    assertThat(response.status()).isEqualTo(200);
    // jaxrsclient is creating a reason when none is present
    // assertThat(response.reason()).isNullOrEmpty();
  }

  @Override
  @Test
  public void parsesRequestAndResponse() throws IOException, InterruptedException {
    server.enqueue(new MockResponse.Builder().body("foo").addHeader("Foo: Bar").build());

    final TestInterface api =
        newBuilder().target(TestInterface.class, "http://localhost:" + server.getPort());

    final Response response = api.post("foo");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.reason()).isEqualTo("OK");
    assertThat(response.headers())
        .hasEntrySatisfying(
            "Content-Length",
            value -> {
              assertThat(value).contains("3");
            })
        .hasEntrySatisfying(
            "Foo",
            value -> {
              assertThat(value).contains("Bar");
            });
    assertThat(response.body().asInputStream())
        .hasSameContentAs(new ByteArrayInputStream("foo".getBytes(UTF_8)));

    /* queries with no values are omitted from the uri. See RFC 6750 */
    MockWebServerAssertions.assertThat(server.takeRequest())
        .hasMethod("POST")
        .hasPath("/?foo=bar&foo=baz&qux")
        .hasBody("foo");
  }

  @Test
  void contentTypeWithoutCharset2() throws Exception {
    server.enqueue(new MockResponse.Builder().body("AAAAAAAA").build());
    final JaxRSClientTestInterface api =
        newBuilder().target(JaxRSClientTestInterface.class, "http://localhost:" + server.getPort());

    final Response response = api.getWithContentType();
    // Response length should not be null
    assertThat(Util.toString(response.body().asReader(UTF_8))).isEqualTo("AAAAAAAA");

    MockWebServerAssertions.assertThat(server.takeRequest())
        .hasHeaders(
            MapEntry.entry("Accept", Collections.singletonList("text/plain")),
            MapEntry.entry("Content-Type", Collections.singletonList("text/plain")))
        .hasMethod("GET");
  }

  public interface JaxRSClientTestInterface {

    @RequestLine("GET /")
    @Headers({"Accept: text/plain", "Content-Type: text/plain"})
    Response getWithContentType();
  }
}
