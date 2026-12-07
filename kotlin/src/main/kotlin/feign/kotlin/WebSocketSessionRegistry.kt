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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Owns the reusable WebSocket sessions created by one [CoroutineFeign] proxy. */
@Experimental
class WebSocketSessionRegistry : AutoCloseable {
  internal val sessions = ConcurrentHashMap<Any, CompletableFuture<WebSocketSession>>()
  private val closed = AtomicBoolean()
  private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /** Number of cached connections currently opening or open. */
  val size: Int
    get() = sessions.size

  internal fun ensureOpen() {
    check(!closed.get()) { "WebSocketSessionRegistry is closed" }
  }

  internal fun trackIndependent(future: CompletableFuture<WebSocketSession>) {
    ensureOpen()
    val key = Any()
    sessions[key] = future
    future.whenComplete { session, error ->
      if (error != null || session == null) {
        sessions.remove(key, future)
      } else if (closed.get()) {
        sessions.remove(key, future)
        shutdownScope.launch { session.close() }
      } else {
        session.completion.invokeOnCompletion { sessions.remove(key, future) }
        if (closed.get() && sessions.remove(key, future)) {
          shutdownScope.launch { session.close() }
        }
      }
    }
  }

  /** Gracefully closes active sessions and cancels handshakes still in progress. */
  suspend fun closeAll() {
    if (!closed.compareAndSet(false, true)) return
    val entries = sessions.entries.toList()
    sessions.clear()
    entries.forEach { (_, future) ->
      if (future.isDone && !future.isCompletedExceptionally && !future.isCancelled) {
        try {
          future.getNow(null)?.close()
        } catch (_: Exception) {
          // Continue closing the remaining sessions during application shutdown.
        }
      } else {
        future.cancel(true)
      }
    }
  }

  /** Suitable for Spring bean destruction; blocks only the caller performing shutdown. */
  override fun close() {
    runBlocking { closeAll() }
  }
}
