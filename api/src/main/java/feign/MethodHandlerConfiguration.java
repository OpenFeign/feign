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

import feign.interceptor.MethodInterceptor;
import java.util.Collections;
import java.util.List;

public class MethodHandlerConfiguration {

  private final MethodMetadata metadata;

  private final Target<?> target;

  private final RetryPolicy retryPolicy;

  private final List<RequestInterceptor> requestInterceptors;

  private final List<MethodInterceptor> methodInterceptors;

  private final Logger logger;

  private final Logger.Level logLevel;

  private final ExchangeListener exchangeListener;

  private final RequestTemplate.Factory buildTemplateFromArgs;

  private final Request.Options options;

  public MethodMetadata getMetadata() {
    return metadata;
  }

  public Target<?> getTarget() {
    return target;
  }

  public RetryPolicy getRetryPolicy() {
    return retryPolicy;
  }

  public List<RequestInterceptor> getRequestInterceptors() {
    return requestInterceptors;
  }

  public List<MethodInterceptor> getMethodInterceptors() {
    return methodInterceptors;
  }

  /**
   * @deprecated use {@link #getExchangeListener()}. Returns {@code null} when this configuration
   *     was created with an {@link ExchangeListener}.
   */
  @Deprecated
  public Logger getLogger() {
    return logger;
  }

  /**
   * @deprecated use {@link #getExchangeListener()}. Returns {@code null} when this configuration
   *     was created with an {@link ExchangeListener}.
   */
  @Deprecated
  public Logger.Level getLogLevel() {
    return logLevel;
  }

  /** The listener notified of every exchange, including the logger at its configured level. */
  public ExchangeListener getExchangeListener() {
    return exchangeListener;
  }

  public RequestTemplate.Factory getBuildTemplateFromArgs() {
    return buildTemplateFromArgs;
  }

  public Request.Options getOptions() {
    return options;
  }

  /**
   * @deprecated use {@link #MethodHandlerConfiguration(MethodMetadata, Target, RetryPolicy, List,
   *     List, ExchangeListener, RequestTemplate.Factory, Request.Options)} with {@code
   *     logger.withLevel(logLevel)}.
   */
  @Deprecated
  public MethodHandlerConfiguration(
      MethodMetadata metadata,
      Target<?> target,
      RetryPolicy retryPolicy,
      List<RequestInterceptor> requestInterceptors,
      Logger logger,
      Logger.Level logLevel,
      RequestTemplate.Factory buildTemplateFromArgs,
      Request.Options options) {
    this(
        metadata,
        target,
        retryPolicy,
        requestInterceptors,
        Collections.emptyList(),
        logger,
        logLevel,
        buildTemplateFromArgs,
        options);
  }

  /**
   * @deprecated use {@link #MethodHandlerConfiguration(MethodMetadata, Target, RetryPolicy, List,
   *     List, ExchangeListener, RequestTemplate.Factory, Request.Options)} with {@code
   *     logger.withLevel(logLevel)}.
   */
  @Deprecated
  public MethodHandlerConfiguration(
      MethodMetadata metadata,
      Target<?> target,
      RetryPolicy retryPolicy,
      List<RequestInterceptor> requestInterceptors,
      List<MethodInterceptor> methodInterceptors,
      Logger logger,
      Logger.Level logLevel,
      RequestTemplate.Factory buildTemplateFromArgs,
      Request.Options options) {
    this(
        metadata,
        target,
        retryPolicy,
        requestInterceptors,
        methodInterceptors,
        checkNotNull(logger, "logger for %s", target),
        checkNotNull(logLevel, "logLevel for %s", target),
        logger.withLevel(logLevel),
        buildTemplateFromArgs,
        options);
  }

  public MethodHandlerConfiguration(
      MethodMetadata metadata,
      Target<?> target,
      RetryPolicy retryPolicy,
      List<RequestInterceptor> requestInterceptors,
      List<MethodInterceptor> methodInterceptors,
      ExchangeListener exchangeListener,
      RequestTemplate.Factory buildTemplateFromArgs,
      Request.Options options) {
    this(
        metadata,
        target,
        retryPolicy,
        requestInterceptors,
        methodInterceptors,
        null,
        null,
        exchangeListener,
        buildTemplateFromArgs,
        options);
  }

  private MethodHandlerConfiguration(
      MethodMetadata metadata,
      Target<?> target,
      RetryPolicy retryPolicy,
      List<RequestInterceptor> requestInterceptors,
      List<MethodInterceptor> methodInterceptors,
      Logger logger,
      Logger.Level logLevel,
      ExchangeListener exchangeListener,
      RequestTemplate.Factory buildTemplateFromArgs,
      Request.Options options) {
    this.target = checkNotNull(target, "target");
    this.retryPolicy = checkNotNull(retryPolicy, "retryPolicy for %s", target);
    this.requestInterceptors =
        List.copyOf(checkNotNull(requestInterceptors, "requestInterceptors for %s", target));
    this.methodInterceptors =
        List.copyOf(checkNotNull(methodInterceptors, "methodInterceptors for %s", target));
    this.logger = logger;
    this.logLevel = logLevel;
    this.exchangeListener = checkNotNull(exchangeListener, "exchangeListener for %s", target);
    this.metadata = checkNotNull(metadata, "metadata for %s", target);
    this.buildTemplateFromArgs = checkNotNull(buildTemplateFromArgs, "metadata for %s", target);
    this.options = checkNotNull(options, "options for %s", target);
  }
}
