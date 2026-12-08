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
package feign.cdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Capability;
import feign.Client;
import feign.Feign;
import feign.InvocationContext;
import feign.Request;
import feign.RequestInterceptor;
import feign.RequestLine;
import feign.RequestTemplate;
import feign.Response;
import feign.ResponseInterceptor;
import feign.RetryContext;
import feign.RetryPolicy;
import feign.core.DefaultClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FeignExtensionTest {

  private final MockWebServer server = new MockWebServer();
  private WeldContainer container;

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void tearDown() throws IOException {
    if (container != null) {
      container.close();
    }
    server.close();
  }

  @FeignClient(url = "http://greeting", requestInterceptors = MockServerRedirect.class)
  interface GreetingApi {
    @RequestLine("GET /greeting")
    String greet();
  }

  static class GreetingService {
    @Inject GreetingApi api;
  }

  @Test
  void injectsAnnotatedClient() throws Exception {
    start(GreetingApi.class, GreetingService.class, MockServerRedirect.class);
    server.enqueue(new MockResponse.Builder().body("hello").build());

    assertThat(container.select(GreetingService.class).get().api.greet()).isEqualTo("hello");
    assertThat(server.takeRequest().getTarget()).isEqualTo("/greeting");
  }

  @Test
  void discoversClientsInAnnotatedBeanArchive() throws Exception {
    container = new Weld(UUID.randomUUID().toString()).initialize();
    container.select(MockServerRedirect.class).get().redirectTo(server.url("/").toString());
    server.enqueue(new MockResponse.Builder().body("hello").build());

    assertThat(container.select(GreetingApi.class).get().greet()).isEqualTo("hello");
  }

  @FeignClient(
      url = "http://shout",
      requestInterceptors = MockServerRedirect.class,
      responseInterceptors = UpperCase.class)
  interface ShoutApi {
    @RequestLine("GET /")
    String shout();
  }

  public static class UpperCase implements ResponseInterceptor {
    @Override
    public Object intercept(InvocationContext context, Chain chain) throws Exception {
      return ((String) chain.next(context)).toUpperCase();
    }
  }

  @Test
  void appliesResponseInterceptors() throws Exception {
    start(ShoutApi.class, MockServerRedirect.class);
    server.enqueue(new MockResponse.Builder().body("hello").build());

    assertThat(container.select(ShoutApi.class).get().shout()).isEqualTo("HELLO");
  }

  @ApplicationScoped
  @FeignClient(url = "http://scoped", requestInterceptors = MockServerRedirect.class)
  interface ApplicationScopedApi {
    @RequestLine("GET /")
    String get();
  }

  @Singleton
  @FeignClient(url = "http://singleton")
  interface SingletonApi {
    @RequestLine("GET /")
    String get();
  }

  @FeignClient(url = "http://dependent")
  interface DependentApi {
    @RequestLine("GET /")
    String get();
  }

  @Test
  void usesScopeDeclaredOnInterface() throws Exception {
    start(
        ApplicationScopedApi.class,
        SingletonApi.class,
        DependentApi.class,
        MockServerRedirect.class);
    server.enqueue(new MockResponse.Builder().body("scoped").build());

    assertThat(scopeOf(ApplicationScopedApi.class)).isEqualTo(ApplicationScoped.class);
    assertThat(scopeOf(SingletonApi.class)).isEqualTo(Singleton.class);
    assertThat(scopeOf(DependentApi.class)).isEqualTo(Dependent.class);
    assertThat(container.select(SingletonApi.class).get())
        .isSameAs(container.select(SingletonApi.class).get());
    assertThat(container.select(DependentApi.class).get())
        .isNotSameAs(container.select(DependentApi.class).get());
    assertThat(container.select(ApplicationScopedApi.class).get().get()).isEqualTo("scoped");
  }

  @FeignClient(url = "http://delegating", requestInterceptors = MockServerRedirect.class)
  interface DelegatingApi {
    @RequestLine("POST /")
    String invoke();
  }

  static class BuilderProducer {
    @Produces
    Feign.Builder builder() {
      return Feign.builder()
          .errorDecoder((methodKey, response) -> {
            throw new IllegalStateException(
                "Error " + response.status() + " while invoking " + methodKey);
          });
    }
  }

  @Test
  void startsFromProducedBuilder() throws Exception {
    start(DelegatingApi.class, BuilderProducer.class, MockServerRedirect.class);
    DelegatingApi api = container.select(DelegatingApi.class).get();
    server.enqueue(new MockResponse.Builder().code(500).body("Failure").build());
    server.enqueue(new MockResponse.Builder().body("Success").build());

    assertThatThrownBy(api::invoke)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Error 500 while invoking DelegatingApi#invoke()");
    assertThat(api.invoke()).isEqualTo("Success");
  }

  static class SharedBuilderProducer {
    @Produces
    @Singleton
    Feign.Builder builder() {
      return Feign.builder();
    }
  }

  @Test
  void rejectsSharedBuilder() {
    assertThatThrownBy(() -> start(DelegatingApi.class, SharedBuilderProducer.class))
        .isInstanceOf(DeploymentException.class)
        .hasMessageContaining("must be @Dependent");
  }

  @FeignClient(
      url = "http://configured",
      client = RecordingClient.class,
      requestInterceptors = MockServerRedirect.class,
      capabilities = CountingCapability.class,
      retryPolicy = RetryOn503.class,
      dismiss404 = true,
      connectTimeoutMillis = 1234,
      readTimeoutMillis = 5678,
      followRedirects = false)
  interface ConfiguredApi {
    @RequestLine("GET /")
    String get();
  }

  @ApplicationScoped
  public static class RecordingClient implements Client {
    private final Client delegate = new DefaultClient(null, null);
    private volatile Request.Options options;

    Request.Options lastOptions() {
      return options;
    }

    @Override
    public Response execute(Request request, Request.Options options) throws IOException {
      this.options = options;
      return delegate.execute(request, options);
    }
  }

  @Singleton
  public static class CountingCapability implements Capability {
    private final AtomicInteger enrichedClients = new AtomicInteger();

    int enrichedClients() {
      return enrichedClients.get();
    }

    @Override
    public Client enrich(Client client) {
      enrichedClients.incrementAndGet();
      return client;
    }
  }

  public static class RetryOn503 implements RetryPolicy {
    private final RetryPolicy delegate =
        RetryPolicy.builder()
            .maxAttempts(2)
            .backoff(Duration.ofMillis(1), Duration.ofMillis(1), 1)
            .retryOnStatus(503)
            .build();

    @Override
    public Optional<Duration> findRetryDelay(RetryContext context) {
      return delegate.findRetryDelay(context);
    }
  }

  @Test
  void appliesBuilderAttributes() throws Exception {
    start(
        ConfiguredApi.class,
        RecordingClient.class,
        CountingCapability.class,
        MockServerRedirect.class);
    ConfiguredApi api = container.select(ConfiguredApi.class).get();
    server.enqueue(new MockResponse.Builder().code(503).build());
    server.enqueue(new MockResponse.Builder().body("retried").build());
    server.enqueue(new MockResponse.Builder().code(404).build());

    assertThat(api.get()).isEqualTo("retried");
    assertThat(server.getRequestCount()).isEqualTo(2);
    assertThat(api.get()).isNull();
    Request.Options options = container.select(RecordingClient.class).get().lastOptions();
    assertThat(options.connectTimeoutMillis()).isEqualTo(1234);
    assertThat(options.readTimeoutMillis()).isEqualTo(5678);
    assertThat(options.isFollowRedirects()).isFalse();
    assertThat(container.select(CountingCapability.class).get().enrichedClients()).isEqualTo(1);
  }

  @FeignClient(url = "http://broken", client = NoDefaultConstructorClient.class)
  interface BrokenApi {
    @RequestLine("GET /")
    String get();
  }

  public static class NoDefaultConstructorClient extends DefaultClient {
    public NoDefaultConstructorClient(String ignored) {
      super(null, null);
    }
  }

  @Test
  void explainsComponentThatCannotBeCreated() {
    start(BrokenApi.class);

    assertThatThrownBy(() -> container.select(BrokenApi.class).get())
        .hasMessageContaining(
            NoDefaultConstructorClient.class.getName()
                + " is neither a CDI bean nor has a no-argument constructor");
  }

  @ApplicationScoped
  public static class MockServerRedirect implements RequestInterceptor {
    private volatile String target;

    void redirectTo(String target) {
      this.target = target;
    }

    @Override
    public void apply(RequestTemplate template) {
      template.target(target);
    }
  }

  private void start(Class<?>... beanClasses) {
    container =
        new Weld(UUID.randomUUID().toString())
            .disableDiscovery()
            .addExtension(new FeignExtension())
            .addBeanClasses(beanClasses)
            .initialize();
    container.select(MockServerRedirect.class).stream()
        .forEach(redirect -> redirect.redirectTo(server.url("/").toString()));
  }

  private Class<?> scopeOf(Class<?> type) {
    BeanManager beanManager = container.getBeanManager();
    Bean<?> bean = beanManager.resolve(beanManager.getBeans(type));
    return bean.getScope();
  }
}
