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

import static feign.Util.ensureClosed;

import feign.Request.Options;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Runs a blocking {@link Client} on an {@link ExecutorService}. */
@Experimental
public class DefaultAsyncClient<C> implements AsyncClient<C> {

  private final Client client;
  private final ExecutorService executorService;

  public DefaultAsyncClient(Client client, ExecutorService executorService) {
    this.client = client;
    this.executorService = executorService;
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
    final Future<?> future =
        executorService.submit(() -> {
          try {
            final Response response = client.execute(request, options);
            if (!result.complete(response)) {
              // cancelled while the client was blocked: nobody else closes this response
              ensureClosed(response);
            }
          } catch (final Throwable throwable) {
            result.completeExceptionally(throwable);
          }
        });
    result.whenComplete((response, throwable) -> {
      if (result.isCancelled()) {
        future.cancel(true);
      }
    });
    return result;
  }
}
