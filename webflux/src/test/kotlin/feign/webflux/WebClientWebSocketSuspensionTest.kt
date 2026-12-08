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

import feign.RequestLine
import feign.kotlin.CoroutineFeign
import feign.kotlin.WebSocket
import feign.kotlin.WebSocketCloseStatus
import feign.kotlin.WebSocketSession
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Holding many open WebSocket sessions must not occupy the calling dispatcher: the handshake
 * suspends the caller and the session then lives on the transport's event loops, so a constrained
 * caller thread stays free for other coroutines.
 *
 * This proves the caller dispatcher is not parked by held-open sessions. It cannot prove that no
 * thread is active at all: the transport's shared event-loop threads perform the I/O.
 */
@OptIn(ExperimentalCoroutinesApi::class, ObsoleteCoroutinesApi::class)
class WebClientWebSocketSuspensionTest {

    interface Idles {
        @RequestLine("GET /idle")
        @WebSocket
        suspend fun hold(): WebSocketSession
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `many idle sessions leave the constrained caller dispatcher free`(): Unit = runBlocking {
        val server = WebSocketTestServer()
        val callerExecutor =
            Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "feign-caller-dispatcher") }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        val connections = CopyOnWriteArrayList<WsTestConnection>()

        try {
            val api =
                CoroutineFeign.builder<Any?>()
                    .webSocketClient(WebClientWebSocketClient())
                    .target(Idles::class.java, server.baseUrl)

            // The API call creates the shared session; copy() opts into 19 independent dials.
            val shared = withTimeout(20_000) { async(callerDispatcher) { api.hold() }.await() }
            val copies =
                withTimeout(20_000) {
                    List(19) { async(callerDispatcher) { shared.copy() } }.awaitAll()
                }
            val held = listOf(shared) + copies
            repeat(20) { connections.add(server.awaitConnection(5_000)) } // 20 live connections
            assertThat(held.all { it.isOpen }).isTrue()

            // while all 20 sessions are held open, another task must run promptly on the
            // single-thread caller dispatcher
            val dispatcherTask = async(callerDispatcher) { Thread.currentThread().name }
            assertThat(withTimeout(2_000) { dispatcherTask.await() })
                .startsWith("feign-caller-dispatcher")

            // every session terminates when the peer drops the connection: the transport
            // failure surfaces through completion instead of being swallowed
            server.close()
            held.forEach { session ->
                withTimeout(10_000) {
                    assertThat(session.completion.await().cause).isNotNull()
                    assertThat(session.isOpen).isFalse()
                }
            }
        } finally {
            callerDispatcher.close()
            callerExecutor.shutdownNow()
            server.close()
            TimeUnit.MILLISECONDS.sleep(200)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `sessions close gracefully without occupying the caller dispatcher`(): Unit = runBlocking {
        val server = WebSocketTestServer()
        val callerExecutor =
            Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "feign-caller-dispatcher") }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()

        try {
            val api =
                CoroutineFeign.builder<Any?>()
                    .webSocketClient(WebClientWebSocketClient())
                    .target(Idles::class.java, server.baseUrl)

            val shared = withTimeout(20_000) { async(callerDispatcher) { api.hold() }.await() }
            val copies =
                withTimeout(20_000) {
                    List(7) { async(callerDispatcher) { shared.copy() } }.awaitAll()
                }
            val held = listOf(shared) + copies
            assertThat(held.all { it.isOpen }).isTrue()

            // closing all sessions runs on the constrained dispatcher without starving it: the
            // close handshakes proceed on the transport while the dispatcher stays available
            val progress = CompletableDeferred<Int>()
            launch(callerDispatcher) {
                held.forEach { session -> session.close(WebSocketCloseStatus.NORMAL_CLOSURE, null) }
                progress.complete(held.count { !it.isOpen })
            }
            assertThat(withTimeout(15_000) { progress.await() }).isEqualTo(8)

            val dispatcherTask = async(callerDispatcher) { Thread.currentThread().name }
            assertThat(withTimeout(2_000) { dispatcherTask.await() })
                .startsWith("feign-caller-dispatcher")
        } finally {
            callerDispatcher.close()
            callerExecutor.shutdownNow()
            server.close()
            TimeUnit.MILLISECONDS.sleep(200)
        }
    }
}
