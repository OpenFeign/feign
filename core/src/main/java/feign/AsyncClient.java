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
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * Submits HTTP {@link Request requests} asynchronously, with an optional context. Use it with
 * {@link Feign.Builder#asyncClient(AsyncClient)}.
 *
 * @param <C> request context type. It is removed in Feign 14, where clients keep their own state.
 */
@Experimental
public interface AsyncClient<C> {

  /**
   * Executes the request asynchronously. Calling {@link CompletableFuture#cancel(boolean)} on the
   * result may cause the execution to be cancelled / aborted, but this is not guaranteed.
   *
   * @param request safe to replay
   * @param options options to apply to this request
   * @param requestContext - the optional context, for example for storing session cookies. The
   *     client should update this appropriately based on the received response before completing
   *     the result.
   * @return a {@link CompletableFuture} to be completed with the response, or completed
   *     exceptionally otherwise, for example with an {@link java.io.IOException} on a network error
   *     connecting to {@link Request#url()}.
   * @deprecated renamed to {@link #executeAsync(Request, Options)} without the context in Feign 14.
   *     Implement {@code executeAsync} and keep this as a delegating method until then.
   */
  @Deprecated
  CompletableFuture<Response> execute(Request request, Options options, Optional<C> requestContext);

  /**
   * Executes the request asynchronously, without a request context. This is the {@link AsyncClient}
   * method in Feign 14. Until then Feign calls {@link #execute(Request, Options, Optional)}, which
   * this method delegates to by default.
   *
   * @param request safe to replay
   * @param options options to apply to this request
   * @return a {@link CompletableFuture} to be completed with the response, or completed
   *     exceptionally otherwise
   */
  default CompletableFuture<Response> executeAsync(Request request, Options options) {
    return execute(request, options, Optional.empty());
  }

  /**
   * @deprecated use {@link DefaultAsyncClient} instead.
   */
  @Deprecated
  class Default<C> extends DefaultAsyncClient<C> {

    public Default(Client client, ExecutorService executorService) {
      super(client, executorService);
    }
  }

  /**
   * A synchronous implementation of {@link AsyncClient}
   *
   * @param <C> - unused context; synchronous clients handle context internally. The type parameter
   *     is removed in Feign 14.
   */
  class Pseudo<C> implements AsyncClient<C> {

    private final Client client;

    public Pseudo(Client client) {
      this.client = client;
    }

    @Deprecated
    @Override
    public CompletableFuture<Response> execute(
        Request request, Options options, Optional<C> requestContext) {
      return executeAsync(request, options);
    }

    @Override
    public CompletableFuture<Response> executeAsync(Request request, Options options) {
      final CompletableFuture<Response> result = new CompletableFuture<>();
      try {
        result.complete(client.execute(request, options));
      } catch (final Exception e) {
        result.completeExceptionally(e);
      }

      return result;
    }
  }
}
