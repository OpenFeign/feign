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

## Redirects and credential headers

When HttpClient follows a redirect to another origin (a different scheme, host or port), the
`Authorization`, `Cookie` and `Proxy-Authorization` headers of the Feign request are not sent
there, nor to any later hop of the same redirect chain. Redirects within the same origin keep
every header. Cookies from the client's cookie store and credentials from its credentials
provider are still applied by HttpClient per target.

Limits:

* Only those three headers are held back. Any other header, such as a custom API key header,
  is forwarded to the redirect target.
* This applies to clients created with `HttpClientBuilder` or `HttpClients`, including the one
  `new ApacheHttpClient()` creates. The deprecated `DefaultHttpClient` family keeps forwarding
  all headers, and a custom `HttpClient` implementation is covered only if it passes the
  `HttpContext` it is called with on to such a client. Otherwise disable redirects through
  `Request.Options` when the request carries credentials.
