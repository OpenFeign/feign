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

import feign.FeignException
import feign.Headers
import feign.Param
import feign.RequestLine
import feign.codec.ErrorDecoder
import feign.kotlin.CoroutineFeign
import feign.kotlin.WebSocket
import feign.kotlin.WebSocketCloseStatus
import feign.kotlin.WebSocketClosedException
import feign.kotlin.WebSocketMessage
import feign.kotlin.WebSocketSession
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * End-to-end full-duplex behavior of {@link WebClientWebSocketClient} behind {@code CoroutineFeign}
 * {@code @WebSocket} methods, observed on the wire through a raw RFC 6455 test server: incremental
 * delivery in both directions, close and cancellation semantics, health-check pings, the idle
 * policy, and error propagation. Handshake failures run against MockWebServer, which answers them
 * with real HTTP statuses.
 */
@OptIn(ExperimentalCoroutinesApi::class, ObsoleteCoroutinesApi::class)
class WebClientWebSocketClientTest {

    interface WsApi {
        @RequestLine("GET /ws/{room}")
        @Headers("X-Handshake: probe")
        @WebSocket
        suspend fun connect(@Param("room") room: String): WebSocketSession
    }

    interface TokenWsApi {
        @RequestLine("GET /ws?token={token}")
        @WebSocket
        suspend fun connect(@Param("token") token: String): WebSocketSession
    }

    private lateinit var server: WebSocketTestServer
    private lateinit var mockServer: MockWebServer

    @BeforeEach
    fun startServers() {
        server = WebSocketTestServer()
        mockServer = MockWebServer().also { it.start() }
    }

    @AfterEach
    fun shutDownServers() {
        server.close()
        mockServer.shutdown()
    }

    private fun newApi(
        configure: WebClientWebSocketClient.Builder.() -> WebClientWebSocketClient.Builder = { this }
    ): WsApi =
        CoroutineFeign.builder<Any?>()
            .webSocketClient(configure(WebClientWebSocketClient.builder()).build())
            .target(WsApi::class.java, server.baseUrl)

    /** An echo peer on the raw server: answers every client text frame with "echo: " + payload. */
    private fun startEchoThread(connection: WsTestConnection): Thread {
        val echo = Thread {
            while (true) {
                val frame =
                    try {
                        connection.awaitFrame(10_000)
                    } catch (_: Exception) {
                        return@Thread
                    }
                if (frame.opcode == WsOpcode.TEXT) {
                    connection.writeText("echo: " + frame.text)
                }
            }
        }
        echo.isDaemon = true
        echo.start()
        return echo
    }

