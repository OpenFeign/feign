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
package feign.kotlin;

import feign.AsyncClient;
import feign.BaseBuilder;
import feign.DefaultAsyncClient;
import feign.Experimental;
import feign.Feign;
import feign.MethodInfoResolver;
import feign.Target;
import feign.Target.HardCodedTarget;
import feign.core.DefaultClient;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import kotlin.coroutines.Continuation;
import kotlinx.coroutines.future.FutureKt;

/** Builds Feign clients whose {@code suspend} functions run on an {@link AsyncClient}. */
@Experimental
public class CoroutineFeign {
  public static CoroutineBuilder builder() {
    return new CoroutineBuilder();
  }

  private static class LazyInitializedExecutorService {

    private static final ExecutorService instance =
        Executors.newCachedThreadPool(r -> {
          final Thread result = new Thread(r);
          result.setDaemon(true);
          return result;
        });
  }

  private static class CoroutineFeignInvocationHandler<T> implements InvocationHandler {

    private final T instance;

    CoroutineFeignInvocationHandler(T instance) {
      this.instance = instance;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
      if ("equals".equals(method.getName()) && method.getParameterCount() == 1) {
        try {
          final Object otherHandler =
              args.length > 0 && args[0] != null ? Proxy.getInvocationHandler(args[0]) : null;
          return equals(otherHandler);
        } catch (final IllegalArgumentException e) {
          return false;
        }
      } else if ("hashCode".equals(method.getName()) && method.getParameterCount() == 0) {
        return hashCode();
      } else if ("toString".equals(method.getName()) && method.getParameterCount() == 0) {
        return toString();
      }

      if (MethodKt.isSuspend(method)) {
        CompletableFuture<?> result = (CompletableFuture<?>) method.invoke(instance, args);
        Continuation<Object> continuation = (Continuation<Object>) args[args.length - 1];
        return FutureKt.await(result, continuation);
      }

      return method.invoke(instance, args);
    }

    @Override
    public boolean equals(Object obj) {
      if (obj instanceof CoroutineFeignInvocationHandler) {
        final CoroutineFeignInvocationHandler<?> other = (CoroutineFeignInvocationHandler<?>) obj;
        return instance.equals(other.instance);
      }
      return false;
    }

    @Override
    public int hashCode() {
      return instance.hashCode();
    }

    @Override
    public String toString() {
      return instance.toString();
    }
  }

  public static class CoroutineBuilder extends BaseBuilder<CoroutineBuilder, CoroutineFeign> {

    private AsyncClient client =
        new DefaultAsyncClient(
            new DefaultClient(null, null), LazyInitializedExecutorService.instance);
    private MethodInfoResolver methodInfoResolver = KotlinMethodInfo::createInstance;
    private SseClient sseClient;
    private WebSocketClient webSocketClient;
    private WebSocketSessionRegistry webSocketSessionRegistry = new WebSocketSessionRegistry();

    public CoroutineBuilder client(AsyncClient client) {
      this.client = client;
      return this;
    }

    /**
     * Registers the client that runs {@link Sse} methods, for example {@code feign-webflux}'s
     * {@code WebClientSseClient}. The buffered {@link AsyncClient} set through {@link
     * #client(AsyncClient)} keeps handling all other methods unchanged.
     *
     * <p>You must register one if your interface has {@code @Sse} methods. Request interceptors run
     * when the flow is collected, so they must not depend on the calling thread.
     */
    @Experimental
    public CoroutineBuilder sseClient(SseClient sseClient) {
      this.sseClient = Objects.requireNonNull(sseClient, "sseClient must not be null");
      return this;
    }

    /**
     * Registers the client that opens {@link WebSocket} sessions, for example {@code
     * feign-webflux}'s {@code WebClientWebSocketClient}. The buffered {@link AsyncClient} set
     * through {@link #client(AsyncClient)} keeps handling all other methods unchanged.
     *
     * <p>You must register one if your interface has {@code @WebSocket} methods. Request
     * interceptors run when the method is invoked, so they must not depend on the calling thread.
     */
    @Experimental
    public CoroutineBuilder webSocketClient(WebSocketClient webSocketClient) {
      this.webSocketClient =
          Objects.requireNonNull(webSocketClient, "webSocketClient must not be null");
      return this;
    }

    /**
     * Sets the lifecycle owner for reusable {@link WebSocketSession}s. Call the registry's suspend
     * {@code closeAll()} from the application graceful-shutdown coroutine to close sessions and
     * cancel pending handshakes without blocking a transport thread.
     */
    @Experimental
    public CoroutineBuilder webSocketSessionRegistry(
        WebSocketSessionRegistry webSocketSessionRegistry) {
      this.webSocketSessionRegistry =
          Objects.requireNonNull(
              webSocketSessionRegistry, "webSocketSessionRegistry must not be null");
      return this;
    }

    public CoroutineBuilder methodInfoResolver(MethodInfoResolver methodInfoResolver) {
      this.methodInfoResolver = methodInfoResolver;
      return this;
    }

    public <T> T target(Class<T> apiType, String url) {
      return target(new HardCodedTarget<>(apiType, url));
    }

    public <T> T target(Target<T> target) {
      return build().newInstance(target);
    }

    @Override
    public CoroutineFeign internalBuild() {
      Feign.Builder feignBuilder =
          Feign.builder()
              .logLevel(logLevel)
              .asyncClient(client)
              .decoder(decoder)
              .errorDecoder(errorDecoder)
              .contract(
                  new WebSocketContract(
                      new SseContract(contract, sseClient != null), webSocketClient != null))
              .retryPolicy(retryPolicy)
              .logger(logger)
              .encoder(encoder)
              .queryMapEncoder(queryMapEncoder)
              .options(options)
              .emptyQueryValueStrategy(emptyQueryValueStrategy)
              .requestInterceptors(requestInterceptors)
              .responseInterceptors(responseInterceptors)
              .methodInterceptors(methodInterceptors)
              .invocationHandlerFactory(invocationHandlerFactory)
              .methodInfoResolver(methodInfoResolver);
      exchangeListeners.forEach(feignBuilder::exchangeListener);
      if (dismiss404) {
        feignBuilder.dismiss404();
      }
      if (decodeVoid) {
        feignBuilder.decodeVoid();
      }
      if (!closeAfterDecode) {
        feignBuilder.doNotCloseAfterDecode();
      }
      if (decodeErrorResponses) {
        feignBuilder.decodeErrorResponses();
      }
      if (sseClient != null) {
        feignBuilder.methodInterceptor(
            new SseMethodInterceptor(sseClient, options, errorDecoder, requestInterceptors));
      }
      if (webSocketClient != null) {
        feignBuilder.methodInterceptor(
            new WebSocketMethodInterceptor(
                webSocketClient,
                options,
                errorDecoder,
                requestInterceptors,
                webSocketSessionRegistry));
      }
      return new CoroutineFeign(feignBuilder.build());
    }
  }

  private final Feign feign;

  protected CoroutineFeign(Feign feign) {
    this.feign = feign;
  }

  public <T> T newInstance(Target<T> target) {
    T instance = feign.newInstance(target);
    return wrap(target.type(), instance);
  }

  private <T> T wrap(Class<T> type, T instance) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            new CoroutineFeignInvocationHandler<>(instance)));
  }
}
