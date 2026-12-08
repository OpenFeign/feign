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

import feign.FeignException
import feign.Request
import feign.RequestInterceptor
import feign.RequestTemplate
import feign.Response
import feign.Target
import feign.codec.ErrorDecoder
import feign.interceptor.Invocation
import feign.interceptor.MethodInterceptor
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.future.await
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription

/**
 * Answers [WebSocket] methods with a live session dialed through the [WebSocketClient]. Sharing is
 * opt-in using [WebSocket.shared]; otherwise every invocation opens an independent connection.
 * Shared sessions are keyed by method, URL, and handshake headers. [WebSocketSession.copy] always
 * opens an independent connection.
 */
internal class WebSocketMethodInterceptor(
    private val webSocketClient: WebSocketClient,
    private val defaultOptions: Request.Options,
    private val errorDecoder: ErrorDecoder,
    private val requestInterceptors: List<RequestInterceptor>,
    private val registry: WebSocketSessionRegistry,
) : MethodInterceptor {

  override fun intercept(invocation: Invocation, chain: MethodInterceptor.Chain): Any? {
    val method = invocation.method()
    if (!method.isAnnotationPresent(WebSocket::class.java)) {
      return chain.next(invocation)
    }
    val template = RequestTemplate.from(invocation.requestTemplate())
    requestInterceptors.forEach { it.apply(template) }
    val request = invocation.target().apply(template)
    val configKey = invocation.methodMetadata().configKey()
    val options = findOptionsOrDefault(invocation.arguments())
    val key =
        ConnectionKey(
            TargetIdentity(invocation.target()), configKey, requestFingerprint(request))
    return if (method.getAnnotation(WebSocket::class.java).shared) {
      connectShared(key, request, options, configKey)
    } else {
      connectFresh(request, options, configKey).also(registry::trackIndependent)
    }
  }

  private fun connectShared(
      key: ConnectionKey,
      request: Request,
      options: Request.Options,
      configKey: String,
  ): CompletableFuture<WebSocketSession> {
    registry.ensureOpen()
    val registryKey = key
    var shouldDial = false
    val shared =
        registry.sessions.compute(registryKey) { _, existing ->
          if (existing != null && isReusable(existing)) {
            existing
          } else {
            shouldDial = true
            CompletableFuture()
          }
        }!!

    if (shouldDial) {
      shared.whenComplete { established, error ->
        if (error != null || established == null) {
          registry.sessions.remove(registryKey, shared)
        } else {
          established.completion.invokeOnCompletion { registry.sessions.remove(registryKey, shared) }
        }
      }
      val dial = connectFresh(request, options, configKey)
      shared.whenComplete { _, _ -> if (shared.isCancelled) dial.cancel(true) }
      dial.whenComplete { established, error ->
        if (error != null) {
          shared.completeExceptionally(error)
        } else {
          shared.complete(established)
        }
      }
    }

    // Cancellation of the suspended connect call cancels an unfinished handshake, matching
    // CoroutineFeign's normal call-cancellation behavior. A later call can establish a new one.
    return shared
  }

  private fun isReusable(session: CompletableFuture<WebSocketSession>): Boolean {
    if (!session.isDone) {
      return true
    }
    if (session.isCompletedExceptionally || session.isCancelled) {
      return false
    }
    return runCatching { session.getNow(null)?.isOpen == true }.getOrDefault(false)
  }

  private fun connectFresh(
      request: Request,
      options: Request.Options,
      configKey: String,
  ): CompletableFuture<WebSocketSession> {
    val session = CompletableFuture<WebSocketSession>()
    val dial =
        SessionDial(session, configKey, request, errorDecoder) { established ->
          ManagedWebSocketSession(established) {
            registry.ensureOpen()
            val independent = connectFresh(request, options, configKey)
            registry.trackIndependent(independent)
            independent.await()
          }
        }
    webSocketClient.connect(request, options).subscribe(dial)
    session.whenComplete { _, _ -> dial.dispose() }
    return session
  }

  private fun requestFingerprint(request: Request): String {
    val canonical = buildString {
      append(request.httpMethod().name)
      append('\n')
      append(request.url())
      request.headers().entries
          .sortedBy { it.key.lowercase(Locale.ROOT) }
          .forEach { (name, values) ->
            append('\n')
            append(name.lowercase(Locale.ROOT))
            values.forEach { value ->
              append(':')
              append(value)
            }
          }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
    return digest.joinToString("") { byte -> "%02x".format(byte) }
  }

  /** The per-request [Request.Options] argument, or the builder default. */
  private fun findOptionsOrDefault(arguments: Array<Any?>?): Request.Options =
      arguments?.firstOrNull { it is Request.Options } as Request.Options? ?: defaultOptions

  private class TargetIdentity(private val target: Target<*>) {
    override fun equals(other: Any?): Boolean =
        other is TargetIdentity && target === other.target

    override fun hashCode(): Int = System.identityHashCode(target)
  }

  private data class ConnectionKey(
      val target: TargetIdentity,
      val configKey: String,
      val requestFingerprint: String,
  )

  /** Bridges one dial to the future the suspend caller awaits and wraps the established session. */
  private class SessionDial(
      private val session: CompletableFuture<WebSocketSession>,
      private val configKey: String,
      private val request: Request,
      private val errorDecoder: ErrorDecoder,
      private val wrap: (WebSocketSession) -> WebSocketSession,
  ) : Subscriber<WebSocketSession> {

    @Volatile private var subscription: Subscription? = null

    override fun onSubscribe(subscription: Subscription) {
      this.subscription = subscription
      subscription.request(1)
    }

    override fun onNext(established: WebSocketSession) {
      session.complete(wrap(established))
    }

    override fun onError(error: Throwable) {
      session.completeExceptionally(mapHandshakeFailure(error))
    }

    override fun onComplete() {
      session.completeExceptionally(
          WebSocketHandshakeException(
              "The WebSocket client completed without delivering a session for $configKey"))
    }

    fun dispose() {
      subscription?.cancel()
    }

    private fun mapHandshakeFailure(error: Throwable): Throwable {
      val statusCode = (error as? WebSocketHandshakeException)?.statusCode ?: return error
      val response =
          Response.builder()
              .status(statusCode)
              .reason(error.message)
              .headers(emptyMap())
              .request(requestWithoutQueryParameters(request))
              .build()
      return errorDecoder.decode(configKey, response)
          ?: FeignException.errorStatus(configKey, response)
    }
  }
}

/** Do not retain query parameters (which commonly contain credentials) in Feign exceptions. */
private fun requestWithoutQueryParameters(request: Request): Request {
  val queryStart = request.url().indexOf('?')
  if (queryStart < 0) return request
  return Request.create(
      request.httpMethod(),
      request.url().substring(0, queryStart),
      request.headers(),
      request.body().orElse(null),
      RequestTemplate().methodMetadata(request.methodMetadata()).feignTarget(request.feignTarget()))
}
