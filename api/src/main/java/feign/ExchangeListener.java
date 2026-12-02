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
package feign;

import java.io.IOException;

/**
 * Receives the HTTP events of each Feign invocation. Every method is a no-op by default, so an
 * implementation, such as a metrics or tracing listener, only overrides the events it needs. Feign
 * calls these methods unconditionally.
 *
 * <p>Register one with {@link BaseBuilder#exchangeListener(ExchangeListener)}. The builder's {@link
 * Logger} takes part through {@link Logger#listenerAt(Logger.Level)}.
 */
public interface ExchangeListener {

  /**
   * Called before the request is handed to the {@link Client}.
   *
   * @param configKey value of {@link Feign#configKey(Class, java.lang.reflect.Method)}
   * @param request the request about to be sent
   */
  default void onRequest(String configKey, Request request) {}

  /**
   * Called when a response is received, before it is decoded. Implementations must not consume the
   * body eagerly: streaming return types such as {@link java.io.InputStream} rely on it being read
   * lazily. To observe the body, return a response whose body wraps the original one.
   *
   * @param configKey value of {@link Feign#configKey(Class, java.lang.reflect.Method)}
   * @param response the response received
   * @param elapsedTime milliseconds between sending the request and receiving the response
   * @return the response to decode, usually {@code response} itself
   */
  default Response onResponse(String configKey, Response response, long elapsedTime)
      throws IOException {
    return response;
  }

  /**
   * Called before a failed invocation is retried.
   *
   * @param configKey value of {@link Feign#configKey(Class, java.lang.reflect.Method)}
   */
  default void onRetry(String configKey) {}

  /**
   * Called when sending the request or reading the response fails with an {@link IOException}.
   *
   * @param configKey value of {@link Feign#configKey(Class, java.lang.reflect.Method)}
   * @param e the failure
   * @param elapsedTime milliseconds since the request was sent
   */
  default void onIOException(String configKey, IOException e, long elapsedTime) {}
}
