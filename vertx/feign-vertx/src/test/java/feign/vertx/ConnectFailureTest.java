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
package feign.vertx;

import static org.assertj.core.api.Assertions.assertThat;

import feign.RetryableException;
import feign.Retryer;
import feign.VertxFeign;
import feign.vertx.testcase.IcecreamServiceApi;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.dns.AddressResolverOptions;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import java.net.UnknownHostException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class ConnectFailureTest {
  private Vertx vertx;

  @BeforeEach
  void createVertxWithoutDnsServer() {
    // nothing answers on this address, so lookups fail without leaving the machine
    AddressResolverOptions resolver =
        new AddressResolverOptions().addServer("127.0.0.1:1").setMaxQueries(1).setQueryTimeout(200);
    vertx = Vertx.vertx(new VertxOptions().setAddressResolverOptions(resolver));
  }

  @AfterEach
  void closeVertx(VertxTestContext testContext) {
    vertx.close().onComplete(testContext.succeedingThenComplete());
  }

  @Test
  void unknownHostIsRetryable(VertxTestContext testContext) {
    VertxFeign.builder()
        .webClient(WebClient.create(vertx))
        .retryer(Retryer.NEVER_RETRY)
        .target(IcecreamServiceApi.class, "http://unknown.invalid")
        .getAvailableFlavors()
        .onComplete(
            testContext.failing(failure ->
                testContext.verify(() -> {
                  assertThat(failure)
                      .isInstanceOf(RetryableException.class)
                      .hasCauseInstanceOf(UnknownHostException.class);
                  testContext.completeNow();
                })));
  }
}
