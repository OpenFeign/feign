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
  The default key includes a SHA-256 digest of the request body, e.g. for `QUERY`.
- `cacheable`: decide which `RequestTemplate`s participate. The default is `GET`,
  `HEAD`, and `QUERY`.
- `sharedCache`: when `true`, responses marked `Cache-Control: private` are not stored, and
  an entry is only reused when the request headers named by its `Vary` are unchanged.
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
  `Vary` field names are matched against the request only with `sharedCache(true)`. If
  they differ and the server still answers `304`, the request is sent a second time
  without the conditional headers, and the request interceptors run again for it.
  Without `sharedCache`, include such headers in `keyFn`.
- There is one entry per key, so callers with different `Vary` headers replace each
  other's entry. Include the header in `keyFn` to keep one entry for each.
- With `sharedCache(true)`, `CachedEntry` holds the `Vary` field names and a SHA-256 digest
  of the matching request headers, never their values. A store that serialises entries
  must keep both fields; entries without them are reused without the check.
- `Cache-Control: private` responses are stored by default. A client that sends
  requests for several principals through one store must either enable
  `sharedCache(true)` or include the credential in `keyFn`; otherwise one caller's
  entry can be served to another.
