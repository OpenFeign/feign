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
import java.nio.charset.Charset;
import java.util.Map;

/**
 * Template for @{@link feign.Body} annotated Templates. Unresolved expressions are preserved as
 * literals and literals are not URI encoded.
 */
public final class BodyTemplate extends Template {

  private static final String JSON_TOKEN_START = "{";
  private static final String JSON_TOKEN_END = "}";
  private static final String JSON_TOKEN_START_ENCODED = "%7B";
  private static final String JSON_TOKEN_END_ENCODED = "%7D";
  private boolean json = false;

  /**
   * Create a new Body Template.
   *
   * @param template to parse.
   * @return a Body Template instance.
   */
  public static BodyTemplate create(String template) {
    return new BodyTemplate(template, Util.UTF_8);
  }

  /**
   * Create a new Body Template.
   *
   * @param template to parse.
   * @param charset to use when encoding the template.
   * @return a Body Template instance.
   */
  public static BodyTemplate create(String template, Charset charset) {
    return new BodyTemplate(template, charset);
  }

  private BodyTemplate(String value, Charset charset) {
    super(value, ExpansionOptions.ALLOW_UNRESOLVED, EncodingOptions.NOT_REQUIRED, false, charset);
    if (value.startsWith(JSON_TOKEN_START_ENCODED) && value.endsWith(JSON_TOKEN_END_ENCODED)) {
      this.json = true;
    }
  }

  @Override
  public String expand(Map<String, ?> variables) {
    return this.expand(variables, true);
  }

  /**
   * Expand the template.
   *
   * @param variables containing the values for expansion.
   * @param decodeSlash if a <code>%2F</code> in a scalar value is decoded to a slash, {@code false}
   *     leaves it as written.
   * @return the expanded body.
   * @since 13.20
   */
  @Override
  public String expand(Map<String, ?> variables, boolean decodeSlash) {
    return this.expand(variables, decodeSlash, true);
  }

  /**
   * Expand the template.
   *
   * @param variables containing the values for expansion.
   * @param decodeSlash if a <code>%2F</code> in a scalar value is decoded to a slash, {@code false}
   *     leaves it as written.
   * @param decodeBraces if a <code>%7B</code> or <code>%7D</code> in a scalar value of a JSON
   *     template is decoded to a brace, {@code false} leaves it as written. The template text and
   *     collection members are decoded either way.
   * @return the expanded body.
   * @since 13.21
   */
  public String expand(Map<String, ?> variables, boolean decodeSlash, boolean decodeBraces) {
    String expanded = super.expand(variables, decodeSlash);
    return this.json && decodeBraces ? restoreBraces(expanded) : expanded;
  }

  @Override
  String finishChunk(TemplateChunk chunk, String expanded, Map<String, ?> variables) {
    return this.json && !isScalarValue(chunk, variables) ? restoreBraces(expanded) : expanded;
  }

  private static boolean isScalarValue(TemplateChunk chunk, Map<String, ?> variables) {
    if (!(chunk instanceof Expression)) {
      return false;
    }
    Expression expression = (Expression) chunk;
    return !expression.isUndefined(variables) && !expression.expandsCollection(variables);
  }

  private static String restoreBraces(String value) {
    return value
        .replace(JSON_TOKEN_START_ENCODED, JSON_TOKEN_START)
        .replace(JSON_TOKEN_END_ENCODED, JSON_TOKEN_END);
  }
}
