# Migration Guide — Feign v14 (Request and Response Body Streaming)

This guide covers the breaking changes introduced in https://github.com/OpenFeign/feign/pull/3360 (streaming requests) and https://github.com/OpenFeign/feign/pull/3551 (streaming responses) and explains how to update your code.

> **Target release:** `v14`

---

## Request Streaming

### Overview

`feign.Request.Body` has been redesigned from a `byte[]`-backed concrete class into a **streaming-ready interface**.
Request bodies are no longer eagerly buffered in memory unless you explicitly use the `byte[]`/`String` factory methods.

For most users, regular Feign usage via interface annotations and `Feign.builder().target(...)` is unchanged.
The **breaking changes** primarily affect code that interacts directly with request body internals, including:

- Custom `Encoder` implementations
- Custom `Client` implementations
- Any code that directly reads `Request.body()`, `Request.length()`, `Request.charset()`, or `RequestTemplate.body()`/
  `RequestTemplate.requestBody()`

#### `DefaultEncoder` streaming support (non-breaking) (https://github.com/OpenFeign/feign/pull/3396)

`DefaultEncoder` now additionally supports `File`, `Path`, `InputStream`, and `Request.Body` as request body types.
This is an additive, non-breaking change. Existing `DefaultEncoder` users do not need to modify code; users can now opt
into streaming by passing these types.

---

### Breaking Changes

#### 1. `Request.Body` is now an interface

**Before:**

```java
// Body was a concrete class with public fields/methods
Request.Body body = Request.Body.create("hello", StandardCharsets.UTF_8);
byte[] bytes = body.asBytes();
String str = body.asString();
int len = body.length();
Optional<Charset> charset = body.getEncoding();
boolean binary = body.isBinary();
```

**After:**

```java
// Body is now an interface — use the factory methods
Request.Body body = Request.Body.of("hello", StandardCharsets.UTF_8);

// To read content, write it to a stream (note: these methods throw checked IOException):
byte[] bytes = body.writeToByteArray();
String str = body.writeToString(StandardCharsets.UTF_8);
long len = body.contentLength(); // -1 if unknown/streaming
boolean repeatable = body.isRepeatable();
```

**Removed methods on `Request.Body`:**

| Removed                         | Replacement                                                                           |
|---------------------------------|---------------------------------------------------------------------------------------|
| `Body.create(String)`           | `Body.of(String)`                                                                     |
| `Body.create(String, Charset)`  | `Body.of(String, Charset)`                                                            |
| `Body.create(byte[])`           | `Body.of(byte[])`                                                                     |
| `Body.create(byte[], Charset)`  | `Body.of(byte[], Charset)`                                                            |
| `Body.encoded(byte[], Charset)` | `Body.of(byte[], Charset)`                                                            |
| `Body.empty()`                  | Pass `null` for no body                                                               |
| `body.asBytes()`                | `body.writeToByteArray()`                                                             |
| `body.asString()`               | `body.writeToString(charset)`                                                         |
| `body.length()` → `int`         | `body.contentLength()` → `long` (returns `-1` if unknown)                             |
| `body.getEncoding()`            | Read charset from `Content-Type` header                                               |
| `body.isBinary()`               | No direct replacement; `body.isRepeatable()` may be useful depending on your use case |

---

#### 2. `Request.body()` now returns `Optional<Request.Body>`

**Before:**

```java
byte[] body = request.body(); // nullable byte[]
if (body != null) {
    out.write(body);
}
```

**After:**

```java
// writeTo(OutputStream) throws checked IOException, so a plain Consumer lambda
// (as used in Optional.ifPresent) cannot propagate it. Use an explicit if-block instead.
Optional<Request.Body> body = request.body();
if (body.isPresent()) {
    body.get().writeTo(out);
}
```

---

#### 3. `Request.length()` removed

**Before:**

```java
int length = request.length();
```

**After:**

