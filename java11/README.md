# feign-java11

This module directs Feign's http requests to Java11 [New HTTP/2 Client](https://openjdk.java.net/jeps/321) that implements HTTP/2.

To use New HTTP/2 Client with Feign, use Java SDK 11. Then, configure Feign to use the Http2Client:

```java
GitHub github = Feign.builder()
                     .client(new Http2Client())
                     .target(GitHub.class, "https://api.github.com");
```

`Request.Options.readTimeout` applies to reading the response body as well as waiting for the
headers. It is an idle timeout: a body read that blocks for longer than `readTimeout` fails with
`HttpTimeoutException`. A `readTimeout` of 0 disables it.

## Redirects

Redirects are followed by the JDK `HttpClient`. `Http2Client` uses `HttpClient.Redirect.NORMAL` by
default: redirects are followed, except from `https` to `http`. To choose another policy, pass
your own `HttpClient`; `Redirect.ALWAYS` and `Redirect.NORMAL` are kept, and
`Request.Options.isFollowRedirects()` still turns redirects off per request.

Which headers are sent to a redirect target is decided by the JDK, not by Feign. Recent JDK
update releases no longer send the `Authorization`, `Cookie` and `Proxy-Authorization` headers
of the request when a redirect goes to another scheme, host or port; this was checked with JDK
17.0.18 and 25.0.2. Older releases, among them 11.0.27, 17.0.12 and 21.0.2, send every request
header to the new target. Keep the JDK up to date if requests carry credentials and the server
may redirect. Other headers, such as a custom API key header, are forwarded by all of these versions.
