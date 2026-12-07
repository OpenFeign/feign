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
import feign.codec.ErrorDecoder
import feign.interceptor.Invocation
import feign.interceptor.MethodInterceptor
import java.util.concurrent.CompletableFuture
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription

/**
 * Answers [WebSocket] methods with a live [WebSocketSession] dialed through the [WebSocketClient].
 *
 * Each invocation copies the bound request template, runs the [RequestInterceptor]s, applies the
 * target, and dials one connection. A `suspend` method suspends the caller until the upgrade
 * handshake completed, then returns the session; cancelling the calling coroutine while suspended
 * aborts the in-flight handshake. A handshake failure answered with an HTTP status is routed
 * through Feign's [ErrorDecoder]; every other dial failure surfaces as-is. Feign's [feign.Logger],
 * [feign.Retryer] and [feign.RetryPolicy] are not used on this path.
 */
internal class WebSocketMethodInterceptor(
    private val webSocketClient: WebSocketClient,
    private val defaultOptions: Request.Options,
    private val errorDecoder: ErrorDecoder,
    private val requestInterceptors: List<RequestInterceptor>,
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
    val session = CompletableFuture<WebSocketSession>()
    val dial = SessionDial(session, configKey, request, errorDecoder)
    webSocketClient.connect(request, findOptionsOrDefault(invocation.arguments())).subscribe(dial)
    // cancelling the awaiting coroutine cancels this future, which aborts the dial
    session.whenComplete { _, _ -> dial.dispose() }
    return session
  }

  /** The per-request [Request.Options] argument, or the builder default. */
  private fun findOptionsOrDefault(arguments: Array<Any?>?): Request.Options =
      arguments?.firstOrNull { it is Request.Options } as Request.Options? ?: defaultOptions

  /**
   * Bridges one dial to the future the suspend caller awaits, routing handshake failures that
   * carry an HTTP status through Feign's [ErrorDecoder]. [dispose] cancels the subscription,
   * which aborts an in-flight handshake.
   */
  private class SessionDial(
      private val session: CompletableFuture<WebSocketSession>,
      private val configKey: String,
      private val request: Request,
      private val errorDecoder: ErrorDecoder,
  ) : Subscriber<WebSocketSession> {

    @Volatile private var subscription: Subscription? = null

    override fun onSubscribe(subscription: Subscription) {
      this.subscription = subscription
      subscription.request(1)
    }

    override fun onNext(established: WebSocketSession) {
      session.complete(established)
    }

    override fun onError(error: Throwable) {
      session.completeExceptionally(mapHandshakeFailure(error))
    }

    override fun onComplete() {
      // one session per dial; a completed publisher without an element is a transport contract
      // violation and is surfaced as a failed dial instead of hanging the caller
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
              .request(request)
              .build()
      return errorDecoder.decode(configKey, response)
          ?: FeignException.errorStatus(configKey, response)
    }
  }
}
