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

import static feign.Util.checkNotNull;

import feign.InvocationHandlerFactory.MethodHandler;
import feign.Request.Options;
import feign.RetryExecutor.Exchange;
import feign.interceptor.Invocation;
import feign.interceptor.MethodInterceptor;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

final class SynchronousMethodHandler implements MethodHandler {

  private final Client client;
  private final ResponseHandler responseHandler;
  private final MethodHandlerConfiguration methodHandlerConfiguration;
  private final RetryExecutor retryExecutor;

  private SynchronousMethodHandler(
      MethodHandlerConfiguration methodHandlerConfiguration,
      Client client,
      ResponseHandler responseHandler) {

    this.methodHandlerConfiguration =
        checkNotNull(methodHandlerConfiguration, "methodHandlerConfiguration");
    this.client = checkNotNull(client, "client for %s", methodHandlerConfiguration.getTarget());
    this.responseHandler = responseHandler;
    this.retryExecutor =
        new RetryExecutor(
            methodHandlerConfiguration.getRetryPolicy(),
            methodHandlerConfiguration.getMetadata(),
            methodHandlerConfiguration.getLogger(),
            methodHandlerConfiguration.getLogLevel());
  }

  @Override
  public Object invoke(Object[] argv) throws Throwable {
    RequestTemplate template = methodHandlerConfiguration.getBuildTemplateFromArgs().create(argv);
    Options options = findOptions(argv);
    Invocation invocation =
        new Invocation(
            methodHandlerConfiguration.getTarget(),
            methodHandlerConfiguration.getMetadata(),
            template,
            argv);

    MethodInterceptor.Chain endOfChain =
        inv -> retryExecutor.execute(exchange -> executeAndDecode(inv, options, exchange));
    MethodInterceptor.Chain chain =
        methodHandlerConfiguration.getMethodInterceptors().stream()
            .reduce(MethodInterceptor::andThen)
            .map(interceptor -> interceptor.apply(endOfChain))
            .orElse(endOfChain);
    return chain.next(invocation);
  }

  Object executeAndDecode(Invocation invocation, Options options, Exchange exchange)
      throws Throwable {
    RequestTemplate template = invocation.requestTemplate();
    Request request = targetRequest(template);
    exchange.request = request;

    if (methodHandlerConfiguration.getLogLevel() != Logger.Level.NONE) {
      methodHandlerConfiguration
          .getLogger()
          .logRequest(
              methodHandlerConfiguration.getMetadata().configKey(),
              methodHandlerConfiguration.getLogLevel(),
              request);
    }

    Response response;
    long start = System.nanoTime();
    try {
      response = client.execute(request, options);
      // ensure the request is set. TODO: remove in Feign 12
      response = response.toBuilder().request(request).build();
    } catch (IOException e) {
      if (methodHandlerConfiguration.getLogLevel() != Logger.Level.NONE) {
        methodHandlerConfiguration
            .getLogger()
            .logIOException(
                methodHandlerConfiguration.getMetadata().configKey(),
                methodHandlerConfiguration.getLogLevel(),
                e,
                elapsedTime(start));
      }
      throw e;
    }

    exchange.response = response;
    invocation.response(response);

    long elapsedTime = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    return responseHandler.handleResponse(
        methodHandlerConfiguration.getMetadata().configKey(), response,
        methodHandlerConfiguration.getMetadata().returnType(), elapsedTime);
  }

  long elapsedTime(long start) {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
  }

  Request targetRequest(RequestTemplate template) {
    for (RequestInterceptor interceptor : methodHandlerConfiguration.getRequestInterceptors()) {
      interceptor.apply(template);
    }
    return methodHandlerConfiguration.getTarget().apply(template);
  }

  Options findOptions(Object[] argv) {
    if (argv == null || argv.length == 0) {
      return methodHandlerConfiguration.getOptions();
    }
    return Stream.of(argv)
        .filter(Options.class::isInstance)
        .map(Options.class::cast)
        .findFirst()
        .orElse(methodHandlerConfiguration.getOptions());
  }

  static class Factory implements MethodHandler.Factory<Object> {

    private final Client client;
    private final RetryPolicy retryPolicy;
    private final List<RequestInterceptor> requestInterceptors;
    private final List<MethodInterceptor> methodInterceptors;
    private final ResponseHandler responseHandler;
    private final Logger logger;
    private final Logger.Level logLevel;
    private final RequestTemplateFactoryResolver requestTemplateFactoryResolver;
    private final Options options;

    Factory(
        Client client,
        RetryPolicy retryPolicy,
        List<RequestInterceptor> requestInterceptors,
        List<MethodInterceptor> methodInterceptors,
        ResponseHandler responseHandler,
        Logger logger,
        Logger.Level logLevel,
        RequestTemplateFactoryResolver requestTemplateFactoryResolver,
        Options options) {
      this.client = checkNotNull(client, "client");
      this.retryPolicy = checkNotNull(retryPolicy, "retryPolicy");
      this.requestInterceptors =
          List.copyOf(checkNotNull(requestInterceptors, "requestInterceptors"));
      this.methodInterceptors = List.copyOf(checkNotNull(methodInterceptors, "methodInterceptors"));
      this.responseHandler = checkNotNull(responseHandler, "responseHandler");
      this.logger = checkNotNull(logger, "logger");
      this.logLevel = checkNotNull(logLevel, "logLevel");
      this.requestTemplateFactoryResolver =
          checkNotNull(requestTemplateFactoryResolver, "requestTemplateFactoryResolver");
      this.options = checkNotNull(options, "options");
    }

    @Override
    public MethodHandler create(Target<?> target, MethodMetadata md, Object requestContext) {
      final RequestTemplate.Factory buildTemplateFromArgs =
          requestTemplateFactoryResolver.resolve(target, md);
      MethodHandlerConfiguration methodHandlerConfiguration =
          new MethodHandlerConfiguration(
              md,
              target,
              retryPolicy,
              requestInterceptors,
              methodInterceptors,
              logger,
              logLevel,
              buildTemplateFromArgs,
              options);
      return new SynchronousMethodHandler(methodHandlerConfiguration, client, responseHandler);
    }
  }
}
