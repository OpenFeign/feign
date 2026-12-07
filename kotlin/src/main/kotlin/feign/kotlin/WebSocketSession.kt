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

import feign.Experimental
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * A full-duplex WebSocket connection opened by a [WebSocket] method.
 *
 * The session is hot: it represents one live connection, not a re-runnable operation. [inbound]
 * and [completion] reflect the same underlying connection.
 *
 * ### Lifecycle
 * - `suspend` [WebSocket] methods suspend until the upgrade handshake completed and the session is
 *   usable, or throw [WebSocketHandshakeException] (or a transport error) if it failed. Non-suspend
 *   methods return a session immediately; the handshake then runs in the background and the first
 *   use of any member waits for its outcome.
 * - [inbound] delivers messages as they arrive, with demand propagated to the transport. Cancelling
 *   collection closes the connection in both directions, mirroring the behavior of [Sse] flows.
 * - [send] queues one outbound frame. Frames are written in the order [send] accepts them. When the
 *   outbound buffer is full, [send] suspends instead of failing, giving callers bounded
 *   backpressure.
 * - The session terminates when either endpoint closes it, when the transport fails, or when the
 *   transport's idle policy closes a quiet connection. Afterwards [isOpen] is false, [inbound]
 *   completes (or errors on an abnormal termination), further [send] calls throw, and [completion]
 *   yields the [WebSocketClose] describing the outcome.
 * - [close] is idempotent and safe to call from any coroutine. Closing a session that already
 *   terminated returns immediately.
 *
 * Implementations run callbacks on the transport's event-loop threads. They must never park a
 * caller thread: every member suspends rather than blocks.
 */
@Experimental
interface WebSocketSession {

    /**
     * The incoming messages of this session, as they arrive.
     *
     * This is a hot flow backed by a single live connection: collect it once, promptly after the
     * session is established. Cancelling the collection closes the connection in both directions
     * with an abnormal closure, exactly like cancelling an [Sse] flow. The flow errors with the
     * transport error when the session terminates abnormally, and completes normally when the
     * session closes cleanly.
     */
    val inbound: Flow<WebSocketMessage>

    /**
     * Registers a message handler that runs for each incoming message until this session ends or
     * the returned job is cancelled. The handler runs as a coroutine in [scope] and may call
     * suspending APIs such as [send]. Choose a dispatcher appropriate for the handler; do not run
     * blocking work on a transport event loop. Use either this callback API or collect [inbound]
     * for a session, not both.
     *
     * The supplied scope owns the handler lifetime. Cancelling the returned job cancels inbound
     * collection and therefore closes this session in both directions.
     */
    fun listen(
        scope: CoroutineScope,
        handler: suspend (WebSocketMessage) -> Unit,
    ): Job = scope.launch {
        inbound.collect { message -> handler(message) }
    }

    /**
     * Sends one message. Suspends while the outbound buffer is full, so a slow connection slows the
     * sender down instead of buffering without limit.
     *
     * @throws IllegalStateException when the session already terminated
     */
    suspend fun send(message: WebSocketMessage)

    /**
     * Closes the session gracefully with a close status and optional reason, waits for the close
     * handshake, and returns once the session is terminated. Idempotent.
     */
    suspend fun close(
        closeStatus: WebSocketCloseStatus = WebSocketCloseStatus.NORMAL_CLOSURE,
        reason: String? = null,
    )

    /**
     * Completes exactly once, with the [WebSocketClose] describing how the session terminated:
     * cleanly for closes initiated by either endpoint, and with a non-null [WebSocketClose.cause]
     * after a transport failure or abnormal termination.
     */
    val completion: Deferred<WebSocketClose>

    /** True between a successful handshake and termination. */
    val isOpen: Boolean
}
