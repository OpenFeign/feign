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

import java.util.List;

/**
 * Chooses how a query parameter with empty values is rendered. {@link
 * StandardEmptyQueryValueStrategy} provides the common choices.
 *
 * @see BaseBuilder#emptyQueryValueStrategy(EmptyQueryValueStrategy)
 */
@FunctionalInterface
public interface EmptyQueryValueStrategy {

  /**
   * Select the values to render for a query parameter. Only called for parameters with at least one
   * value, a valueless {@code ?name} always renders as a bare {@code name}. Values that are not
   * blank may still be unresolved expressions, such as {@code {param}}. An expanded collection is
   * passed here with its trailing empty values only, which are rendered when they are returned.
   *
   * <pre>
   * ["", "a"] -&gt; ["", "a"]  renders name=&amp;name=a
   * [""]      -&gt; []         renders name
   * [""]      -&gt; null       removes the parameter
   * </pre>
   *
   * @param name of the query parameter.
   * @param values declared for the parameter, never {@literal null}.
   * @return the values to render, an empty list for a bare {@code name}, or {@literal null} to
   *     remove the parameter.
   */
  List<String>   apply(String name,List<String> values);
}
