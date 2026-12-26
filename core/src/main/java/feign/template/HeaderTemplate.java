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
package feign.template;

import feign.Util;
import feign.template.Template.EncodingOptions;
import feign.template.Template.ExpansionOptions;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Template for HTTP Headers. Variables that are unresolved are ignored and Literals are not
 * encoded.
 */
public final class HeaderTemplate {

  private final String name;
  private final List<Template> values = new CopyOnWriteArrayList<>();

  public static HeaderTemplate create(String name, Iterable<String> values) {
    if (name == null || name.isEmpty()) {
      throw new IllegalArgumentException("name is required.");
    }

    if (values == null) {
      throw new IllegalArgumentException("values are required");
    }

    return new HeaderTemplate(name, values, Util.UTF_8);
  }

  public static HeaderTemplate literal(String name, Iterable<String> values) {
    if (name == null || name.isEmpty()) {
      throw new IllegalArgumentException("name is required.");
    }

    if (values == null) {
      throw new IllegalArgumentException("values are required");
    }

    return new HeaderTemplate(name, values, Util.UTF_8, true);
  }

  /**
   * Append values to a Header Template.
   *
   * @param headerTemplate to append to.
   * @param values to append.
   * @return a new Header Template with the values added.
   */
  public static HeaderTemplate append(HeaderTemplate headerTemplate, Iterable<String> values) {
    Set<String> seen = new LinkedHashSet<>();
    List<Template> kept = new ArrayList<>();
    for (Template template : headerTemplate.values) {
      if (seen.add(stripCrlf(template.toString()))) {
        kept.add(template);
      }
    }
    HeaderTemplate appended =
        create(
            headerTemplate.getName(),
            StreamSupport.stream(values.spliterator(), false)
                .filter(Util::isNotBlank)
                .filter(seen::add)
                .collect(Collectors.toList()));
    appended.values.addAll(0, kept);
    return appended;
  }

  /**
   * Append values to a Header Template, as literals
   *
   * @param headerTemplate to append to.
   * @param values to append.
   * @return a new Header Template with the values added.
   */
  public static HeaderTemplate appendLiteral(
      HeaderTemplate headerTemplate, Iterable<String> values) {
    LinkedHashSet<String> headerValues = new LinkedHashSet<>(headerTemplate.getValues());
    headerValues.addAll(
        StreamSupport.stream(values.spliterator(), false)
            .filter(Util::isNotBlank)
            .collect(Collectors.toCollection(LinkedHashSet::new)));
    return literal(headerTemplate.getName(), headerValues);
  }

  /**
   * Create a new Header Template.
   *
   * @param name of the Header.
   * @param values for the Header.
   * @param charset to use when encoding the values.
   */
  private HeaderTemplate(String name, Iterable<String> values, Charset charset) {
    this(name, values, charset, false);
  }

  /**
   * Create a new Header Template.
   *
   * @param name of the header
   * @param values of the header
   * @param charset for the header
   * @param literal indicator. Will treat all values as literals instead of possible expressions.
   */
  private HeaderTemplate(String name, Iterable<String> values, Charset charset, boolean literal) {
    validateName(name);
    this.name = name;

    for (String value : values) {
      if (value == null || value.isEmpty()) {
        /* skip */
        continue;
      }

      if (literal) {
        this.values.add(
            new Template(
                ExpansionOptions.ALLOW_UNRESOLVED,
                EncodingOptions.NOT_REQUIRED,
                false,
                charset,
                Collections.singletonList(Literal.create(value))));
      } else {
        this.values.add(
            new Template(
                value, ExpansionOptions.REQUIRED, EncodingOptions.NOT_REQUIRED, false, charset));
      }
    }
  }

  public Collection<String> getValues() {
    return Collections.unmodifiableList(
        this.values.stream()
            .map(Template::toString)
            .map(HeaderTemplate::stripCrlf)
            .collect(Collectors.toList()));
  }

  public List<String> getVariables() {
    List<String> variables = new ArrayList<>();
    for (Template template : this.values) {
      variables.addAll(template.getVariables());
    }
    return Collections.unmodifiableList(variables);
  }

  public String getName() {
    return this.name;
  }

  public String expand(Map<String, ?> variables) {
    return this.expand(variables, true);
  }

  /**
   * Expand the header values.
   *
   * @param variables containing the values for expansion.
   * @param decodeSlash if a <code>%2F</code> in a scalar value is decoded to a slash, {@code false}
   *     leaves it as written.
   * @return the expanded header value.
   * @since 13.20
   */
  public String expand(Map<String, ?> variables, boolean decodeSlash) {
    List<String> expanded = new ArrayList<>();
    if (!this.values.isEmpty()) {
      for (Template template : this.values) {
        String result = template.expand(variables, decodeSlash);

        if (result == null) {
          /* ignore unresolved values */
          continue;
        }

        expanded.add(stripCrlf(result));
      }
    }

    StringBuilder result = new StringBuilder();
    if (!expanded.isEmpty()) {
      result.append(String.join(", ", expanded));
    }

    return result.toString();
  }

  /**
   * Removes carriage return and line feed characters from a resolved header value. Values are
   * written to the header verbatim, so a CR or LF in a value would terminate the header line and
   * inject additional headers.
   *
   * @param value to sanitise.
   * @return the value without CR or LF characters.
   */
  private static String stripCrlf(String value) {
    return value.replace("\r", "").replace("\n", "");
  }

    /**
     * Rejects a header name that is not an RFC 9110 token. Names are written to the request line
     * verbatim followed by {@code ": "} and the value, so a name containing a colon, whitespace or
     * CR/LF (for example a runtime {@code @HeaderMap} key such as {@code "Injected: evil"}) would be
     * parsed by the receiving server as a different header than the one the caller named.
     *
     * @param name to validate.
     */
    private static void validateName(String name) {
      for (int i = 0; i < name.length(); i++) {
        char c = name.charAt(i);
        boolean token =
            (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
        if (!token) {
          throw new IllegalArgumentException("invalid header name: " + name);
        }
      }
    }
}
