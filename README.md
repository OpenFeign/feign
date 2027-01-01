<p align="center"><img src="src/docs/feign-logo.svg" alt="Feign logo" width="160"></p>

# Feign simplifies the process of writing Java HTTP clients

[![Join the chat at https://gitter.im/OpenFeign/feign](https://badges.gitter.im/Join%20Chat.svg)](https://gitter.im/OpenFeign/feign?utm_source=badge&utm_medium=badge&utm_campaign=pr-badge&utm_content=badge)
[![Build](https://github.com/OpenFeign/feign/actions/workflows/build.yml/badge.svg?branch=master)](https://github.com/OpenFeign/feign/actions/workflows/build.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.openfeign/feign-core)](https://central.sonatype.com/artifact/io.github.openfeign/feign-core)

Feign is a Java to HTTP client binder inspired by [Retrofit](https://github.com/square/retrofit), [JAXRS-2.0](https://jax-rs-spec.java.net/nonav/2.0/apidocs/index.html), and [WebSocket](http://www.oracle.com/technetwork/articles/java/jsr356-1937161.html).  Feign's first goal was reducing the complexity of binding [Denominator](https://github.com/Netflix/Denominator) uniformly to HTTP APIs regardless of [ReSTfulness](http://www.slideshare.net/adrianfcole/99problems).

---
### Why Feign and not X?

Feign is a declarative HTTP client: you describe an API as a Java interface, and Feign generates the implementation that builds, sends, and decodes the requests. You write (and unit-test) the interface your application actually depends on, and mock it in tests like any other interface.

When comparing Feign to the alternatives:

- **Plain HTTP toolkits (OkHttp, Apache HttpClient, UniRest)** - these libraries provide the transport: connections, pooling, and low-level request/response objects. Feign does not replace them; it runs on top of a pluggable [`Client`](#client) (Apache HttpClient, OkHttp, Google HTTP Client, or the Java 11 HttpClient). What Feign adds is the interface layer, templated URLs, retries, error handling, and pluggable encoders and decoders.
- **Retrofit** - the closest relative (Feign was inspired by it). Retrofit is a fine choice, especially on Android. Feign focuses on server-side Java 8+ applications and integrates with the wider JVM ecosystem: `HystrixFeign` for circuit breaking, Micrometer and Dropwizard metrics, SLF4J logging, JAX-RS annotations via the `jaxrs` contract, async calls via `CompletableFuture`, and Spring Cloud OpenFeign for Spring applications.
- **JAX-RS clients (Jersey, CXF)** - a JAX-RS runtime gives you both server and client tooling, and typed clients are built around the server-side annotation model. With Feign you write a plain interface - annotated with standard JAX-RS annotations if you like (`JAXRSContract`) - and get a working client without hosting a JAX-RS runtime.
- **Akka HTTP Client** - a Scala toolkit built around the actor model. Feign serves the same need for Java teams that prefer interfaces and blocking or `CompletableFuture`-based calls.

In short: choose Feign when you want HTTP API clients that are readable, mockable Java interfaces, with the transport, codec, metrics, and resilience layers selected from pluggable modules instead of baked in. Feign is limited to text-based APIs (JSON, XML, form data, ...); it is not a general-purpose HTTP toolkit.

### How does Feign work?

Feign works by processing annotations into a templatized request. Arguments are applied to these templates in a straightforward fashion before output.  Although Feign is limited to supporting text-based APIs, it dramatically simplifies system aspects such as replaying requests. Furthermore, Feign makes it easy to unit test your conversions knowing this.

### Java Version Compatibility

Feign 10.x and above are built on Java 8 and should work on Java 9, 10, and 11.  For those that need JDK 6 compatibility, please use Feign 9.x

To compile Feign itself from a checkout, see [Building from source](HACKING.md#building-from-source).

## Feature overview

This is a map with current key features provided by feign:

```mermaid
%%{init: {'theme': 'neutral'}}%%
flowchart LR
  %% Left Side: Serialization & Extensions
  J1([Jackson]) & J2([Jackson 3]) & J3([Jackson Jr]) & J4([GSON]) & J5([Moshi]) & J6([Fastjson2]) & J7([JSON-java]) --- JSON([JSON])
  X1([JAXB]) & X2([JAXB Jakarta]) & X3([Jackson JAXB]) & X4([Sax]) --- XML([XML])
  F1([Form]) & F2([Form Spring]) --- Form([Form])
  M_E1([Multi encoder - experimental]) & M_E2([Multi decoder - experimental]) --- Multi([Predicate-based])
  JSON & XML & Form & Multi --- Enc([encoders/decoders]) --- Feign([Feign])

  M1([Dropwizard Metrics 4]) & M2([Dropwizard Metrics 5]) & M3([Micrometer]) --- Metrics([metrics]) --- Feign

  I1([RequestInterceptor]) & I2([ResponseInterceptor]) --- Inter([interceptors])
  MI1([Bean Validation - JSR-303]) & MI2([Bean Validation - Jakarta]) & MI3([HTTP Cache - ETag / Last-Modified]) --- I3([MethodInterceptor]) --- Inter
  Inter --- Feign

  EX1([Hystrix]) & EX2([SLF4J]) & EX3([Mock]) & EX4([Annotation Error Decoder]) --- Extras([extras]) --- Feign

  %% Right Side: Clients, Contracts & Languages
  Feign --- Clients([clients]) --- C1([java.net.URL]) & C2([Apache HTTP]) & C3([Apache HC5]) & C4([Google HTTP]) & C5([Java 11 Http2]) & C6([OK Http]) & C7([Ribbon])
  Feign --- Async([async clients]) --- A1([java.net.URL]) & A2([Apache HC5]) & A3([OkHttp]) & A4([Vertx]) & A5([Reactive Wrappers])
  Feign --- Contracts([contracts]) --- CT1([Feign]) & CT2([JAX-RS]) & CT3([JAX-RS 2]) & CT4([JAX-RS 3 / Jakarta]) & CT5([JAX-RS 4]) & CT6([Spring]) & CT7([SOAP]) & CT8([SOAP Jakarta]) & CT9([Spring boot - 3rd party])
  Feign --- Lang([language]) --- L1([Kotlin]) & L2([GraphQL])
```

# Roadmap
## Feign 11 and beyond
Making _API_ clients easier

Short Term - What we're working on now. ⏰
---
* Response Caching
  * Support caching of api responses.  Allow for users to define under what conditions a response is eligible for caching and what type of caching mechanism should be used.
  * Support in-memory caching and external cache implementations (EhCache, Google, Spring, etc...)
* Complete URI Template expression support
  * Support [level 1 through level 4](https://tools.ietf.org/html/rfc6570#section-1.2) URI template expressions. Available on 13.x behind the `feign.template.rfc6570` system property.
  * Use [URI Templates TCK](https://github.com/uri-templates/uritemplate-test) to verify compliance.
* `Logger` API refactor
  * Refactor the `Logger` API to adhere closer to frameworks like SLF4J providing a common mental model for logging within Feign.  This model will be used by Feign itself throughout and provide clearer direction on how the `Logger` will be used.
* `Retry` API refactor
  * Refactor the `Retry` API to support user-supplied conditions and better control over back-off policies. **This may result in non-backward-compatible breaking changes**

Medium Term - What's up next. ⏲
---
* Async execution support via `CompletableFuture`
  * Allow for `Future` chaining and executor management for the request/response lifecycle.  **Implementation will require non-backward-compatible breaking changes**.  However this feature is required before Reactive execution can be considered.
* Reactive execution support via [Reactive Streams](https://www.reactive-streams.org/)
  * For JDK 9+, consider a native implementation that uses `java.util.concurrent.Flow`.
  * Support for [Project Reactor](https://projectreactor.io/) and [RxJava 2+](https://github.com/ReactiveX/RxJava) implementations on JDK 8.

Long Term - The future ☁️
---
* Additional Circuit Breaker Support.
  * Support additional Circuit Breaker implementations like [Resilience4J](https://resilience4j.readme.io/) and Spring Circuit Breaker

---

# Usage

The feign library is available from [Maven Central](https://central.sonatype.com/artifact/io.github.openfeign/feign-core).

```xml
<dependency>
    <groupId>io.github.openfeign</groupId>
    <artifactId>feign-core</artifactId>
    <version>??feign.version??</version>
</dependency>
```

### Basics

Usage typically looks like this, an adaptation of the [canonical Retrofit sample](https://github.com/square/retrofit/blob/master/samples/src/main/java/com/example/retrofit/SimpleService.java).

```java
interface GitHub {
  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@Param("owner") String owner, @Param("repo") String repo);

  @RequestLine("POST /repos/{owner}/{repo}/issues")
  void createIssue(Issue issue, @Param("owner") String owner, @Param("repo") String repo);

}

public static class Contributor {
  String login;
  int contributions;
}

public static class Issue {
  String title;
  String body;
  List<String> assignees;
  int milestone;
  List<String> labels;
}

public class MyApp {
  public static void main(String... args) {
    GitHub github = Feign.builder()
                         .decoder(new GsonDecoder())
                         .target(GitHub.class, "https://api.github.com");

    // Fetch and print a list of the contributors to this library.
    List<Contributor> contributors = github.contributors("OpenFeign", "feign");
    for (Contributor contributor : contributors) {
      System.out.println(contributor.login + " (" + contributor.contributions + ")");
    }
  }
}
```

### Interface Annotations

Feign annotations define the `Contract` between the interface and how the underlying client
should work.  Feign's default contract defines the following annotations:

| Annotation     | Interface Target | Usage |
|----------------|------------------|-------|
| `@RequestLine` | Method           | Defines the `HttpMethod` and `UriTemplate` for request.  `Expressions`, values wrapped in curly-braces `{expression}` are resolved using their corresponding `@Param` annotated parameters. |
| `@Param`       | Parameter        | Defines a template variable, whose value will be used to resolve the corresponding template `Expression`, by name provided as annotation value. If value is missing it will try to get the name from bytecode method parameter name (if the code was compiled with `-parameters` flag). |
| `@Headers`     | Method, Type     | Defines a `HeaderTemplate`; a variation on a `UriTemplate`.  that uses `@Param` annotated values to resolve the corresponding `Expressions`.  When used on a `Type`, the template will be applied to every request.  When used on a `Method`, the template will apply only to the annotated method. |
| `@QueryMap`    | Parameter        | Defines a `Map` of name-value pairs, or POJO, to expand into a query string. |
| `@HeaderMap`   | Parameter        | Defines a `Map` of name-value pairs, to expand into `Http Headers` |
| `@Body`        | Method           | Defines a `Template`, similar to a `UriTemplate` and `HeaderTemplate`, that uses `@Param` annotated values to resolve the corresponding `Expressions`.|


> **Overriding the Request Line**
>
> If there is a need to target a request to a different host then the one supplied when the Feign client was created, or
> you want to supply a target host for each request, include a `java.net.URI` parameter and Feign will use that value
> as the request target.
>
> ```java
> @RequestLine("POST /repos/{owner}/{repo}/issues")
> void createIssue(URI host, Issue issue, @Param("owner") String owner, @Param("repo") String repo);
> ```
>

### Templates and Expressions

Feign `Expressions` represent Simple String Expressions (Level 1) as defined by [URI Template - RFC 6570](https://tools.ietf.org/html/rfc6570).  `Expressions` are expanded using
their corresponding `Param` annotated method parameters.

*Example*

```java
public interface GitHub {

  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@Param("owner") String owner, @Param("repo") String repository);

  class Contributor {
    String login;
    int contributions;
  }
}

public class MyApp {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                         .decoder(new GsonDecoder())
                         .target(GitHub.class, "https://api.github.com");

    /* The owner and repository parameters will be used to expand the owner and repo expressions
     * defined in the RequestLine.
     *
     * the resulting uri will be https://api.github.com/repos/OpenFeign/feign/contributors
     */
    github.contributors("OpenFeign", "feign");
  }
}
```

Expressions must be enclosed in curly braces `{}` and may contain regular expression patterns, separated by a colon `:`  to restrict
resolved values.  *Example* `owner` must be alphabetic. `{owner:[a-zA-Z]*}`

#### Request Parameter Expansion

`RequestLine` and `QueryMap` templates follow the [URI Template - RFC 6570](https://tools.ietf.org/html/rfc6570) specification for Level 1 templates, which specifies the following:

* Unresolved expressions are omitted.
* All literals and variable values are pct-encoded, if not already encoded or marked `encoded` via a `@Param` annotation.

We also have limited support for Level 3, Path Style Expressions, with the following restrictions:

* Maps and Lists are expanded by default.
* Only Single variable templates are supported.

Literal and scalar query values containing commas remain one value. Bind an `Iterable` or array
for repeated parameters. Keep comma data inside individual collection elements; literal commas
around a collection expression are interpreted as collection separators.

A custom `@Param` expander receives an array as a whole value. `Iterable` arguments are expanded
one element at a time.

*Examples:*

```
{;who}             ;who=fred
{;half}            ;half=50%25
{;empty}           ;empty=
{;list}            ;list=red;list=green;list=blue
{;map}             ;semi=%3B;dot=.;comma=%2C
```

```java
public interface MatrixService {

  @RequestLine("GET /repos{;owners}")
  List<Contributor> contributors(@Param("owners") List<String> owners);

  class Contributor {
    String login;
    int contributions;
  }
}
```

If `owners` in the above example is defined as `Matt, Jeff, Susan`, the uri will expand to `/repos;owners=Matt;owners=Jeff;owners=Susan` 

For more information see [RFC 6570, Section 3.2.7](https://datatracker.ietf.org/doc/html/rfc6570#section-3.2.7)

#### RFC 6570 Operators (opt-in)

Set the `feign.template.rfc6570` system property to `true`. This enables Level 2 to 4 operators
like `+ # . / ; ? &`. It also enables variable lists (`{x,y}`) and the explode modifier
(`{list*}`) in `@RequestLine` and query templates.

By default, this setting is off. When it is off, templates work the same as before.

Templates are parsed when the client is built. You must set this property before calling
`target(...)`. You can do this on the command line using `-Dfeign.template.rfc6570=true` or by
using `System.setProperty`.

```java
public interface Search {

  @RequestLine("GET /files/{+path}")
  Response file(@Param("path") String path);

  @RequestLine("GET /search{?q,page}")
  Response search(@Param("q") String q, @Param("page") Integer page);

  @RequestLine("GET /items{/id}{?tags*}")
  Response items(@Param("id") String id, @Param("tags") List<String> tags);
}
```

```
{+path}            docs/read%20me.txt   (reserved characters are kept)
{?q,page}          ?q=a%20b&page=2      (undefined variables are omitted)
{/id}{?tags*}      /42?tags=x&tags=y
?fixed=yes{&q}     ?fixed=yes&q=z
{x,y}              1,2
```

If you do not turn on this property, operator expressions stay as encoded literals (for example,
`{+path}` becomes `%7B+path%7D`). Also, `{x,y}` or `{list*}` will be read as a single variable
with that literal name. This variable never resolves and always expands to an empty string.
Turning on the property fixes both problems.

**Warning:** `{+x}` and `{#x}` do not encode reserved characters such as `/`, `?`, `#` and `@`.
Never pass untrusted values to them, because such a value can change the path, query or fragment
of the request.

Feign intentionally differs from the RFC in these ways, even when the property is enabled:

* `:` starts a regular expression, not a prefix length, so `{var:3}` is not supported.
* Single variable `{var}` and `{;var}` expressions work the same way as described above:
  * Maps expand as `key=value` pairs.
  * `{;list}` repeats the name for every member.
  * If a value is already pct-encoded, it is not encoded again.
* Variable names can also include `-`, `$`, `[` and `]`. If an expression is malformed, it stays
  as a literal instead of causing an error.
* Operators are not supported in `@Headers` and `@Body` templates.

The [uritemplate-test](https://github.com/uri-templates/uritemplate-test) suite tests
`UriTemplate` when the property is turned on. You can find a list of every deviation in
`core/src/test/resources/uritemplate-test/feign-expectations.json`.

#### Undefined vs. Empty Values ####

Undefined expressions are expressions where the value for the expression is an explicit `null` or no value is provided.
Per [URI Template - RFC 6570](https://tools.ietf.org/html/rfc6570), it is possible to provide an empty value
for an expression.  When Feign resolves an expression, it first determines if the value is defined, if it is then
the query parameter will remain.  If the expression is undefined, the query parameter is removed.  See below
for a complete breakdown.

*Empty String*
```java
public void test() {
   Map<String, Object> parameters = new LinkedHashMap<>();
   parameters.put("param", "");
   this.demoClient.test(parameters);
}
```
Result
```
http://localhost:8080/test?param
```

By default an empty value renders as a bare `param`, as it did before 13.19. Use `emptyQueryValueStrategy` on the builder
to pick another rendering. This applies to `@Param` expressions, request line literals such as `?param=`, `@QueryMap`
entries and queries added by interceptors. `null` values always remove the parameter.

| Strategy                                | Result                              |
|-----------------------------------------|-------------------------------------|
| `StandardEmptyQueryValueStrategy.BARE`  | `http://localhost:8080/test?param`  |
| `StandardEmptyQueryValueStrategy.KEEP`  | `http://localhost:8080/test?param=` |
| `StandardEmptyQueryValueStrategy.DROP`  | `http://localhost:8080/test`        |

```java
DemoClient client = Feign.builder()
    .emptyQueryValueStrategy(StandardEmptyQueryValueStrategy.KEEP)
    .target(DemoClient.class, "http://localhost:8080");
```

`EmptyQueryValueStrategy` is a functional interface, so a lambda can decide per parameter:

```java
Feign.builder()
    .emptyQueryValueStrategy((name, values) -> name.equals("filter")
        ? StandardEmptyQueryValueStrategy.KEEP.apply(name, values)
        : StandardEmptyQueryValueStrategy.DROP.apply(name, values));
```

*Missing*
```java
public void test() {
   Map<String, Object> parameters = new LinkedHashMap<>();
   this.demoClient.test(parameters);
}
```
Result
```
http://localhost:8080/test
```

*Undefined*
```java
public void test() {
   Map<String, Object> parameters = new LinkedHashMap<>();
   parameters.put("param", null);
   this.demoClient.test(parameters);
}
```
Result
```
http://localhost:8080/test
```

See [Advanced Usage](#advanced-usage) for more examples.

> **What about slashes? `/`**
>
> @RequestLine templates do not encode slash `/` characters by default.  To change this behavior, set the `decodeSlash` property on the `@RequestLine` to `false`.

> **What about plus? `+`**
>
> Per the URI specification, a `+` sign is allowed in both the path and query segments of a URI, however, handling of
> the symbol on the query can be inconsistent.  In some legacy systems, the `+` is equivalent to the a space.  Feign takes the approach of modern systems, where a
> `+` symbol should not represent a space and is explicitly encoded as `%2B` when found on a query string.
>
> If you wish to use `+` as a space, then use the literal ` ` character or encode the value directly as `%20`

##### Custom Expansion

The `@Param` annotation has an optional property `expander` allowing for complete control over the individual parameter's expansion.
The `expander` property must reference a class that implements the `Expander` interface:

```java
public interface Expander {
    String expand(Object value);
}
```
The result of this method adheres to the same rules stated above.  If the result is `null` or an empty string,
the value is omitted.  If the value is not pct-encoded, it will be.  See [Custom @Param Expansion](#custom-param-expansion) for more examples.

#### Request Headers Expansion

`Headers` and `HeaderMap` templates follow the same rules as [Request Parameter Expansion](#request-parameter-expansion)
with the following alterations:

* Unresolved expressions are omitted.  If the result is an empty header value, the entire header is removed.
* No pct-encoding is performed.

See [Headers](#headers) for examples.

> **A Note on `@Param` parameters and their names**:
>
> All expressions with the same name, regardless of their position on the `@RequestLine`, `@QueryMap`, `@BodyTemplate`, or `@Headers` will resolve to the same value.
> In the following example, the value of `contentType`, will be used to resolve both the header and path expression:
>
> ```java
> public interface ContentService {
>   @RequestLine("GET /api/documents/{contentType}")
>   @Headers("Accept: {contentType}")
>   String getDocumentByType(@Param("contentType") String type);
> }
>```
>
> Keep this in mind when designing your interfaces.

#### Request Body Expansion

`Body` templates follow the same rules as [Request Parameter Expansion](#request-parameter-expansion)
with the following alterations:

* Unresolved expressions are omitted.
* Expanded value will **not** be passed through an `Encoder` before being placed on the request body.
* A `Content-Type` header must be specified.  See [Body Templates](#body-templates) for examples.

---
### Customization

Feign has several aspects that can be customized.  
For simple cases, you can use `Feign.builder()` to construct an API interface with your custom components.<br>
For request setting, you can use `options(Request.Options options)` on `target()` to set connectTimeout, connectTimeoutUnit, readTimeout, readTimeoutUnit, followRedirects.<br>
For example:

```java
interface Bank {
  @RequestLine("POST /account/{id}")
  Account getAccountInfo(@Param("id") String id);
}

public class BankService {
  public static void main(String[] args) {
    Bank bank = Feign.builder()
        .decoder(new AccountDecoder())
        .options(new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true))
        .target(Bank.class, "https://api.examplebank.com");
  }
}
```

Feign always applies a `Request.Options` instance on every request. If you do not call
`.options(...)` on the builder (and do not pass a per-call `Request.Options` argument),
Feign uses `new Request.Options()` defaults: 10 seconds connect timeout, 60 seconds read
timeout, and `followRedirects = true`. Built-in HTTP clients (such as `OkHttpClient`,
`ApacheHttpClient`, `ApacheHttp5Client`, `Http2Client`, and `GoogleHttpClient`) apply these
values per request, overriding matching timeout and redirect settings configured directly on
the underlying HTTP client while preserving other client-specific settings (for example,
OkHttp's `writeTimeout` or Apache `RequestConfig`'s connection request timeout). Configure
connect/read timeouts and redirects through `Request.Options` rather than directly on the
wrapped client.

### Per-Call Timeouts

A synchronous client method can take a `Request.Options` argument to override the
builder settings for one invocation. Feign uses a non-null argument as request
configuration and does not serialize it into the request body.

```java
interface AccountApi {
  @RequestLine("GET /accounts/{id}")
  String getAccount(@Param("id") String id, Request.Options options);

  @RequestLine("GET /accounts/{id}")
  String getAccount(@Param("id") String id);
}

AccountApi api = Feign.builder()
    .options(new Request.Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, true))
    .target(AccountApi.class, "https://api.examplebank.com");

String account = api.getAccount("42",
    new Request.Options(5, TimeUnit.SECONDS, 5, TimeUnit.SECONDS, true));
```

`getAccount("42", options)` uses the supplied timeouts for that invocation.
In this example, `getAccount("42")` uses the builder defaults of 10 seconds to
connect and 60 seconds to read.

### Multiple Interfaces
Feign can produce multiple api interfaces.  These are defined as `Target<T>` (default `HardCodedTarget<T>`), which allow for dynamic discovery and decoration of requests prior to execution.

For example, the following pattern might decorate each request with the current url and auth token from the identity service.

```java
public class CloudService {
  public static void main(String[] args) {
    CloudDNS cloudDNS = Feign.builder()
      .target(new CloudIdentityTarget<CloudDNS>(user, apiKey));
  }

  class CloudIdentityTarget extends Target<CloudDNS> {
    /* implementation of a Target */
  }
}
```

### Examples
Feign includes example [GitHub](./example-github) and [Wikipedia](./example-wikipedia) clients. The denominator project can also be scraped for Feign in practice. Particularly, look at its [example daemon](https://github.com/Netflix/denominator/tree/master/example-daemon).

---
### Integrations
Feign intends to work well with other Open Source tools.  Modules are welcome to integrate with your favorite projects!

### Encoder/Decoder

#### Gson
[Gson](./gson) includes a codec you can use with a JSON API.

```java
GitHub github = Feign.builder()
                     .codec(new GsonCodec())
                     .target(GitHub.class, "https://api.github.com");
```

You can also configure the encoder and decoder separately:

```java
GitHub github = Feign.builder()
                     .encoder(new GsonEncoder())
                     .decoder(new GsonDecoder())
                     .target(GitHub.class, "https://api.github.com");
```

#### Jackson
[Jackson](./jackson) includes a codec you can use with a JSON API.

```java
GitHub github = Feign.builder()
                     .codec(new JacksonCodec())
                     .target(GitHub.class, "https://api.github.com");
```

You can also configure the encoder and decoder separately:

```java
GitHub github = Feign.builder()
                     .encoder(new JacksonEncoder())
                     .decoder(new JacksonDecoder())
                     .target(GitHub.class, "https://api.github.com");
```

For the lighter weight Jackson Jr, use `JacksonJrEncoder` and `JacksonJrDecoder` from
the [Jackson Jr Module](./jackson-jr).

#### Moshi
[Moshi](./moshi) includes a codec you can use with a JSON API.

```java
GitHub github = Feign.builder()
                     .codec(new MoshiCodec())
                     .target(GitHub.class, "https://api.github.com");
```

You can also configure the encoder and decoder separately:

```java
GitHub github = Feign.builder()
                     .encoder(new MoshiEncoder())
                     .decoder(new MoshiDecoder())
                     .target(GitHub.class, "https://api.github.com");
```

#### Sax
[SaxDecoder](./sax) allows you to decode XML in a way that is compatible with normal JVM and also Android environments.

Here's an example of how to configure Sax response parsing:
```java
Api api = Feign.builder()
               .decoder(SAXDecoder.builder()
                                  .registerContentHandler(UserIdHandler.class)
                                  .build())
               .target(Api.class, "https://apihost");
```

#### JAXB
[JAXB](./jaxb) includes a codec you can use with an XML API.

```java
Api api = Feign.builder()
               .codec(new JAXBCodec(jaxbFactory))
               .target(Api.class, "https://apihost");
```

You can also configure the encoder and decoder separately:

```java
Api api = Feign.builder()
               .encoder(new JAXBEncoder(jaxbFactory))
               .decoder(new JAXBDecoder(jaxbFactory))
               .target(Api.class, "https://apihost");
```

#### SOAP
[SOAP](./soap) includes a codec you can use with an XML API.

This module adds support for encoding and decoding SOAP Body objects via JAXB and SOAPMessage. It also provides SOAPFault decoding capabilities by wrapping them into the original `javax.xml.ws.soap.SOAPFaultException`, so that you'll only need to catch `SOAPFaultException` in order to handle SOAPFault.

```java
Api api = Feign.builder()
               .codec(new SOAPCodec(jaxbFactory))
               .errorDecoder(new SOAPErrorDecoder())
               .target(MyApi.class, "http://api");
```

You can also configure the encoder and decoder separately:

```java
Api api = Feign.builder()
               .encoder(new SOAPEncoder(jaxbFactory))
               .decoder(new SOAPDecoder(jaxbFactory))
               .errorDecoder(new SOAPErrorDecoder())
               .target(MyApi.class, "http://api");
```

NB: you may also need to add `SOAPErrorDecoder` if SOAP Faults are returned in response with error http codes (4xx, 5xx, ...)

#### Fastjson2

[fastjson2](./fastjson2) includes a codec you can use with a JSON API.

```java
GitHub github = Feign.builder()
                     .codec(new Fastjson2Codec())
                     .target(GitHub.class, "https://api.github.com");
```

You can also configure the encoder and decoder separately:

```java
GitHub github = Feign.builder()
                     .encoder(new Fastjson2Encoder())
                     .decoder(new Fastjson2Decoder())
                     .target(GitHub.class, "https://api.github.com");
```

### Contract

#### JAX-RS
[JAXRSContract](./jaxrs) overrides annotation processing to instead use standard ones supplied by the JAX-RS specification.  This is currently targeted at the 1.1 spec.

Here's the example above re-written to use JAX-RS:
```java
interface GitHub {
  @GET @Path("/repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@PathParam("owner") String owner, @PathParam("repo") String repo);
}

public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                       .contract(new JAXRSContract())
                       .target(GitHub.class, "https://api.github.com");
  }
}
```

#### Combining contracts

> This API is `@Experimental` and may change incompatibly, or be removed, in a future release.

`MultiContract` lets one interface use the annotations of several declarative contracts, for
example while moving it from Feign's annotations to Spring MVC ones:

```java
interface GitHub {
  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@Param("owner") String owner, @Param("repo") String repo);

  @GetMapping("/repos/{owner}/{repo}/issues")
  List<Issue> issues(@PathVariable("owner") String owner, @PathVariable("repo") String repo);
}

GitHub github = Feign.builder()
                     .contracts(new DefaultContract(), new SpringContract())
                     .target(GitHub.class, "https://api.github.com");
```

Each annotation is handled by the first contract in the list that understands it, so put the
contract whose interpretation should win first. `.contracts(...)` is shorthand for
`.contract(MultiContract.of(...))`. Clients configured with a single contract are not affected.

### Client

#### OkHttp
[OkHttpClient](./okhttp) directs Feign's http requests to [OkHttp](https://github.com/lysine-dev/okhttp), which enables SPDY and better network control.

To use OkHttp with Feign, add the OkHttp module to your classpath. Then, configure Feign to use the OkHttpClient:

```java
public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                     .client(new OkHttpClient())
                     .target(GitHub.class, "https://api.github.com");
  }
}
```

#### Ribbon
[RibbonClient](./ribbon) overrides URL resolution of Feign's client, adding smart routing and resiliency capabilities provided by [Ribbon](https://github.com/Netflix/ribbon).

Integration requires you to pass your ribbon client name as the host part of the url, for example `myAppProd`.
```java
public class Example {
  public static void main(String[] args) {
    MyService api = Feign.builder()
          .client(RibbonClient.create())
          .target(MyService.class, "https://myAppProd");
  }
}
```

#### Java 11 Http2
[Http2Client](./java11) directs Feign's http requests to Java11 [New HTTP/2 Client](https://openjdk.java.net/jeps/321) that implements HTTP/2.

To use New HTTP/2 Client with Feign, use Java SDK 11. Then, configure Feign to use the Http2Client:

```java
GitHub github = Feign.builder()
                     .client(new Http2Client())
                     .target(GitHub.class, "https://api.github.com");
```

### Breaker

#### Hystrix
[HystrixFeign](./hystrix) configures circuit breaker support provided by [Hystrix](https://github.com/Netflix/Hystrix).

To use Hystrix with Feign, add the Hystrix module to your classpath. Then use the `HystrixFeign` builder:

```java
public class Example {
  public static void main(String[] args) {
    MyService api = HystrixFeign.builder().target(MyService.class, "https://myAppProd");
  }
}
```

### Logger

#### SLF4J
[SLF4JModule](./slf4j) allows directing Feign's logging to [SLF4J](http://www.slf4j.org/), allowing you to easily use a logging backend of your choice (Logback, Log4J, etc.)

To use SLF4J with Feign, add both the SLF4J module and an SLF4J binding of your choice to your classpath.  Then, configure Feign to use the Slf4jLogger:

```java
public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                     .logger(new Slf4jLogger())
                     .logLevel(Level.FULL)
                     .target(GitHub.class, "https://api.github.com");
  }
}
```

### Decoders
`Feign.builder()` allows you to specify additional configuration such as how to decode a response.

If any methods in your interface return types besides `Response`, `String`, `byte[]` or `void`, you'll need to configure a non-default `Decoder`.

Here's how to configure JSON decoding (using the `feign-gson` extension):

```java
public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                     .decoder(new GsonDecoder())
                     .target(GitHub.class, "https://api.github.com");
  }
}
```

If you need to pre-process the response before give it to the Decoder, you can use the `mapAndDecode` builder method.
An example use case is dealing with an API that only serves jsonp, you will maybe need to unwrap the jsonp before
send it to the Json decoder of your choice:

```java
public class Example {
  public static void main(String[] args) {
    JsonpApi jsonpApi = Feign.builder()
                         .mapAndDecode((response, type) -> jsopUnwrap(response, type), new GsonDecoder())
                         .target(JsonpApi.class, "https://some-jsonp-api.com");
  }
}
```

A `ResponseMapper` can also add headers before decoding. `Response.headers()` is read-only, so
copy the headers and return a rebuilt response.

```java
import feign.Feign;
import feign.codec.Decoder;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

class HeaderExample {
  static Feign.Builder withClientSource(Decoder decoder) {
    return Feign.builder().mapAndDecode(
        (response, type) -> {
          Map<String, Collection<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
          headers.putAll(response.headers());
          headers.put("X-Client-Source", Collections.singletonList("feign"));
          return response.toBuilder().headers(headers).build();
        },
        decoder);
  }
}
```

The mapper runs when Feign calls the decoder. To enrich headers returned to callers through
`Response` or `TypedResponse.headers()`, decorate the `Client` and return the enriched response
from `Client.execute`.

If any methods in your interface return type `Stream`, you'll need to configure a `StreamDecoder`.

Here's how to configure Stream decoder without delegate decoder:

```java
public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
            .decoder(StreamDecoder.create((r, t) -> {
              BufferedReader bufferedReader = new BufferedReader(r.body().asReader(UTF_8));
              return bufferedReader.lines().iterator();
            }))
            .target(GitHub.class, "https://api.github.com");
  }
}
``` 

Here's how to configure Stream decoder with delegate decoder:

```java

public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
            .decoder(StreamDecoder.create((r, t) -> {
              BufferedReader bufferedReader = new BufferedReader(r.body().asReader(UTF_8));
              return bufferedReader.lines().iterator();
            }, (r, t) -> "this is delegate decoder"))
            .target(GitHub.class, "https://api.github.com");
  }
}
```

#### Server-sent events

> This API is `@Experimental` and may change incompatibly, or be removed, in a future release.

`SseDecoder` reads a `text/event-stream` response lazily, as `Stream<SseEvent>` through
`StreamDecoder`, or as `Iterator<SseEvent>`. Each event is available as soon as the server has sent
it, while the response is still open.

```java
interface Chat {
  @RequestLine("GET /events")
  @Headers("Accept: text/event-stream")
  Stream<SseEvent> events();
}

public class Example {
  public static void main(String[] args) {
    Chat chat = Feign.builder()
                     .decoder(StreamDecoder.create(SseDecoder.create()))
                     .doNotCloseAfterDecode() // required, or the response is closed before it is read
                     .target(Chat.class, "https://api.example.com");

    try (Stream<SseEvent> events = chat.events()) {
      events.forEach(event -> System.out.println(event.data()));
    }
  }
}
```

For methods returning `Iterator<SseEvent>`, use `.decoder(SseDecoder.create())`. To support both in
one client, use `StreamDecoder.create(SseDecoder.create(), SseDecoder.create())`.

* `doNotCloseAfterDecode()` applies to every method of the client, so use a separate client for
  streaming if your other decoders do not close the response themselves.
* The caller must close the `Stream`. An `Iterator` that is not read to the end must be cast to
  `Closeable` and closed.
* With the default client, closing early does not wait for more events, but the connection may not be
  reused. Other HTTP clients may read the rest of the response on close.
* Read and close from the same thread. Closing while another thread waits for an event may block until
  more data arrives or the read timeout expires.
* `Logger.Level.HEADERS` and `Logger.Level.FULL` read the whole body before decoding, so no event
  arrives until the server ends the stream. Use `NONE` or `BASIC`.
* The read timeout applies between bytes, not to the whole stream. Set it longer than the longest
  silence you expect from the server. A timeout while reading events is thrown as a `DecodeException`.
* There is no automatic reconnect, and `Last-Event-ID` is not sent. `id()` and `retry()` are there if
  you want to do it yourself.
* Events without `data`, such as comments sent as heartbeats, are returned too, with a null `data()`.
* `SseEvent.create(data, event, id, retry, comment)` builds an event, for example to stub a client in
  your own tests.

#### Multiple decoders

> This API is `@Experimental` and may change incompatibly, or be removed, in a future release.

A single client sometimes has to read more than one format &mdash; JSON for most endpoints, XML for
a legacy one, plain text for a health check. `MultiDecoder` hands each response to the first decoder
that accepts it.

Most first-party decoders already declare what they can handle, so they can simply be listed, in the
order they should be consulted:

```java
interface MixedClient {
  @RequestLine("GET /orders/{id}")
  Order order(@Param("id") String id);

  @RequestLine("GET /legacy/orders/{id}")
  Order legacyOrder(@Param("id") String id);
}

public class Example {
  public static void main(String[] args) {
    MixedClient client = Feign.builder()
                              .decoders(new GsonDecoder(), new JAXBDecoder())
                              .target(MixedClient.class, "https://foo.com");
  }
}
```

Routing is driven by what the server actually sent back, so a client that talks to endpoints
answering `application/json` and `application/xml` no longer needs one Feign instance per format.

There is no implicit fallback. A response that no decoder accepts fails with a `DecodeException`
naming the decoders that were tried and what each one wants:

```
Unable to decode 200 response (Content-Type: text/plain) as com.example.Order. Decoders tried, in order:
  - GsonDecoder
  - JAXBDecoder
Add a decoder guarded by DecoderPredicate.any() last to act as a default.
```

To get a default, pair a decoder with the predicate that accepts everything and list it **last**:

```java
Feign.builder()
     .decoders(
         new GsonDecoder(),
         new JAXBDecoder(),
         PredicatedDecoder.of(DecoderPredicate.any(), new DefaultDecoder()));
```

The same pairing works for any decoder that does not declare itself, including one you do not
control. `MultiDecoder.builder()` spells it out when a lambda reads better than a wrapper:

```java
Decoder decoder =
    MultiDecoder.builder()
        .add(new GsonDecoder())                                   // declares itself
        .add(DecoderPredicate.xmlContentType(), someXmlDecoder)    // paired
        .add((response, type) -> type == byte[].class, binaryDecoder)
        .add(DecoderPredicate.any(), new DefaultDecoder())         // the default, last
        .build();
```

Decoders are consulted in the order they were added, so put the narrowest one first.

##### Declaring your own decoder

Implement `PredicatedDecoder` and say what you handle. `canDecode` has no default: a decoder that
declares nothing would claim every response, which is rarely what its author meant.

```java
public class MyDecoder implements PredicatedDecoder {

  @Override
  public boolean canDecode(Response response, Type type) {
    return Util.isJsonContentType(response);
  }

  @Override
  public Object decode(Response response, Type type) throws IOException {
    // ...
  }
}
```

`DecoderPredicate` is the `@FunctionalInterface` here, so predicates can be lambdas. It ships with
`any()`, `jsonContentType()`, `xmlContentType()`, `contentType(mediaType)`, `emptyBody()`,
`status(codes...)` and `returnType(type)`, plus `and`/`or`/`negate` to combine them. Each one
describes itself, which is what shows up in the error message above; wrap your own lambdas in
`DecoderPredicate.describedAs("it is Tuesday", ...)` to read as well.

`PredicatedDecoder.of(predicate, decoder)` replaces whatever the decoder says about itself, so it
can widen a decoder as well as narrow it. To keep the decoder's own declaration and add to it, use
`narrowing`:

```java
// JSON responses as usual, but only when the call actually succeeded
PredicatedDecoder.narrowing(DecoderPredicate.status(200, 201), new GsonDecoder());
```

**Predicates must not read the response body.** For most clients it is a single-pass stream, so
consuming it in `canDecode` would leave nothing for the decoder that is eventually chosen. Decide
on the status, the headers and the expected type instead.

**If you wrap a decoder, forward `canDecode` to your delegate**, otherwise wrapping silently changes
what the decoder handles. `OptionalDecoder` and the metrics modules' `MeteredDecoder` forward for
exactly this reason.

### Encoders
The simplest way to send a request body to a server is to define a `POST` method that has a `String` or `byte[]` parameter without any annotations on it. You will likely need to add a `Content-Type` header.

```java
interface LoginClient {
  @RequestLine("POST /")
  @Headers("Content-Type: application/json")
  void login(String content);
}

public class Example {
  public static void main(String[] args) {
    client.login("{\"user_name\": \"denominator\", \"password\": \"secret\"}");
  }
}
```

By configuring an `Encoder`, you can send a type-safe request body. Here's an example using the `feign-gson` extension:

```java
static class Credentials {
  final String user_name;
  final String password;

  Credentials(String user_name, String password) {
    this.user_name = user_name;
    this.password = password;
  }
}

interface LoginClient {
  @RequestLine("POST /")
  void login(Credentials creds);
}

public class Example {
  public static void main(String[] args) {
    LoginClient client = Feign.builder()
                              .encoder(new GsonEncoder())
                              .target(LoginClient.class, "https://foo.com");

    client.login(new Credentials("denominator", "secret"));
  }
}
```

#### Multiple encoders

> This API is `@Experimental` and may change incompatibly, or be removed, in a future release.

A single client sometimes has to speak more than one format &mdash; JSON for most endpoints, XML for
a legacy one, plain bytes for an upload. `MultiEncoder` hands each request to the first encoder that
accepts it.

Most first-party encoders already declare what they can handle, so they can simply be listed, in the
order they should be consulted:

```java
interface MixedClient {
  @RequestLine("POST /orders")
  @Headers("Content-Type: application/json")
  void createOrder(Order order);

  @RequestLine("POST /legacy/orders")
  @Headers("Content-Type: application/xml")
  void createLegacyOrder(Order order);
}

public class Example {
  public static void main(String[] args) {
    MixedClient client = Feign.builder()
                              .encoders(new GsonEncoder(), new JAXBEncoder())
                              .target(MixedClient.class, "https://foo.com");
  }
}
```

There is no implicit fallback. A request that no encoder accepts fails with an `EncodeException`
naming the encoders that were tried and what each one wants:

```
Unable to encode java.lang.String (Content-Type: text/plain) for POST /orders. Encoders tried, in order:
  - GsonEncoder
  - JAXBEncoder
Add an encoder guarded by EncoderPredicate.any() last to act as a default.
```

To get a default, pair an encoder with the predicate that accepts everything and list it **last**:

```java
Feign.builder()
     .encoders(
         new GsonEncoder(),
         new JAXBEncoder(),
         PredicatedEncoder.of(EncoderPredicate.any(), new DefaultEncoder()));
```

The same pairing works for any encoder that does not declare itself, including one you do not
control. `MultiEncoder.builder()` spells it out when a lambda reads better than a wrapper:

```java
Encoder encoder =
    MultiEncoder.builder()
        .add(new GsonEncoder())                                    // declares itself
        .add(EncoderPredicate.xmlContentType(), someXmlEncoder)     // paired
        .add((object, bodyType, template) -> bodyType == byte[].class, binaryEncoder)
        .add(EncoderPredicate.any(), new DefaultEncoder())          // the default, last
        .build();
```

Encoders are consulted in the order they were added, so put the narrowest one first. Note that
`Content-Type: application/json` with a null body is claimed by a JSON encoder before
`EncoderPredicate.emptyBody()` gets a chance &mdash; order accordingly.

##### Declaring your own encoder

Implement `PredicatedEncoder` and say what you handle. `canEncode` has no default: an encoder that
declares nothing would claim every request, which is rarely what its author meant.

```java
public class MyEncoder implements PredicatedEncoder {

  @Override
  public boolean canEncode(Object object, Type bodyType, RequestTemplate template) {
    return Util.isJsonContentType(template);
  }

  @Override
  public void encode(Object object, Type bodyType, RequestTemplate template) {
    // ...
  }
}
```

`EncoderPredicate` is the `@FunctionalInterface` here, so predicates can be lambdas. It ships with
`any()`, `jsonContentType()`, `xmlContentType()`, `contentType(mediaType)`, `emptyBody()`,
`bodyType(type)` and `formEncoded()`, plus `and`/`or`/`negate` to combine them. Each one describes
itself, which is what shows up in the error message above; wrap your own lambdas in
`EncoderPredicate.describedAs("it is Tuesday", ...)` to read as well.

`PredicatedEncoder.of(predicate, encoder)` replaces whatever the encoder says about itself, so it
can widen an encoder as well as narrow it. To keep the encoder's own declaration and add to it, use
`narrowing`:

```java
// only this vendor content type, and only what Gson would have taken anyway
PredicatedEncoder.narrowing(
    EncoderPredicate.contentType("application/vnd.acme+json"), new GsonEncoder());
```

**If you wrap an encoder, forward `canEncode` to your delegate**, otherwise wrapping silently
changes what the encoder handles. The metrics modules' `MeteredEncoder` forwards for exactly this
reason.

##### Form encoders

`FormEncoder` and `SpringFormEncoder` wrap a delegate encoder, so they cannot honestly declare what
they handle &mdash; the delegate's applicability is unknown to them. Instead, each offers a
delegate-free flavour that does:

```java
Feign.builder()
     .encoders(
         FormEncoder.createPredicatedFormEncoder(),  // form and multipart requests only
         new JacksonEncoder());
```

It accepts form and multipart requests carrying a map or a user pojo, and leaves everything else to
the encoders registered alongside it. Constructing one directly with a `null` delegate does the same
thing: anything it cannot encode itself fails with an `EncodeException` instead of being passed on.

### @Body templates
The `@Body` annotation indicates a template to expand using parameters annotated with `@Param`. You will likely need to add a `Content-Type` header.

```java
interface LoginClient {

  @RequestLine("POST /")
  @Headers("Content-Type: application/xml")
  @Body("<login \"user_name\"=\"{user_name}\" \"password\"=\"{password}\"/>")
  void xml(@Param("user_name") String user, @Param("password") String password);

  @RequestLine("POST /")
  @Headers("Content-Type: application/json")
  // json curly braces must be escaped!
  @Body("%7B\"user_name\": \"{user_name}\", \"password\": \"{password}\"%7D")
  void json(@Param("user_name") String user, @Param("password") String password);
}

public class Example {
  public static void main(String[] args) {
    client.xml("denominator", "secret"); // <login "user_name"="denominator" "password"="secret"/>
    client.json("denominator", "secret"); // {"user_name": "denominator", "password": "secret"}
  }
}
```

`@Body` parses values containing `{` as templates. In particular, `@Body("{}")` is rejected
as an empty expression at client creation. A static `@Body("%7B%7D")` value is sent as written
and is not URL-decoded.

For a literal JSON document, including `{}`, use an unannotated `String` or `byte[]` body
parameter with the default encoder, and specify a `Content-Type` header. See
[Encoders](#encoders) for an example. A custom encoder may serialize a `String` differently.

### Headers
Feign supports settings headers on requests either as part of the api or as part of the client
depending on the use case.

#### Set headers using apis
In cases where specific interfaces or calls should always have certain header values set, it
makes sense to define headers as part of the api.

Static headers can be set on an api interface or method using the `@Headers` annotation.

```java
@Headers("Accept: application/json")
interface BaseApi<V> {
  @Headers("Content-Type: application/json")
  @RequestLine("PUT /api/{key}")
  void put(@Param("key") String key, V value);
}
```

Methods can specify dynamic content for static headers using variable expansion in `@Headers`.

```java
public interface Api {
   @RequestLine("POST /")
   @Headers("X-Ping: {token}")
   void post(@Param("token") String token);
}
```

In cases where both the header field keys and values are dynamic and the range of possible keys cannot
be known ahead of time and may vary between different method calls in the same api/client (e.g. custom
metadata header fields such as "x-amz-meta-\*" or "x-goog-meta-\*"), a Map parameter can be annotated
with `HeaderMap` to construct a query that uses the contents of the map as its header parameters.

```java
public interface Api {
   @RequestLine("POST /")
   void post(@HeaderMap Map<String, Object> headerMap);
}
```

These approaches specify header entries as part of the api and do not require any customizations
when building the Feign client.

#### Setting headers per target
To customize headers for each request method on a Target, a RequestInterceptor can be used. RequestInterceptors can be
shared across Target instances and are expected to be thread-safe. RequestInterceptors are applied to all request
methods on a Target.

If you need per method customization, a custom Target is required, as the a RequestInterceptor does not have access to
the current method metadata.

For an example of setting headers using a `RequestInterceptor`, see the `Request Interceptors` section.

Headers can be set as part of a custom `Target`.

```java
  static class DynamicAuthTokenTarget<T> implements Target<T> {
    public DynamicAuthTokenTarget(Class<T> clazz,
                                  UrlAndTokenProvider provider,
                                  ThreadLocal<String> requestIdProvider);

    @Override
    public Request apply(RequestTemplate input) {
      TokenIdAndPublicURL urlAndToken = provider.get();
      if (input.url().indexOf("http") != 0) {
        input.insert(0, urlAndToken.publicURL);
      }
      input.header("X-Auth-Token", urlAndToken.tokenId);
      input.header("X-Request-ID", requestIdProvider.get());

      return input.request();
    }
  }

  public class Example {
    public static void main(String[] args) {
      Bank bank = Feign.builder()
              .target(new DynamicAuthTokenTarget(Bank.class, provider, requestIdProvider));
    }
  }
```

These approaches depend on the custom `RequestInterceptor` or `Target` being set on the Feign
client when it is built and can be used as a way to set headers on all api calls on a per-client
basis. This can be useful for doing things such as setting an authentication token in the header
of all api requests on a per-client basis. The methods are run when the api call is made on the
thread that invokes the api call, which allows the headers to be set dynamically at call time and
in a context-specific manner -- for example, thread-local storage can be used to set different
header values depending on the invoking thread, which can be useful for things such as setting
thread-specific trace identifiers for requests.

#### Set zero Content-Length Header

To specify `Content-Length: 0` header when making a request with empty body, system property `sun.net.http.allowRestrictedHeaders` should be set to `true`

If not, the `Content-Length` header will not be added.

### Advanced usage

#### Base Apis
In many cases, apis for a service follow the same conventions. Feign supports this pattern via single-inheritance interfaces.

Consider the example:
```java
interface BaseAPI {
  @RequestLine("GET /health")
  String health();

  @RequestLine("GET /all")
  List<Entity> all();
}
```

You can define and target a specific api, inheriting the base methods.
```java
interface CustomAPI extends BaseAPI {
  @RequestLine("GET /custom")
  String custom();
}
```

In many cases, resource representations are also consistent. For this reason, type parameters are supported on the base api interface.

```java
@Headers("Accept: application/json")
interface BaseApi<V> {

  @RequestLine("GET /api/{key}")
  V get(@Param("key") String key);

  @RequestLine("GET /api")
  List<V> list();

  @Headers("Content-Type: application/json")
  @RequestLine("PUT /api/{key}")
  void put(@Param("key") String key, V value);
}

interface FooApi extends BaseApi<Foo> { }

interface BarApi extends BaseApi<Bar> { }
```

#### Logging
You can log the http messages going to and from the target by setting up a `Logger`.  Here's the easiest way to do that:
```java
public class Example {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                     .decoder(new GsonDecoder())
                     .logger(new Logger.JavaLogger("GitHub.Logger").appendToFile("logs/http.log"))
                     .logLevel(Logger.Level.FULL)
                     .target(GitHub.class, "https://api.github.com");
  }
}
```

> **A Note on Response Rebuffering**:
> At `Logger.Level.HEADERS` and `Logger.Level.FULL`, Feign's `Logger.logAndRebufferResponse` reads the entire response body into memory, closes the original stream, and re-wraps the response with a `byte[]` body so that the byte length (and body, at `FULL`) can be logged. For streaming or compressed responses (for example `GZIPInputStream`/`InflaterInputStream` wrapped by `DefaultClient`), this eagerly consumes and decompresses the stream before decoding while keeping original headers such as `Content-Encoding` intact. Use `Logger.Level.NONE` or `Logger.Level.BASIC` to avoid reading and rebuffering the response body during logging.

> **A Note on JavaLogger**:
> Avoid using of default ```JavaLogger()``` constructor - it was marked as deprecated and will be removed soon.

The SLF4JLogger (see above) may also be of interest.

To omit selected HTTP headers from the log, override `shouldLogRequestHeader`
and `shouldLogResponseHeader`. Header names are case-insensitive. For example:

```java
Logger logger = new Logger.JavaLogger("GitHub.Logger") {
  @Override
  protected boolean shouldLogRequestHeader(String header) {
    return !"Authorization".equalsIgnoreCase(header)
        && !"Cookie".equalsIgnoreCase(header);
  }

  @Override
  protected boolean shouldLogResponseHeader(String header) {
    return !"Set-Cookie".equalsIgnoreCase(header);
  }
};
```

Configure the builder with `.logger(logger).logLevel(Logger.Level.HEADERS)` to log
headers without request or response bodies.

To keep the header names but hide their values, or to hide credentials in the query string of the
request URL, name them on any `Logger`, including `Slf4jLogger`:

```java
GitHub github = Feign.builder()
                     .logger(new Slf4jLogger()
                         .setRedactedHeaders("Authorization", "Cookie", "Set-Cookie")
                         .setRedactedQueryParameters("api_key"))
                     .logLevel(Logger.Level.HEADERS)
                     .target(GitHub.class, "https://api.github.com");
```

```
---> GET https://api.github.com/user?page=2&api_key=<redacted> HTTP/1.1
Authorization: <redacted>
```

Names are matched case-insensitively. The request line is logged from `BASIC` on, so query parameters
are redacted at that level too. Nothing is redacted unless it is named.

The hooks and settings above cover HTTP header lines and the URL of the request line only. They do
not inspect or redact bodies, other URLs (such as one in a `Location` header) or exception messages.
At `FULL`, a server that echoes request headers in a JSON response body can still
expose those values in the log. Use `HEADERS` to omit bodies, or provide a custom
`Logger` if you need to redact body content.

Large bodies can flood the log at `FULL`. Any `Logger`, including `Slf4jLogger`, can cap the
number of body bytes it writes:

```java
GitHub github = Feign.builder()
                     .logger(new Slf4jLogger().setMaxBodyLogBytes(1024))
                     .logLevel(Logger.Level.FULL)
                     .target(GitHub.class, "https://api.github.com");
```

A larger body is logged as at most its first 1024 bytes, cut on a character boundary, followed by
`... (truncated, 10240 bytes)` with the full body size. Only that prefix is decoded for the log; the
decoder still receives the whole response body. Bodies are logged in full unless a limit is set.

#### Request Interceptors
When you need to change all requests, regardless of their target, you'll want to configure a `RequestInterceptor`.
For example, if you are acting as an intermediary, you might want to propagate the `X-Forwarded-For` header.

```java
static class ForwardedForInterceptor implements RequestInterceptor {
  @Override public void apply(RequestTemplate template) {
    template.header("X-Forwarded-For", "origin.host.com");
  }
}

public class Example {
  public static void main(String[] args) {
    Bank bank = Feign.builder()
                 .decoder(accountDecoder)
                 .requestInterceptor(new ForwardedForInterceptor())
                 .target(Bank.class, "https://api.examplebank.com");
  }
}
```

Another common example of an interceptor would be authentication, such as using the built-in `BasicAuthRequestInterceptor`.

```java
public class Example {
  public static void main(String[] args) {
    Bank bank = Feign.builder()
                 .decoder(accountDecoder)
                 .requestInterceptor(new BasicAuthRequestInterceptor(username, password))
                 .target(Bank.class, "https://api.examplebank.com");
  }
}
```

Header values that an interceptor adds are sent as they are. By default, query values that an interceptor adds are still
parsed as templates. `template.query("fwd", "{name}")` sends `fwd={name}`, and `{}` fails with "an expression is
required". Call `literalQueriesAfterResolve(true)` to send them as encoded literals instead. With that, `{name}` goes out
as `fwd=%7Bname%7D` and `{}` as `fwd=%7B%7D`:

```java
Bank bank = Feign.builder()
             .literalQueriesAfterResolve(true)
             .requestInterceptor(template -> template.query("fwd", "{name}"))
             .target(Bank.class, "https://api.examplebank.com");
```

#### Encoded Slashes in Header and Body Values

A `%2F` in a `@Param` value used in a `@Headers` or `@Body` template is decoded by default, so `a%2Fb` is sent as
`a/b`. Call `decodeSlashInHeadersAndBody(false)` to send such values as written:

```java
Bank bank = Feign.builder()
             .decodeSlashInHeadersAndBody(false)
             .target(Bank.class, "https://api.examplebank.com");
```

#### Encoded Braces in JSON Body Values

A `%7B` or `%7D` in a `@Param` value used in a JSON `@Body` template is decoded by default, so `%7Bid%7D` is sent as
`{id}`. Call `decodeBracesInJsonBody(false)` to send such values as written. The template's own `%7B` and `%7D` and the
members of a collection value are decoded either way:

```java
Bank bank = Feign.builder()
             .decodeBracesInJsonBody(false)
             .target(Bank.class, "https://api.examplebank.com");
```

#### Request Interceptors and Retries

When a request is retried, the interceptor runs again on the same `RequestTemplate`, and
`header`/`query` append values rather than replace them. Values added by an interceptor on the
failed attempt are still on the template for the next attempt. If your interceptor computes
per-attempt values, such as a token or checksum, clear the previous value first by passing an
empty value.

```java
static class ChecksumInterceptor implements RequestInterceptor {
  @Override public void apply(RequestTemplate template) {
    template.header("X-Checksum", Collections.emptyList()); // remove value from previous attempt
    template.header("X-Checksum", checksumOf(template.body()));
  }
}
```

#### Custom @Param Expansion
Parameters annotated with `Param` expand based on their `toString`. By
specifying a custom `Param.Expander`, users can control this behavior,
for example formatting dates.

```java
public interface Api {
  @RequestLine("GET /?since={date}") Result list(@Param(value = "date", expander = DateToMillis.class) Date date);
}
```

#### Dynamic Query Parameters
A Map parameter can be annotated with `QueryMap` to construct a query that uses the contents of the map as its query parameters.

```java
public interface Api {
  @RequestLine("GET /find")
  V find(@QueryMap Map<String, Object> queryMap);
}
```

This may also be used to generate the query parameters from a POJO object using a `QueryMapEncoder`.

```java
public interface Api {
  @RequestLine("GET /find")
  V find(@QueryMap CustomPojo customPojo);
}
```

When used in this manner, without specifying a custom `QueryMapEncoder`, the query map will be generated using member variable names as query parameter names. You can annotate a specific field of `CustomPojo` with the `@Param` annotation to specify a different name to the query parameter. The following POJO will generate query params of "/find?name={name}&number={number}&region_id={regionId}" (order of included query parameters not guaranteed, and as usual, if any value is null, it will be left out).

```java
public class CustomPojo {
  private final String name;
  private final int number;
  @Param("region_id")
  private final String regionId;

  public CustomPojo (String name, int number, String regionId) {
    this.name = name;
    this.number = number;
    this.regionId = regionId;
  }
}
```

The `expander` of a field's `@Param` annotation is applied as well, to each element when the value is a collection. The following field will generate "/find?since={millis}":

```java
public class CustomPojo {
  @Param(value = "since", expander = DateToMillis.class)
  private final Date date;
}
```

To setup a custom `QueryMapEncoder`:

```java
public class Example {
  public static void main(String[] args) {
    MyApi myApi = Feign.builder()
                 .queryMapEncoder(new MyCustomQueryMapEncoder())
                 .target(MyApi.class, "https://api.hostname.com");
  }
}
```

When annotating objects with @QueryMap, the default encoder uses reflection to inspect provided objects Fields to expand the objects values into a query string. If you prefer that the query string be built using getter and setter methods, as defined in the Java Beans API, please use the BeanQueryMapEncoder

```java
public class Example {
  public static void main(String[] args) {
    MyApi myApi = Feign.builder()
                 .queryMapEncoder(new BeanQueryMapEncoder())
                 .target(MyApi.class, "https://api.hostname.com");
  }
}
```

### Error Handling
If you need more control over handling unexpected responses, Feign instances can
register a custom `ErrorDecoder` via the builder.

```java
public class Example {
  public static void main(String[] args) {
    MyApi myApi = Feign.builder()
                 .errorDecoder(new MyErrorDecoder())
                 .target(MyApi.class, "https://api.hostname.com");
  }
}
```

All responses that result in an HTTP status not in the 2xx range will trigger the `ErrorDecoder`'s `decode` method, allowing
you to handle the response, wrap the failure into a custom exception or perform any additional processing.
If you want to retry the request again, throw a `RetryableException`.  This will invoke the registered
`Retryer`.

#### Error responses as values
Some APIs describe a failure in the response body, using the same envelope as a success. Call
`decodeErrorResponses()` to decode that body into the method's return type instead of throwing:

```java
interface MyApi {
  @RequestLine("POST /users")
  BaseResponse createUser(NewUser user);
}

MyApi myApi = Feign.builder()
                 .decoder(new JacksonDecoder())
                 .decodeErrorResponses()
                 .target(MyApi.class, "https://api.hostname.com");
```

The error body is returned as a value only when all of these hold. Otherwise the call throws, as it does without the flag:

* the status is 400 or above, other than 404 (use `dismiss404()` for 404);
* the method returns a value. `void` methods always throw;
* the body is between 1 and 8192 bytes;
* the decoder accepts the response (`PredicatedDecoder.canDecode`), so a JSON decoder is never handed an HTML error page;
* the `ErrorDecoder` did not return a `RetryableException`, so the `Retryer` keeps working;
* the body decodes. If it doesn't, the `ErrorDecoder`'s exception is thrown with the decode failure attached as suppressed.

The flag applies to every method on the client, and the decoder sees the status the server sent. With the default
decoder and a `String` return type, the error body is returned as the string. This option is experimental.

### Retry
Feign, by default, will automatically retry `IOException`s, regardless of HTTP method, treating them as transient network
related exceptions, and any `RetryableException` thrown from an `ErrorDecoder`.  To customize this
behavior, register a custom `Retryer` instance via the builder.

The following example shows how to refresh token and retry with `ErrorDecoder` and `Retryer` when received a 401 response.

```java
public class Example {
    public static void main(String[] args) {
        var github = Feign.builder()
                .decoder(new GsonDecoder())
                .retryer(new MyRetryer(100, 3))
                .errorDecoder(new MyErrorDecoder())
                .target(Github.class, "https://api.github.com");

        var contributors = github.contributors("foo", "bar", "invalid_token");
        for (var contributor : contributors) {
            System.out.println(contributor.login + " " + contributor.contributions);
        }
    }

    static class MyErrorDecoder implements ErrorDecoder {

        private final ErrorDecoder defaultErrorDecoder = new Default();

        @Override
        public Exception decode(String methodKey, Response response) {
            // wrapper 401 to RetryableException in order to retry
            if (response.status() == 401) {
                return new RetryableException(response.status(), response.reason(), response.request().httpMethod(), (Long) null, response.request());
            }
            return defaultErrorDecoder.decode(methodKey, response);
        }
    }

    static class MyRetryer implements Retryer {

        private final long period;
        private final int maxAttempts;
        private int attempt = 1;

        public MyRetryer(long period, int maxAttempts) {
            this.period = period;
            this.maxAttempts = maxAttempts;
        }

        @Override
        public void continueOrPropagate(RetryableException e) {
            if (++attempt > maxAttempts) {
                throw e;
            }
            if (e.status() == 401) {
                // remove Authorization first, otherwise Feign will add a new Authorization header
                // cause github responses a 400 bad request
                e.request().requestTemplate().removeHeader("Authorization");
                e.request().requestTemplate().header("Authorization", "Bearer " + getNewToken());
                try {
                    Thread.sleep(period);
                } catch (InterruptedException ex) {
                    throw e;
                }
            } else {
                throw e;
            }
        }

        // Access an external api to obtain new token
        // In this example, we can simply return a fixed token to demonstrate how Retryer works
        private String getNewToken() {
            return "newToken";
        }

        @Override
        public Retryer clone() {
            return new MyRetryer(period, maxAttempts);
        }
    }
}
```

`Retryer`s are responsible for determining if a retry should occur from the method
`continueOrPropagate(RetryableException e)`.  This method returns `void`: returning normally permits
the retry, while throwing a `RetryableException` propagates the failure and stops retrying.  A
`Retryer` instance will be created for each `Client` execution, allowing you to maintain state
between each request if desired.

If the retry is determined to be unsuccessful, the last `RetryableException` will be thrown.  To throw the original
cause that led to the unsuccessful retry, build your Feign client with the `exceptionPropagationPolicy()` option.

`Retryer` and `exceptionPropagationPolicy()` are deprecated and removed in Feign 14. Use a `RetryPolicy` instead.

#### RetryPolicy (opt-in, the Feign 14 default)
A `RetryPolicy` is consulted every time an attempt fails: the client threw an `IOException`, or the response was
turned into an exception, typically by the `ErrorDecoder`. It returns how long to wait before the next attempt, or
nothing to stop. It is a stateless function of the `RetryContext` (attempt number, request, response if any, failure,
time elapsed), so one instance serves every call concurrently. `AsyncFeign` and `VertxFeign` schedule the delay
instead of blocking a thread.

Set one with `retryPolicy(...)`. It then replaces the `Retryer` and `exceptionPropagationPolicy()`, which are ignored.
Without it, Feign 13 keeps using the `Retryer` exactly as before.

```java
GitHub github = Feign.builder()
    .retryPolicy(RetryPolicy.builder()
        .maxAttempts(3)
        .backoff(Duration.ofMillis(200), Duration.ofSeconds(2), 2)
        .retryOnStatus(429, 503)
        .retryOnException(IOException.class)
        .build())
    .target(GitHub.class, "https://api.github.com");
```

A `RetryableException` is always retried. The settings `retryOnStatus` and `retryOnException` only work for
idempotent requests (`GET`, `HEAD`, `PUT`, `DELETE`, `OPTIONS`, `TRACE`). A non-idempotent request such as `POST` is
sent again only with `.retryNonIdempotent(true)`, so add it only if your server can safely handle a `POST` twice. You
can use `retryIf(Predicate<RetryContext>)` to add other rules. When the policy stops, it throws the last error. An
`IOException` is thrown inside a `RetryableException`.

Feign 14 uses `RetryPolicy.newDefaultRetryPolicy()` if you do not set anything. This policy tries up to 5 times. It waits
150ms, 225ms, 337ms, and 506ms between tries. It retries `RetryableException`s, which the default `ErrorDecoder` returns
for error responses with a `Retry-After` header, and `IOException`s for idempotent requests. Unlike the default in
version 13.x, it never resends a `POST`, even when the connection failed.

Migrating from `Retryer`:

| Feign 13 | `RetryPolicy` |
|---|---|
| `retryer(new Retryer.Default())` (the default) | `retryPolicy(RetryPolicy.builder().retryOnException(IOException.class).retryNonIdempotent(true).build())` |
| `retryer(new Retryer.Default(period, maxPeriod, maxAttempts))` | `RetryPolicy.builder().maxAttempts(maxAttempts).backoff(Duration.ofMillis(period * 3 / 2), Duration.ofMillis(maxPeriod), 1.5)...` |
| `retryer(Retryer.NEVER_RETRY)` | `retryPolicy(RetryPolicy.never())` |
| An `ErrorDecoder` returning `RetryableException` for 429/503 | `retryOnStatus(429, 503)` |
| `exceptionPropagationPolicy(UNWRAP)` | Unwrap `RetryableException` in a `MethodInterceptor` |
| `Capability.enrich(Retryer)` | `Capability.enrich(RetryPolicy)` |

#### Response Interceptor
If you need to treat what would otherwise be an error as a success and return a result rather than throw an exception then you may use a `ResponseInterceptor`.

As an example Feign includes a simple `RedirectionInterceptor` that can be used to extract the location header from redirection responses.
```java
public interface Api {
  // returns a 302 response
  @RequestLine("GET /location")
  String location();
}

public class MyApp {
  public static void main(String[] args) {
    // Configure the HTTP client to ignore redirection
    Api api = Feign.builder()
                   .options(new Options(10, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, false))
                   .responseInterceptor(new RedirectionInterceptor())
                   .target(Api.class, "https://redirect.example.com");
  }
}
```

### Metrics
By default, feign won't collect any metrics.

But, it's possible to add metric collection capabilities to any feign client.

Metric Capabilities provide a first-class Metrics API that users can tap into to gain insight into the request/response lifecycle.

> **A Note on Metrics modules**:
>
> All the metric-integrations are built in separate modules and not available in the `feign-core` module. You will need to add them to your dependencies.

#### Dropwizard Metrics 4

```java
public class MyApp {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                         .addCapability(new Metrics4Capability())
                         .target(GitHub.class, "https://api.github.com");

    github.contributors("OpenFeign", "feign");
    // metrics will be available from this point onwards
  }
}
```

#### Dropwizard Metrics 5

```java
public class MyApp {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                         .addCapability(new Metrics5Capability())
                         .target(GitHub.class, "https://api.github.com");

    github.contributors("OpenFeign", "feign");
    // metrics will be available from this point onwards
  }
}
```

#### Micrometer

```java
public class MyApp {
  public static void main(String[] args) {
    GitHub github = Feign.builder()
                         .addCapability(new MicrometerCapability())
                         .target(GitHub.class, "https://api.github.com");

    github.contributors("OpenFeign", "feign");
    // metrics will be available from this point onwards
  }
}
```

See the [micrometer module README](./micrometer/README.md) for the full list of
metrics that are published, their tags and how to use `MicrometerObservationCapability`.

#### Static and Default Methods
Interfaces targeted by Feign may have static or default methods (if using Java 8+).
These allows Feign clients to contain logic that is not expressly defined by the underlying API.
For example, static methods make it easy to specify common client build configurations; default methods can be used to compose queries or define default parameters.

```java
interface GitHub {
  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  List<Contributor> contributors(@Param("owner") String owner, @Param("repo") String repo);

  @RequestLine("GET /users/{username}/repos?sort={sort}")
  List<Repo> repos(@Param("username") String owner, @Param("sort") String sort);

  default List<Repo> repos(String owner) {
    return repos(owner, "full_name");
  }

  /**
   * Lists all contributors for all repos owned by a user.
   */
  default List<Contributor> contributors(String user) {
    MergingContributorList contributors = new MergingContributorList();
    for(Repo repo : this.repos(user)) {
      contributors.addAll(this.contributors(user, repo.getName()));
    }
    return contributors.mergeResult();
  }

  static GitHub connect() {
    return Feign.builder()
                .decoder(new GsonDecoder())
                .target(GitHub.class, "https://api.github.com");
  }
}
```


### Async execution via `CompletableFuture`

Methods may return `CompletableFuture` when `Feign.builder()` is given an `AsyncClient` through `asyncClient(...)`.

```java
interface GitHub {
  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  CompletableFuture<List<Contributor>> contributors(@Param("owner") String owner, @Param("repo") String repo);

  @RequestLine("GET /repos/{owner}/{repo}")
  Repository repository(@Param("owner") String owner, @Param("repo") String repo);
}

public class MyApp {
  public static void main(String... args) throws Exception {
    GitHub github = Feign.builder()
                         .asyncClient(new AsyncApacheHttp5Client())
                         .decoder(new GsonDecoder())
                         .target(GitHub.class, "https://api.github.com");

    // Fetch and print a list of the contributors to this library.
    CompletableFuture<List<Contributor>> contributors = github.contributors("OpenFeign", "feign");
    for (Contributor contributor : contributors.get(1, TimeUnit.SECONDS)) {
      System.out.println(contributor.login + " (" + contributor.contributions + ")");
    }
  }
}
```

With `asyncClient(...)` set, every method runs on the async client and `client(...)` is not used:
- Methods returning `CompletableFuture<T>` return without waiting. The response is decoded to `T`. Retryer, interceptors, error decoder, logger and capabilities apply as they do for blocking methods. Failures complete the future exceptionally.
- Other methods wait for the async client's result.
- Without `asyncClient(...)` nothing changes. A `CompletableFuture` return type is handed to the `Decoder`, as before.

These classes implement `AsyncClient`:
- `DefaultAsyncClient`: runs a blocking `Client` on an `ExecutorService` that you supply and shut down.
- `AsyncClient.Pseudo`: runs a blocking `Client` on the calling thread.
- `AsyncApacheHttp5Client` (`feign-hc5`), `Http2Client` (`feign-java11`), `OkHttpClient` (`feign-okhttp`) and `WebClientAsyncClient` (`feign-webflux`).

Feign 14 removes the `AsyncClient` context. `execute(Request, Options, Optional<C>)` is deprecated and renamed to `executeAsync(Request, Options)`. To migrate a custom `AsyncClient` now, implement `executeAsync` and make `execute(...)` call it. Feign 13 still calls `execute(...)`.

`AsyncFeign` is deprecated and will be removed in Feign 14. To migrate, replace `AsyncFeign.builder().client(asyncClient)` with `Feign.builder().asyncClient(asyncClient)`. A per-target request context (`target(..., context)`) has no replacement in `Feign.builder()`. The async client always gets an empty context.

## Maven’s Bill of Material (BOM)

Keeping all feign libraries on the same version is essential to avoid incompatible binaries. When consuming external dependencies, can be tricky to make sure only one version is present.

With that in mind, feign build generates a module called `feign-bom` that locks the versions for all `feign-*` modules.

The Bill Of Material is a special POM file that groups dependency versions that are known to be valid and tested to work together. This will reduce the developers’ pain of having to test the compatibility of different versions and reduce the chances to have version mismatches.


[Here](https://repo1.maven.org/maven2/io/github/openfeign/feign-bom/11.9/feign-bom-11.9.pom) is one example of what feign BOM file looks like.

#### Usage

```xml
<project>

...

  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>io.github.openfeign</groupId>
        <artifactId>feign-bom</artifactId>
        <version>??feign.version??</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>
</project>
```
# Form Encoder

This module adds support for encoding **application/x-www-form-urlencoded** and **multipart/form-data** forms.

## Add dependency

Include the dependency to your app:

**Maven**:

```xml
<dependencies>
  ...
  <dependency>
    <groupId>io.github.openfeign.form</groupId>
    <artifactId>feign-form</artifactId>
    <version>4.0.0</version>
  </dependency>
  ...
</dependencies>
```

**Gradle**:

```groovy
compile 'io.github.openfeign.form:feign-form:4.0.0'
```

## Requirements

The `feign-form` extension depend on `OpenFeign` and its *concrete* versions:

- all `feign-form` releases before **3.5.0** works with `OpenFeign` **9.\*** versions;
- starting from `feign-form`'s version **3.5.0**, the module works with `OpenFeign` **10.1.0** versions and greater.

> **IMPORTANT:** there is no backward compatibility and no any guarantee that the `feign-form`'s versions after **3.5.0** work with `OpenFeign` before **10.\***. `OpenFeign` was refactored in 10th release, so the best approach - use the freshest `OpenFeign` and `feign-form` versions.

Notes:

- [spring-cloud-openfeign](https://github.com/spring-cloud/spring-cloud-openfeign) uses `OpenFeign` **9.\*** till **v2.0.3.RELEASE** and uses **10.\*** after. Anyway, the dependency already has suitable `feign-form` version, see [dependency pom](https://github.com/spring-cloud/spring-cloud-openfeign/blob/master/spring-cloud-openfeign-dependencies/pom.xml#L19), so you don't need to specify it separately;

- `spring-cloud-starter-feign` is a **deprecated** dependency and it always uses the `OpenFeign`'s **9.\*** versions.

## Usage

Add `FormEncoder` to your `Feign.Builder` like so:

```java
SomeApi github = Feign.builder()
                      .encoder(new FormEncoder())
                      .target(SomeApi.class, "http://api.some.org");
```

Moreover, you can decorate the existing encoder, for example JsonEncoder like this:

```java
SomeApi github = Feign.builder()
                      .encoder(new FormEncoder(new JacksonEncoder()))
                      .target(SomeApi.class, "http://api.some.org");
```

And use them together:

```java
interface SomeApi {

  @RequestLine("POST /json")
  @Headers("Content-Type: application/json")
  void json (Dto dto);

  @RequestLine("POST /form")
  @Headers("Content-Type: application/x-www-form-urlencoded")
  void from (@Param("field1") String field1, @Param("field2") String[] values);
}
```

You can specify two types of encoding forms by `Content-Type` header.

### application/x-www-form-urlencoded

```java
interface SomeApi {

  @RequestLine("POST /authorization")
  @Headers("Content-Type: application/x-www-form-urlencoded")
  void authorization (@Param("email") String email, @Param("password") String password);

  // Group all parameters within a POJO
  @RequestLine("POST /user")
  @Headers("Content-Type: application/x-www-form-urlencoded")
  void addUser (User user);

  class User {

    Integer id;

    String name;
  }
}
```

### multipart/form-data

```java
interface SomeApi {

  // File parameter
  @RequestLine("POST /send_photo")
  @Headers("Content-Type: multipart/form-data")
  void sendPhoto (@Param("is_public") Boolean isPublic, @Param("photo") File photo);

  // byte[] parameter
  @RequestLine("POST /send_photo")
  @Headers("Content-Type: multipart/form-data")
  void sendPhoto (@Param("is_public") Boolean isPublic, @Param("photo") byte[] photo);

  // FormData parameter
  @RequestLine("POST /send_photo")
  @Headers("Content-Type: multipart/form-data")
  void sendPhoto (@Param("is_public") Boolean isPublic, @Param("photo") FormData photo);

  // Group all parameters within a POJO
  @RequestLine("POST /send_photo")
  @Headers("Content-Type: multipart/form-data")
  void sendPhoto (MyPojo pojo);

  class MyPojo {

    @FormProperty("is_public")
    Boolean isPublic;

    File photo;
  }
}
```

In the example above, the `sendPhoto` method uses the `photo` parameter using three different supported types.

* `File` will use the File's extension to detect the `Content-Type`;
* `byte[]` will use `application/octet-stream` as `Content-Type`;
* `FormData` will use the `FormData`'s `Content-Type` and `fileName`;
* Client's custom POJO for grouping parameters (including types above).

`FormData` is custom object that wraps a `byte[]` and defines a `Content-Type` and `fileName` like this:

```java
  FormData formData = new FormData("image/png", "filename.png", myDataAsByteArray);
  someApi.sendPhoto(true, formData);
```

### Spring MultipartFile and Spring Cloud Netflix @FeignClient support

You can also use Form Encoder with Spring `MultipartFile` and `@FeignClient`.

Include the dependencies to your project's pom.xml file:

```xml
<dependencies>
  <dependency>
    <groupId>io.github.openfeign.form</groupId>
    <artifactId>feign-form</artifactId>
    <version>4.0.0</version>
  </dependency>
  <dependency>
    <groupId>io.github.openfeign.form</groupId>
    <artifactId>feign-form-spring</artifactId>
    <version>4.0.0</version>
  </dependency>
</dependencies>
```

```java
@FeignClient(
    name = "file-upload-service",
    configuration = FileUploadServiceClient.MultipartSupportConfig.class
)
public interface FileUploadServiceClient extends IFileUploadServiceClient {

  public class MultipartSupportConfig {

    @Autowired
    private ObjectFactory<HttpMessageConverters> messageConverters;

    @Bean
    public Encoder feignFormEncoder () {
      return new SpringFormEncoder(new SpringEncoder(messageConverters));
    }
  }
}
```

Or, if you don't need Spring's standard encoder:

```java
@FeignClient(
    name = "file-upload-service",
    configuration = FileUploadServiceClient.MultipartSupportConfig.class
)
public interface FileUploadServiceClient extends IFileUploadServiceClient {

  public class MultipartSupportConfig {

    @Bean
    public Encoder feignFormEncoder () {
      return new SpringFormEncoder();
    }
  }
}
```

Thanks to [tf-haotri-pham](https://github.com/tf-haotri-pham) for his feature, which makes use of Apache commons-fileupload library, which handles the parsing of the multipart response. The body data parts are held as byte arrays in memory.

To use this feature, include SpringManyMultipartFilesReader in the list of message converters for the Decoder and have the Feign client return an array of MultipartFile:

```java
@FeignClient(
    name = "${feign.name}",
    url = "${feign.url}"
    configuration = DownloadClient.ClientConfiguration.class
)
public interface DownloadClient {

  @RequestMapping("/multipart/download/{fileId}")
  MultipartFile[] download(@PathVariable("fileId") String fileId);

  class ClientConfiguration {

    @Autowired
    private ObjectFactory<HttpMessageConverters> messageConverters;

    @Bean
    public Decoder feignDecoder () {
      List<HttpMessageConverter<?>> springConverters =
            messageConverters.getObject().getConverters();

      List<HttpMessageConverter<?>> decoderConverters =
            new ArrayList<HttpMessageConverter<?>>(springConverters.size() + 1);

      decoderConverters.addAll(springConverters);
      decoderConverters.add(new SpringManyMultipartFilesReader(4096));

      HttpMessageConverters httpMessageConverters = new HttpMessageConverters(decoderConverters);

      return new SpringDecoder(new ObjectFactory<HttpMessageConverters>() {

        @Override
        public HttpMessageConverters getObject() {
          return httpMessageConverters;
        }
      });
    }
  }
}
```
