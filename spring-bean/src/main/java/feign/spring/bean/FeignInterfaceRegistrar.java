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

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.ResourceLoaderAware;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;

class FeignInterfaceRegistrar
    implements ImportBeanDefinitionRegistrar, EnvironmentAware, ResourceLoaderAware {

  private Environment environment;
  private ResourceLoader resourceLoader;

  @Override
  public void setEnvironment(Environment environment) {
    this.environment = environment;
  }

  @Override
  public void setResourceLoader(ResourceLoader resourceLoader) {
    this.resourceLoader = resourceLoader;
  }

  @Override
  public void registerBeanDefinitions(
      AnnotationMetadata importingClass, BeanDefinitionRegistry registry) {
    ClassPathScanningCandidateComponentProvider scanner = scanner();
    for (String basePackage : basePackages(importingClass)) {
      for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
        register(candidate, registry);
      }
    }
  }

  private void register(BeanDefinition candidate, BeanDefinitionRegistry registry) {
    AnnotationMetadata metadata = ((AnnotatedBeanDefinition) candidate).getMetadata();
    if (metadata.isAnnotated(Controller.class.getName())) {
      throw new IllegalStateException(
          "@FeignInterface "
              + metadata.getClassName()
              + " must not be a @Controller, because the client would serve its mappings");
    }
    Class<?> type =
        ClassUtils.resolveClassName(metadata.getClassName(), resourceLoader.getClassLoader());
    RootBeanDefinition definition = new RootBeanDefinition(FeignInterfaceFactoryBean.class);
    definition.getConstructorArgumentValues().addGenericArgumentValue(type);
    definition.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, type);
    registry.registerBeanDefinition(type.getName(), definition);
  }

  private ClassPathScanningCandidateComponentProvider scanner() {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false, environment) {
          @Override
          protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
            return definition.getMetadata().isInterface()
                && definition.getMetadata().isIndependent();
          }
        };
    scanner.setResourceLoader(resourceLoader);
    scanner.addIncludeFilter(new AnnotationTypeFilter(FeignInterface.class));
    return scanner;
  }

  private static Set<String> basePackages(AnnotationMetadata importingClass) {
    Map<String, Object> attributes =
        importingClass.getAnnotationAttributes(EnableFeignInterfaces.class.getName());
    Set<String> packages = new LinkedHashSet<>();
    for (String basePackage : (String[]) attributes.get("basePackages")) {
      packages.add(basePackage);
    }
    for (Class<?> basePackageClass : (Class<?>[]) attributes.get("basePackageClasses")) {
      packages.add(ClassUtils.getPackageName(basePackageClass));
    }
    if (packages.isEmpty()) {
      packages.add(ClassUtils.getPackageName(importingClass.getClassName()));
    }
    return packages;
  }
}
