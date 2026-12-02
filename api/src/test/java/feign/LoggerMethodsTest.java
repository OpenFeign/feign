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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import feign.Logger.Level;
import java.io.ByteArrayInputStream;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class LoggerMethodsTest {

  Logger logger =
      new Logger() {
        @Override
        protected void log(String configKey, String format, Object... args) {}
      };

  @Test
  void loggingDoesNotCloseStreamingBodyUntilCallerDoes() throws Exception {
    Request request =
        Request.create(Request.HttpMethod.GET, "/api", Collections.emptyMap(), null, null);
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .request(request)
            .headers(Collections.emptyMap())
            .body(new ByteArrayInputStream("some text".getBytes(UTF_8)), null)
            .build();
    Response.Body spyBody = spy(response.body());
    response = response.toBuilder().body(spyBody).build();

    Response logged = logger.listenerAt(Level.FULL).onResponse("someMethod()", response, 100);

    verify(spyBody, never()).close();
    logged.close();
    verify(spyBody).close();
  }

  @Test
  void atLeastReturnsTrueForEqualLevel() {
    assertThat(Level.BASIC.atLeast(Level.BASIC)).isTrue();
  }

  @Test
  void atLeastReturnsTrueWhenMoreVerbose() {
    assertThat(Level.FULL.atLeast(Level.HEADERS)).isTrue();
  }

  @Test
  void atLeastReturnsFalseWhenLessVerbose() {
    assertThat(Level.NONE.atLeast(Level.FULL)).isFalse();
  }
}
