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
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a Feign interface that {@link EnableFeignInterfaces} registers as a Spring bean. Every
 * attribute left at its default keeps what the base {@link Feign.Builder} has, which is either
 * {@code Feign.builder()} or the prototype-scoped {@link Feign.Builder} bean of the context. A
 * class you name is the context's bean of that type, or a new instance created by the context if
 * there is none.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface FeignInterface {

  /** Supports {@code ${...}} placeholders, resolved against the {@code Environment}. */
  String url();

  Class<? extends Client> client() default Client.class;

  Class<? extends Contract> contract() default Contract.class;

  Class<? extends Encoder> encoder() default Encoder.class;

  Class<? extends Decoder> decoder() default Decoder.class;

  Class<? extends ErrorDecoder> errorDecoder() default ErrorDecoder.class;

  Class<? extends Logger> logger() default Logger.class;

  Logger.Level logLevel() default Logger.Level.NONE;

  Class<? extends InvocationHandlerFactory> invocationHandlerFactory() default
      InvocationHandlerFactory.class;

  Class<? extends RequestInterceptor>[] requestInterceptors() default {};

  Class<? extends ResponseInterceptor>[] responseInterceptors() default {};

  Class<? extends MethodInterceptor>[] methodInterceptors() default {};

  Class<? extends Capability>[] capabilities() default {};

  /** Once set, Feign ignores {@link #retryer()}. */
  Class<? extends RetryPolicy> retryPolicy() default RetryPolicy.class;

  /**
   * @deprecated removed in Feign 14; use {@link #retryPolicy()}.
   */
  @Deprecated
  Class<? extends Retryer> retryer() default Retryer.class;

  boolean dismiss404() default false;

  /**
   * Setting any of the three {@link Request.Options} attributes replaces the builder's options. A
   * negative timeout then means Feign's default: 10 seconds to connect, 60 seconds to read.
   */
  long connectTimeoutMillis() default -1;

  long readTimeoutMillis() default -1;

  boolean followRedirects() default true;
}
