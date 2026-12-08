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
import feign.Request
import org.reactivestreams.Publisher

/**
 * Dials the WebSocket connection of a [WebSocket] method and publishes the live [WebSocketSession]
 * once the upgrade handshake succeeded.
 *
 * The returned publisher is cold: every subscription dials a new connection and emits exactly one
 * element, the established session. Implementations must never block a caller thread: the
 * handshake runs on the transport's event loop, and the result is delivered asynchronously. A
 * failed handshake signals [WebSocketHandshakeException], carrying the HTTP status the peer
 * answered with when the transport can report it; Feign then runs the configured
 * [feign.codec.ErrorDecoder] on failures with a status. Cancelling the subscription aborts the
 * in-flight handshake and releases the connection.
 *
 * [feign.webflux.WebClientWebSocketClient] is the standard implementation.
 */
@Experimental
fun interface WebSocketClient {

    /**
     * Returns a cold publisher that dials one WebSocket connection per subscription and emits the
     * established [WebSocketSession].
     *
     * @param request the fully resolved request: parameters bound, handshake headers included,
     *   [feign.RequestInterceptor]s and the target applied. The request has no body.
     * @param options the per-request [Request.Options]; an implementation that cannot honor them
     *   must document what it ignores
     */
    fun connect(request: Request, options: Request.Options): Publisher<WebSocketSession>
}
