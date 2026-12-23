OkHttp
===================

This module directs Feign's http requests to [OkHttp](https://github.com/lysine-dev/okhttp), which enables SPDY and better network control.

To use OkHttp with Feign, add the OkHttp module to your classpath. Then, configure Feign to use the OkHttpClient:

```java
GitHub github = Feign.builder()
                     .client(new OkHttpClient())
                     .target(GitHub.class, "https://api.github.com");
```

When wrapping a pre-configured `okhttp3.OkHttpClient`, Feign still applies `Request.Options`
on every request (defaulting to 10s connect timeout, 60s read timeout, and `followRedirects = true`
when `.options(...)` is not set on `Feign.builder()`). This overrides the delegate's connect
timeout, read timeout, and redirect policy, while preserving other settings such as
`writeTimeout` or interceptors. Configure connect/read timeouts and redirects via
`Feign.builder().options(...)` or a per-call `Request.Options` parameter.