```java
// contentLength() does not throw, so Optional.map is safe here.
long length = request.body()
    .map(Request.Body::contentLength)
    .orElse(0L);
```

---

#### 4. `Request.charset()` removed

**Before:**

```java
Charset charset = request.charset();
```

**After:** Read the charset from the `Content-Type` request header. There is no longer a charset field on `Request`
itself.

---

#### 5. `Request.isBinary()` removed

**Before:**

```java
boolean binary = request.isBinary();
```

**After:**

```java
// There is no direct replacement for request.isBinary().
// Depending on why you were checking it, request body repeatability may be useful:
boolean repeatable = request.body()
    .map(Request.Body::isRepeatable)
    .orElse(false);
```

---

#### 6. `Request.create(...)` overloads removed

The `byte[]` + `Charset`-based `Request.create(...)` overloads have been removed.

**Before:**

```java
Request.create(HttpMethod.GET, url, headers, bodyBytes, charset);
Request.create(HttpMethod.GET, url, headers, bodyBytes, charset, requestTemplate);
// Deprecated String-based variant:
Request.create("GET", url, headers, bodyBytes, charset);
```

**After:**

```java
// With a body:
Request.create(HttpMethod.GET, url, headers, Request.Body.of(bodyBytes), requestTemplate);

// Without a body:
Request.create(HttpMethod.GET, url, headers, null, null);
```

---

#### 7. `RequestTemplate` API changes

##### `RequestTemplate.body(String)` removed

**Before:**

```java
template.body("hello world");
```

**After:**

```java
template.body(Request.Body.of("hello world"));
```

##### `RequestTemplate.body(byte[], Charset)` deprecated

**Before:**

```java
template.body(bytes, StandardCharsets.UTF_8);
```

**After:**

```java
template.body(Request.Body.of(bytes, StandardCharsets.UTF_8));
// or, if charset is irrelevant for your use case:
template.body(Request.Body.of(bytes));
```

##### `RequestTemplate.body()` (returns `byte[]`) removed

**Before:**

```java
byte[] body = template.body();
```

**After:**

```java
// writeToByteArray() throws checked IOException, so a plain Function lambda
// (as used in Optional.map) cannot propagate it. Use an explicit if-block instead.
byte[] body = null;
Optional<Request.Body> requestBody = template.requestBody();
if (requestBody.isPresent()) {
    body = requestBody.get().writeToByteArray();
}
```

##### `RequestTemplate.requestBody()` is no longer `@Deprecated`

The method now returns `Optional<Request.Body>` and is the primary accessor.

##### `RequestTemplate.requestCharset()` removed

**Before:**

```java
Charset charset = template.requestCharset();
```

**After:** Read charset from the `Content-Type` header. There is no longer a charset tracked on the template itself.

---

#### 8. Custom `Encoder` implementations

If you implement a custom `Encoder`, update calls to `template.body(...)`:

**Before:**

```java
template.body(serialized.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
// or
template.body(serialized);
```

**After:**

```java
template.body(Request.Body.of(serialized, StandardCharsets.UTF_8));
// or, for UTF-8 strings:
template.body(Request.Body.of(serialized));
```

---

#### 9. Custom `Client` implementations

If you implement a custom `Client`, update how you write the request body:

**Before:**

```java
byte[] body = request.body();
if (body != null) {
    outputStream.write(body);
}
```

**After:**

```java
// writeTo(OutputStream) throws checked IOException, so a plain Consumer lambda
// (as used in Optional.ifPresent) cannot propagate it. Use an explicit if-block instead.
Optional<Request.Body> body = request.body();
if (body.isPresent()) {
    body.get().writeTo(outputStream);
}
```

For retry-capable clients, check `body.isRepeatable()` before attempting a retry — non-repeatable (streaming) bodies
cannot be re-sent.

---

#### 10. `FeignException.errorReading(...)` — request body no longer captured

