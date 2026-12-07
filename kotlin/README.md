# feign-kotlin

Kotlin support for Feign, including coroutine (suspend function) clients.

## CoroutineFeign

`CoroutineFeign` builds clients whose `suspend` functions are executed asynchronously:

```kotlin
val api = CoroutineFeign.builder()
  .client(AsyncClient.Default(Client.Default(null, null), Executors.newCachedThreadPool()))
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
val api = CoroutineFeign.builder<GitHubApi>()
  .client(Http2Client() as AsyncClient<GitHubApi>) // or AsyncApacheHttp5Client()
  .decoder(JacksonDecoder())
  .target(GitHubApi::class.java, "https://api.github.com")
```

The HTTP request now runs on the async client's own I/O machinery, and response
decoding happens on the thread that completes the future rather than on a
dedicated pool thread. See `NonBlockingCoroutineFeignTest` for a runnable
example.

## WebSocket sessions

Methods annotated with `@WebSocket` return a live, full-duplex `WebSocketSession`. The handshake
is asynchronous, and each invocation opens one connection. Register a handler once with `listen`
to process incoming messages, while the returned session remains available for independent sends:

```kotlin
interface ChatApi {
    @RequestLine("GET /ws/chat/{room}")
    @WebSocket
    suspend fun connect(@Param("room") room: String): WebSocketSession
}

val api = CoroutineFeign.builder<ChatApi>()
    .client(WebClientAsyncClient<Any>()) // ordinary buffered HTTP methods
    .webSocketClient(WebClientWebSocketClient())
    .target(ChatApi::class.java, "https://chat.example.com")

val session = api.connect("support") // suspends until the upgrade succeeds
val listening = session.listen(applicationScope) { message ->
    handleIncoming(message) // suspending handler, dispatched through applicationScope
}

// Send whenever application events require it; no inbound for-loop is needed.
applicationScope.launch {
    session.send(WebSocketMessage.text("hello"))
}

// On application shutdown: close gracefully, then join the listener.
applicationScope.launch {
    session.close()
    listening.join()
}
```

`WebSocketSession` also exposes `isOpen`, a terminal `completion`, and an explicit `close` with a
status and optional reason. Use either `listen(scope) { ... }` or collect the hot `inbound` flow for a
session, not both. The scope owns the listener job; cancelling it cancels inbound collection and
closes the connection. Outbound sends are ordered
and suspend under bounded backpressure. A transport error ends the session and is available from
`completion` (and as an inbound flow error when applicable).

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

val api = CoroutineFeign.builder<AiApi>()
    .client(WebClientAsyncClient<Any>())          // buffered methods, unchanged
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
- Feign's `Logger`, `Retryer` and `RetryPolicy` are not used for `@Sse` methods. There is no
  automatic reconnection, and no `Last-Event-ID` tracking or replay.
- Request interceptors run when the flow is collected, on the collector's thread. Do not read
  caller-thread state such as a `ThreadLocal` in them.
- Errors during streaming surface as flow errors. HTTP error statuses go through the configured
  `ErrorDecoder`.
