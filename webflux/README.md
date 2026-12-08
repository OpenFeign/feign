# feign-webflux

A non-blocking [AsyncClient](https://github.com/OpenFeign/feign/blob/master/core/src/main/java/feign/AsyncClient.java)
for Feign, backed by Spring's
[WebClient](https://docs.spring.io/spring-framework/reference/integration/web-clients.html).

Requests execute on the `WebClient`'s reactive transport (Reactor Netty by default) and the
`CompletableFuture` returned to Feign is completed from the transport's completion thread. No
thread is parked waiting for a response, so this client is a natural companion to
`CoroutineFeign` (see [`feign-kotlin`](../kotlin/README.md)) and other non-blocking setups.

## Maven

```xml
<dependency>
  <groupId>io.github.openfeign</groupId>
  <artifactId>feign-webflux</artifactId>
  <version>${feign.version}</version>
</dependency>
```

`feign-webflux` requires Java 17 or newer, matching Spring Framework 7; adding this optional module does not change Feign Core's Java baseline. It depends on `spring-webflux` only. The actual HTTP connector is a runtime choice:
add [Reactor Netty](https://projectreactor.io/docs/netty/release/reference/index.html) (used by
default when present), Jetty, Apache HttpComponents or rely on the JDK `HttpClient` connector
provided by Spring.

```xml
<dependency>
  <groupId>io.projectreactor.netty</groupId>
  <artifactId>reactor-netty-http</artifactId>
  <version>1.3.8</version>
</dependency>
<!-- required by the Reactor Netty connector, already present in Spring Boot applications -->
<dependency>
  <groupId>org.springframework</groupId>
  <artifactId>spring-context</artifactId>
</dependency>
```

## Usage with Feign.builder()

```java
interface GitHub {

  @RequestLine("GET /repos/{owner}/{repo}/contributors")
  CompletableFuture<List<Contributor>> contributors(@Param("owner") String owner, @Param("repo") String repo);
}

GitHub github = Feign.builder()
    .asyncClient(new WebClientAsyncClient<>())
    .decoder(new GsonDecoder())
    .target(GitHub.class, "https://api.github.com");
```

## Usage with CoroutineFeign

Combined with the [`feign-kotlin`](../kotlin/README.md) module, `suspend` calls suspend the
calling coroutine while the WebClient transport handles the pending HTTP I/O asynchronously.
Response decoding runs on the thread that completes the future, normally a Reactor Netty event-loop
thread; as with other `AsyncClient` implementations, decoders and callbacks should not perform
blocking or long-running work on that thread.

```kotlin
interface GitHubApi {
  @RequestLine("GET /users/{owner}/repos")
  suspend fun listRepositories(@Param("owner") owner: String): List<Repo>
}

val api = CoroutineFeign.builder<GitHubApi>()
  .client(WebClientAsyncClient<Any>() as AsyncClient<GitHubApi>)
  .decoder(JacksonDecoder())
  .target(GitHubApi::class.java, "https://api.github.com")

val repositories = api.listRepositories("openfeign")
```

## Server-Sent Events (SSE) streaming

`WebClientSseClient` implements the `SseClient` interface from
[`feign-kotlin`](../kotlin/README.md). It runs `@Sse` methods of a `CoroutineFeign` client as live
streams. Spring's standard SSE codec decodes events one at a time, and nothing aggregates a 2xx
response body. Requests are translated with the same rules as the buffered `WebClientAsyncClient`.

```kotlin
interface AiApi {
  @RequestLine("POST /chat/completions")
  @Headers("Content-Type: application/json", "Accept: text/event-stream")
  @Sse
  suspend fun chatStream(body: ChatRequest): Flow<SseEvent>
}

val builder = WebClient.builder()
val api = CoroutineFeign.builder<AiApi>()
  .client(WebClientAsyncClient<Any>(builder) as AsyncClient<AiApi>) // buffered methods
  .sseClient(WebClientSseClient(builder))                          // @Sse methods
  .encoder(JacksonEncoder(objectMapper))
  .target(AiApi::class.java, "https://ai.example.com/v1")
```

Behavior notes for the streaming client:

- Only error responses (4xx/5xx) are buffered, within the codec's in-memory limit. They go to
  the configured Feign `ErrorDecoder`. Successful 2xx bodies are never aggregated.
- Feign `Request.Options` timeouts are not applied to the SSE stream. Configure connect and idle
  timeouts on the WebClient connector. The read timeout does not limit how long a stream lives.
- Cancelling the flow cancels the exchange and closes the connection.
- Each subscription sends a new request. Partially consumed streams are never retried.
- There is no automatic reconnection, and no `Last-Event-ID` tracking or replay. The event
  `retry` and `id` fields are exposed exactly as received.

## WebSocket sessions

`WebClientWebSocketClient` implements the `WebSocketClient` SPI from
[`feign-kotlin`](../kotlin/README.md). A method annotated with `@WebSocket` returns a live,
full-duplex `WebSocketSession`: register a `listen(scope) { ... }` callback for inbound messages,
then use the returned session's suspending `send` method whenever the application needs to write.
The hot inbound `Flow<WebSocketMessage>` remains available for Reactor/Flow composition; use either
inbound consumption style per session. Spring's reactive `WebSocketClient`
performs the upgrade and keeps socket I/O on its reactive transport; a quiet, open connection does
not park a calling coroutine thread. Event-loop callbacks must remain short and non-blocking.

```kotlin
val api = CoroutineFeign.builder<ChatApi>()
  .client(WebClientAsyncClient<Any>())
  .webSocketClient(
    WebClientWebSocketClient.builder()
      .pingInterval(Duration.ofSeconds(20)) // optional health-check ping; disabled by default
      .maxIdleDuration(Duration.ofMinutes(2)) // optional inbound-idle close; disabled by default
      .build())
  .target(ChatApi::class.java, "https://chat.example.com")
```

The builder also accepts a Spring `WebSocketClient` via `delegate(...)`, and lets applications set
the bounded inbound buffer capacity. `pingInterval` sends periodic ping frames; `maxIdleDuration`
closes a connection after no inbound activity for the configured duration. Both policies are
optional. Health-check pings and idle expiry use shared asynchronous scheduling, not a thread per
connection. WebSocket `Request.Options` read timeouts do not bound a session's lifetime; configure
the handshake connect timeout on the underlying transport.

For Reactor Netty, applications can share the same `HttpClient` (and therefore its event-loop
resources) between `WebClientAsyncClient` and the WebSocket transport:

```kotlin
val httpClient = HttpClient.create()
val webClient = WebClient.builder()
  .clientConnector(ReactorClientHttpConnector(httpClient))
  .build()
val webSocketClient = WebClientWebSocketClient.builder()
  .delegate(ReactorNettyWebSocketClient(httpClient))
  .build()
```

A WebFlux server can relay a downstream WebSocket to an upstream Feign WebSocket in one
Flow/Reactor composition. Use the session's `inbound` flow for the upstream-to-downstream direction
and bridge the server's inbound publisher to `session.send` for the reverse direction. Tie both
subscriptions and the upstream session to the server handler's cancellation/lifecycle. Feign
provides the outbound client session, not a server endpoint abstraction. The executable in-process
relay test is [WebFluxWebSocketRelayTest](src/test/kotlin/feign/webflux/WebFluxWebSocketRelayTest.kt);
it verifies both frame directions and that an idle relay does not occupy its caller thread.

For example, the core of a Spring WebFlux `WebSocketHandler` can be structured as follows (frame
conversion omitted for brevity):

```kotlin
override fun handle(client: WebSocketSession): Mono<Void> = mono {
  val upstream = liveApi.connect() // dials a new upstream unless @WebSocket(shared = true)
  try {
    coroutineScope {
      val upstreamToClient = launch {
        client.send(upstream.inbound.asFlux().map(::toSpringFrame)).awaitSingleOrNull()
      }
      client.receive().asFlow()
        .map(::toFeignMessage)
        .collect { upstream.send(it) }
      upstreamToClient.cancelAndJoin()
      upstream.close()
    }
  } finally {
    if (upstream.isOpen) upstream.close()
  }
  null
}
```

In a production handler, use `session.copy()` when each downstream client must have its own
upstream connection; session reuse is opt-in per API method with `@WebSocket(shared = true)`.
The relay test above demonstrates the complete two-way arrangement and cleanup. While both sockets
are idle, the suspended coroutine and reactive subscriptions do not pin a caller thread; the
transport's shared event loops continue to multiplex socket I/O.

`@Sse` and `@WebSocket` are mutually exclusive on an individual method, but separate methods in
one Feign interface may use both clients. See the [`feign-kotlin` API guide](../kotlin/README.md#websocket-sessions)
for the session lifecycle and signature requirements.

## Spring configuration

Inject Spring's reactive `WebSocketClient` into the WebSocket adapter. A `WebClient` itself is
HTTP-only and cannot perform the WebSocket upgrade; when using Reactor Netty, configure both it and
the `WebSocketClient` from the same `HttpClient` to share event-loop resources. Put the target host
in `application.yml`; declare the Feign proxy and session registry as singleton beans. Close the registry from the application's graceful-shutdown coroutine with the suspend
`closeAll()` method; this gracefully closes sessions and cancels handshakes without blocking a
transport event loop.

```yaml
remote:
  live:
    base-url: wss://stream.example.com
```

```kotlin
@ConfigurationProperties("remote.live")
data class LiveProperties(var baseUrl: String = "")

@Configuration
@EnableConfigurationProperties(LiveProperties::class)
class LiveClientConfiguration {
  @Bean
  fun liveSessions() = WebSocketSessionRegistry()

  @Bean
  fun liveApi(
    webSocketClient: org.springframework.web.reactive.socket.client.WebSocketClient,
    properties: LiveProperties,
    liveSessions: WebSocketSessionRegistry,
  ): LiveApi = CoroutineFeign.builder<LiveApi>()
    .webSocketClient(WebClientWebSocketClient(webSocketClient))
    .webSocketSessionRegistry(liveSessions)
    .target(LiveApi::class.java, properties.baseUrl)
}

// Application services inject the singleton LiveApi and connect/send/listen through it.
```

`@FeignClient` belongs to the separate Spring Cloud OpenFeign integration and does not currently
create a `CoroutineFeign` WebSocket proxy. The configuration bean above is the supported Spring
integration pattern in this PR: URL resolution and singleton lifecycle stay in Spring, while the
interface remains a regular Feign contract. Configure the injected `WebSocketClient` from your
shared `HttpClient`, for example `ReactorNettyWebSocketClient(httpClient)`, as shown earlier.

## Reusing WebClient configuration

`WebClientAsyncClient` accepts a `WebClient` or a `WebClient.Builder`, so connection pooling,
timeouts, filters and codecs configured there are reused as is. In Netty environments the event
loop group and connection pool are shared with the rest of the application:

```java
HttpClient httpClient = HttpClient.create()
    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2_000)
    .responseTimeout(Duration.ofSeconds(5))
    .compress(true);

WebClient webClient = WebClient.builder()
    .clientConnector(new ReactorClientHttpConnector(httpClient))
    .build();

GitHub github = Feign.builder()
    .asyncClient(new WebClientAsyncClient<>(webClient))
    .target(GitHub.class, "https://api.github.com");
```

## Behavior notes

- Response bodies of buffered `AsyncClient` requests are fully aggregated in memory before
  decoding. `@Sse` methods executed through `WebClientSseClient` stream instead; see the section
  above.
- HTTP error statuses (4xx/5xx) are buffered and passed to Feign's configured `ErrorDecoder`.
- Feign `Request.Options` timeouts are not applied to the SSE stream. Configure connect and idle
  timeouts on the supplied WebClient connector; the per-request read timeout does not cap the
  stream lifetime.
- The response decoder runs on the future completion thread, typically the Reactor Netty event loop.
  Keep decoders and completion callbacks non-blocking and short.
- The default Reactor Netty resources are shared globally. If supplying custom Netty resources or a
  custom connector, the application remains responsible for their lifecycle and disposal.
