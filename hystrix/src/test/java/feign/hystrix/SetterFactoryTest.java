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
package feign.hystrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.netflix.config.ConfigurationManager;
import com.netflix.hystrix.HystrixCommand;
import com.netflix.hystrix.HystrixCommandGroupKey;
import com.netflix.hystrix.HystrixCommandKey;
import com.netflix.hystrix.HystrixCommandProperties;
import com.netflix.hystrix.exception.HystrixRuntimeException;
import feign.Feign;
import feign.Request;
import feign.RequestLine;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class SetterFactoryTest {

  interface TestInterface {
    @RequestLine("POST /")
    String invoke();
  }

  interface ArchaiusTimeoutInterface {
    @RequestLine("GET /slow")
    String slow();
  }

  public final MockWebServer server = new MockWebServer();

  @Test
  void customSetter() {

    server.enqueue(new MockResponse.Builder().code(500).build());

    SetterFactory commandKeyIsRequestLine =
        (target, method) -> {
          String groupKey = target.name();
          String commandKey = method.getAnnotation(RequestLine.class).value();
          return HystrixCommand.Setter.withGroupKey(HystrixCommandGroupKey.Factory.asKey(groupKey))
              .andCommandKey(HystrixCommandKey.Factory.asKey(commandKey));
        };

    TestInterface api =
        HystrixFeign.builder()
            .setterFactory(commandKeyIsRequestLine)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    Throwable exception =
        assertThatExceptionOfType(HystrixRuntimeException.class)
            .isThrownBy(() -> api.invoke())
            .actual();
    assertThat(exception.getMessage()).contains("POST / failed and no fallback available.");
  }

  @BeforeEach
  void setUp() throws IOException {
    server.start();
  }

  @Test
  void requestOptionsDoNotOverrideHystrixCommandTimeout() {
    server.enqueue(
        new MockResponse.Builder().body("ok").bodyDelay(500, TimeUnit.MILLISECONDS).build());

    SetterFactory shortHystrixTimeout =
        (target, method) ->
            HystrixCommand.Setter.withGroupKey(HystrixCommandGroupKey.Factory.asKey(target.name()))
                .andCommandKey(HystrixCommandKey.Factory.asKey("short-hystrix-timeout"))
                .andCommandPropertiesDefaults(
                    HystrixCommandProperties.Setter().withExecutionTimeoutInMilliseconds(100));

    TestInterface api =
        HystrixFeign.builder()
            .options(new Request.Options(5, TimeUnit.SECONDS, 5, TimeUnit.SECONDS, true))
            .setterFactory(shortHystrixTimeout)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    HystrixRuntimeException exception =
        assertThrows(HystrixRuntimeException.class, () -> api.invoke());
    assertThat(exception.getFailureType()).isEqualTo(HystrixRuntimeException.FailureType.TIMEOUT);
    assertThat(exception.getMessage())
        .contains("short-hystrix-timeout timed-out and no fallback available.");
  }

  @Test
  void setterFactoryOverridesDefaultHystrixExecutionTimeout() {
    server.enqueue(
        new MockResponse.Builder().body("ok").bodyDelay(1200, TimeUnit.MILLISECONDS).build());

    SetterFactory extendedHystrixTimeout =
        (target, method) ->
            HystrixCommand.Setter.withGroupKey(HystrixCommandGroupKey.Factory.asKey(target.name()))
                .andCommandKey(HystrixCommandKey.Factory.asKey("extended-hystrix-timeout"))
                .andCommandPropertiesDefaults(
                    HystrixCommandProperties.Setter().withExecutionTimeoutInMilliseconds(3000));

    TestInterface api =
        HystrixFeign.builder()
            .setterFactory(extendedHystrixTimeout)
            .target(TestInterface.class, "http://localhost:" + server.getPort());

    assertThat(api.invoke()).isEqualTo("ok");
  }

  @Test
  void archaiusPropertyOverridesHystrixExecutionTimeoutForDefaultCommandKey() throws Exception {
    server.enqueue(
        new MockResponse.Builder().body("ok").bodyDelay(500, TimeUnit.MILLISECONDS).build());

    String commandKey =
        Feign.configKey(
            ArchaiusTimeoutInterface.class, ArchaiusTimeoutInterface.class.getMethod("slow"));
    String propertyKey =
        "hystrix.command." + commandKey + ".execution.isolation.thread.timeoutInMilliseconds";
    ConfigurationManager.getConfigInstance().setProperty(propertyKey, 100);
    try {
      ArchaiusTimeoutInterface api =
          HystrixFeign.builder()
              .options(new Request.Options(5, TimeUnit.SECONDS, 5, TimeUnit.SECONDS, true))
              .target(ArchaiusTimeoutInterface.class, "http://localhost:" + server.getPort());

      HystrixRuntimeException exception =
          assertThrows(HystrixRuntimeException.class, () -> api.slow());
      assertThat(exception.getFailureType()).isEqualTo(HystrixRuntimeException.FailureType.TIMEOUT);
      assertThat(exception.getMessage())
          .contains(commandKey + " timed-out and no fallback available.");
    } finally {
      ConfigurationManager.getConfigInstance().clearProperty(propertyKey);
    }
  }

  @AfterEach
  void afterEachTest() throws IOException {
    server.close();
  }
}