`FeignException` no longer captures the request body when a read error occurs, because the body may be a non-repeatable
stream. Code asserting `exception.contentUTF8()` returns the request body must be updated:

**Before:**

```java
assertThat(exception.contentUTF8()).isEqualTo("Request body");
```

**After:**

```java
assertThat(exception.contentUTF8()).isEmpty();
```

---

#### 11. `mock` module — `RequestKey` no longer stores `Charset`

**Before:**

```java
RequestKey.builder(...).charset(StandardCharsets.UTF_8).build();
```

**After:** The `charset(Charset)` method has been removed from `RequestKey.Builder`. Remove it from your mock setup
code.

---

#### 12. `Request.Body` no longer implements `Serializable`

`feign.Request.Body` previously implemented `java.io.Serializable`. This has been removed.
If you were serializing `Request.Body` objects (e.g., for caching or distributed tracing), you will need an alternative
serialization strategy.

---

#### 13. Vert.x integration — `VertxFeign.Builder` now requires `.vertx(Vertx)`

**Before:**

```java
VertxFeign.builder()
    .webClient(webClient)
    .target(MyApi.class, url);
```

**After:**

```java
VertxFeign.builder()
    .vertx(vertx)           // required — NPE with descriptive message if missing
    .webClient(webClient)
    .target(MyApi.class, url);
```

---

### Implementing a Custom Streaming Body

If you want to stream a body (e.g., from a file or `InputStream`), implement `Request.Body` directly. Because
`writeTo(OutputStream)` itself declares `throws IOException`, the lambda **can** propagate it freely — the restriction
only applies to standard functional interfaces (`Consumer`, `Function`, etc.) that don't
declare checked exceptions.

```java
// One-shot InputStream — non-repeatable (isRepeatable() defaults to false)
Request.Body streamingBody = outputStream -> {
    try (InputStream in = Files.newInputStream(path)) {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            outputStream.write(buffer, 0, read);
        }
        // or, with Java 9+:
        // in.transferTo(outputStream);
    }
    // IOException propagates naturally — no try-catch needed here
};
template.body(streamingBody);
```

For a repeatable streaming body (e.g., backed by a file that can be re-read):

```java
public class FileBody implements Request.Body {
    private final Path path;

    public FileBody(Path path) {
        this.path = path;
    }

    @Override
    public void writeTo(OutputStream out) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            // or, with Java 9+:
            // in.transferTo(out);
        }
    }

    @Override
    public boolean isRepeatable() {
        return true;
    }

    @Override
    public long contentLength() {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return Request.Body.super.contentLength(); // returns -1
        }
    }
}
```

---

### Spring Cloud OpenFeign Compatibility

`RequestTemplate#body(byte[], Charset)` is kept `@Deprecated` for backward compatibility with
`spring-cloud-openfeign-core`. Spring Cloud OpenFeign users are not required to make any changes immediately, but should
migrate to `body(Request.Body)` once the Spring team provides an updated release.

---

## Response Streaming

### Overview

Feign now supports response streaming via `DefaultDecoder` (which now supports InputStream and Reader return types) or via custom `Decoder` implementations. Previously, Feign read the entire content of the response into memory prior to processing - this made it difficult to use Feign when downloading large response payloads.

Example:

```java
interface ExampleInterface {

  @RequestLine("GET /")
  InputStream getLargeStream();

}

ExampleInterface api = Feign.builder()
  .target(ExampleInterface.class, "http://localhost");

try(InputStream is = api.getLargeStream()){ // Note that caller is responsible for closing the returned InputStream
  // work with the stream...
}
```

To support this change, a breaking change was made in how Feign automatically closes the underlying response body during response processing.

### Breaking Changes

If a Feign interface template method returns a `Closeable` object type, Feign will no longer automatically close the input stream from the server.  It is now the caller's responsibility to call `close()`.

The caller is now responsible for calling close:

```java
  try (InputStream is = api.getLargeStream()) {
    // process stream
  }

```

