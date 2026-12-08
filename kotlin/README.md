# feign-kotlin

Kotlin support for Feign, including coroutine (suspend function) clients.

## CoroutineFeign

`CoroutineFeign` builds clients whose `suspend` functions are executed asynchronously. It
configures `Feign.builder().asyncClient(...)` and resolves `suspend` functions as asynchronous
methods:

```kotlin
val api = CoroutineFeign.builder()
  .client(DefaultAsyncClient(DefaultClient(null, null), Executors.newCachedThreadPool()))
  .target(GitHubApi::class.java, "https://api.github.com")

val repositories = api.listRepositories("openfeign") // suspend fun
```

## Using suspend functions with the blocking builder

`CoroutineFeign` already resolves the declared Kotlin return type for `suspend`
functions. If you use the plain blocking `Feign.builder()` with an interface that
contains `suspend` functions, the JVM signature reports `java.lang.Object` as the
return type, and decoders would receive `Object` instead of the declared type
(see [#2019](https://github.com/OpenFeign/feign/issues/2019)).

Wrap your contract with `KotlinDelegatingContract` to fix the resolved type:

```kotlin
val api = Feign.builder()
  .contract(KotlinDelegatingContract(Contract.Default()))
  .decoder(JacksonDecoder())
  .target(GitHubApi::class.java, "https://api.github.com")
```

## Truly non-blocking execution

By default `CoroutineFeign` wraps a blocking `Client` with
`DefaultAsyncClient`, which runs the blocking I/O on a cached thread pool. The
suspending call never blocks the caller, but a thread is still occupied per
in-flight request.

For fully non-blocking execution, plug in any `AsyncClient` implementation that
completes its `CompletableFuture` without an extra thread, e.g.
`feign-http2client` (`Http2Client`, Java 11+ `HttpClient`), `feign-hc5`
(`AsyncApacheHttp5Client`), `feign-vertx`, or `feign-webflux`
(`WebClientAsyncClient`, Spring `WebClient` on Reactor Netty):

```kotlin
val api = CoroutineFeign.builder()
  .client(Http2Client()) // or AsyncApacheHttp5Client()
  .decoder(JacksonDecoder())
  .target(GitHubApi::class.java, "https://api.github.com")
```

The HTTP request now runs on the async client's own I/O machinery, and response
decoding happens on the thread that completes the future rather than on a
dedicated pool thread. See `NonBlockingCoroutineFeignTest` for a runnable
example.

## WebSocket sessions

Methods annotated with `@WebSocket` return a live, full-duplex `WebSocketSession`. A `CoroutineFeign`
Each invocation opens an independent connection by default. Set `@WebSocket(shared = true)` to
reuse the in-flight/open session for the same target, method, URL and handshake headers on that
proxy. `session.copy()` always opens an independent connection with the same resolved handshake
configuration. A closed or failed shared session is removed and the next API call reconnects.

Register one or more callbacks once; each receives every incoming message in order, independently
of sends initiated elsewhere. The callback jobs run in the supplied scope, and cancelling one
unregisters only that callback. Per-listener queues are bounded (default 64); a slow callback
backpressures fan-out instead of causing unbounded memory growth or silently dropping frames.
`listenerCount` and `toString()` expose how many callbacks are currently registered. Use either
`listen(scope) { ... }` or collect `inbound` for a session, not both.

```kotlin
interface LiveApi {
    @RequestLine("GET /live")
    @WebSocket(shared = true)
    suspend fun connect(): WebSocketSession
}

// A singleton Spring bean can hold this Feign proxy; endpoint comes from application config.
val api = CoroutineFeign.builder()
    .webSocketClient(WebClientWebSocketClient(webSocketClient))
    .webSocketSessionRegistry(sessionRegistry)
    .target(LiveApi::class.java, properties.baseUrl)

val session = api.connect() // suspends through the handshake; repeated calls reuse this session because sharing is opted in
val listening = session.listen(applicationScope) { message -> handleIncoming(message) }

// Send independently from any application-owned coroutine.
applicationScope.launch { session.send(WebSocketMessage.text("hello")) }

// When explicitly creating another simultaneous connection:
val anotherSession = session.copy()
```

For Spring, inject Spring's reactive `WebSocketClient` (not `WebClient`, which is HTTP-only),
declare the Feign proxy once as a singleton `@Bean`, and read the target URL from `application.yml`;
callers inject that API rather than invoking `target(...)`. The registry can also
be closed from the application graceful-shutdown coroutine with `sessionRegistry.closeAll()`;
this suspend cleanup also cancels pending handshakes without blocking an event-loop thread. Spring Cloud's `@FeignClient` is not part of OpenFeign's `CoroutineFeign` API;
this module currently uses a normal Kotlin interface plus a Spring configuration bean.

The WebSocket transport is event-driven: while idle, no caller/coroutine thread is parked waiting
for a frame. Reactor Netty's shared event loop handles I/O readiness and short callbacks. Handlers
run in the dispatcher of the scope supplied to `listen`, so use an application dispatcher for
CPU/blocking work and keep event-loop callbacks short.

`WebSocketSession` also exposes `isOpen`, a terminal `completion`, and an explicit `close` with a
status and optional reason. Outbound sends are ordered and suspend under bounded backpressure. A
transport error ends the session and is available from `completion`.

`@Sse` and `@WebSocket` select different streaming protocols and cannot be applied to the same
method. An interface may declare both kinds of methods; each needs its corresponding client
registered (`sseClient` and `webSocketClient`). Unannotated methods keep the normal buffered
coroutine behavior. `WebSocket` methods must be `suspend` and return `WebSocketSession`.

The `WebSocketClient` SPI receives the fully resolved Feign `Request`, including encoded body,
headers, target and request interceptors. `feign-webflux` supplies `WebClientWebSocketClient`;
see its [WebFlux usage and transport settings](../webflux/README.md#websocket-sessions).

## Server-Sent Events (SSE) streaming

Methods with the `@Sse` annotation return a `Flow<SseEvent>`. They run as live streams: events
are emitted as soon as they arrive, and the response body is never aggregated in memory. You must
add the annotation to every streaming method. Methods without it keep the regular buffered
coroutine behavior.

```kotlin
data class ChatRequest(val model: String, val messages: List<Map<String, String>>)

interface AiApi {
    @RequestLine("GET /events")
    @Headers("Accept: text/event-stream")
    @Sse
    fun events(): Flow<SseEvent>

    @RequestLine("POST /chat/completions")
    @Headers("Content-Type: application/json", "Accept: text/event-stream")
    @Sse
    suspend fun chatStream(body: ChatRequest): Flow<SseEvent>
}

val api = CoroutineFeign.builder()
    .client(WebClientAsyncClient())               // buffered methods, unchanged
    .sseClient(WebClientSseClient())              // @Sse methods stream through this client
    .encoder(JacksonEncoder(objectMapper))        // native body encoding, reused for @Sse methods
    .target(AiApi::class.java, "https://ai.example.com/v1")

api.chatStream(ChatRequest("gpt", messages))
    .collect { event -> print(event.data ?: "") } // events arrive incrementally
```

`WebClientSseClient` (from [`feign-webflux`](../webflux/README.md)) is the standard client. Any
implementation of the `SseClient` interface works. It receives a fully resolved `Request`:
parameters are bound, the body is encoded, and `RequestInterceptor`s and the target are applied.
It returns the events as an `org.reactivestreams.Publisher<SseEvent>`, and signals a non-2xx
response as `SseErrorResponseException`.

`SseEvent` holds the parsed fields of a dispatched event: `data` (null for comment-only keep-alive
frames), `event`, `id`, `retry` and `comment`. The client does the parsing; `WebClientSseClient`
uses Spring's standard SSE codec.

`@Sse` methods are served by a `MethodInterceptor`, so method interceptors you register on the
builder run before them.

### Supported signatures and validation

- Both `suspend fun ... : Flow<SseEvent>` and plain `fun ... : Flow<SseEvent>` are supported.
- If you use `@Sse` on anything else, the proxy is not created and you get an
  `IllegalArgumentException`. This covers a `Flow` element type other than `SseEvent`, a return
  type that is not a `Flow`, and a default method.
- An interface with `@Sse` methods needs an `SseClient` on the builder. Without one, creating the
  proxy fails with an `IllegalStateException`. Interfaces without `@Sse` methods do not need one.

### Behavior notes

- The arguments are bound and the body is encoded once per call. The returned flow is cold:
  every collection re-runs the request interceptors and sends a new request. Partially consumed
  streams are never retried or replayed.
- Cancelling collection cancels the in-flight request and closes the connection.
- A `Request.Options` argument overrides the builder options for that call. How much of it a
  stream can honor depends on the client; `WebClientSseClient` documents what it ignores.
- Feign's `Logger` and `RetryPolicy` are not used for `@Sse` methods. There is no automatic
  reconnection, and no `Last-Event-ID` tracking or replay.
- Request interceptors run when the flow is collected, on the collector's thread. Do not read
  caller-thread state such as a `ThreadLocal` in them.
- Errors during streaming surface as flow errors. HTTP error statuses go through the configured
  `ErrorDecoder`.
