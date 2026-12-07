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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Adds shared connection lifetime, listener fan-out, and an independent-copy factory. */
internal class ManagedWebSocketSession(
    private val delegate: WebSocketSession,
    private val copyFactory: suspend () -> WebSocketSession,
) : WebSocketSession {

  private enum class InboundMode { NONE, FLOW, LISTENERS }

  private class Listener(
      val channel: Channel<WebSocketMessage>,
      val job: Job,
  )

  private val lock = Any()
  private val listeners = LinkedHashSet<Listener>()
  private val pending = Channel<WebSocketMessage>(LISTENER_BUFFER_CAPACITY)
  private val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private var inboundMode = InboundMode.NONE
  private var reader: Job? = null

  override val inbound: Flow<WebSocketMessage> = flow {
    synchronized(lock) {
      check(inboundMode == InboundMode.NONE) {
        "A WebSocket session can use either inbound Flow collection or listen handlers, not both"
      }
      inboundMode = InboundMode.FLOW
    }
    delegate.inbound.collect { emit(it) }
  }

  override fun listen(
      scope: CoroutineScope,
      bufferCapacity: Int,
      handler: suspend (WebSocketMessage) -> Unit,
  ): Job {
    check(isOpen) { "The WebSocket session is closed; cannot register a listener" }
    require(bufferCapacity > 0) { "bufferCapacity must be positive" }
    val channel = Channel<WebSocketMessage>(bufferCapacity)
    val job = scope.launch(start = CoroutineStart.LAZY) {
      for (message in channel) {
        handler(message)
      }
    }
    val registration = Listener(channel, job)
    job.invokeOnCompletion { unregister(registration) }

    synchronized(lock) {
      check(inboundMode != InboundMode.FLOW) {
        "A WebSocket session can use either inbound Flow collection or listen handlers, not both"
      }
      inboundMode = InboundMode.LISTENERS
      if (listeners.isEmpty()) {
        while (true) {
          val message = pending.tryReceive().getOrNull() ?: break
          check(channel.trySend(message).isSuccess) {
            "The pending WebSocket listener buffer exceeded its configured capacity"
          }
        }
      }
      listeners.add(registration)
    }
    job.start()
    startReader()
    return job
  }

  override val listenerCount: Int
    get() = synchronized(lock) { listeners.size }

  override suspend fun copy(): WebSocketSession = copyFactory()

  override suspend fun send(message: WebSocketMessage) = delegate.send(message)

  override suspend fun close(closeStatus: WebSocketCloseStatus, reason: String?) =
      delegate.close(closeStatus, reason)

  override val completion
    get() = delegate.completion

  override val isOpen: Boolean
    get() = delegate.isOpen

  override fun toString(): String =
      "WebSocketSession(open=$isOpen, listeners=$listenerCount)"

  private fun startReader() {
    val newReader =
        synchronized(lock) {
          reader
              ?: readerScope
                  .launch(start = CoroutineStart.LAZY) { readInbound() }
                  .also { reader = it }
        }
    newReader.start()
  }

  private suspend fun readInbound() {
    try {
      delegate.inbound.collect { message -> fanOut(message) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } finally {
      val remaining = synchronized(lock) {
        val current = listeners.toList()
        listeners.clear()
        current
      }
      remaining.forEach {
        it.channel.close()
        it.job.cancel()
      }
      pending.close()
      readerScope.cancel()
    }
  }

  private suspend fun fanOut(message: WebSocketMessage) {
    val targets = synchronized(lock) {
      if (listeners.isEmpty()) {
        if (!pending.trySend(message).isSuccess) null else emptyList()
      } else {
        listeners.toList()
      }
    }
    if (targets == null) {
      delegate.close(
          WebSocketCloseStatus.POLICY_VIOLATION,
          "No WebSocket listeners consumed messages within the bounded buffer")
      return
    }
    for (listener in targets) {
      try {
        listener.channel.send(message)
      } catch (_: ClosedSendChannelException) {
        // A listener may be cancelled after the fan-out snapshot was taken.
      }
    }
  }

  private fun unregister(listener: Listener) {
    synchronized(lock) {
      listeners.remove(listener)
      listener.channel.cancel()
    }
  }

  private companion object {
    const val LISTENER_BUFFER_CAPACITY = WebSocketSession.DEFAULT_LISTENER_BUFFER_CAPACITY
  }
}
