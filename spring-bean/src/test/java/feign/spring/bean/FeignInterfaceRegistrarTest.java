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
package feign.spring.bean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Feign;
import feign.Request;
import feign.spring.bean.clients.ClientsConfiguration;
import feign.spring.bean.clients.ConfiguredApi;
import feign.spring.bean.clients.GreetingApi;
import feign.spring.bean.clients.TenantHeader;
import feign.spring.bean.controller.ControllerApi;
import java.io.IOException;
import java.util.Map;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.core.env.MapPropertySource;

class FeignInterfaceRegistrarTest {

  private final MockWebServer server = new MockWebServer();
  private AnnotationConfigApplicationContext context;

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void tearDown() throws IOException {
    if (context != null) {
      context.close();
    }
    server.close();
  }

  static class GreetingService {
    @Autowired GreetingApi api;
  }

  @Test
  void injectsByTypeWithPlaceholderUrl() throws Exception {
    start(GreetingService.class);
    server.enqueue(new MockResponse.Builder().body("hello").build());

    assertThat(context.getBean(GreetingService.class).api.greet()).isEqualTo("HELLO");
    assertThat(context.getBeanNamesForType(GreetingApi.class))
        .containsExactly(GreetingApi.class.getName());
    assertThat(server.takeRequest().getTarget()).isEqualTo("/greeting");
  }

  @Test
  void instantiatesComponentsThatAreNotBeans() throws Exception {
    start();
    server.enqueue(new MockResponse.Builder().body("hello").build());

    context.getBean(GreetingApi.class).greet();

    assertThat(server.takeRequest().getHeaders().get("X-Tenant")).isEqualTo("none");
  }

  @Configuration(proxyBeanMethods = false)
  static class TenantConfiguration {
    @Bean
    TenantHeader tenantHeader() {
      return new TenantHeader("acme");
    }
  }

  @Test
  void usesComponentBeans() throws Exception {
    start(TenantConfiguration.class);
    server.enqueue(new MockResponse.Builder().body("hello").build());

    context.getBean(GreetingApi.class).greet();

    assertThat(server.takeRequest().getHeaders().get("X-Tenant")).isEqualTo("acme");
  }

  @Configuration(proxyBeanMethods = false)
  static class ComponentBeans {
    @Bean
    ConfiguredApi.RecordingClient recordingClient() {
      return new ConfiguredApi.RecordingClient();
    }

    @Bean
    ConfiguredApi.CountingCapability countingCapability() {
      return new ConfiguredApi.CountingCapability();
    }
  }

  @Test
  void appliesBuilderAttributes() throws Exception {
    start(ComponentBeans.class);
    ConfiguredApi api = context.getBean(ConfiguredApi.class);
    server.enqueue(new MockResponse.Builder().code(503).build());
    server.enqueue(new MockResponse.Builder().body("retried").build());
    server.enqueue(new MockResponse.Builder().code(404).build());

    assertThat(api.get()).isEqualTo("retried");
    assertThat(server.getRequestCount()).isEqualTo(2);
    assertThat(api.get()).isNull();
    Request.Options options = context.getBean(ConfiguredApi.RecordingClient.class).lastOptions();
    assertThat(options.connectTimeoutMillis()).isEqualTo(1234);
    assertThat(options.readTimeoutMillis()).isEqualTo(5678);
    assertThat(options.isFollowRedirects()).isFalse();
    assertThat(context.getBean(ConfiguredApi.CountingCapability.class).enrichedClients())
        .isEqualTo(1);
  }

  @Configuration(proxyBeanMethods = false)
  static class PrototypeBuilder {
    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    Feign.Builder builder() {
      return Feign.builder()
          .errorDecoder((methodKey, response) ->
              new IllegalStateException(
                  "Error " + response.status() + " while invoking " + methodKey));
    }
  }

  @Test
  void startsFromPrototypeBuilderBean() {
    start(PrototypeBuilder.class);
    server.enqueue(new MockResponse.Builder().code(500).build());

    assertThatThrownBy(() -> context.getBean(GreetingApi.class).greet())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Error 500 while invoking GreetingApi#greet()");
  }

  @Configuration(proxyBeanMethods = false)
  static class SingletonBuilder {
    @Bean
    Feign.Builder builder() {
      return Feign.builder();
    }
  }

  @Test
  void rejectsSingletonBuilderBean() {
    start(SingletonBuilder.class);

    assertThatThrownBy(() -> context.getBean(GreetingApi.class))
        .rootCause()
        .hasMessageContaining("Feign.Builder bean 'builder' must be prototype-scoped");
  }

  @Configuration(proxyBeanMethods = false)
  @EnableFeignInterfaces(basePackageClasses = ControllerApi.class)
  static class ControllerClients {}

  @Test
  void rejectsControllerInterfaces() {
    assertThatThrownBy(() -> new AnnotationConfigApplicationContext(ControllerClients.class))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(ControllerApi.class.getName() + " must not be a @Controller");
  }

  private void start(Class<?>... configurations) {
    context = new AnnotationConfigApplicationContext();
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(
            new MapPropertySource("test", Map.of("greeting.url", server.url("/").toString())));
    context.register(ClientsConfiguration.class);
    if (configurations.length > 0) {
      context.register(configurations);
    }
    context.refresh();
  }
}
