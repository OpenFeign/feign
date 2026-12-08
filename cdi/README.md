Feign CDI
=========

This module lets you `@Inject` Feign clients with Jakarta Contexts and Dependency Injection (CDI 4). It needs Java 11 or later and any CDI 4 container, such as Weld or OpenWebBeans.

Add the dependency:

```xml
<dependency>
  <groupId>io.github.openfeign</groupId>
  <artifactId>feign-cdi</artifactId>
  <version>${feign.version}</version>
</dependency>
```

Annotate a Feign interface with `@FeignClient` and inject it:

```java
@FeignClient(url = "https://api.github.com", decoder = GsonDecoder.class)
interface GitHub {
  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@Param("owner") String owner, @Param("repo") String repo);
}

@ApplicationScoped
class Contributors {
  @Inject GitHub github;
}
```

The jar registers `feign.cdi.FeignExtension` in `META-INF/services/jakarta.enterprise.inject.spi.Extension`, so the container finds it on its own. `@FeignClient` is a stereotype. This means interfaces are discovered even in the default `bean-discovery-mode="annotated"`.

### @FeignClient attributes

The defaults leave the builder as it is.

| Attribute | Default | Builder call |
| --- | --- | --- |
| `url` | required | `target(type, url)` |
| `client` | builder's | `client(...)` |
| `contract` | builder's | `contract(...)` |
| `encoder` | builder's | `encoder(...)` |
| `decoder` | builder's | `decoder(...)` |
| `errorDecoder` | builder's | `errorDecoder(...)` |
| `logger` | builder's | `logger(...)` |
| `logLevel` | `NONE`, which keeps the builder's level | `logLevel(...)` |
| `invocationHandlerFactory` | builder's | `invocationHandlerFactory(...)` |
| `requestInterceptors` | none | `requestInterceptor(...)` for each |
| `responseInterceptors` | none | `responseInterceptor(...)` for each, chained in order |
| `methodInterceptors` | none | `methodInterceptor(...)` for each |
| `capabilities` | none | `addCapability(...)` for each |
| `retryPolicy` | builder's | `retryPolicy(...)`; once set, `retryer` is ignored |
| `retryer` | builder's | `retryer(...)`. This is deprecated. Use `retryPolicy` instead |
| `dismiss404` | `false` | `dismiss404()` |
| `connectTimeoutMillis` | `-1` | `options(...)` |
| `readTimeoutMillis` | `-1` | `options(...)` |
| `followRedirects` | `true` | `options(...)` |

The module looks up each class you name as a CDI bean. Beans in any scope work, and `@Dependent` instances are destroyed with the client. If no bean exists, it creates the class with its no-argument constructor. A `Capability` bean must be `@Dependent` or `@Singleton`. Normal scopes such as `@ApplicationScoped` don't work for it, because its interface can't be proxied.

Setting any of `connectTimeoutMillis`, `readTimeoutMillis` or `followRedirects` replaces the builder's `Request.Options`. A timeout left at `-1` then falls back to Feign's default: 10 seconds to connect and 60 seconds to read.

```java
@FeignClient(
    url = "https://api.example.com",
    client = OkHttpClient.class,
    responseInterceptors = AuditInterceptor.class,
    retryPolicy = RetryOnUnavailable.class,
    dismiss404 = true,
    readTimeoutMillis = 5_000)
interface Inventory { ... }

public class RetryOnUnavailable implements RetryPolicy {
  private final RetryPolicy delegate =
      RetryPolicy.builder().maxAttempts(3).retryOnStatus(503).build();

  @Override
  public Optional<Duration> findRetryDelay(RetryContext context) {
    return delegate.findRetryDelay(context);
  }
}
```

### Scopes

The client bean uses the scope declared on the interface, such as `@ApplicationScoped`, `@RequestScoped` or `@Singleton`. If none is declared, it uses `@Dependent`.

### Sharing configuration with a produced `Feign.Builder`

If the application produces a `Feign.Builder`, every client starts from it. The client's own `@FeignClient` attributes are applied after that. The producer must be `@Dependent`, because each client changes its own builder. A builder with another scope fails deployment.

```java
public class FeignConfiguration {
  @Produces
  Feign.Builder builder() {
    return Feign.builder().encoder(new GsonEncoder()).decoder(new GsonDecoder());
  }
}
```

### Migrating from io.github.openfeign.cdi:feign-cdi

The standalone `io.github.openfeign.cdi:feign-cdi:0.1.6` artifact used `javax.enterprise`. It is replaced by this module:

- Change the coordinates to `io.github.openfeign:feign-cdi`, and move from `javax.*` to `jakarta.*` (CDI 4).
- The packages `feign.cdi.api` and `feign.cdi.impl` are now one package, `feign.cdi`. `CDIClient` is gone. Leave `client` unset to get the builder's default client.
- `decode404` is now `dismiss404`.
- `connectTimeoutMillis` and `readTimeoutMillis` default to `-1`, which keeps the builder's options. Before, they always set 10 and 60 seconds.
- The scope declared on the interface is used. Before, every client was `@Dependent` ([feign-cdi#8](https://github.com/OpenFeign/feign-cdi/issues/8)).
- A produced `Feign.Builder` no longer disables the annotation. Its attributes are applied on top of the produced builder.
- New attributes: `responseInterceptors` ([feign-cdi#9](https://github.com/OpenFeign/feign-cdi/issues/9)), `methodInterceptors`, `capabilities`, `retryPolicy` and `followRedirects`.
