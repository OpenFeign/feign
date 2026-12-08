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

import feign.Contract;
import feign.Feign;
import feign.spring.SpringContract;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/** Backs off when Spring Cloud OpenFeign is on the classpath, so the two never compete. */
@AutoConfiguration
@ConditionalOnMissingClass("org.springframework.cloud.openfeign.FeignClientsRegistrar")
public class FeignInterfaceAutoConfiguration {

  @Bean
  @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
  @ConditionalOnMissingBean
  Feign.Builder feignBuilder(ObjectProvider<Contract> contract) {
    Feign.Builder builder = Feign.builder();
    contract.ifAvailable(builder::contract);
    return builder;
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(name = "feign.spring.SpringContract")
  static class SpringContractConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Contract springContract() {
      return new SpringContract();
    }
  }
}