or

```java
  InputStream is = api.getLargeStream();
  try{
    // process stream
  } finally {
    is.close();
  }

```

### Implementing a Custom Streaming Response Decoder

A custom streaming response decoder handles a type that implements `Closeable`.

For example:

```java

public class ExampleStream implements Closeable{
  // ...
}

public class ExampleStreamingDecoder implements PredicatedDecoder {

  @Override
  public boolean canDecode(Response response, Type type) {
    if (ExampleStream.class.equals(type)) return true;

    return false;
  }

  @Override
  public Object decode(Response response, Type type)
      throws IOException, DecodeException, FeignException {

    if (ExampleStream.class.equals(type)) return new ExampleStream(response.body().asInputStream());

    throw new DecodeException(
        response.status(),
        format("%s is not a type supported by this decoder.", type),
        response.request());
  }

}
```

---

## Immutability

Objects that one client shares across threads are now read-only once they are built.

### Breaking Changes

#### 1. `Request` is immutable

- `Request.header(String, String)` and `Request.header(String, Collection)` are removed. Use `request.withHeader(name, values)`, which returns a copy.
- `Request.create(...)` copies the headers. Later changes to the map you passed have no effect, and `request.headers()` cannot be modified.
- `Request.requestTemplate()` is removed. Use `request.methodMetadata()` and `request.feignTarget()` instead. Both are `null` for a request Feign did not build.
- `Response.Builder.requestTemplate(RequestTemplate)` is removed. It was never read.

**Before:**

```java
RequestTemplate template = response.request().requestTemplate();
String uri = template.methodMetadata().template().path();
Target<?> target = template.feignTarget();
```

**After:**

```java
Request request = response.request();
String uri = request.methodMetadata().template().path();
Target<?> target = request.feignTarget();
```

The micrometer `FeignContext` carrier works the same way. A propagated header replaces the carrier with a copy, so send `context.getCarrier()`, not the original request.

#### 2. `Request.Options` is a final value class

- `Options.setMethodOptions(...)` and `Options.getMethodOptions(...)` are removed. They kept options per thread in a map that was never cleared. To override options for one call, declare an `Options` parameter on the interface method.
- `Options` is `final` and implements `equals`/`hashCode`.
- `Util.getThreadIdentifier()` is removed.

#### 3. `MethodMetadata` is read-only once the contract has parsed it

Once Feign has parsed an interface, the setters on its `MethodMetadata` throw `IllegalStateException`. Examples are `configKey(...)`, `setBodyRequired(...)` and `ignoreMethod()`. The collection getters, such as `formParams()` and `indexToName()`, return unmodifiable views. A `Contract` still builds metadata as before.

#### 4. Built clients no longer share the builder's interceptor lists

`target(...)`/`build()` copies the request and method interceptors. Adding an interceptor to a builder after a client was built no longer affects that client.

## Retry

### Overview

The `Retryer` was stateful and could be cloned. It is now replaced by `RetryPolicy`, which is stateless and thread-safe. Feign asks the policy after every failed attempt. An attempt fails if the client throws an `IOException` or if the response becomes an exception. The policy tells Feign how long to wait before trying again. If it returns nothing, the retries stop. Methods run on an `AsyncClient` now schedule the wait time. They no longer sleeps on the thread that finished the failed attempt.

### Breaking Changes

#### 1. `Retryer` is replaced by `RetryPolicy`

