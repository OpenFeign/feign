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
package feign.cache;

import feign.Experimental;
import feign.FeignException;
import feign.Request;
import feign.RequestTemplate;
import feign.Response;
import feign.TypedResponse;
import feign.Types;
import feign.Util;
import feign.interceptor.Invocation;
import feign.interceptor.MethodInterceptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.BaseStream;

/**
 * A {@link MethodInterceptor} that adds conditional revalidation headers ({@code If-None-Match} /
 * {@code If-Modified-Since}) to outgoing requests and, on a {@code 304 Not Modified} response,
 * returns the previously decoded value from {@link HttpCacheStore} without re-decoding.
 *
 * <p>Successful responses (2xx) carrying an {@code ETag} or {@code Last-Modified} header are
 * stored. Responses with {@code Cache-Control: no-store} or {@code Vary: *} are skipped, and so are
 * responses with {@code Cache-Control: private} when {@link #sharedCache(boolean)} is enabled.
 *
 * <p>Methods that return {@link Response}, {@link InputStream}, {@link Reader}, an {@link Iterator}
 * or a stream, directly or inside a {@link TypedResponse} or {@link Optional}, bypass the cache,
 * because such a value can only be read once.
 *
 * <p>Default scope is HTTP {@code GET}, {@code HEAD}, and {@code QUERY}; override via {@link
 * #cacheable(Function)}.
 *
 * <p><b>Important:</b> 304 detection relies on the configured {@link feign.codec.ErrorDecoder}
 * raising a {@link FeignException} for non-2xx responses (the default behaviour). If a custom error
 * decoder swallows or transforms 304 responses, the cache hit path will not fire.
 */
@Experimental
public final class HttpCacheInterceptor implements MethodInterceptor {

  private static final Pattern NO_STORE = Pattern.compile("(?i)\\bno-store\\b");

  private static final Pattern PRIVATE = Pattern.compile("(?i)\\bprivate\\b");

  private final HttpCacheStore store;
  private final Function<Invocation, String> keyFn;
  private final Function<RequestTemplate, Boolean> cacheable;
  private final boolean sharedCache;

  public HttpCacheInterceptor(HttpCacheStore store) {
    this(store, HttpCacheInterceptor::defaultKey, HttpCacheInterceptor::defaultCacheable, false);
  }

  private HttpCacheInterceptor(
      HttpCacheStore store,
      Function<Invocation, String> keyFn,
      Function<RequestTemplate, Boolean> cacheable,
      boolean sharedCache) {
    this.store = store;
    this.keyFn = keyFn;
    this.cacheable = cacheable;
    this.sharedCache = sharedCache;
  }

  /** Override how cache keys are derived from an invocation. */
  public HttpCacheInterceptor key(Function<Invocation, String> keyFn) {
    return new HttpCacheInterceptor(store, keyFn, cacheable, sharedCache);
  }

  /** Override which requests participate in the cache. */
  public HttpCacheInterceptor cacheable(Function<RequestTemplate, Boolean> cacheable) {
    return new HttpCacheInterceptor(store, keyFn, cacheable, sharedCache);
  }

  /**
   * Treat the store as shared by several principals, so {@code Cache-Control: private} responses
   * are not stored.
   */
  public HttpCacheInterceptor sharedCache(boolean sharedCache) {
    return new HttpCacheInterceptor(store, keyFn, cacheable, sharedCache);
  }

  @Override
  public Object intercept(Invocation invocation, Chain chain) throws Throwable {
    RequestTemplate template = invocation.requestTemplate();
    if (isReadOnce(invocation.methodMetadata().returnType())
        || !Boolean.TRUE.equals(cacheable.apply(template))) {
      return chain.next(invocation);
    }
    String key = keyFn.apply(invocation);
    CachedEntry hit = store.get(key);
    addConditionalHeaders(template, hit);
    try {
      Object result = chain.next(invocation);
      maybeStore(key, result, invocation.response());
      return result;
    } catch (FeignException e) {
      if (e.status() == 304 && hit != null) {
        return hit.value();
      }
      throw e;
    }
  }

  /** A value that can only be read once cannot be handed out again from the store. */
  private static boolean isReadOnce(Type returnType) {
    Class<?> type = Types.getRawType(returnType);
    if (type == TypedResponse.class || type == Optional.class) {
      return returnType instanceof ParameterizedType
          && isReadOnce(Types.resolveLastTypeParameter(returnType, type));
    }
    return Response.class.isAssignableFrom(type)
        || InputStream.class.isAssignableFrom(type)
        || Reader.class.isAssignableFrom(type)
        || Iterator.class.isAssignableFrom(type)
        || BaseStream.class.isAssignableFrom(type);
  }

  private static void addConditionalHeaders(RequestTemplate template, CachedEntry hit) {
    if (hit == null) {
      return;
    }
    if (hit.etag() != null) {
      template.header("If-None-Match", hit.etag());
    }
    if (hit.lastModified() != null) {
      template.header("If-Modified-Since", hit.lastModified());
    }
  }

  private void maybeStore(String key, Object result, Response response) {
    if (response == null) {
      return;
    }
    int status = response.status();
    if (status < 200 || status >= 300) {
      return;
    }
    Map<String, Collection<String>> headers = response.headers();
    if (!storable(headers)) {
      return;
    }
    String etag = firstHeader(headers, "ETag");
    String lastMod = firstHeader(headers, "Last-Modified");
    if (etag == null && lastMod == null) {
      return;
    }
    store.put(key, new CachedEntry(result, etag, lastMod, Instant.now()));
  }

  private static String defaultKey(Invocation invocation) {
    RequestTemplate template = invocation.requestTemplate();
    String base =
        invocation.methodMetadata().configKey() + "|" + template.method() + " " + template.url();
    Optional<Request.Body> body = template.requestBody();
    if (body.isEmpty()) {
      return base;
    }
    try {
      return base + "|" + Arrays.hashCode(body.get().writeToByteArray());
    } catch (IOException e) {
      throw new UncheckedIOException("Unable to read request body to build the cache key", e);
    }
  }

  private static Boolean defaultCacheable(RequestTemplate template) {
    String method = template.method();
    if (!"GET".equalsIgnoreCase(method)
        && !"HEAD".equalsIgnoreCase(method)
        && !"QUERY".equalsIgnoreCase(method)) {
      return false;
    }
    // a body that can only be read once cannot be hashed into the cache key
    return template.requestBody().map(Request.Body::isRepeatable).orElse(true);
  }

  private boolean storable(Map<String, Collection<String>> headers) {
    for (String value : Util.valuesOrEmpty(headers, "Cache-Control")) {
      if (value == null) {
        continue;
      }
      if (NO_STORE.matcher(value).find() || (sharedCache && PRIVATE.matcher(value).find())) {
        return false;
      }
    }
    for (String value : Util.valuesOrEmpty(headers, "Vary")) {
      if (value == null) {
        continue;
      }
      for (String field : value.split(",")) {
        if ("*".equals(field.trim())) {
          return false;
        }
      }
    }
    return true;
  }

  private static String firstHeader(Map<String, Collection<String>> headers, String name) {
    Collection<String> values = headers.get(name);
    if (values == null || values.isEmpty()) {
      return null;
    }
    return values.iterator().next();
  }
}
