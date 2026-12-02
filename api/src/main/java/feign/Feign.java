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
package feign;

import feign.InvocationHandlerFactory.MethodHandler;
import feign.Request.Options;
import feign.Target.HardCodedTarget;
import feign.codec.Decoder;
import feign.codec.Encoder;
import feign.codec.ErrorDecoder;
import feign.interceptor.MethodInterceptor;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Feign's purpose is to ease development against http apis that feign restfulness. <br>
 * In implementation, Feign is a {@link Feign#newInstance factory} for generating {@link Target
 * targeted} http apis.
 */
public abstract class Feign {

  public static Builder builder() {
    return new Builder();
  }

  /**
   * Configuration keys are formatted as unresolved <a href=
   * "http://docs.oracle.com/javase/6/docs/jdk/api/javadoc/doclet/com/sun/javadoc/SeeTag.html" >see
   * tags</a>. This method exposes that format, in case you need to create the same value as {@link
   * MethodMetadata#configKey()} for correlation purposes.
   *
   * <p>Here are some sample encodings:
   *
   * <pre>
   * <ul>
   *   <li>{@code
   * Route53
   * }: would match a class {@code
   * route53.Route53
   * }</li>
   *   <li>{@code Route53#list()}: would match a method {@code route53.Route53#list()}</li>
   *   <li>{@code Route53#listAt(Marker)}: would match a method {@code
   * route53.Route53#listAt(Marker)}</li>
   *   <li>{@code Route53#listByNameAndType(String, String)}: would match a method {@code
   * route53.Route53#listAt(String, String)}</li>
   * </ul>
   * </pre>
   *
   * Note that there is no whitespace expected in a key!
   *
   * @param targetType {@link feign.Target#type() type} of the Feign interface.
   * @param method invoked method, present on {@code type} or its super.
   * @see MethodMetadata#configKey()
   */
  public static String configKey(Class targetType, Method method) {
    StringBuilder builder = new StringBuilder();
    builder.append(targetType.getSimpleName());
    builder.append('#').append(method.getName()).append('(');
    for (Type param : method.getGenericParameterTypes()) {
      param = Types.resolve(targetType, targetType, param);
      builder.append(Types.getRawType(param).getSimpleName()).append(',');
    }
    if (method.getParameterTypes().length > 0) {
      builder.deleteCharAt(builder.length() - 1);
    }
    return builder.append(')').toString();
  }

  /**
   * @deprecated use {@link #configKey(Class, Method)} instead.
   */
  @Deprecated
  public static String configKey(Method method) {
    return configKey(method.getDeclaringClass(), method);
  }

  /**
   * Returns a new instance of an HTTP API, defined by annotations in the {@link Feign Contract},
   * for the specified {@code target}. You should cache this result.
   */
  public abstract <T> T newInstance(Target<T> target);

  public static class Builder extends BaseBuilder<Builder, Feign> {

    private Client client = ServiceLoaderUtils.defaults().client();
    private boolean clientConfigured;
    private AsyncClient asyncClient;
    private MethodInfoResolver methodInfoResolver = MethodInfo::new;

    @Override
    public Builder logLevel(Logger.Level logLevel) {
      return super.logLevel(logLevel);
    }

    @Override
    public Builder contract(Contract contract) {
      return super.contract(contract);
    }

    public Builder client(Client client) {
      this.client = client;
      this.clientConfigured = true;

      return this;
    }

    /**
     * Executes methods returning {@link CompletableFuture} with the given {@link AsyncClient},
     * without blocking the caller. The response is decoded into the future's type argument. Without
     * an async client, such methods are blocking: the {@link Decoder} receives the whole {@code
     * CompletableFuture} type.
     *
     * <p>Other methods keep using the {@link #client(Client) blocking client} when one is set;
     * otherwise they also go through the async client and wait for its result. {@link
     * AsyncClient.Pseudo} and {@link DefaultAsyncClient} adapt a blocking {@link Client}, on the
     * calling thread or on an executor respectively.
     */
    public Builder asyncClient(AsyncClient asyncClient) {
      this.asyncClient = asyncClient;
      return this;
    }

    /**
     * Decides which methods are asynchronous and the type their response is decoded into. Only used
     * with an {@link #asyncClient(AsyncClient) async client}. Defaults to methods returning {@link
     * CompletableFuture}; {@code feign-kotlin} adds {@code suspend} functions.
     */
    @Experimental
    public Builder methodInfoResolver(MethodInfoResolver methodInfoResolver) {
      this.methodInfoResolver = methodInfoResolver;
      return this;
    }

    @Override
    public Builder retryPolicy(RetryPolicy retryPolicy) {
      return super.retryPolicy(retryPolicy);
    }

    @Override
    public Builder logger(Logger logger) {
      return super.logger(logger);
    }

