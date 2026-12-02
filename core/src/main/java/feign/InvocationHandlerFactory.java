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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.util.Map;

/** Controls reflective method dispatch. */
public interface InvocationHandlerFactory {

  InvocationHandler create(Target target, Map<Method, MethodHandler> dispatch);

  /**
   * Like {@link InvocationHandler#invoke(Object, java.lang.reflect.Method, Object[])}, except for a
   * single method.
   */
  interface MethodHandler {

    Object invoke(Object[] argv) throws Throwable;

    /**
     * @param <C> request context type. The type parameter is removed in Feign 14.
     */
    interface Factory<C> {

      /**
       * @deprecated replaced by {@link #create(Target, MethodMetadata)} without the context in
       *     Feign 14. Until then Feign calls this method.
       */
      @Deprecated
      MethodHandler create(Target<?> target, MethodMetadata md, C requestContext);

      /**
       * The Feign 14 form of {@link #create(Target, MethodMetadata, Object)}, without a context.
       */
      default MethodHandler create(Target<?> target, MethodMetadata md) {
        return create(target, md, null);
      }
    }
  }

  /**
   * @deprecated use {@link DefaultInvocationHandlerFactory} instead.
   */
  @Deprecated
  static final class Default extends DefaultInvocationHandlerFactory {}
}