    private suspend fun awaitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                error("condition not met within 10s: $description")
            }
            delay(5)
        }
    }

    @Test
    fun `full duplex exchange echoes client messages and delivers server pushes`(): Unit =
        runBlocking {
            val session = withTimeout(10_000) { newApi().connect("lobby") }
            assertThat(session.isOpen).isTrue()
            val connection = server.awaitConnection()
            assertThat(connection.header("X-Handshake")).isEqualTo("probe")
            assertThat(connection.header("Upgrade")).isEqualTo("websocket")

            connection.writeText("hello") // server push while the collector subscribes
            val received = Channel<String>(capacity = 8)
            val collector = launch { session.inbound.collect { received.send(it.text()) } }
            assertThat(withTimeout(10_000) { received.receive() }).isEqualTo("hello")

            startEchoThread(connection)
            session.send(WebSocketMessage.text("hi server"))
            assertThat(withTimeout(10_000) { received.receive() }).isEqualTo("echo: hi server")
            connection.writeText("push")
            assertThat(withTimeout(10_000) { received.receive() }).isEqualTo("push")

            session.close(WebSocketCloseStatus.NORMAL_CLOSURE, "bye")
            val close = withTimeout(10_000) { session.completion.await() }
            assertThat(close.status).isEqualTo(WebSocketCloseStatus.NORMAL_CLOSURE)
            assertThat(close.reason).isEqualTo("bye")
            assertThat(close.cause).isNull()
            assertThat(session.isOpen).isFalse()

            // the server observed the close frame and the TCP teardown
            assertThat(connection.awaitCloseCode(5_000)).isEqualTo(1000)
            assertThat(connection.awaitClientDisconnect(5_000)).isTrue()
            collector.join()
        }

    @Test
    fun `messages arrive incrementally while the connection stays open`(): Unit = runBlocking {
        val session = withTimeout(10_000) { newApi().connect("room") }
        val connection = server.awaitConnection()
        val received = Channel<String>(capacity = 8)
        val collector = launch { session.inbound.collect { received.send(it.text()) } }

        // frames cross the wire one at a time, only when the server writes them, and the
        // session stays open across them
        connection.writeText("first")
        assertThat(withTimeout(10_000) { received.receive() }).isEqualTo("first")
        connection.writeText("second")
        assertThat(withTimeout(10_000) { received.receive() }).isEqualTo("second")
        connection.writeText("third")
        assertThat(withTimeout(10_000) { received.receive() }).isEqualTo("third")
        assertThat(session.isOpen).isTrue()

        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
        collector.join()
    }

    @Test
    fun `client messages reach the wire while the server pushes concurrently`(): Unit =
        runBlocking {
            val session = withTimeout(10_000) { newApi().connect("room") }
            val connection = server.awaitConnection()
            val collector = launch { session.inbound.collect {} }

            // interleaved traffic in both directions on the same connection
            session.send(WebSocketMessage.text("one"))
            connection.writeText("a")
            session.send(WebSocketMessage.binary(byteArrayOf(1, 2, 3)))
            connection.writeText("b")
            session.send(WebSocketMessage.text("two"))

            awaitUntil("three client frames on the wire") { connection.receivedCount() >= 3 }
            val clientFrames = connection.receivedFrames().filter { it.opcode == WsOpcode.TEXT }
            assertThat(clientFrames.map { it.text }).containsExactly("one", "two")
            assertThat(connection.receivedFrames().filter { it.opcode == WsOpcode.BINARY }.single().payload)
                .containsExactly(1, 2, 3)

            session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
            collector.join()
        }

    @Test
    fun `cancelling inbound collection closes the connection while the server holds it`(): Unit =
        runBlocking {
            val session = withTimeout(10_000) { newApi().connect("room") }
            val connection = server.awaitConnection()
            val collector = launch { session.inbound.collect {} }
            delay(200) // the collector is subscribed and the connection is quiet

            collector.cancelAndJoin()

            val close = withTimeout(10_000) { session.completion.await() }
            assertThat(close.status).isEqualTo(WebSocketCloseStatus.ABNORMAL_CLOSURE)
            assertThat(session.isOpen).isFalse()
            // the server sees the connection end: an abnormal close frame, then TCP teardown
            assertThat(connection.awaitCloseCode(5_000)).isEqualTo(1005)
            assertThat(connection.awaitClientDisconnect(5_000)).isTrue()
        }

    @Test
    fun `graceful close performs the close handshake and completes inbound normally`(): Unit =
        runBlocking {
            val session = withTimeout(10_000) { newApi().connect("room") }
            val connection = server.awaitConnection()
            var inboundError: Throwable? = null
            val collector = launch {
                try {
                    session.inbound.collect {}
                } catch (failure: Throwable) {
                    inboundError = failure
                }
            }

            session.close(WebSocketCloseStatus.NORMAL_CLOSURE, "bye")

            val close = withTimeout(10_000) { session.completion.await() }
            assertThat(close.status).isEqualTo(WebSocketCloseStatus.NORMAL_CLOSURE)
            assertThat(close.reason).isEqualTo("bye")
            assertThat(connection.awaitCloseCode(5_000)).isEqualTo(1000)
            assertThat(connection.awaitClientDisconnect(5_000)).isTrue()
            collector.join()
            assertThat(inboundError).isNull()
        }

    @Test
    fun `peer clean close completes inbound and completion carries the peer status`(): Unit =
        runBlocking {
            val session = withTimeout(10_000) { newApi().connect("room") }
            val connection = server.awaitConnection()
            var inboundError: Throwable? = null
            val collector = launch {
                try {
                    session.inbound.collect {}
                } catch (failure: Throwable) {
                    inboundError = failure
                }
            }

            connection.writeClose(1000, "done")

            val close = withTimeout(10_000) { session.completion.await() }
            assertThat(close.status.code).isEqualTo(1000)
            assertThat(close.reason).isEqualTo("done")
            assertThat(close.cause).isNull()
            collector.join()
            assertThat(inboundError).isNull()
        }

    @Test
    fun `peer abnormal close errors inbound with websocket closed exception`(): Unit =
        runBlocking {
            val session = withTimeout(10_000) { newApi().connect("room") }
            val connection = server.awaitConnection()
            val inboundError = CompletableDeferred<Throwable>()
            val collector = launch {
                try {
                    session.inbound.collect {}
                } catch (failure: Throwable) {
                    inboundError.complete(failure)
                }
            }

            connection.writeClose(1011, "boom")

            val close = withTimeout(10_000) { session.completion.await() }
            assertThat(close.status.code).isEqualTo(1011)
            val error = withTimeout(10_000) { inboundError.await() }
            assertThat(error).isInstanceOf(WebSocketClosedException::class.java)
            assertThat((error as WebSocketClosedException).code).isEqualTo(1011)
            assertThat(error.message).contains("boom")
            collector.join()
        }

    @Test
    fun `abrupt server death is surfaced instead of swallowed`(): Unit = runBlocking {
        val session = withTimeout(10_000) { newApi().connect("room") }
        val connection = server.awaitConnection()
        val inboundError = CompletableDeferred<Throwable>()
        val collector = launch {
            try {
                session.inbound.collect {}
            } catch (failure: Throwable) {
                inboundError.complete(failure)
            }
        }

        connection.abort() // TCP reset without any close frame

        val close = withTimeout(10_000) { session.completion.await() }
        assertThat(close.cause).isNotNull()
        assertThat(session.isOpen).isFalse()
        val error = withTimeout(10_000) { inboundError.await() }
        assertThat(error).isInstanceOf(WebSocketClosedException::class.java)
        assertThat((error as WebSocketClosedException).code).isEqualTo(1006)
        collector.join()
    }

    @Test
    fun `health check pings are put on the wire on the configured interval`(): Unit =
        runBlocking {
            val session =
                withTimeout(10_000) {
                    newApi { pingInterval(Duration.ofMillis(50)) }.connect("room")
                }
            val connection = server.awaitConnection()
            val collector = launch { session.inbound.collect {} }

            // the raw server answers pings with pongs; the transport consumes them as control
            // frames and they never surface as messages
            awaitUntil("three pings on the wire") {
                connection.receivedFrames().count { it.opcode == WsOpcode.PING } >= 3
            }
            assertThat(connection.receivedFrames().none { it.opcode == WsOpcode.TEXT }).isTrue()

            session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
            collector.join()
        }

    @Test
    fun `no health check pings are sent when disabled`(): Unit = runBlocking {
        val session = withTimeout(10_000) { newApi().connect("room") }
        val connection = server.awaitConnection()
        val collector = launch { session.inbound.collect {} }

        delay(300)

        assertThat(connection.receivedFrames().none { it.opcode == WsOpcode.PING }).isTrue()

        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
        collector.join()
    }

    @Test
    fun `idle timeout closes a quiet connection`(): Unit = runBlocking {
        val session =
            withTimeout(10_000) { newApi { maxIdleDuration(Duration.ofMillis(400)) }.connect("room") }
        val connection = server.awaitConnection()
        val collector = launch { session.inbound.collect {} }

        val close = withTimeout(10_000) { session.completion.await() }
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.GOING_AWAY)
        assertThat(close.reason).contains("idle")
        assertThat(close.cause).isNull()
        assertThat(session.isOpen).isFalse()
        // the peer is told why, with 1001, and observes the disconnect
        assertThat(connection.awaitCloseCode(5_000)).isEqualTo(1001)
        assertThat(connection.awaitClientDisconnect(5_000)).isTrue()
        collector.join()
    }

    @Test
    fun `inbound activity keeps the session open beyond the idle duration`(): Unit = runBlocking {
        val session =
            withTimeout(10_000) { newApi { maxIdleDuration(Duration.ofMillis(500)) }.connect("room") }
        val connection = server.awaitConnection()
        val collector = launch { session.inbound.collect {} }

        val beats = AtomicLong()
        val pumper = launch {
            repeat(6) {
                delay(150)
                connection.writeText("beat")
                beats.incrementAndGet()
            }
        }
        pumper.join()
        assertThat(beats.get()).isEqualTo(6)
        assertThat(session.isOpen).isTrue() // 900ms passed, idle window is 500ms

        val close = withTimeout(10_000) { session.completion.await() } // beats stopped, idle fires
        assertThat(close.status).isEqualTo(WebSocketCloseStatus.GOING_AWAY)
        collector.join()
    }

    @Test
    fun `handshake failure with an http status surfaces as a feign exception`(): Unit =
        runBlocking {
            mockServer.enqueue(MockResponse().setResponseCode(404).setBody("no websocket here"))
            val mockApi =
                CoroutineFeign.builder<Any?>()
                    .webSocketClient(WebClientWebSocketClient())
                    .target(WsApi::class.java, mockServer.url("/").toString())

            assertThatThrownBy { runBlocking { withTimeout(10_000) { mockApi.connect("room") } } }
                .isInstanceOf(FeignException::class.java)
                .hasMessageContaining("404")
        }

    @Test
    fun `handshake errors do not expose query credentials`(): Unit = runBlocking {
        mockServer.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
        val api =
            CoroutineFeign.builder<Any?>()
                .webSocketClient(WebClientWebSocketClient())
                .target(TokenWsApi::class.java, mockServer.url("/").toString())

        val error =
            runCatching { withTimeout(10_000) { api.connect("secret-token-value") } }.exceptionOrNull()
        assertThat(error).isInstanceOf(FeignException::class.java)
        assertThat(error!!.message).doesNotContain("secret-token-value")
    }

    @Test
    fun `handshake failure uses the configured error decoder`(): Unit = runBlocking {
        mockServer.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
        val mockApi =
            CoroutineFeign.builder<Any?>()
                .webSocketClient(WebClientWebSocketClient())
                .errorDecoder(
                    ErrorDecoder { _, response ->
                        IllegalArgumentException("decoded ${response.status()}")
                    })
                .target(WsApi::class.java, mockServer.url("/").toString())

        assertThatThrownBy { runBlocking { withTimeout(10_000) { mockApi.connect("room") } } }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("decoded 403")
    }

    @Test
    fun `the caller thread stays available while the session is open and idle`(): Unit =
        runBlocking {
            val singleThread = newSingleThreadContext("ws-caller")
            try {
                withTimeout(15_000) {
                    withContext(singleThread) {
                        val session = newApi().connect("room")
                        assertThat(session.isOpen).isTrue()
                        assertThat(Thread.currentThread().name).startsWith("ws-caller")
                        val connection = server.awaitConnection()

                        // independent work runs on the same single thread while the session is held
                        val done = CompletableDeferred<String>()
                        launch(singleThread) {
                            repeat(100) { kotlinx.coroutines.yield() }
                            done.complete(Thread.currentThread().name)
                        }
                        assertThat(done.await()).startsWith("ws-caller")

                        session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null)
                        connection.awaitCloseCode(5_000)
                    }
                }
            } finally {
                singleThread.close()
            }
        }
}