    @Override
    public Builder encoder(Encoder encoder) {
      return super.encoder(encoder);
    }

    @Override
    public Builder decoder(Decoder decoder) {
      return super.decoder(decoder);
    }

    @Override
    public Builder queryMapEncoder(QueryMapEncoder queryMapEncoder) {
      return super.queryMapEncoder(queryMapEncoder);
    }

    @Override
    public Builder mapAndDecode(ResponseMapper mapper, Decoder decoder) {
      return super.mapAndDecode(mapper, decoder);
    }

    @Deprecated
    @Override
    public Builder decode404() {
      return super.decode404();
    }

    @Override
    public Builder errorDecoder(ErrorDecoder errorDecoder) {
      return super.errorDecoder(errorDecoder);
    }

    @Override
    public Builder options(Options options) {
      return super.options(options);
    }

    @Override
    public Builder requestInterceptor(RequestInterceptor requestInterceptor) {
      return super.requestInterceptor(requestInterceptor);
    }

    @Override
    public Builder requestInterceptors(Iterable<RequestInterceptor> requestInterceptors) {
      return super.requestInterceptors(requestInterceptors);
    }

    @Override
    public Builder methodInterceptor(MethodInterceptor methodInterceptor) {
      return super.methodInterceptor(methodInterceptor);
    }

    @Override
    public Builder methodInterceptors(Iterable<MethodInterceptor> methodInterceptors) {
      return super.methodInterceptors(methodInterceptors);
    }

    @Override
    public Builder invocationHandlerFactory(InvocationHandlerFactory invocationHandlerFactory) {
      return super.invocationHandlerFactory(invocationHandlerFactory);
    }

    @Override
    public Builder doNotCloseAfterDecode() {
      return super.doNotCloseAfterDecode();
    }

    @Override
    public Builder decodeVoid() {
      return super.decodeVoid();
    }

    @Override
    public Builder addCapability(Capability capability) {
      return super.addCapability(capability);
    }

    public <T> T target(Class<T> apiType, String url) {
      return target(new HardCodedTarget<>(apiType, url));
    }

    public <T> T target(Target<T> target) {
      return build().newInstance(target);
    }

    @Override
    List<Field> getFieldsToEnrich() {
      if (asyncClient != null) {
        return super.getFieldsToEnrich();
      }
      return super.getFieldsToEnrich().stream()
          .filter(field -> !field.getName().equals("asyncClient"))
          .collect(Collectors.toList());
    }

    @Override
    public Feign internalBuild() {
      final ExchangeListener exchangeListener = exchangeListener();
      final ResponseHandler responseHandler =
          new ResponseHandler(
              exchangeListener,
              decoder,
              errorDecoder,
              dismiss404,
              closeAfterDecode,
              decodeVoid,
              decodeErrorResponses,
              responseInterceptorChain());
      final RequestTemplateFactoryResolver requestTemplateFactoryResolver =
          new RequestTemplateFactoryResolver(encoder, queryMapEncoder, emptyQueryValueStrategy);
      final SynchronousMethodHandler.Factory synchronousFactory =
          new SynchronousMethodHandler.Factory(
              client,
              retryPolicy,
              requestInterceptors,
              methodInterceptors,
              responseHandler,
              exchangeListener,
              requestTemplateFactoryResolver,
              options);
      if (asyncClient == null) {
        return new ReflectiveFeign(contract, synchronousFactory, invocationHandlerFactory);
      }
      final AsynchronousMethodHandler.Factory asynchronousFactory =
          new AsynchronousMethodHandler.Factory(
              asyncClient,
              retryPolicy,
              requestInterceptors,
              methodInterceptors,
              responseHandler,
              exchangeListener,
              methodInfoResolver,
              requestTemplateFactoryResolver,
              options);
      final boolean blockingClientConfigured = clientConfigured;
      final MethodHandler.Factory methodHandlerFactory =
          (target, metadata) -> {
            MethodInfo methodInfo = asynchronousFactory.methodInfo(target, metadata);
            if (methodInfo.isAsyncReturnType() || !blockingClientConfigured) {
              return asynchronousFactory.create(target, metadata, methodInfo);
            }
            return synchronousFactory.create(target, metadata);
          };
      return new ReflectiveFeign(contract, methodHandlerFactory, invocationHandlerFactory);
    }
  }

  public static class ResponseMappingDecoder implements Decoder {

    private final ResponseMapper mapper;
    private final Decoder delegate;

    public ResponseMappingDecoder(ResponseMapper mapper, Decoder decoder) {
      this.mapper = mapper;
      this.delegate = decoder;
    }

    @Override
    public Object decode(Response response, Type type) throws IOException {
      return delegate.decode(mapper.map(response, type), type);
    }
  }
}
