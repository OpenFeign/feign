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
package feign.spring.bean.clients;

import feign.Capability;
import feign.Client;
import feign.Request;
import feign.RequestLine;
import feign.Response;
import feign.RetryContext;
import feign.RetryPolicy;
import feign.core.DefaultClient;
import feign.spring.bean.FeignInterface;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

@FeignInterface(
    url = "${greeting.url}",
    client = ConfiguredApi.RecordingClient.class,
    capabilities = ConfiguredApi.CountingCapability.class,
    retryPolicy = ConfiguredApi.RetryOn503.class,
    dismiss404 = true,
    connectTimeoutMillis = 1234,
    readTimeoutMillis = 5678,
    followRedirects = false)
public interface ConfiguredApi {

  @RequestLine("GET /")
  String get();

  class RecordingClient implements Client {
    private final Client delegate = new DefaultClient(null, null);
    private volatile Request.Options options;

    public Request.Options lastOptions() {
      return options;
    }

    @Override
    public Response execute(Request request, Request.Options options) throws IOException {
      this.options = options;
      return delegate.execute(request, options);
    }
  }

  class CountingCapability implements Capability {
    private final AtomicInteger enrichedClients = new AtomicInteger();

    public int enrichedClients() {
      return enrichedClients.get();
    }

    @Override
    public Client enrich(Client client) {
      enrichedClients.incrementAndGet();
      return client;
    }
  }

  class RetryOn503 implements RetryPolicy {
    private final RetryPolicy delegate =
        RetryPolicy.builder()
            .maxAttempts(2)
            .backoff(Duration.ofMillis(1), Duration.ofMillis(1), 1)
            .retryOnStatus(503)
            .build();

    @Override
    public Optional<Duration> findRetryDelay(RetryContext context) {
      return delegate.findRetryDelay(context);
    }
  }
}
