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
import java.time.Duration;
import java.util.function.Consumer;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

class FeignInterfaceFactoryBean<T> implements FactoryBean<T>, BeanFactoryAware, EnvironmentAware {

  private static final Request.Options DEFAULT_OPTIONS = new Request.Options();

  private final Class<T> type;
  private final FeignInterface config;
  private ConfigurableListableBeanFactory beanFactory;
  private Environment environment;

  FeignInterfaceFactoryBean(Class<T> type) {
    this.type = type;
    this.config = type.getAnnotation(FeignInterface.class);
  }

  @Override
  public void setBeanFactory(BeanFactory beanFactory) {
    this.beanFactory = (ConfigurableListableBeanFactory) beanFactory;
  }

  @Override
  public void setEnvironment(Environment environment) {
    this.environment = environment;
  }

  @Override
  public T getObject() {
    Feign.Builder builder = baseBuilder();
    configure(builder);
    return builder.target(type, environment.resolveRequiredPlaceholders(config.url()));
  }

  @Override
  public Class<T> getObjectType() {
    return type;
  }

  private Feign.Builder baseBuilder() {
    String[] names = beanFactory.getBeanNamesForType(Feign.Builder.class);
    if (names.length == 0) {
      return Feign.builder();
    }
    for (String name : names) {
      if (!beanFactory.isPrototype(name)) {
        throw new IllegalStateException(
            "Feign.Builder bean '"
                + name
                + "' must be prototype-scoped, because each @FeignInterface configures its own"
                + " copy");
      }
    }
    return beanFactory.getBean(Feign.Builder.class);
  }

  @SuppressWarnings("deprecation")
  private void configure(Feign.Builder builder) {
    set(config.client(), Client.class, builder::client);
    set(config.contract(), Contract.class, builder::contract);
    set(config.encoder(), Encoder.class, builder::encoder);
    set(config.decoder(), Decoder.class, builder::decoder);
    set(config.errorDecoder(), ErrorDecoder.class, builder::errorDecoder);
    set(config.logger(), Logger.class, builder::logger);
    set(
        config.invocationHandlerFactory(),
        InvocationHandlerFactory.class,
        builder::invocationHandlerFactory);
    set(config.retryer(), Retryer.class, builder::retryer);
    set(config.retryPolicy(), RetryPolicy.class, builder::retryPolicy);
    for (Class<? extends RequestInterceptor> interceptor : config.requestInterceptors()) {
      builder.requestInterceptor(lookup(interceptor));
    }
    for (Class<? extends ResponseInterceptor> interceptor : config.responseInterceptors()) {
      builder.responseInterceptor(lookup(interceptor));
    }
    for (Class<? extends MethodInterceptor> interceptor : config.methodInterceptors()) {
      builder.methodInterceptor(lookup(interceptor));
    }
    for (Class<? extends Capability> capability : config.capabilities()) {
      builder.addCapability(lookup(capability));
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

  private <C> void set(Class<? extends C> configured, Class<C> unset, Consumer<C> setter) {
    if (configured != unset) {
      setter.accept(lookup(configured));
    }
  }

  private <C> C lookup(Class<C> component) {
    return beanFactory
        .getBeanProvider(component)
        .getIfAvailable(() -> beanFactory.createBean(component));
  }
}
