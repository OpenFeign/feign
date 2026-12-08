/*
 * Copyright © 2012 The Feign Authors (feign@commonhaus.dev)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package feign.kotlin

import feign.FeignException
import feign.Headers
import feign.Param
import feign.Request
import feign.RequestInterceptor
import feign.RequestLine
import feign.codec.ErrorDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

/**
 * Routing and validation of [WebSocket] methods in [CoroutineFeign], against test
 * [WebSocketClient]s: session routing, full-duplex flow through the SPI, cancellation of the
 * handshake, handshake error mapping, and the contract rules.
 */
@OptIn(ExperimentalCoroutinesApi::class, ObsoleteCoroutinesApi::class)
class CoroutineWebSocketTest {

    interface ChatApi {
        @RequestLine("GET /ws/chat/{room}")
        @Headers("Sec-WebSocket-Protocol: chat")
        @WebSocket(shared = true)
        suspend fun chat(@Param("room") room: String): WebSocketSession

        @RequestLine("GET /ws/options")
        @WebSocket
        suspend fun chatWithOptions(options: Request.Options): WebSocketSession
    }

    interface IncompatibleAnnotationsApi {
        @RequestLine("GET /mixed")
        @Sse
        @WebSocket
        fun mixed(): Flow<SseEvent>
    }

    interface NonSuspendApi {
        @RequestLine("GET /ws")
        @WebSocket
        fun connectNonSuspend(): WebSocketSession
    }

    interface WrongReturnApi {
        @RequestLine("GET /ws")
        @WebSocket
        suspend fun wrongReturn(): String
    }

    interface RequestBodyApi {
        @RequestLine("POST /ws")
        @WebSocket
        suspend fun withBody(body: String): WebSocketSession
    }

    interface DefaultMethodApi {
        @RequestLine("GET /ws")
        @WebSocket
        fun defaultMethod(): WebSocketSession = error("never called")
    }

    private val dialAborted = AtomicInteger()

    /** A live in-memory session that records outgoing messages and feeds inbound ones. */
    private class FakeSession : WebSocketSession {
        private val inboundShared = MutableSharedFlow<WebSocketMessage>(extraBufferCapacity = 64)
        private val terminated = CompletableDeferred<WebSocketClose>()
        val sent = CopyOnWriteArrayList<WebSocketMessage>()

        override val inbound: Flow<WebSocketMessage>
            get() = inboundShared

        val inboundSubscribers: Int
            get() = inboundShared.subscriptionCount.value

        override suspend fun send(message: WebSocketMessage) {
            check(terminated.isActive) { "session closed" }
            sent.add(message)
        }

        override suspend fun close(closeStatus: WebSocketCloseStatus, reason: String?) {
            terminated.complete(WebSocketClose(closeStatus, reason))
        }

        override val completion: Deferred<WebSocketClose>
            get() = terminated

        override val isOpen: Boolean
            get() = !terminated.isCompleted

        fun tryEmit(message: WebSocketMessage) {
            check(inboundShared.tryEmit(message)) { "inbound buffer overflow" }
        }

        suspend fun awaitInboundSubscribers(count: Int) {
            val deadline = System.currentTimeMillis() + 5_000
            while (inboundShared.subscriptionCount.value < count) {
                if (System.currentTimeMillis() > deadline) {
                    error("condition not met within 5s: inbound subscribers")
                }
                delay(5)
            }
        }
    }

    private class RecordingWebSocketClient(
        private val sessions:
            (request: Request, options: Request.Options) -> Publisher<WebSocketSession> =
            { _, _ -> error("no session publisher configured") },
    ) : WebSocketClient {
        val requests = CopyOnWriteArrayList<Request>()
        val requestOptions = CopyOnWriteArrayList<Request.Options>()
        val dialCount = AtomicInteger()

        override fun connect(
            request: Request,
            options: Request.Options
        ): Publisher<WebSocketSession> {
            dialCount.incrementAndGet()
            requests.add(request)
            requestOptions.add(options)
            return sessions(request, options)
        }
    }