| 13.x | 14.x |
| --- | --- |
| `Retryer` | `RetryPolicy` (`Optional<Duration> findRetryDelay(RetryContext)`) |
| `Retryer.NEVER_RETRY` | `RetryPolicy.never()` |
| `new Retryer.Default()` / `new feign.core.DefaultRetryer()` | `RetryPolicy.newDefaultRetryPolicy()` |
| `new DefaultRetryer(period, maxPeriod, maxAttempts)` | `RetryPolicy.builder().maxAttempts(maxAttempts).backoff(Duration.ofMillis((long) (period * 1.5)), Duration.ofMillis(maxPeriod), 1.5).retryOnException(IOException.class).retryNonIdempotent(true).build()` |
| `builder.retryer(retryer)` | `builder.retryPolicy(policy)` |
| `Capability.enrich(Retryer)` | `Capability.enrich(RetryPolicy)` |
| `FeignDefaults.retryer()` | `FeignDefaults.retryPolicy()` |
| `MethodHandlerConfiguration.getRetryer()` | `MethodHandlerConfiguration.getRetryPolicy()` |
| `MethodHandlerConfiguration(..., Retryer, ..., Logger, Logger.Level, ...)` | `MethodHandlerConfiguration(MethodMetadata, Target, RetryPolicy, List, List, ExchangeListener, RequestTemplate.Factory, Options)` with `logger.listenerAt(logLevel)` |
| `MethodHandlerConfiguration.getLogger()`, `getLogLevel()` | `MethodHandlerConfiguration.getExchangeListener()` |

A policy keeps no state. It reads the attempt number, request, response, failure and elapsed time from the `RetryContext`. A `Retryer` that changed the request before the next attempt, for example to refresh a token, should do that in a `RequestInterceptor` instead. Interceptors run again for every attempt.

**Before:**

```java
class MaxThree implements Retryer {
  private int attempt = 1;

  public void continueOrPropagate(RetryableException e) {
    if (attempt++ >= 3) throw e;
  }

  public Retryer clone() {
    return new MaxThree();
  }
}
```

**After:**

```java
RetryPolicy maxThree =
    context -> context.attempt() < 3 ? Optional.of(Duration.ZERO) : Optional.empty();
```

#### 2. The default no longer re-sends non-idempotent requests after an I/O error

In 13.x, every `IOException` was retried. This meant a `POST` that timed out while reading the response was sent again, and the server could process it twice.

Now, `RetryPolicy.newDefaultRetryPolicy()` only retries an `IOException` if the method is idempotent (`GET`, `HEAD`, `PUT`, `DELETE`, `OPTIONS`, `TRACE`, RFC 9110 §9.2.2). A non-idempotent request is resent only with `retryNonIdempotent(true)`, even when the failure is a `ConnectException`: a client that follows redirects can fail to connect to the redirect target after the origin processed the request.

`RetryableException`s, including those the default `ErrorDecoder` returns for responses with a `Retry-After` header, are still retried for every method. The number of attempts and the backoff are unchanged.

To keep the 13.x behaviour:

```java
Feign.builder()
    .retryPolicy(RetryPolicy.builder()
        .retryOnException(IOException.class)
        .retryNonIdempotent(true)
        .build())
```

#### 3. `ExceptionPropagationPolicy` is removed

`builder.exceptionPropagationPolicy(...)` and the `ExceptionPropagationPolicy` enum are removed. Feign throws the same exceptions as 13.x did with the default `NONE`:

- If the client throws an `IOException`, Feign wraps it in a `RetryableException`. The `IOException` is the cause.
- If the `ErrorDecoder` throws an exception (including a `RetryableException`), Feign throws it as it is.

With `UNWRAP`, 13.x threw the cause of the last `RetryableException` instead. To keep that, unwrap it in a `MethodInterceptor`. Method interceptors run outside the retries:

```java
Feign.builder()
    .methodInterceptor((invocation, chain) -> {
      try {
        return chain.next(invocation);
      } catch (RetryableException e) {
        Throwable cause = e.getCause();
        if (cause instanceof RuntimeException || cause instanceof Error) {
          throw cause;
        }
        for (Class<?> declared : invocation.method().getExceptionTypes()) {
          if (declared.isInstance(cause)) {
            throw cause;
          }
        }
        throw e;
      }
    })
```

