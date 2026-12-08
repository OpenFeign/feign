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
package feign.cdi;

import feign.Feign;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.WithAnnotations;
import java.util.LinkedHashSet;
import java.util.Set;

/** Registers a bean for every interface annotated with {@link FeignClient}. */
public class FeignExtension implements Extension {

  private final Set<Class<?>> clients = new LinkedHashSet<>();

  void collect(@Observes @WithAnnotations(FeignClient.class) ProcessAnnotatedType<?> event) {
    Class<?> type = event.getAnnotatedType().getJavaClass();
    if (type.isInterface()) {
      clients.add(type);
    }
  }

  void register(@Observes AfterBeanDiscovery event, BeanManager beanManager) {
    for (Class<?> client : clients) {
      event.addBean(new FeignClientBean(client, beanManager));
    }
  }

  void validate(@Observes AfterDeploymentValidation event, BeanManager beanManager) {
    if (clients.isEmpty()) {
      return;
    }
    Set<Bean<?>> builders = beanManager.getBeans(Feign.Builder.class);
    if (builders.isEmpty()) {
      return;
    }
    Bean<?> builder = beanManager.resolve(builders);
    if (builder.getScope() != Dependent.class) {
      event.addDeploymentProblem(
          new DeploymentException(
              "Feign.Builder "
                  + builder
                  + " must be @Dependent, because each @FeignClient configures its own copy"));
    }
  }
}