    private fun newChatBuilder(webSocketClient: WebSocketClient): CoroutineFeign.CoroutineBuilder<Any?> =
        CoroutineFeign.builder<Any?>().webSocketClient(webSocketClient)

    private fun newChatApi(
        webSocketClient: WebSocketClient,
        configure: CoroutineFeign.CoroutineBuilder<Any?>.() ->
            CoroutineFeign.CoroutineBuilder<Any?> = { this }
    ): ChatApi = newChatBuilder(webSocketClient).configure().target(ChatApi::class.java, "http://localhost:1234")

    @Test
    fun `suspend method returns the live session with target, params, headers and interceptors applied`():
        Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) }
        val api =
            newChatApi(client, configure = {
                requestInterceptor(RequestInterceptor { it.header("X-Auth", "local-credential") })
            })

        val session = withTimeout(5_000) { api.chat("room 1") }

        assertThat(session.isOpen).isTrue()
        val request = client.requests.single()
        assertThat(request.url()).isEqualTo("http://localhost:1234/ws/chat/room%201")
        assertThat(request.headers()["Sec-WebSocket-Protocol"]).containsExactly("chat")
        assertThat(request.headers()["X-Auth"]).containsExactly("local-credential")
        assertThat(request.httpMethod().name).isEqualTo("GET")
    }

    @Test
    fun `outgoing messages are handed to the peer in order`(): Unit = runBlocking {
        val fake = FakeSession()
        val api = newChatApi(RecordingWebSocketClient { _, _ -> Mono.just(fake) })

        val session = api.chat("room")
        session.send(WebSocketMessage.text("one"))
        session.send(WebSocketMessage.binary(byteArrayOf(1, 2)))
        session.send(WebSocketMessage.text("two"))

        assertThat(fake.sent)
            .containsExactly(
                WebSocketMessage.text("one"),
                WebSocketMessage.binary(byteArrayOf(1, 2)),
                WebSocketMessage.text("two"))
    }

    @Test
    fun `inbound messages are delivered as they arrive`(): Unit = runBlocking {
        val fake = FakeSession()
        val api = newChatApi(RecordingWebSocketClient { _, _ -> Mono.just(fake) })
        val session = api.chat("room")
        val received = Channel<WebSocketMessage>(capacity = 8)
        val collector = launch { session.inbound.take(2).collect { received.send(it) } }
        fake.awaitInboundSubscribers(1)

        fake.tryEmit(WebSocketMessage.text("a"))
        fake.tryEmit(WebSocketMessage.text("b"))

        assertThat(withTimeout(5_000) { received.receive() }.text()).isEqualTo("a")
        assertThat(withTimeout(5_000) { received.receive() }.text()).isEqualTo("b")
        collector.cancel()
        fake.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
    }

    @Test
    fun `listeners fan out concurrently while caller sends independently`(): Unit = runBlocking {
        val fake = FakeSession()
        val api = newChatApi(RecordingWebSocketClient { _, _ -> Mono.just(fake) })
        val session = api.chat("room")
        val firstReceived = Channel<WebSocketMessage>(capacity = 8)
        val secondReceived = Channel<WebSocketMessage>(capacity = 8)
        val first = session.listen(this) { message -> firstReceived.send(message) }
        val second = session.listen(this) { message -> secondReceived.send(message) }
        fake.awaitInboundSubscribers(1)

        fake.tryEmit(WebSocketMessage.text("from-peer"))
        session.send(WebSocketMessage.text("from-caller"))

        assertThat(withTimeout(5_000) { firstReceived.receive() }.text()).isEqualTo("from-peer")
        assertThat(withTimeout(5_000) { secondReceived.receive() }.text()).isEqualTo("from-peer")
        assertThat(fake.sent).containsExactly(WebSocketMessage.text("from-caller"))
        assertThat(session.listenerCount).isEqualTo(2)
        assertThat(session.toString()).contains("listeners=2")

        first.cancel()
        awaitUntil("first listener removed") { session.listenerCount == 1 }
        fake.tryEmit(WebSocketMessage.text("second-only"))
        assertThat(withTimeout(5_000) { secondReceived.receive() }.text()).isEqualTo("second-only")
        second.cancel()
        fake.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
    }

    @Test
    fun `overflowing the pending buffer without listeners closes with internal error`(): Unit = runBlocking {
        val fake = FakeSession()
        val api = newChatApi(RecordingWebSocketClient { _, _ -> Mono.just(fake) })
        val session = api.chat("room")
        val listener = session.listen(this) {}
        fake.awaitInboundSubscribers(1)
        listener.cancel()
        awaitUntil("listener removed") { session.listenerCount == 0 }

        repeat(WebSocketSession.DEFAULT_LISTENER_BUFFER_CAPACITY + 1) {
            fake.tryEmit(WebSocketMessage.text("unread-$it"))
        }

        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.INTERNAL_ERROR)
    }

    @Test
    fun `close resolves completion and terminates the session`(): Unit = runBlocking {
        val api = newChatApi(RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) })

        val session = api.chat("room")
        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, "bye")

        assertThat(session.isOpen).isFalse()
        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.NORMAL_CLOSURE)
        assertThat(close.reason).isEqualTo("bye")
    }

    @Test
    fun `repeated invocation reuses the open connection for the same target and request`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) }
        val api = newChatApi(client)

        val first = api.chat("room")
        val second = api.chat("room")

        assertThat(client.dialCount.get()).isEqualTo(1)
        assertThat(first).isSameAs(second)
    }

    @Test
    fun `connection sharing is opt in`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) }
        val api = newChatApi(client)

        val first = api.chatWithOptions(Request.Options(1000, 1000))
        val second = api.chatWithOptions(Request.Options(1000, 1000))

        assertThat(client.dialCount.get()).isEqualTo(2)
        assertThat(first).isNotSameAs(second)
    }

    @Test
    fun `registry closes shared sessions and prevents reconnect after shutdown`(): Unit = runBlocking {
        val registry = WebSocketSessionRegistry()
        val fakes = CopyOnWriteArrayList<FakeSession>()
        val client =
            RecordingWebSocketClient { _, _ ->
                Mono.just(FakeSession().also(fakes::add))
            }
        val api =
            newChatBuilder(client)
                .webSocketSessionRegistry(registry)
                .target(ChatApi::class.java, "http://localhost:1234")

        val session = api.chat("room")
        val copy = session.copy()
        assertThat(registry.size).isEqualTo(2)

        registry.closeAll()

        assertThat(session.isOpen).isFalse()
        assertThat(copy.isOpen).isFalse()
        assertThat(registry.size).isZero()
        assertThatThrownBy { runBlocking { api.chat("room") } }
            .hasRootCauseInstanceOf(IllegalStateException::class.java)
            .hasRootCauseMessage("WebSocketSessionRegistry is closed")
    }

    @Test
    fun `copy opens an independent connection and closed shared sessions reconnect`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) }
        val api = newChatApi(client)

        val first = api.chat("room")
        val copy = first.copy()
        assertThat(client.dialCount.get()).isEqualTo(2)
        assertThat(copy).isNotSameAs(first)

        first.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
        val reconnected = api.chat("room")
        assertThat(client.dialCount.get()).isEqualTo(3)
        assertThat(reconnected).isNotSameAs(first)
    }

    @Test
    fun `a per-request options argument reaches the client`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) }
        val api = newChatApi(client)

        api.chatWithOptions(Request.Options(1111, 22222))

        assertThat(client.requestOptions.single().connectTimeoutMillis()).isEqualTo(1111)
        assertThat(client.requestOptions.single().readTimeoutMillis()).isEqualTo(22222)
    }

    @Test
    fun `cancelling the handshake await aborts the dial`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ ->
            Flux.never<WebSocketSession>().doOnCancel { dialAborted.incrementAndGet() }
        }
        val api = newChatApi(client)

        val timedOut =
            try {
                withTimeout(300) { api.chat("room") }
                false
            } catch (expected: TimeoutCancellationException) {
                true
            }

        assertThat(timedOut).isTrue()
        awaitUntil("dial aborted") { dialAborted.get() >= 1 }
    }

    @Test
    fun `handshake failure with an http status goes through the error decoder`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ ->
            Flux.error(WebSocketHandshakeException("handshake rejected", 404))
        }
        val decodedStatus = AtomicInteger(-1)
        val api =
            newChatBuilder(client)
                .errorDecoder(
                    ErrorDecoder { _, response ->
                        decodedStatus.set(response.status())
                        IllegalArgumentException("decoded ${response.status()}")
                    })
                .target(ChatApi::class.java, "http://localhost:1234")

        assertThatThrownBy { runBlocking { api.chat("room") } }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("decoded 404")
        assertThat(decodedStatus.get()).isEqualTo(404)
    }

    @Test
    fun `handshake failure with an http status falls back to a feign exception`(): Unit = runBlocking {
        val client = RecordingWebSocketClient { _, _ ->
            Flux.error(WebSocketHandshakeException("handshake rejected", 503))
        }
        val api = newChatApi(client)

        assertThatThrownBy { runBlocking { api.chat("room") } }
            .isInstanceOf(FeignException::class.java)
            .hasMessageContaining("503")
    }

    @Test
    fun `handshake failure without a status surfaces as websocket handshake exception`(): Unit =
        runBlocking {
            val client = RecordingWebSocketClient { _, _ ->
                Flux.error(WebSocketHandshakeException("connection refused"))
            }
            val api = newChatApi(client)

            assertThatThrownBy { runBlocking { api.chat("room") } }
                .isInstanceOf(WebSocketHandshakeException::class.java)
                .hasMessage("connection refused")
        }

    @Test
    fun `sse and websocket annotations are mutually exclusive`() {
        val builder = newChatBuilder(RecordingWebSocketClient())

        assertThatThrownBy {
            builder.target(IncompatibleAnnotationsApi::class.java, "http://localhost:1234")
        }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("mutually exclusive")
    }

    @Test
    fun `websocket method must be suspend`() {
        val builder = newChatBuilder(RecordingWebSocketClient())

        assertThatThrownBy { builder.target(NonSuspendApi::class.java, "http://localhost:1234") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("must be a suspend function")
    }

    @Test
    fun `websocket method must return websocket session`() {
        val builder = newChatBuilder(RecordingWebSocketClient())

        assertThatThrownBy { builder.target(WrongReturnApi::class.java, "http://localhost:1234") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("must return WebSocketSession")
    }

    @Test
    fun `websocket method must not carry a request body`() {
        val builder = newChatBuilder(RecordingWebSocketClient())

        assertThatThrownBy { builder.target(RequestBodyApi::class.java, "http://localhost:1234") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("must not carry a request body")
    }

    @Test
    fun `websocket method without a configured websocket client is rejected`() {
        val builder = CoroutineFeign.builder<Any?>()

        assertThatThrownBy { builder.target(ChatApi::class.java, "http://localhost:1234") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("no WebSocket client is configured")
    }

    @Test
    fun `websocket default method is rejected`() {
        val builder = newChatBuilder(RecordingWebSocketClient())

        assertThatThrownBy { builder.target(DefaultMethodApi::class.java, "http://localhost:1234") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("does not support default methods")
    }

    @Test
    fun `the caller thread stays available while the session is idle`(): Unit = runBlocking {
        val api = newChatApi(RecordingWebSocketClient { _, _ -> Mono.just(FakeSession()) })
        val singleThread = newSingleThreadContext("ws-caller-thread")
        try {
            withTimeout(10_000) {
                withContext(singleThread) {
                    val session = api.chat("room")
                    val callerThread = Thread.currentThread()
                    assertThat(callerThread.name).startsWith("ws-caller-thread")

                    // independent work runs on the same single thread while the session is open
                    val done = CompletableDeferred<Thread>()
                    launch(singleThread) {
                        repeat(100) { yield() }
                        done.complete(Thread.currentThread())
                    }
                    assertThat(done.await()).isSameAs(callerThread)
                    assertThat(session.isOpen).isTrue()
                }
            }
        } finally {
            singleThread.close()
        }
    }

    private suspend fun awaitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                error("condition not met within 5s: $description")
            }
            delay(5)
        }
    }
}
