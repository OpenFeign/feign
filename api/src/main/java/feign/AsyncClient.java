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

import feign.Request.Options;
import java.util.concurrent.CompletableFuture;

/**
 * Submits HTTP {@link Request requests} asynchronously. Use it with {@link
 * Feign.Builder#asyncClient(AsyncClient)}. State shared across requests, such as cookies, belongs
 * to the client implementation.
 */
@Experimental
public interface AsyncClient {

  /**
   * Executes the request asynchronously. Calling {@link CompletableFuture#cancel(boolean)} on the
   * result may cause the execution to be cancelled / aborted, but this is not guaranteed.
   *
   * @param request safe to replay
   * @param options options to apply to this request
   * @return a {@link CompletableFuture} to be completed with the response, or completed
   *     exceptionally otherwise, for example with an {@link java.io.IOException} on a network error
   *     connecting to {@link Request#url()}.
   */
  CompletableFuture<Response> executeAsync(Request request, Options options);

  /** Runs a blocking {@link Client} on the calling thread. */
  class Pseudo implements AsyncClient {

    private final Client client;

    public Pseudo(Client client) {
      this.client = client;
    }

    @Override
    public CompletableFuture<Response> executeAsync(Request request, Options options) {
      final CompletableFuture<Response> responseFuture = new CompletableFuture<>();
      try {
        responseFuture.complete(client.execute(request, options));
      } catch (final Exception e) {
        responseFuture.completeExceptionally(e);
      }

      return responseFuture;
    }
  }
}
