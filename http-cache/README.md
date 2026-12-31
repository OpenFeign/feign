Feign HTTP Cache
================

A `MethodInterceptor` that performs conditional HTTP revalidation using `ETag` and
`Last-Modified` headers. On the first call, the decoded response is stored alongside
its validators. Subsequent calls send `If-None-Match` / `If-Modified-Since` headers,
and a `304 Not Modified` response short-circuits to the cached value.

Marked `@Experimental` while the underlying `feign.interceptor.MethodInterceptor` API stabilises.

```xml
<dependency>
  <groupId>io.github.openfeign</groupId>
  <artifactId>feign-http-cache</artifactId>
  <version>${feign.version}</version>
</dependency>
```

Usage
-----

```java
HttpCacheStore store = new InMemoryHttpCacheStore();

Api api = Feign.builder()
    .methodInterceptor(new HttpCacheInterceptor(store))
    .target(Api.class, "https://example.com");
```

Plug in a different store (Caffeine, Redis, etc.) by implementing `HttpCacheStore`.

Customising
-----------

- `keyFn`: derive the cache key from an `Invocation` (e.g. include a tenant header).
  The default key includes the request body hash for `QUERY` bodies.
- `cacheable`: decide which `RequestTemplate`s participate. The default is `GET`,
  `HEAD`, and `QUERY`.
- `sharedCache`: when `true`, responses marked `Cache-Control: private` are not stored.
  Off by default, since a client built per credential acts as a private cache.

```java
HttpCacheInterceptor configured = new HttpCacheInterceptor(store)
    .key(invocation -> invocation.methodMetadata().configKey()
        + "|" + invocation.requestTemplate().url()
        + "|" + invocation.requestTemplate().headers().get("X-Tenant"))
    .cacheable(template -> "GET".equalsIgnoreCase(template.method()));
```

Caveats
-------

- 304 detection relies on the configured `ErrorDecoder` raising a `FeignException`
  for non-2xx responses (the default). A custom error decoder that swallows or
  transforms 304 will break cache hits.
- The store retains the **decoded** response object. Decoding happens once, on the
  first 200; on a 304 the cached object is returned as-is. Mutations on the returned
  object propagate to subsequent callers — return immutable values from your decoder
  if that matters.
- Methods that return `Response`, `InputStream`, `Reader`, `Iterator` or `Stream`, directly
  or inside a `TypedResponse` or `Optional`, bypass the cache, because such a value can
  only be read once.
- Freshness windows (`max-age`, etc.) are not enforced. Every cached entry triggers
  revalidation.
- Responses marked `Cache-Control: no-store` or `Vary: *` are never stored. Other
  `Vary` field names are not matched against the request, so include them in `keyFn`
  when a response varies on a header the default key ignores.
- `Cache-Control: private` responses are stored by default. A client that sends
  requests for several principals through one store must either enable
  `sharedCache(true)` or include the credential in `keyFn`; otherwise one caller's
  entry can be served to another.
