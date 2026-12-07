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

/**
 * Marks a Feign method as a full-duplex WebSocket exchange.
 *
 * The method must be a `suspend` function returning [WebSocketSession]. With [CoroutineFeign] and a
 * [WebSocketClient], invoking it dials one WebSocket connection, suspends until the upgrade
 * handshake completed, and hands back the live session. The caller drives the exchange on the
 * session: collect [WebSocketSession.inbound] for the messages the peer sends, [WebSocketSession.send]
 * to write outgoing messages, [WebSocketSession.close] for a graceful close, and
 * [WebSocketSession.completion] to await the terminal [WebSocketClose].
 *
 * ```kotlin
 * interface ChatApi {
 *     @WebSocket
 *     @RequestLine("GET /ws/chat/{room}")
 *     suspend fun chat(@Param("room") room: String): WebSocketSession
 * }
 * ```
 *
 * Cancelling the coroutine that collects `inbound` closes the connection in both directions.
 * Each invocation opens a new connection. [Sse] and [WebSocket] are mutually exclusive per method;
 * one interface may contain both kinds of methods. Methods without [WebSocket] keep the regular
 * buffered coroutine behavior.
 */
@Experimental
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class WebSocket
