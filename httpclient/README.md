Apache HttpClient
===================

This module directs Feign's http requests to Apache's [HttpClient](https://hc.apache.org/httpcomponents-client-ga/).

To use HttpClient with Feign, add the HttpClient module to your classpath. Then, configure Feign to use the HttpClient:

```java
GitHub github = Feign.builder()
                     .client(new ApacheHttpClient())
                     .target(GitHub.class, "https://api.github.com");
```

When wrapping a pre-configured `HttpClient`, Feign still applies `Request.Options` on every
request (defaulting to 10s connect timeout, 60s read timeout, and `followRedirects = true`
when `.options(...)` is not set on `Feign.builder()`). This overrides `connectTimeout`,
`socketTimeout`, and `redirectsEnabled` from the underlying `RequestConfig`, while preserving
other `RequestConfig` settings. Configure timeouts and redirects via `Feign.builder().options(...)`
or a per-call `Request.Options` parameter.
