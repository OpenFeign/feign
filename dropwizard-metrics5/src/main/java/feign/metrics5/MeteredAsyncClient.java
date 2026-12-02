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
package feign.metrics5;

import feign.AsyncClient;
import feign.FeignException;
import feign.Request;
import feign.Request.Options;
import feign.Response;
import io.dropwizard.metrics5.MetricRegistry;
import io.dropwizard.metrics5.Timer;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Warp feign {@link AsyncClient} with metrics. */
public class MeteredAsyncClient extends BaseMeteredClient implements AsyncClient {

  private final AsyncClient asyncClient;

  public MeteredAsyncClient(
      AsyncClient asyncClient, MetricRegistry metricRegistry, MetricSuppliers metricSuppliers) {
    super(metricRegistry, new FeignMetricName(AsyncClient.class), metricSuppliers);
    this.asyncClient = asyncClient;
  }

  public MeteredAsyncClient(
      AsyncClient asyncClient,
      MetricRegistry metricRegistry,
      MetricSuppliers metricSuppliers,
      Map<String, String> customTags) {
    super(metricRegistry, new FeignMetricName(AsyncClient.class, customTags), metricSuppliers);
    this.asyncClient = asyncClient;
  }

  @Override
  public CompletableFuture<Response> executeAsync(Request request, Options options) {
    final Timer.Context timer = createTimer(request);
    return asyncClient
        .executeAsync(request, options)
        .whenComplete(
            (response, th) -> {
              if (th == null) {
                recordSuccess(request, response);
              } else if (th instanceof FeignException) {
                FeignException e = (FeignException) th;
                recordFailure(request, e);
              } else if (th instanceof Exception) {
                Exception e = (Exception) th;
                recordFailure(request, e);
              }
            })
        .whenComplete((response, th) -> timer.close());
  }
}