A `RetryPolicy` sees the `IOException` itself, not the wrapper. Use `retryOnException(IOException.class)`, not `retryOnException(RetryableException.class)`.

#### 4. Requests with a non-repeatable body are not retried

If `Request.Body.isRepeatable()` returns `false`, Feign throws the failure without asking the `RetryPolicy`. This applies to `Feign`, on both the blocking and the `AsyncClient` path, and to `VertxFeign`.

By default, `isRepeatable()` is `false`. If you have a custom `Request.Body` (including a lambda) that can be written more than once, you must override `isRepeatable()` so the request keeps being retried.

#### 5. Status-based retries no longer need an `ErrorDecoder`

In 13.x, a response was retried only if the `ErrorDecoder` returned a `RetryableException`.

A `RetryPolicy` also sees the response, so `retryOnStatus(429, 503)` retries those statuses with any `ErrorDecoder`. The policy reads `Retry-After` only from `RetryableException.retryAfter()`. A custom `ErrorDecoder` that wants the header honoured returns a `RetryableException` carrying `retryAfter`, or the policy adds a `retryIf` condition.

When the retries run out, Feign throws the `ErrorDecoder`'s exception, for example `FeignException.ServiceUnavailable`. The default policy retries no status unless the default `ErrorDecoder` found a `Retry-After` header.

#### 6. Asynchronous retries do not block

Methods run on an `AsyncClient` wait between attempts with `CompletableFuture.delayedExecutor`. `VertxFeign` uses a Vert.x timer. In 13.x, the code slept on the thread that finished the failed attempt, which was often an event loop. If you cancel the returned future during the wait, the retries stop and the next attempt does not start.

---

## Logger

`feign.Logger` is still an abstract class, and `Feign.builder().logger(...).logLevel(...)` works as before. What changed is when the logger runs and what it does with bodies.

### Response bodies are no longer rebuffered

- Before, at `HEADERS` and `FULL`, the response body was read into a `byte[]`, so you could read it more than once. Now it is passed through unchanged. A decoder or `ErrorDecoder` that reads a streamed body twice must buffer it itself.
- At `FULL`, body logging is a capped streaming tee. Up to 8192 bytes of a streamed response body are captured while the decoder or your code reads it. The body lines and `<--- END HTTP` are logged when the stream reaches its end or is closed, which can be after decoding has started. A body closed before its end is logged as `<--- END HTTP (N bytes read before close)`. A repeatable (`byte[]`) body is still logged straight away.
- Bodies longer than the cap are cut on a character boundary and followed by `<body truncated after N bytes>`. Change the cap with `logger.setMaxBodyLogBytes(n)`.
- At `HEADERS`, `<--- END HTTP (N-byte body)` is logged only when the length is known up front. Otherwise it reads `<--- END HTTP (unknown length)`. A request body of unknown length likewise ends with `---> END HTTP (unknown length)`.
- At `FULL`, a non-repeatable request body is logged as `<streaming body, N bytes>` and is not read. A repeatable one is capped like response bodies.

### `logAndRebufferResponse` is deprecated

`Logger.logAndRebufferResponse(String, Level, Response, long)` is deprecated. Feign still calls it, and it delegates to the new `protected Response logAndWrapResponse(String, Level, Response, long)`. Override `logAndWrapResponse` instead. Either way, return the response you are given (or one wrapping it) rather than a buffered copy.

### Level checks moved into the logger

The method handlers do not check `Logger.Level` anymore. Instead, they call an `ExchangeListener` on every exchange. `Logger.listenerAt(Level)` returns the listener that checks the level and then calls the protected hooks. A `Logger` whose backend can be switched off overrides `isLoggable()`, so nothing is formatted or captured while it is off.

