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

import feign.kotlin.WebSocketClose
import feign.kotlin.WebSocketCloseStatus
import feign.kotlin.WebSocketClosedException
import feign.kotlin.WebSocketMessage
import feign.kotlin.WebSocketSession
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactor.asFlux
import kotlinx.coroutines.reactor.asMono
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.coroutines.EmptyCoroutineContext
import reactor.core.Disposable
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.WebSocketMessage as SpringWebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession as SpringWebSocketSession

/**
 * [WebSocketSession] over Spring's reactive WebSocket [SpringWebSocketSession].
 *
 * Inbound: the transport's frame stream is subscribed exactly once, eagerly, and relayed through a
 * bounded hot sink. Text and binary frames become [WebSocketMessage]s; ping/pong control frames are
 * answered by the transport and reset the idle timer. Frames arriving while nobody collects are
 * buffered up to the configured capacity; overflow terminates the session loudly instead of
 * dropping frames silently or buffering without limit.
 *
 * Outbound: user messages and health-check pings are serialized through one bounded channel, and
 * Spring's send pipeline writes them in order. When the channel is full, [send] suspends under
 * backpressure rather than buffering without limit.
 *
 * Termination: local close, peer close, transport failure, overflow, and the idle policy all
 * resolve [completion] exactly once, unblock [inbound] (completing it for close statuses 1000 and
 * 1001, erroring it with a [WebSocketClosedException] otherwise), stop the timers, close the
 * outbound channel, and release the connection. Cancelling inbound collection also terminates the
 * session in both directions, mirroring `@Sse` flows.
 *
 * Everything runs on the transport's event loop and kotlinx' shared delay scheduler; no thread is
 * created per connection and no callback parks a thread.
 */
