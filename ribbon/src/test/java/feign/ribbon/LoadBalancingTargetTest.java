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
package feign.ribbon;

import static com.netflix.config.ConfigurationManager.getConfigInstance;
import static org.assertj.core.api.Assertions.assertThat;

import feign.Feign;
import feign.RequestLine;
import java.io.IOException;
import java.net.URL;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class LoadBalancingTargetTest {

  public final MockWebServer server1 = new MockWebServer();
  public final MockWebServer server2 = new MockWebServer();

  @BeforeEach
  void setUp() throws IOException {
    server1.start();
    server2.start();
  }

  static String hostAndPort(URL url) {
    // our build slaves have underscores in their hostnames which aren't permitted by ribbon
    return "localhost:" + url.getPort();
  }

  @Test
  void loadBalancingDefaultPolicyRoundRobin() throws Exception {
    String name = "LoadBalancingTargetTest-loadBalancingDefaultPolicyRoundRobin";
    String serverListKey = name + ".ribbon.listOfServers";

    server1.enqueue(new MockResponse.Builder().body("success!").build());
    server2.enqueue(new MockResponse.Builder().body("success!").build());

    getConfigInstance()
        .setProperty(
            serverListKey,
            hostAndPort(server1.url("").url()) + "," + hostAndPort(server2.url("").url()));

    try {
      LoadBalancingTarget<TestInterface> target =
          LoadBalancingTarget.create(TestInterface.class, "http://" + name);
      TestInterface api = Feign.builder().target(target);

      api.post();
      api.post();

      assertThat(server1.getRequestCount()).isOne();
      assertThat(server2.getRequestCount()).isOne();
      // TODO: verify ribbon stats match
      // assertEquals(target.lb().getLoadBalancerStats().getSingleServerStat())
    } finally {
      getConfigInstance().clearProperty(serverListKey);
    }
  }

  @Test
  void loadBalancingTargetPath() throws Exception {
    String name = "LoadBalancingTargetTest-loadBalancingTargetPath";
    String serverListKey = name + ".ribbon.listOfServers";

    server1.enqueue(new MockResponse.Builder().body("success!").build());

    getConfigInstance().setProperty(serverListKey, hostAndPort(server1.url("").url()));

    try {
      LoadBalancingTarget<TestInterface> target =
          LoadBalancingTarget.create(TestInterface.class, "http://" + name + "/context-path");
      TestInterface api = Feign.builder().target(target);

      api.get();

      assertThat(target.url()).isEqualTo("http:///context-path");
      assertThat(server1.takeRequest().getTarget()).isEqualTo("/context-path/servers");
    } finally {
      getConfigInstance().clearProperty(serverListKey);
    }
  }

  interface TestInterface {

    @RequestLine("POST /")
    void post();

    @RequestLine("GET /servers")
    void get();
  }

  @AfterEach
  void afterEachTest() throws IOException {
    server1.close();
    server2.close();
  }
}
