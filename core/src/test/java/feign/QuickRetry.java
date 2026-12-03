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
import java.time.Duration;

final class QuickRetry {

  private QuickRetry() {}

  /** Retries {@link IOException}s and {@link RetryableException}s of any method without waiting. */
  static RetryPolicy newNoBackoffRetryPolicy(int maxAttempts) {
    return RetryPolicy.builder()
        .maxAttempts(maxAttempts)
        .backoff(Duration.ZERO, Duration.ZERO, 1)
        .retryOnException(IOException.class)
        .retryNonIdempotent(true)
        .build();
  }
}