| Deprecated | Replacement |
|---|---|
| `ResponseHandler(Logger.Level, Logger, Decoder, ErrorDecoder, boolean, boolean, boolean, ResponseInterceptor.Chain)` | `ResponseHandler(ExchangeListener, Decoder, ErrorDecoder, boolean, boolean, boolean, boolean, ResponseInterceptor.Chain)` with `logger.listenerAt(level)` |
| `ResponseHandler(Logger.Level, Logger, Decoder, ErrorDecoder, boolean, boolean, boolean, boolean, ResponseInterceptor.Chain)` | Same as above |

### New: `ExchangeListener`

If you need metrics or tracing and do not need log text, implement `ExchangeListener` and register it with `builder.exchangeListener(...)`. You can call `builder.exchangeListener(...)` more than once. Listeners run after the logger, in the order they were added.

---

## AsyncFeign merged into Feign

### Overview

`AsyncFeign` and `AsyncFeign.AsyncBuilder` are removed. `Feign.builder()` builds both blocking and asynchronous clients: give it an `AsyncClient` with `asyncClient(...)`, and methods returning `CompletableFuture<T>` run on it without blocking. Every other method also runs on the async client and waits for its result, even when a blocking `client(...)` is set. Without `asyncClient(...)` nothing changes: a `CompletableFuture` return type is handed to the `Decoder`.

Retries go through the same `RetryPolicy` on both paths, and logging through the same `Logger` and `ExchangeListener`s.

### Breaking Changes

| 13.x | 14.x |
| --- | --- |
| `AsyncFeign.builder().client(asyncClient)` | `Feign.builder().asyncClient(asyncClient)` |
| `AsyncFeign.builder()` without a client | `Feign.builder().asyncClient(new DefaultAsyncClient(client, executor))`. You own the executor. |
| `AsyncFeign.AsyncBuilder.methodInfoResolver(...)` | `Feign.Builder.methodInfoResolver(...)` (`@Experimental`) |
| `AsyncFeign<C>.newInstance(target)` | `Feign.newInstance(target)` |
| `AsyncClient<C>` | `AsyncClient` |
| `AsyncClient.execute(Request, Options, Optional<C>)` | `AsyncClient.executeAsync(Request, Options)` |
| `DefaultAsyncClient<C>`, `AsyncClient.Pseudo<C>` | `DefaultAsyncClient`, `AsyncClient.Pseudo` |
| `AsyncContextSupplier`, `defaultContextSupplier(...)` | removed: keep shared state in the `AsyncClient` |
| `target(..., context)`, `newInstance(target, context)`, `ReflectiveFeign.newInstance(target, context)` | removed: for `feign-hc5`, use `new AsyncApacheHttp5Client(httpClient, contextSupplier)` |
| `Capability.enrich(AsyncClient<Object>)` | `Capability.enrich(AsyncClient)` |
| `Capability.enrich(AsyncContextSupplier)`, `Capability.enrich(AsyncResponseHandler)` | removed |
| `InvocationHandlerFactory.MethodHandler.Factory<C>.create(target, metadata, context)` | `MethodHandler.Factory.create(target, metadata)` |
| `ReflectiveFeign<C>` | `ReflectiveFeign` |
| `WebClientAsyncClient<C>` | `WebClientAsyncClient` |
| `CoroutineFeign<C>`, `CoroutineBuilder<C>` | `CoroutineFeign`, `CoroutineBuilder`. `client(AsyncClient)` takes the untyped `AsyncClient`. |

The `AsyncClient` method is renamed to `executeAsync` because `Http2Client`, `OkHttpClient` and `MockClient` implement both `Client` and `AsyncClient`. Without the context parameter both methods would have the same signature. A lambda implementation only needs to drop the third parameter.

**Before:**

```java
CookieStore cookies = new BasicCookieStore();
GitHub github = AsyncFeign.<HttpClientContext>builder()
    .client(new AsyncApacheHttp5Client())
    .defaultContextSupplier(() -> {
      HttpClientContext context = HttpClientContext.create();
      context.setCookieStore(cookies);
      return context;
    })
    .target(GitHub.class, "https://api.github.com");
```

