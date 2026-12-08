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
package feign.webflux

import feign.kotlin.WebSocketCloseStatus
import feign.kotlin.WebSocketClosedException
import feign.kotlin.WebSocketMessage
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Function
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferFactory
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.http.HttpHeaders
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.HandshakeInfo
import org.springframework.web.reactive.socket.WebSocketMessage as SpringWebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession as SpringWebSocketSession
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks

/**
 * Lifecycle behavior of [WebClientWebSocketSession] against a fake Spring WebSocket session:
 * health-check pings, idle policy, message relay, overflow, peer close and cancellation.
 */
class WebClientWebSocketSessionTest {

    /** A fake transport session with an injectable inbound stream and recorded writes. */
    private class FakeSpringSession : SpringWebSocketSession {
        val sent = CopyOnWriteArrayList<SpringWebSocketMessage>()
        val closeRequests = CopyOnWriteArrayList<CloseStatus>()
        @Volatile var peerCloseStatus: Mono<CloseStatus> = Mono.never()
        @Volatile private var open = true
        private val inboundSubject: Sinks.Many<SpringWebSocketMessage> =
            Sinks.many().unicast().onBackpressureBuffer()
        private val bufferFactory: DataBufferFactory = DefaultDataBufferFactory.sharedInstance

        override fun getId(): String = "fake-session"

        override fun getHandshakeInfo(): HandshakeInfo =
            HandshakeInfo(URI("ws://localhost/fake"), HttpHeaders(), Mono.never(), "chat")

        override fun bufferFactory(): DataBufferFactory = bufferFactory

        override fun getAttributes(): Map<String, Any> = emptyMap()

        override fun receive(): Flux<SpringWebSocketMessage> = inboundSubject.asFlux()

        override fun send(messages: Publisher<SpringWebSocketMessage>): Mono<Void> =
            Flux.from(messages).doOnNext { sent.add(it) }.then()

        override fun isOpen(): Boolean = open

        override fun close(): Mono<Void> = close(CloseStatus(1000))

        override fun close(closeStatus: CloseStatus): Mono<Void> {
            closeRequests.add(closeStatus)
            open = false
            return Mono.empty()
        }

        override fun closeStatus(): Mono<CloseStatus> = peerCloseStatus

        override fun textMessage(payload: String): SpringWebSocketMessage =
            SpringWebSocketMessage(SpringWebSocketMessage.Type.TEXT, bufferFactory.wrap(payload.toByteArray()))

        override fun binaryMessage(payload: Function<DataBufferFactory, DataBuffer>): SpringWebSocketMessage =
            SpringWebSocketMessage(SpringWebSocketMessage.Type.BINARY, payload.apply(bufferFactory))

        override fun pingMessage(payload: Function<DataBufferFactory, DataBuffer>): SpringWebSocketMessage =
            SpringWebSocketMessage(SpringWebSocketMessage.Type.PING, payload.apply(bufferFactory))

        override fun pongMessage(payload: Function<DataBufferFactory, DataBuffer>): SpringWebSocketMessage =
            SpringWebSocketMessage(SpringWebSocketMessage.Type.PONG, payload.apply(bufferFactory))

        fun emitInbound(message: SpringWebSocketMessage) {
            inboundSubject.tryEmitNext(message)
        }

        fun completeInbound() {
            inboundSubject.tryEmitComplete()
        }
    }

    private fun newSession(
        spring: FakeSpringSession = FakeSpringSession(),
        pingInterval: Duration? = null,
        maxIdleDuration: Duration? = null,
        inboundBufferCapacity: Int = 16,
    ): WebClientWebSocketSession =
        WebClientWebSocketSession(spring, pingInterval, maxIdleDuration, inboundBufferCapacity)

