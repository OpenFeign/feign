Apache Http Components 5
========================

This module directs Feign's http requests to Apache's [HttpClient 5](https://hc.apache.org/httpcomponents-client-5.0.x/index.html).

To use HttpClient with Feign, add the `feign-hc5` module to your classpath. Then, configure Feign to use the `ApacheHttp5Client`:

```java
GitHub github = Feign.builder()
                     .client(new ApacheHttp5Client())
                     .target(GitHub.class, "https://api.github.com");
```

### Async client

`AsyncApacheHttp5Client` runs methods that return `CompletableFuture` without blocking. You can use it with `Feign.builder()`:

```java
GitHub github = Feign.builder()
                     .asyncClient(new AsyncApacheHttp5Client())
                     .target(GitHub.class, "https://api.github.com");
```

`Feign.builder()` gives each request an empty context, so by default every request gets a fresh `HttpClientContext`. To keep state such as cookies across requests, pass a context supplier:

```java
CloseableHttpAsyncClient httpClient = HttpAsyncClients.createDefault();
httpClient.start();
CookieStore cookieStore = new BasicCookieStore();

GitHub github = Feign.builder()
                     .asyncClient(new AsyncApacheHttp5Client(httpClient, () -> {
                       HttpClientContext context = HttpClientContext.create();
                       context.setCookieStore(cookieStore);
                       return context;
                     }))
                     .target(GitHub.class, "https://api.github.com");
```

The supplier is called once per request. It must return a new context each time, because the client writes per-request timeouts into it. Share state such as the `CookieStore` instead.

## Redirects and credential headers

When a redirect points to another origin (a different scheme, host or port) and the Feign request carries an `Authorization` or a `Cookie` header, HttpClient 5 does not follow it: the redirect response is returned to the caller as it is. Redirects within the same origin are followed normally and keep every header, and requests that carry neither of those two headers are redirected regardless of origin.

This is the behavior of HttpClient's own `DefaultRedirectStrategy`, so it differs from the `feign-httpclient` module, which follows the redirect and holds the credential headers back (see its README). If a redirect chain has to reach another origin, supply a custom `RedirectStrategy` to the `HttpClientBuilder`, or disable redirects through `Request.Options` while the request carries credentials.
