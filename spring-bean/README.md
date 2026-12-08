Feign Spring Bean
=================

This module registers Feign interfaces as Spring beans, so you can inject them by type. It needs Java 17. It is built against Spring Framework 7.1 and Spring Boot 4.2, and its tests also run on Spring Framework 6.2 and Spring Boot 3.5. It works with Spring Boot, but doesn't need it.

Add the dependency:

```xml
<dependency>
  <groupId>io.github.openfeign</groupId>
  <artifactId>feign-spring-bean</artifactId>
  <version>${feign.version}</version>
</dependency>
```

Annotate an interface with `@FeignInterface`, enable scanning with `@EnableFeignInterfaces`, and inject the interface:

```java
@FeignInterface(url = "${github.url:https://api.github.com}", decoder = GsonDecoder.class)
public interface GitHub {
  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@Param("owner") String owner, @Param("repo") String repo);
}

@Configuration
@EnableFeignInterfaces
class ClientConfiguration {}

@Service
class Contributors {
  Contributors(GitHub github) { ... }
}
```

`@EnableFeignInterfaces` scans `basePackages` and the packages of `basePackageClasses`. If neither is set, it scans the package of the annotated class. Each interface becomes a singleton bean whose type is the interface and whose name is the interface's fully qualified name.

### @FeignInterface attributes

The defaults leave the builder as it is.

| Attribute | Default | Builder call |
| --- | --- | --- |
| `url` | required. `${...}` placeholders are resolved from the `Environment` | `target(type, url)` |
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

If the context has a bean of a class you name, that bean is used. Otherwise the context creates a new instance with `createBean`, so constructor injection works.

Setting any of `connectTimeoutMillis`, `readTimeoutMillis` or `followRedirects` replaces the builder's `Request.Options`. A timeout left at `-1` then falls back to Feign's default: 10 seconds to connect and 60 seconds to read.

### Sharing configuration with a `Feign.Builder` bean

If the context has a `Feign.Builder` bean, every interface starts from it. The interface's own `@FeignInterface` attributes are applied after that. The bean must be prototype-scoped, because each interface changes its own builder. A singleton builder fails when the client is created.

```java
@Bean
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
Feign.Builder feignBuilder() {
  return Feign.builder().encoder(new GsonEncoder()).decoder(new GsonDecoder());
}
```

### Spring Boot

With `spring-boot-autoconfigure` on the classpath, `FeignInterfaceAutoConfiguration` provides:

- a prototype-scoped `Feign.Builder` that uses the context's `Contract` bean, if there is one
- a `SpringContract` bean, if `feign-spring` is on the classpath, so `@GetMapping`, `@PathVariable` and similar annotations describe requests

Both back off when the application defines its own bean. The whole auto-configuration backs off when Spring Cloud OpenFeign is on the classpath. You still need `@EnableFeignInterfaces`.

### Server-side mappings

A Feign interface describes requests the application makes, not requests it serves. On Spring 6 and later, Spring MVC only maps beans whose type is annotated with `@Controller`. So an interface with `@RequestMapping` and `@GetMapping` is not exposed as an endpoint. An interface annotated with `@Controller` or `@RestController` would be exposed, so `@EnableFeignInterfaces` rejects it at startup.

### Coming from Spring Cloud OpenFeign

The annotations are named `@FeignInterface` and `@EnableFeignInterfaces`, not `@FeignClient` and `@EnableFeignClients`. This lets the two never be confused in imports, and lets an application migrate one interface at a time.

The differences:

- **Configuration lives on the annotation.** It is not in per-client child contexts, `configuration` classes or `spring.cloud.openfeign.*` properties. Only `url` is resolved from the `Environment`.
- **The URL is required.** There is no `name` or `value` lookup through Spring Cloud LoadBalancer or service discovery. To get load balancing, set a `client` that provides it.
- **No fallbacks or circuit breakers.** Add them with a `Capability`, a `MethodInterceptor` or a client wrapper.
- **No `@FeignClient(primary)`, `qualifiers` or `contextId`.** Each bean is named after the interface's fully qualified name.
- **The default contract is Feign's own.** It becomes `SpringContract` only through the Boot auto-configuration, or if you set `contract = SpringContract.class`.
- **They don't run together.** When Spring Cloud OpenFeign is on the classpath, the auto-configuration stays off. `@EnableFeignInterfaces` still works, but you must supply any builder and contract yourself.