    private suspend fun awaitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                error("condition not met within 5s: $description")
            }
            delay(5)
        }
    }

    @Test
    fun `health check pings are sent on the configured interval`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring, pingInterval = Duration.ofMillis(50))
        val lifecycle = session.lifecycle().subscribe()

        awaitUntil("two pings observed") {
            spring.sent.count { it.type == SpringWebSocketMessage.Type.PING } >= 2
        }

        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
        assertThat(session.completion.await().status).isEqualTo(WebSocketCloseStatus.NORMAL_CLOSURE)
        lifecycle.dispose()
    }

    @Test
    fun `no health check pings are sent when disabled`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring)
        val lifecycle = session.lifecycle().subscribe()

        delay(200)

        assertThat(spring.sent).isEmpty()
        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
        lifecycle.dispose()
    }

    @Test
    fun `a quiet session is closed by the idle policy with going away`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring, maxIdleDuration = Duration.ofMillis(300))
        val lifecycle = session.lifecycle().subscribe()

        val close = withTimeout(5_000) { session.completion.await() }

        assertThat(close.status).isEqualTo(WebSocketCloseStatus.GOING_AWAY)
        assertThat(close.reason).contains("idle")
        assertThat(close.cause).isNull()
        val closeRequest = spring.closeRequests.single()
        assertThat(closeRequest.code).isEqualTo(1001)
        assertThat(session.isOpen).isFalse()
        lifecycle.dispose()
    }

    @Test
    fun `inbound activity keeps the session open beyond the idle duration`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring, maxIdleDuration = Duration.ofMillis(400))
        val lifecycle = session.lifecycle().subscribe()

        val pumper = launch {
            repeat(8) {
                delay(100)
                spring.emitInbound(spring.textMessage("beat-$it"))
            }
        }
        delay(600) // two idle periods' worth of beats have kept the session alive so far
        assertThat(session.isOpen).isTrue()

        pumper.cancelAndJoin() // activity stops, so the idle policy closes the quiet session
        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.GOING_AWAY)
        awaitUntil("close request reached the transport") { spring.closeRequests.isNotEmpty() }
        assertThat(spring.closeRequests.single().code).isEqualTo(1001)
        lifecycle.dispose()
    }

    @Test
    fun `inbound text and binary messages are relayed to the collector`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring)
        val received = Channel<WebSocketMessage>(capacity = 4)
        val collector = launch { session.inbound.take(2).collect { received.send(it) } }

        spring.emitInbound(spring.textMessage("hi"))
        spring.emitInbound(spring.binaryMessage { it.wrap(byteArrayOf(9, 8)) })

        assertThat(withTimeout(5_000) { received.receive() }.text()).isEqualTo("hi")
        assertThat(withTimeout(5_000) { received.receive() }.bytes!!.toList())
            .containsExactly(9.toByte(), 8.toByte())
        collector.cancel()
        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
    }

    @Test
    fun `inbound overflow terminates the session when nobody collects`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring, inboundBufferCapacity = 1)

        spring.emitInbound(spring.textMessage("one"))
        spring.emitInbound(spring.textMessage("two"))

        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.INTERNAL_ERROR)
        assertThat(close.cause).isNotNull()
        assertThat(session.isOpen).isFalse()
    }

    @Test
    fun `peer clean close completes inbound and completion carries the peer status`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        spring.peerCloseStatus = Mono.just(CloseStatus(1000, "done"))
        val session = newSession(spring)
        var inboundError: Throwable? = null
        val collector = launch {
            try {
                session.inbound.collect()
            } catch (failure: Throwable) {
                inboundError = failure
            }
        }

        spring.emitInbound(spring.textMessage("last"))
        spring.completeInbound()

        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status.code).isEqualTo(1000)
        assertThat(close.reason).isEqualTo("done")
        assertThat(close.cause).isNull()
        assertThat(inboundError).isNull() // the collector completed without an error
        collector.join()
    }

    @Test
    fun `peer abnormal close errors inbound with websocket closed exception`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        spring.peerCloseStatus = Mono.just(CloseStatus(1011, "boom"))
        val session = newSession(spring)
        val inboundError = CompletableDeferred<Throwable>()
        val collector = launch {
            try {
                session.inbound.collect()
            } catch (failure: Throwable) {
                inboundError.complete(failure)
            }
        }

        spring.completeInbound()

        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status.code).isEqualTo(1011)
        val error = withTimeout(5_000) { inboundError.await() }
        assertThat(error).isInstanceOf(WebSocketClosedException::class.java)
        assertThat((error as WebSocketClosedException).code).isEqualTo(1011)
        assertThat(error.message).contains("boom")
        collector.join()
    }

    @Test
    fun `cancelling inbound collection terminates the session`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring)
        val firstMessage = CompletableDeferred<Unit>()
        val collector = launch {
            session.inbound.firstOrNull()
            firstMessage.complete(Unit)
        }

        spring.emitInbound(spring.textMessage("ping"))
        withTimeout(5_000) { firstMessage.await() } // the collector is now subscribed and cancels

        val close = withTimeout(5_000) { session.completion.await() }
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.ABNORMAL_CLOSURE)
        assertThat(session.isOpen).isFalse()
        collector.join()
    }

    @Test
    fun `outgoing messages are written through the transport in order`(): Unit = runBlocking {
        val spring = FakeSpringSession()
        val session = newSession(spring)
        val lifecycle = session.lifecycle().subscribe()

        session.send(WebSocketMessage.text("one"))
        session.send(WebSocketMessage.binary(byteArrayOf(1, 2)))
        session.send(WebSocketMessage.text("two"))

        awaitUntil("three messages written") { spring.sent.size >= 3 }
        assertThat(spring.sent.map { it.type })
            .containsExactly(
                SpringWebSocketMessage.Type.TEXT,
                SpringWebSocketMessage.Type.BINARY,
                SpringWebSocketMessage.Type.TEXT)
        assertThat(spring.sent[0].payloadAsText).isEqualTo("one")

        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
        lifecycle.dispose()
    }
}
