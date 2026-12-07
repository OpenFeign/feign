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
 * The terminal state of a [WebSocketSession].
 *
 * A clean close, initiated by either endpoint, produces a close with a null [cause]. An abnormal
 * termination, such as a transport error or a lost connection, produces a close whose [cause]
 * carries the error. The same close is exposed by [WebSocketSession.completion]; the inbound flow
 * additionally errors with [cause] when it is not null.
 *
 * @property status the close status code reported by the transport
 * @property reason the close reason sent by the peer, or null
 * @property cause the error that terminated the session, or null on a clean close
 */
@Experimental
data class WebSocketClose(
    val status: WebSocketCloseStatus,
    val reason: String? = null,
    val cause: Throwable? = null,
)
