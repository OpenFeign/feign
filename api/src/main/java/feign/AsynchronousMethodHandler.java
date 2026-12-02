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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

final class AsynchronousMethodHandler implements MethodHandler {

  private final AsyncClient client;
  private final ResponseHandler responseHandler;
  private final MethodInfo methodInfo;
  private final MethodHandlerConfiguration methodHandlerConfiguration;
  private final RetryExecutor retryExecutor;

  private AsynchronousMethodHandler(
      MethodHandlerConfiguration methodHandlerConfiguration,
      AsyncClient client,
      ResponseHandler responseHandler,
      MethodInfo methodInfo) {
    this.methodHandlerConfiguration =
        checkNotNull(methodHandlerConfiguration, "methodHandlerConfiguration");
    this.client = checkNotNull(client, "client for %s", methodHandlerConfiguration.getTarget());
    this.responseHandler = responseHandler;
    this.methodInfo = methodInfo;
    this.retryExecutor =
        new RetryExecutor(
            methodHandlerConfiguration.getRetryPolicy(),
            methodHandlerConfiguration.getMetadata(),
            methodHandlerConfiguration.getExchangeListener());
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
        inv -> {
          CompletableFuture<Object> result =
              retryExecutor.executeAsync(exchange -> executeAndDecode(inv, options, exchange));
          if (methodInfo.isAsyncReturnType()) {
            return result;
          }
          try {
            return result.join();
          } catch (CompletionException e) {
            throw e.getCause();
          }
        };
    MethodInterceptor.Chain chain =
        methodHandlerConfiguration.getMethodInterceptors().stream()
            .reduce(MethodInterceptor::andThen)
            .map(interceptor -> interceptor.apply(endOfChain))
            .orElse(endOfChain);
    return chain.next(invocation);
  }

  private CompletableFuture<Object> executeAndDecode(
      Invocation invocation, Options options, Exchange exchange) {
    RequestTemplate template = invocation.requestTemplate();
    Request request = targetRequest(template);
    exchange.request = request;

    methodHandlerConfiguration
        .getExchangeListener()
        .onRequest(methodHandlerConfiguration.getMetadata().configKey(), request);

    long start = System.nanoTime();
    return client
        .executeAsync(request, options)
        .thenApply(
            response -> {
              // TODO: remove in Feign 12
              Response withRequest = ensureRequestIsSet(response, request);
              exchange.response = withRequest;
              invocation.response(withRequest);
              return withRequest;
            })
        .exceptionally(
            throwable -> {
              CompletionException completionException =
                  throwable instanceof CompletionException
                      ? (CompletionException) throwable
                      : new CompletionException(throwable);
              if (completionException.getCause() instanceof IOException) {
                IOException ioException = (IOException) completionException.getCause();
                methodHandlerConfiguration
                    .getExchangeListener()
                    .onIOException(
                        methodHandlerConfiguration.getMetadata().configKey(),
                        ioException,
                        elapsedTime(start));
              }
              throw completionException;
            })
        .thenCompose(response -> handleResponse(response, elapsedTime(start)));
  }

  private static Response ensureRequestIsSet(Response response, Request request) {
    return response.toBuilder().request(request).build();
  }

  private CompletableFuture<Object> handleResponse(Response response, long elapsedTime) {
    try {
      return CompletableFuture.completedFuture(
          responseHandler.handleResponse(
              methodHandlerConfiguration.getMetadata().configKey(),
              response,
              methodInfo.underlyingReturnType(),
              elapsedTime));
    } catch (Exception e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  private long elapsedTime(long start) {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
  }

  private Request targetRequest(RequestTemplate template) {
    for (RequestInterceptor interceptor : methodHandlerConfiguration.getRequestInterceptors()) {
      interceptor.apply(template);
    }
    return methodHandlerConfiguration.getTarget().apply(template);
  }

  private Options findOptions(Object[] argv) {
    if (argv == null || argv.length == 0) {
      return this.methodHandlerConfiguration.getOptions();
    }
    return Stream.of(argv)
        .filter(Options.class::isInstance)
        .map(Options.class::cast)
        .findFirst()
        .orElse(this.methodHandlerConfiguration.getOptions());
  }

  static class Factory implements MethodHandler.Factory {

    private final AsyncClient client;
    private final RetryPolicy retryPolicy;
    private final List<RequestInterceptor> requestInterceptors;
    private final List<MethodInterceptor> methodInterceptors;
    private final ResponseHandler responseHandler;
    private final ExchangeListener exchangeListener;
    private final MethodInfoResolver methodInfoResolver;
    private final RequestTemplateFactoryResolver requestTemplateFactoryResolver;
    private final Options options;

    Factory(
        AsyncClient client,
        RetryPolicy retryPolicy,
        List<RequestInterceptor> requestInterceptors,
        List<MethodInterceptor> methodInterceptors,
        ResponseHandler responseHandler,
        ExchangeListener exchangeListener,
        MethodInfoResolver methodInfoResolver,
        RequestTemplateFactoryResolver requestTemplateFactoryResolver,
        Options options) {
      this.client = checkNotNull(client, "client");
      this.retryPolicy = checkNotNull(retryPolicy, "retryPolicy");
      this.requestInterceptors =
          List.copyOf(checkNotNull(requestInterceptors, "requestInterceptors"));
      this.methodInterceptors = List.copyOf(checkNotNull(methodInterceptors, "methodInterceptors"));
      this.responseHandler = checkNotNull(responseHandler, "responseHandler");
      this.exchangeListener = checkNotNull(exchangeListener, "exchangeListener");
      this.methodInfoResolver = checkNotNull(methodInfoResolver, "methodInfoResolver");
      this.requestTemplateFactoryResolver =
          checkNotNull(requestTemplateFactoryResolver, "requestTemplateFactoryResolver");
      this.options = checkNotNull(options, "options");
    }

    @Override
    public MethodHandler create(Target<?> target, MethodMetadata metadata) {
      return create(target, metadata, methodInfo(target, metadata));
    }

    MethodInfo methodInfo(Target<?> target, MethodMetadata metadata) {
      return methodInfoResolver.resolve(target.type(), metadata.method());
    }

    MethodHandler create(Target<?> target, MethodMetadata metadata, MethodInfo methodInfo) {
      final RequestTemplate.Factory buildTemplateFromArgs =
          requestTemplateFactoryResolver.resolve(target, metadata);

      MethodHandlerConfiguration methodHandlerConfiguration =
          new MethodHandlerConfiguration(
              metadata,
              target,
              retryPolicy,
              requestInterceptors,
              methodInterceptors,
              exchangeListener,
              buildTemplateFromArgs,
              options);
      return new AsynchronousMethodHandler(
          methodHandlerConfiguration, client, responseHandler, methodInfo);
    }
  }
}
