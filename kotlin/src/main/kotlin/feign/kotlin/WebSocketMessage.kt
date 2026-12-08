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
 * A single WebSocket data message, either text or binary.
 *
 * Control frames (ping/pong/close) are never exposed as [WebSocketMessage]s; they are handled by
 * the transport.
 */
@Experimental
class WebSocketMessage private constructor(
    val text: String?,
    val bytes: ByteArray?,
) {

    /** True when this message carries UTF-8 text. */
    val isText: Boolean
        get() = text != null

    /** True when this message carries binary bytes. */
    val isBinary: Boolean
        get() = bytes != null

    /** Returns the payload as UTF-8 text. Binary payloads are decoded; text payloads pass through. */
    fun text(): String = text ?: bytes!!.toString(Charsets.UTF_8)

    override fun toString(): String =
        if (text != null) {
            "WebSocketMessage(text=${text.take(64)})"
        } else {
            "WebSocketMessage(bytes=${bytes!!.size})"
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WebSocketMessage) return false
        return text == other.text && (bytes?.contentEquals(other.bytes) ?: (other.bytes == null))
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + (bytes?.contentHashCode() ?: 0)
        return result
    }

    companion object {

        /** Creates a text message sent as a single WebSocket text frame. */
        @JvmStatic
        fun text(text: String): WebSocketMessage =
            WebSocketMessage(text, null)

        /** Creates a binary message sent as a single WebSocket binary frame. */
        @JvmStatic
        fun binary(bytes: ByteArray): WebSocketMessage =
            WebSocketMessage(null, bytes.copyOf())
    }
}