**After:**

```java
CookieStore cookies = new BasicCookieStore();
GitHub github = Feign.builder()
    .asyncClient(new AsyncApacheHttp5Client(httpClient, () -> {
      HttpClientContext context = HttpClientContext.create();
      context.setCookieStore(cookies);
      return context;
    }))
    .target(GitHub.class, "https://api.github.com");
```

### GraphQL subscriptions need the blocking client

`GraphqlCapability` runs subscriptions over the WebSocket of the blocking `Client` it enriches. An async client never reaches it, so `target(...)` throws `IllegalStateException` for an interface with subscription methods when `asyncClient(...)` is set. Queries and mutations work with an async client.

## Request Interceptors

### Breaking Changes

#### 1. Query values added after `resolve()` are literals

A `RequestInterceptor` runs on a template that is already resolved. In Feign 13, query values it added were still parsed
as templates. `template.query("fwd", "{name}")` sent `fwd={name}`, and `template.query("fwd", "{}")` threw "an
expression is required". Feign 14 encodes these values as literals by default, the same way header values already are:

| interceptor adds | Feign 13 | Feign 14 |
|------------------|----------|----------|
| `{name}` | `fwd={name}` | `fwd=%7Bname%7D` |
| `{}` | throws | `fwd=%7B%7D` |
| `{x:(}` | `fwd=%7Bx:(%7D` | `fwd=%7Bx:(%7D` |

Values that are already pct-encoded are not encoded twice. `@Param`, request-line and `@QueryMap` values are not
affected. To keep the Feign 13 behaviour:

```java
Feign.builder()
    .literalQueriesAfterResolve(false)
    .requestInterceptor(template -> template.query("fwd", "{name}"))
    .target(Api.class, url);
```

`RequestTemplate.literalQueriesAfterResolve(boolean)` sets the same thing on a single template.

## Header Names

### Breaking Changes

#### 1. Header names must be RFC 9110 tokens

Feign 13 rejects only header names that contain a colon or a control character, or start with a space. Feign 14 rejects
every name that is not an RFC 9110 token: letters, digits and ``!#$%&'*+-.^_`|~``. `@Headers`, `@HeaderMap` keys and
`RequestTemplate.header(...)` throw `IllegalArgumentException("invalid header name: ...")` for anything else.

| header name | Feign 13 | Feign 14 |
|-------------|----------|----------|
| `X-Custom_1.2` | sent | sent |
| `X Test`, `X-{name}`, `X/Y`, `X[0]`, `X@Y`, `X(Y)`, `X-Über` | sent as written | throws |
| `Injected: evil`, a name with CR, LF or tab | throws | throws |

Whitespace around the name of an `@Headers` entry is trimmed, so `@Headers("Accept : application/json")` sends `Accept`.
A header name is never expanded as a template: `@Headers("X-{name}: {value}")` sent a header literally named `X-{name}`
in Feign 13 and fails in Feign 14.

## Http2Client (`feign-java11`)

### Breaking Changes

#### 1. Redirects from https to http are no longer followed by default

In Feign 13, `Http2Client` followed redirects with `HttpClient.Redirect.ALWAYS`, which includes a redirect from an
`https` URL to an `http` URL. Feign 14 uses `HttpClient.Redirect.NORMAL`: redirects are followed as before, except from
`https` to `http`. For such a redirect the 3xx response is returned to the caller.

This applies to `new Http2Client()`, to `new Http2Client(Request.Options)` and to the copy `Http2Client` creates when
`Request.Options` enables redirects on a supplied `HttpClient` that has them turned off. A supplied `HttpClient` that
is configured with `Redirect.NORMAL` is now used as it is, instead of being replaced by a copy that uses
`Redirect.ALWAYS`. To keep the Feign 13 behaviour, supply a client that asks for it:

```java
Feign.builder()
    .client(new Http2Client(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build()))
    .target(Api.class, url);
```
