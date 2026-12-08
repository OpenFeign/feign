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

import feign.Contract
import feign.MethodMetadata
import java.lang.reflect.Type

/**
 * Rejects invalid [WebSocket] declarations when the proxy is created, before any request is sent.
 *
 * A [WebSocket] method must be a `suspend` function returning [WebSocketSession]: the session is a
 * live, one-of-a-kind exchange that the caller drives with [WebSocketSession.send] and
 * [WebSocketSession.inbound], so neither a buffered return type nor a stream of frames matches it.
 */
internal class WebSocketContract(
    private val delegate: Contract,
    private val webSocketClientConfigured: Boolean,
) : Contract {

  override fun parseAndValidateMetadata(targetType: Class<*>): List<MethodMetadata> {
    rejectSseWebSocketMethods(targetType)
    val metadataList = delegate.parseAndValidateMetadata(targetType)
    rejectDefaultWebSocketMethods(targetType)
    val wsMetadata = metadataList.filter { it.method().isAnnotationPresent(WebSocket::class.java) }
    if (wsMetadata.isEmpty()) {
      return metadataList
    }
    check(webSocketClientConfigured) {
      val wsMethodKeys = wsMetadata.joinToString(", ") { it.configKey() }
      "The interface ${targetType.name} declares @WebSocket method(s) $wsMethodKeys but no " +
          "WebSocket client is configured. Register one on the builder, for example " +
          "CoroutineFeign.builder().webSocketClient(WebClientWebSocketClient()); the buffered " +
          "AsyncClient cannot upgrade connections."
    }
    wsMetadata.forEach { validate(it) }
    return metadataList
  }

  private fun rejectSseWebSocketMethods(targetType: Class<*>) {
    targetType.methods
        .firstOrNull {
          it.isAnnotationPresent(Sse::class.java) && it.isAnnotationPresent(WebSocket::class.java)
        }
        ?.let {
          throw IllegalArgumentException(
              "@Sse and @WebSocket are mutually exclusive: ${targetType.simpleName}#${it.name} " +
                  "carries both annotations.")
        }
  }

  private fun rejectDefaultWebSocketMethods(targetType: Class<*>) {
    targetType.methods
        .firstOrNull { it.isDefault && it.isAnnotationPresent(WebSocket::class.java) }
        ?.let {
          throw IllegalArgumentException(
              "@WebSocket does not support default methods: ${targetType.simpleName}#${it.name}. " +
                  "Annotate abstract methods only.")
        }
  }

  private fun validate(metadata: MethodMetadata) {
    val method = metadata.method()
    val configKey = metadata.configKey()
    check(method.isSuspend) {
      "The @WebSocket method $configKey must be a suspend function: it suspends the caller until " +
          "the upgrade handshake completed and returns the live session."
    }
    val returnType: Type? = method.kotlinMethodReturnType
    if (returnType != WebSocketSession::class.java) {
      throw IllegalArgumentException(
          "The @WebSocket method $configKey must return WebSocketSession, but declares $returnType")
    }
    check(metadata.bodyIndex() == null) {
      "The @WebSocket method $configKey must not carry a request body: the handshake is a GET " +
          "upgrade and only path, query and header parameters are supported. Outbound data goes " +
          "through WebSocketSession.send instead."
    }
  }
}
