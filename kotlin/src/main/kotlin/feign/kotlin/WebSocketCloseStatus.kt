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
 * A WebSocket close status code as defined by RFC 6455 section 7.4.1.
 *
 * Standard codes are exposed as constants; transports and servers may also use custom codes in the
 * ranges 3000-3999 (registered) and 4000-4999 (private), created with [create]. Instances compare
 * by code alone.
 */
@Experimental
class WebSocketCloseStatus private constructor(
    val code: Int,
    val standardReason: String?,
) {

    override fun equals(other: Any?): Boolean =
        this === other || (other is WebSocketCloseStatus && other.code == code)

    override fun hashCode(): Int = code

    override fun toString(): String =
        standardReason?.let { "WebSocketCloseStatus($code $it)" } ?: "WebSocketCloseStatus($code)"

    companion object {

        /** 1000: the purpose for which the connection was established has been fulfilled. */
        @JvmField
        val NORMAL_CLOSURE = WebSocketCloseStatus(1000, "normal closure")

        /** 1001: the endpoint is going away, for example because of a server shutdown. */
        @JvmField
        val GOING_AWAY = WebSocketCloseStatus(1001, "going away")

        /** 1002: the connection was closed due to a protocol error. */
        @JvmField
        val PROTOCOL_ERROR = WebSocketCloseStatus(1002, "protocol error")

        /** 1003: the connection was closed because the endpoint received data it cannot accept. */
        @JvmField
        val UNSUPPORTED_DATA = WebSocketCloseStatus(1003, "unsupported data")

        /** 1005: no status code was present in a close frame; reserved and never sent on the wire. */
        @JvmField
        val NO_STATUS_CODE = WebSocketCloseStatus(1005, "no status code")

        /** 1006: abnormal closure, for example a lost connection; reserved and never sent on the wire. */
        @JvmField
        val ABNORMAL_CLOSURE = WebSocketCloseStatus(1006, "abnormal closure")

        /** 1007: the connection was closed because a message contained invalid payload data. */
        @JvmField
        val INVALID_PAYLOAD_DATA = WebSocketCloseStatus(1007, "invalid payload data")

        /** 1008: the connection was closed because a message violated policy. */
        @JvmField
        val POLICY_VIOLATION = WebSocketCloseStatus(1008, "policy violation")

        /** 1009: the connection was closed because a message was too big to process. */
        @JvmField
        val MESSAGE_TOO_BIG = WebSocketCloseStatus(1009, "message too big")

        /** 1011: the server closed the connection because it encountered an unexpected condition. */
        @JvmField
        val INTERNAL_ERROR = WebSocketCloseStatus(1011, "internal error")

        /** 1012: the server is restarting. */
        @JvmField
        val SERVICE_RESTART = WebSocketCloseStatus(1012, "service restart")

        /** 1013: the server is overloaded and the client should try again later. */
        @JvmField
        val TRY_AGAIN_LATER = WebSocketCloseStatus(1013, "try again later")

        /** Creates a status for a custom or registered close code, such as 3000-4999. */
        @JvmStatic
        fun create(code: Int): WebSocketCloseStatus = WebSocketCloseStatus(code, null)
    }
}
