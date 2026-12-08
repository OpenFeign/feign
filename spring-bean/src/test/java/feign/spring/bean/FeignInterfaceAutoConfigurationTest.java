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
package feign.spring.bean;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Contract;
import feign.Feign;
import feign.core.DefaultContract;
import feign.spring.SpringContract;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.ClassUtils;

class FeignInterfaceAutoConfigurationTest {

  private static final String SPRING_CLOUD_OPENFEIGN = "org.springframework.cloud.openfeign.";

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(FeignInterfaceAutoConfiguration.class));

  @Test
  void providesPrototypeBuilderAndSpringContract() {
    runner
        .withClassLoader(new FilteredClassLoader(name -> name.startsWith(SPRING_CLOUD_OPENFEIGN)))
        .run(context -> {
          assertThat(context).hasSingleBean(Contract.class);
          assertThat(context.getBean(Contract.class)).isInstanceOf(SpringContract.class);
          assertThat(context.getBeanFactory().isPrototype("feignBuilder")).isTrue();
          assertThat(context.getBean(Feign.Builder.class))
              .isNotSameAs(context.getBean(Feign.Builder.class));
        });
  }

  @Test
  void keepsApplicationContract() {
    runner
        .withClassLoader(new FilteredClassLoader(name -> name.startsWith(SPRING_CLOUD_OPENFEIGN)))
        .withBean(Contract.class, DefaultContract::new)
        .run(context ->
            assertThat(context.getBean(Contract.class)).isInstanceOf(DefaultContract.class));
  }

  @Test
  void skipsSpringContractWithoutFeignSpring() {
    runner
        .withClassLoader(
            new FilteredClassLoader(name ->
                name.startsWith(SPRING_CLOUD_OPENFEIGN)
                    || name.equals(SpringContract.class.getName())))
        .run(context -> {
          assertThat(context).hasBean("feignBuilder");
          assertThat(context).doesNotHaveBean(Contract.class);
        });
  }

  @Test
  void backsOffForSpringCloudOpenFeign() {
    assertThat(ClassUtils.isPresent(SPRING_CLOUD_OPENFEIGN + "FeignClientsRegistrar", null))
        .isTrue();
    runner.run(context -> assertThat(context).doesNotHaveBean(Feign.Builder.class));
  }
}
