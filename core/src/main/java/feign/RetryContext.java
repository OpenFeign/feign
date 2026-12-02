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

import java.time.Duration;
import java.util.Optional;

/**
 * What a {@link RetryPolicy} knows about a failed attempt. A new context is created for every
 * failed attempt, so a policy never has to keep state of its own.
 *
 * @since 13.20
 */
public interface RetryContext {

  /** The number of the attempt that just failed, starting at {@code 1}. */
  int attempt();

  /** The request sent by the failed attempt. */
  Request request();

  /**
   * The response received by the failed attempt, if the server answered. Its status and headers can
   * be inspected; its body has already been handed to the {@link feign.codec.ErrorDecoder} and must
   * not be read.
   */
  Optional<Response> response();

  /**
   * Why the attempt failed: the {@link java.io.IOException} raised by the {@link Client}, or the
   * exception raised while handling the response, typically the one returned by the {@link
   * feign.codec.ErrorDecoder}.
   */
  Throwable failure();

  /** The method being invoked. */
  MethodMetadata methodMetadata();

  /** Time elapsed since the first attempt started. */
  Duration elapsedSinceFirstAttempt();
}