internal class WebClientWebSocketSession(
    private val spring: SpringWebSocketSession,
    private val pingInterval: Duration?,
    private val maxIdleDuration: Duration?,
    private val inboundBufferCapacity: Int,
) : WebSocketSession {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val outbound = Channel<OutboundFrame>(capacity = OUTBOUND_BUFFER_CAPACITY)
  private val termination = CompletableDeferred<WebSocketClose>()
  private val closeStarted = AtomicBoolean(false)
  private val lastInboundNanos = AtomicLong(System.nanoTime())

  private val inboundSink: Sinks.Many<WebSocketMessage> =
      Sinks.many().multicast().onBackpressureBuffer(inboundBufferCapacity, false)

  @Volatile private var inboundDisposable: Disposable? = null

  override val inbound: Flow<WebSocketMessage> =
      inboundSink
          .asFlux()
          .asFlow()
          // ending the collection terminates the session: a cancelled collector closes the
          // connection in both directions, and a completed collection means the session already
          // terminated, where terminate is a no-op
          .onCompletion { cancelInboundOnCollectionEnd() }

  init {
    // the transport's frame stream is subscribed once: activity marking, relaying and termination
    // detection run whether or not the caller collects inbound
    inboundDisposable =
        spring
            .receive()
            .doOnNext { lastInboundNanos.set(System.nanoTime()) }
            .subscribe(
                { frame -> relay(frame) },
                { error ->
                  terminate(WebSocketClose(WebSocketCloseStatus.ABNORMAL_CLOSURE, null, error))
                },
                { resolvePeerClose() })
    armHealthCheck()
    armIdlePolicy()
  }

  /**
   * The `Mono<Void>` that keeps the upgrade open until the session terminates. Passed to Spring's
   * WebSocket client as the handler result: the connection is released when this completes.
   */
  fun lifecycle(): Mono<Void> =
      spring
          .send(drainOutbound().asFlux().map { frame -> toSpringMessage(frame) })
          .doOnError { terminate(WebSocketClose(WebSocketCloseStatus.ABNORMAL_CLOSURE, null, it)) }
          .then(termination.asMono(EmptyCoroutineContext))
          .then()

  /**
   * Drains the outbound channel as a single-consumer flow: [receiveAsFlow] and friends no longer
   * exist, so the drain walks the channel iterator, which suspends on demand and ends when the
   * channel closes on termination.
   */
  private fun drainOutbound(): Flow<OutboundFrame> = flow {
    val frames = outbound.iterator()
    while (frames.hasNext()) {
      emit(frames.next())
    }
  }

  override suspend fun send(message: WebSocketMessage) {
    try {
      outbound.send(OutboundFrame.Payload(message))
    } catch (e: ClosedSendChannelException) {
      throw IllegalStateException("The WebSocket session is closed; cannot send", e)
    }
  }

  override suspend fun close(closeStatus: WebSocketCloseStatus, reason: String?) {
    if (!closeStarted.compareAndSet(false, true)) {
      termination.await() // another close path is already finishing
      return
    }
    val close = WebSocketClose(closeStatus, reason)
    outbound.close()
    try {
      // the close frame must cross the wire while the session is still alive: termination
      // resolves only afterwards, because its completion releases the connection
      withTimeoutOrNull(CLOSE_HANDSHAKE_TIMEOUT.toMillis()) {
        spring.close(CloseStatus(closeStatus.code, reason)).awaitSingleOrNull()
      }
    } finally {
      if (termination.complete(close)) {
        unblockInbound(close)
        scope.cancel()
        disposeInbound()
      }
    }
  }

  override val completion: Deferred<WebSocketClose>
    get() = termination

  override val isOpen: Boolean
    get() = !termination.isCompleted && spring.isOpen

  private fun relay(frame: SpringWebSocketMessage) {
    val message =
        when (frame.type) {
          SpringWebSocketMessage.Type.TEXT -> WebSocketMessage.text(frame.payloadAsText)
          SpringWebSocketMessage.Type.BINARY ->
              WebSocketMessage.binary(frame.payload.readAllBytes())
          else -> return // ping/pong control frames: answered by the transport, timer already reset
        }
    val result = inboundSink.tryEmitNext(message)
    if (result.isFailure) {
      terminate(
          WebSocketClose(
              WebSocketCloseStatus.INTERNAL_ERROR,
              "inbound buffer overflow",
              IllegalStateException(
                  "The inbound buffer of $inboundBufferCapacity messages overflowed; the session " +
                      "was terminated instead of dropping frames. Collect inbound promptly or raise " +
                      "the transport's inboundBufferCapacity.")))
    }
  }

  /** Resolves termination after the peer closed, with the close status the transport reports. */
  private fun resolvePeerClose() {
    scope.launch {
      val status =
          withContext(NonCancellable) {
            withTimeoutOrNull(CLOSE_STATUS_TIMEOUT.toMillis()) {
              spring.closeStatus().awaitSingleOrNull()
            }
          }
      val close =
          when {
            status == null ->
                WebSocketClose(
                    WebSocketCloseStatus.ABNORMAL_CLOSURE, null, WebSocketClosedException(1006, null))
            // 1006 is never sent on the wire: the transport reports it when the connection dropped
            // without a close frame, so the termination is abnormal and carries the error
            status.code == WebSocketCloseStatus.ABNORMAL_CLOSURE.code ->
                WebSocketClose(
                    WebSocketCloseStatus.ABNORMAL_CLOSURE,
                    status.reason,
                    WebSocketClosedException(status.code, status.reason))
            else -> WebSocketClose(WebSocketCloseStatus.create(status.code), status.reason)
          }
      terminate(close)
    }
  }

  private fun cancelInboundOnCollectionEnd() {
    scope.launch {
      if (termination.isActive) {
        disposeInbound()
        terminate(WebSocketClose(WebSocketCloseStatus.ABNORMAL_CLOSURE))
      }
    }
  }

  private fun disposeInbound() {
    inboundDisposable?.dispose()
  }

  private fun armHealthCheck() {
    val interval = pingInterval ?: return
    scope.launch {
      while (termination.isActive) {
        delay(interval.toMillis())
        // best effort: a ping is dropped when the outbound buffer is full
        outbound.trySend(OutboundFrame.Ping)
      }
    }
  }

  private fun armIdlePolicy() {
    val idle = maxIdleDuration ?: return
    scope.launch {
      while (termination.isActive) {
        delay(idle.toMillis())
        if (System.nanoTime() - lastInboundNanos.get() >= idle.toNanos()) {
          close(
              WebSocketCloseStatus.GOING_AWAY,
              "no inbound activity for $idle; closed by idle policy")
          return@launch
        }
      }
    }
  }

  /**
   * Resolves [termination] exactly once and releases all session resources. Called by the Java
   * transport in this module to forward failures of the client subscription that are not
   * observable through the inbound or outbound pipelines; the class itself is internal, so this
   * stays module-internal in practice.
   */
  @JvmName("terminate")
  internal fun terminate(close: WebSocketClose) {
    closeStarted.set(true)
    if (!termination.complete(close)) {
      return
    }
    unblockInbound(close)
    outbound.close()
    scope.cancel()
    disposeInbound()
  }

  /** Ends the inbound flow: normal completion on a clean close, a [WebSocketClosedException] otherwise. */
  private fun unblockInbound(close: WebSocketClose) {
    if (close.cause == null && close.status.code in CLEAN_CLOSE_CODES) {
      inboundSink.tryEmitComplete()
    } else {
      inboundSink.tryEmitError(
          WebSocketClosedException(close.status.code, close.reason).apply {
            close.cause?.let { initCause(it) }
          })
    }
  }

  private fun toSpringMessage(frame: OutboundFrame): SpringWebSocketMessage =
      when (frame) {
        OutboundFrame.Ping ->
            spring.pingMessage { factory -> factory.wrap(ByteBuffer.allocate(0)) }
        is OutboundFrame.Payload -> {
          val message = frame.message
          if (message.isText) {
            spring.textMessage(message.text())
          } else {
            val bytes = message.bytes!!
            spring.binaryMessage { factory -> factory.wrap(ByteBuffer.wrap(bytes)) }
          }
        }
      }

  private sealed interface OutboundFrame {
    data object Ping : OutboundFrame

    data class Payload(val message: WebSocketMessage) : OutboundFrame
  }

  companion object {
    /** Messages buffered ahead of the wire before [send] suspends. */
    private const val OUTBOUND_BUFFER_CAPACITY = 64

    /** Close statuses after which the inbound flow completes instead of erroring. */
    private val CLEAN_CLOSE_CODES = 1000..1001

    private val CLOSE_HANDSHAKE_TIMEOUT: Duration = Duration.ofSeconds(5)

    private val CLOSE_STATUS_TIMEOUT: Duration = Duration.ofSeconds(5)
  }
}

/** Returns the remaining bytes of a received data buffer without disturbing shared buffers. */
private fun DataBuffer.readAllBytes(): ByteArray =
    ByteArray(readableByteCount()).also { read(it) }
