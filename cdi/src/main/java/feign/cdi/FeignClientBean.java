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

import feign.Capability;
import feign.Client;
import feign.Contract;
import feign.Feign;
import feign.InvocationHandlerFactory;
import feign.Logger;
import feign.Request;
import feign.RequestInterceptor;
import feign.ResponseInterceptor;
import feign.RetryPolicy;
import feign.Retryer;
import feign.codec.Decoder;
import feign.codec.Encoder;
import feign.codec.ErrorDecoder;
import feign.interceptor.MethodInterceptor;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.CreationException;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.InjectionPoint;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.function.Consumer;

final class FeignClientBean implements Bean<Object> {

  private static final Request.Options DEFAULT_OPTIONS = new Request.Options();

  private final Class<?> type;
  private final FeignClient config;
  private final Class<? extends Annotation> scope;
  private final BeanManager beanManager;

  FeignClientBean(Class<?> type, BeanManager beanManager) {
    this.type = type;
    this.config = type.getAnnotation(FeignClient.class);
    this.scope = scopeOf(type, beanManager);
    this.beanManager = beanManager;
  }

  static Class<? extends Annotation> scopeOf(Class<?> type, BeanManager beanManager) {
    for (Annotation annotation : type.getAnnotations()) {
      Class<? extends Annotation> annotationType = annotation.annotationType();
      if (beanManager.isScope(annotationType)) {
        return annotationType;
      }
    }
    return Dependent.class;
  }

  @Override
  public Object create(CreationalContext<Object> context) {
    Feign.Builder builder =
        beanManager.getBeans(Feign.Builder.class).isEmpty()
            ? Feign.builder()
            : lookup(Feign.Builder.class, context);
    configure(builder, context);
    return builder.target(type, config.url());
  }

  @SuppressWarnings("deprecation")
  private void configure(Feign.Builder builder, CreationalContext<Object> context) {
    set(config.client(), Client.class, context, builder::client);
    set(config.contract(), Contract.class, context, builder::contract);
    set(config.encoder(), Encoder.class, context, builder::encoder);
    set(config.decoder(), Decoder.class, context, builder::decoder);
    set(config.errorDecoder(), ErrorDecoder.class, context, builder::errorDecoder);
    set(config.logger(), Logger.class, context, builder::logger);
    set(
        config.invocationHandlerFactory(),
        InvocationHandlerFactory.class,
        context,
        builder::invocationHandlerFactory);
    set(config.retryer(), Retryer.class, context, builder::retryer);
    set(config.retryPolicy(), RetryPolicy.class, context, builder::retryPolicy);
    for (Class<? extends RequestInterceptor> interceptor : config.requestInterceptors()) {
      builder.requestInterceptor(lookup(interceptor, context));
    }
    for (Class<? extends ResponseInterceptor> interceptor : config.responseInterceptors()) {
      builder.responseInterceptor(lookup(interceptor, context));
    }
    for (Class<? extends MethodInterceptor> interceptor : config.methodInterceptors()) {
      builder.methodInterceptor(lookup(interceptor, context));
    }
    for (Class<? extends Capability> capability : config.capabilities()) {
      builder.addCapability(lookup(capability, context));
    }
    if (config.logLevel() != Logger.Level.NONE) {
      builder.logLevel(config.logLevel());
    }
    if (config.dismiss404()) {
      builder.dismiss404();
    }
    if (config.connectTimeoutMillis() >= 0
        || config.readTimeoutMillis() >= 0
        || !config.followRedirects()) {
      builder.options(
          new Request.Options(
              timeout(config.connectTimeoutMillis(), DEFAULT_OPTIONS.connectTimeoutMillis()),
              timeout(config.readTimeoutMillis(), DEFAULT_OPTIONS.readTimeoutMillis()),
              config.followRedirects()));
    }
  }

  private static Duration timeout(long millis, long fallbackMillis) {
    return Duration.ofMillis(millis < 0 ? fallbackMillis : millis);
  }

  private <T> void set(
      Class<? extends T> configured,
      Class<T> unset,
      CreationalContext<Object> context,
      Consumer<T> setter) {
    if (configured != unset) {
      setter.accept(lookup(configured, context));
    }
  }

  private <T> T lookup(Class<T> component, CreationalContext<Object> context) {
    Set<Bean<?>> beans = beanManager.getBeans(component);
    if (beans.isEmpty()) {
      return instantiate(component);
    }
    Bean<?> bean = beanManager.resolve(beans);
    return component.cast(beanManager.getReference(bean, component, context));
  }

  private static <T> T instantiate(Class<T> component) {
    try {
      return component.getDeclaredConstructor().newInstance();
    } catch (ReflectiveOperationException e) {
      throw new CreationException(
          component.getName() + " is neither a CDI bean nor has a no-argument constructor", e);
    }
  }

  @Override
  public void destroy(Object instance, CreationalContext<Object> context) {
    context.release();
  }

  @Override
  public Class<?> getBeanClass() {
    return type;
  }

  @Override
  public Set<InjectionPoint> getInjectionPoints() {
    return Collections.emptySet();
  }

  @Override
  public Set<Type> getTypes() {
    return Set.of(type, Object.class);
  }

  @Override
  public Set<Annotation> getQualifiers() {
    return Set.of(Default.Literal.INSTANCE, Any.Literal.INSTANCE);
  }

  @Override
  public Class<? extends Annotation> getScope() {
    return scope;
  }

  @Override
  public String getName() {
    return null;
  }

  @Override
  public Set<Class<? extends Annotation>> getStereotypes() {
    return Set.of(FeignClient.class);
  }

  @Override
  public boolean isAlternative() {
    return false;
  }

  @Override
  public String toString() {
    return "FeignClientBean[" + type.getName() + "]";
  }
}
