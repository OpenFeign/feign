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

import feign.spring.bean.mapped.MappedApi;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class HandlerMappingTest {

  @Configuration(proxyBeanMethods = false)
  @EnableWebMvc
  @EnableFeignInterfaces(basePackageClasses = MappedApi.class)
  static class WebConfiguration {}

  @RestController
  static class RealController {
    @GetMapping("/real")
    String real() {
      return "real";
    }
  }

  @Test
  void feignInterfaceWithRequestMappingIsNotAHandler() {
    try (AnnotationConfigWebApplicationContext context =
        new AnnotationConfigWebApplicationContext()) {
      context.setServletContext(new MockServletContext());
      context.register(WebConfiguration.class, RealController.class);
      context.refresh();

      assertThat(context.getBean(MappedApi.class)).isNotNull();
      assertThat(context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods().values())
          .extracting(handler -> handler.getBeanType().getName())
          .containsExactly(RealController.class.getName());
    }
  }
}
