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

import feign.Param
import feign.RequestLine
import feign.kotlin.CoroutineFeign
import feign.kotlin.WebSocket
import feign.kotlin.WebSocketCloseStatus
import feign.kotlin.WebSocketMessage
import feign.kotlin.WebSocketSession
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactor.asFlux
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.reactor.mono
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame as NettyTextFrame
import io.netty.handler.codec.http.websocketx.WebSocketFrame as NettyFrame
import okhttp3.OkHttpClient
import okhttp3.Request as ClientRequest
import okhttp3.WebSocket as ClientSocket
import okhttp3.WebSocketListener as ClientSocketListener
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import reactor.core.publisher.Mono
import reactor.netty.DisposableServer
import reactor.netty.http.server.HttpServer
import reactor.netty.http.websocket.WebsocketInbound
import reactor.netty.http.websocket.WebsocketOutbound

/**
 * Application-level relay composition harness: an in-process WebFlux-style WebSocket server
 * forwards a downstream client's frames to an upstream service through the Feign {@code
 * @WebSocket} client session, and forwards the upstream frames back down.
 *
 * This models how a Spring WebFlux {@code WebSocketHandler} server composes the Feign WebSocket
 * client: the server bridges its inbound frame publisher into the session's {@code send}, and the
 * session's {@code inbound} flow into its outbound frame publisher. Feign core itself has no
 * server-side API; the relay logic here is application code, exactly as it would live in a WebFlux
 * service.
 *
 * The thread assertions prove that holding the relay open leaves the constrained caller dispatcher
 * free and that no relay bridge work runs on caller threads. They cannot prove that no thread is
 * active at all: the transport's shared event loops do the I/O.
 */
class WebFluxWebSocketRelayTest {

    interface UpstreamApi {
        @RequestLine("GET /upstream/{topic}")
        @WebSocket
        suspend fun relay(@Param("topic") topic: String): WebSocketSession
    }

    private val upstream = WebSocketTestServer()

    private val disposableServer: DisposableServer =
        HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .route { routes ->
                routes.ws("/relay") { inbound, outbound -> relayHandler(inbound, outbound) }
            }
            .bindNow()

    @Suppress("UNCHECKED_CAST")
    private val api: UpstreamApi =
        CoroutineFeign.builder<Any?>()
            .client(WebClientAsyncClient<Any>() as feign.AsyncClient<Any?>)
            .webSocketClient(WebClientWebSocketClient())
            .target(UpstreamApi::class.java, upstream.baseUrl)

    /** Threads observed while relaying downstream frames into the Feign session. */
    private val relayBridgeThreads = CopyOnWriteArrayList<String>()

    @AfterEach
    fun shutDown() {
        disposableServer.disposeNow()
        upstream.close()
        TimeUnit.MILLISECONDS.sleep(200)
    }

    /**
     * The application's relay logic: downstream inbound frames become the Feign session's
     * outbound messages; the session's inbound flow becomes the downstream outbound frames. When
     * the downstream client goes away, the handler completes and both directions are disposed.
     */
    private fun relayHandler(inbound: WebsocketInbound, outbound: WebsocketOutbound) =
        mono<Void> {
            val session = api.relay("quotes")
            try {
                coroutineScope {
                    // upstream to downstream runs as a launched reactive send pipeline; it completes
                    // when the session terminates
                    val upstreamToDownstream = launch {
                        // NettyOutbound.then() is a reactor Mono<Void> at runtime
                        @Suppress("UNCHECKED_CAST")
                        val completion =
                            outbound
                                .sendObject(session.inbound.asFlux().map(::toNettyFrame))
                                .then() as Mono<Void>
                        completion.awaitSingleOrNull()
                    }
                    // downstream to upstream: collect ends when the downstream client goes away,
                    // which closes the session and completes both directions
                    inbound
                        .aggregateFrames()
                        .receiveFrames()
                        .filter { frame -> frame is NettyTextFrame }
                        .map { frame -> WebSocketMessage.text((frame as NettyTextFrame).text()) }
                        .asFlow()
                        .onEach { relayBridgeThreads.add(Thread.currentThread().name) }
                        .collect { message -> session.send(message) }
                    upstreamToDownstream.cancelAndJoin()
                    session.close(WebSocketCloseStatus.NORMAL_CLOSURE, "relay done")
                }
            } catch (failed: Throwable) {
                // the downstream client went away or the upstream failed: dispose both directions
                session.close(WebSocketCloseStatus.GOING_AWAY, "relay aborted")
            }
            null // Mono<Void>
        }

    private fun toNettyFrame(message: WebSocketMessage): NettyFrame = NettyTextFrame(message.text())

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `relay forwards both directions without occupying a caller dispatcher`(): Unit =
        runBlocking {
            // the downstream edge client, as a real application would connect; the relay dials the
            // upstream Feign client session as soon as the downstream socket is established
            val receivedFromRelay = CopyOnWriteArrayList<String>()
            val downstreamOpen = CompletableDeferred<Unit>()
            val downstream =
                OkHttpClient()
                    .newWebSocket(
                        ClientRequest.Builder()
                            .url(
                                "ws://127.0.0.1:" +
                                    (disposableServer.address() as InetSocketAddress).port + "/relay")
                            .build(),
                        object : ClientSocketListener() {
                            override fun onOpen(webSocket: ClientSocket, response: okhttp3.Response) {
                                downstreamOpen.complete(Unit)
                            }

                            override fun onMessage(webSocket: ClientSocket, text: String) {
                                receivedFromRelay.add(text)
                            }
                        })

            downstreamOpen.await()
            val upstreamConnection = upstream.awaitConnection()
            val echo = Thread {
                while (true) {
                    upstreamConnection.writeText("up:" + upstreamConnection.awaitFrame().text)
                }
            }
            echo.isDaemon = true
            echo.start()

            val callerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "relay-caller") }
            val callerDispatcher = callerExecutor.asCoroutineDispatcher()
            try {
                listOf("a", "b", "c", "d").forEach { downstream.send(it) }
                withTimeout(10_000) {
                    while (receivedFromRelay.size < 4) {
                        kotlinx.coroutines.delay(20)
                    }
                }

                assertThat(receivedFromRelay)
                    .containsSubsequence("up:a", "up:b", "up:c", "up:d")

                // while the relay session is live, the constrained caller dispatcher must stay free
                val dispatcherTask = async(callerDispatcher) { Thread.currentThread().name }
                assertThat(withTimeout(2_000) { dispatcherTask.await() }).startsWith("relay-caller")

                // the relay bridge work runs on the transport's event loops, not on caller threads
                assertThat(downstream.send("probe-more")).isTrue()
                withTimeout(10_000) {
                    while (receivedFromRelay.size < 5) {
                        kotlinx.coroutines.delay(20)
                    }
                }
                assertThat(receivedFromRelay.last()).isEqualTo("up:probe-more")
                assertThat(relayBridgeThreads).isNotEmpty()
                assertThat(relayBridgeThreads.none { it == "relay-caller" || it == "main" }).isTrue()

                downstream.close(1000, "done")
            } finally {
                callerDispatcher.close()
                callerExecutor.shutdownNow()
                downstream.cancel()
                echo.interrupt()
            }
        }
}
