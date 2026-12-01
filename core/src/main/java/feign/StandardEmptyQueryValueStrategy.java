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
import java.util.stream.Collectors;

/** The standard ways to render a query parameter whose value is an empty string. */
public enum StandardEmptyQueryValueStrategy implements EmptyQueryValueStrategy {

  /** Renders {@code ?name=}, as described by RFC 6570. */
  KEEP {
    @Override
    public List<String> apply(String name, List<String> values) {
      return values;
    }
  },

  /** Renders {@code ?name}. This is the default. */
  BARE {
    @Override
    public List<String> apply(String name, List<String> values) {
      return withoutBlanks(values);
    }
  },

  /** Removes the parameter. */
  DROP {
    @Override
    public List<String> apply(String name, List<String> values) {
      List<String> remaining = withoutBlanks(values);
      return remaining.isEmpty() ? null : remaining;
    }
  };

  private static List<String> withoutBlanks(List<String> values) {
    return values.stream().filter(Util::isNotBlank).collect(Collectors.toList());
  }
}
