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
import static org.assertj.core.api.Assertions.assertThat;

import feign.Request.Body;
import feign.Request.HttpMethod;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.DefaultLocale;

public class RequestTest {

  @Test
  void stringBodyIsEncodedWithUtf8NotThePlatformDefault() {
    String content = "spécial-çhars-€";

    Body body = Body.create(content);

    assertThat(body.asBytes()).isEqualTo(content.getBytes(UTF_8));
    assertThat(body.getEncoding()).hasValue(UTF_8);
    assertThat(body.isBinary()).isFalse();
    assertThat(body.asString()).isEqualTo(content);
  }

  @Test
  void requestWithoutBodyHasNullBodyAndCharsetZeroLengthAndIsBinary() {
    Request request = createGetRequestWithNullBody();

    assertThat(request.body()).isNull();
    assertThat(request.charset()).isNull();
    assertThat(request.isBinary()).isTrue();
    assertThat(request.length()).isZero();
  }

  @Test
  void toStringOfRequestWithoutBodyOmitsBodySection() {
    Request request = createGetRequestWithNullBody();

    assertThat(request).hasToString("GET http://example.com HTTP/1.1\n");
  }

  @Test
  void requestBuiltFromTemplateWithoutBodyOmitsBodyFromToString() {
    Request request =
        new RequestTemplate()
            .method(HttpMethod.GET)
            .target("http://example.com")
            .resolve(Collections.emptyMap())
            .request();

    assertThat(request).hasToString("GET http://example.com HTTP/1.1\n");
  }

  @Test
  void binaryBodyWithoutCharsetPrintsBinaryDataInToString() {
    Request request =
        new RequestTemplate()
            .method(HttpMethod.POST)
            .target("http://example.com")
            .body(new byte[] {1, 2, 3}, null)
            .resolve(Collections.emptyMap())
            .request();

    assertThat(request)
        .hasToString("POST http://example.com HTTP/1.1\nContent-Length: 3\n\nBinary data");
  }

  @Test
  @DefaultLocale("tr-TR")
  void lowercaseMethodNameIsNormalizedRegardlessOfDefaultLocale() {
    Request request =
        Request.create("options", "http://example.com", Collections.emptyMap(), null, null);

    assertThat(request.httpMethod()).isEqualTo(HttpMethod.OPTIONS);
  }

  private static Request createGetRequestWithNullBody() {
    return Request.create(
        HttpMethod.GET, "http://example.com", Collections.emptyMap(), (Body) null, null);
  }
}
