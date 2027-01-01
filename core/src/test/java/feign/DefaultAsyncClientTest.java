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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DefaultAsyncClientTest {

  private final ExecutorService executor = Executors.newSingleThreadExecutor();

  private final Request request =
      Request.create(
          Request.HttpMethod.GET, "http://localhost:0", Collections.emptyMap(), null, Util.UTF_8);

  @AfterEach
  void stopExecutor() {
    executor.shutdownNow();
  }

  /** Blocking socket reads ignore interrupts, so the client can still return after a cancel. */
  @Test
  void closesTheResponseThatArrivesAfterCancel() throws Exception {
    CountDownLatch clientStarted = new CountDownLatch(1);
    CountDownLatch callerCancelled = new CountDownLatch(1);
    AtomicBoolean bodyClosed = new AtomicBoolean();
    Client ignoresInterrupts =
        (request, options) -> {
          clientStarted.countDown();
          awaitIgnoringInterrupts(callerCancelled);
          return Response.builder()
              .status(200)
              .request(request)
              .body(new CloseTrackingStream(bodyClosed), null)
              .build();
        };

    CompletableFuture<Response> result =
        new DefaultAsyncClient<>(ignoresInterrupts, executor)
            .executeAsync(request, new Request.Options());
    assertThat(clientStarted.await(5, TimeUnit.SECONDS)).isTrue();
    result.cancel(true);
    callerCancelled.countDown();
    executor.shutdown();

    assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    assertThat(bodyClosed).isTrue();
  }

  private static void awaitIgnoringInterrupts(CountDownLatch latch) {
    while (true) {
      try {
        latch.await();
        return;
      } catch (InterruptedException ignored) {
        // keep waiting, as a blocking socket read does
      }
    }
  }

  private static final class CloseTrackingStream extends ByteArrayInputStream {

    private final AtomicBoolean closed;

    private CloseTrackingStream(AtomicBoolean closed) {
      super(new byte[] {1});
      this.closed = closed;
    }

    @Override
    public void close() {
      closed.set(true);
    }
  }
}
