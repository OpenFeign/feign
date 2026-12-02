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
