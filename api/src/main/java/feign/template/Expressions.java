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

import feign.Param.Expander;
import feign.Util;
import java.lang.reflect.Array;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class Expressions {

  /**
   * System property controlling the maximum allowed length of a single expression. Defaults to
   * {@link #DEFAULT_MAX_EXPRESSION_LENGTH}. Setting it to {@code 0} (or any non-positive value)
   * disables the length check entirely.
   */
  static final String MAX_EXPRESSION_LENGTH_PROPERTY = "feign.template.expression.maxLength";

  private static final int DEFAULT_MAX_EXPRESSION_LENGTH = 10000;

  /**
   * System property enabling the RFC 6570 Level 2 to 4 operators ({@code + # . / ; ? &}),
   * multi-variable expressions and the explode modifier in uri and query templates. Disabled by
   * default.
   */
  public static final String RFC6570_PROPERTY = "feign.template.rfc6570";

  private static final String PATH_STYLE_OPERATOR = ";";

  /**
   * Literals may be present and preceded the expression.
   *
   * <p>The expression part must start with a '{' and end with a '}'. The contents of the expression
   * may start with an RFC Operator or the operators reserved by the rfc: Level 2 Operators: '+' and
   * '#' Level 3 Operators: '.' and '/' and ';' and '?' and '&' Reserved Operators: '=' and ',' and
   * '!' and '@' and '|'
   *
   * <p>The RFC specifies that '{' or '}' or '(' or ')' or'$' is are illegal characters. Feign does
   * not honor this portion of the RFC Expressions allow '$' characters for Collection expansions,
   * and all other characters are legal as a regular expression may be passed as a Value Modifier in
   * Feign
   *
   * <p>This is not a complete implementation of the rfc
   *
   * <p><a href="https://www.rfc-editor.org/rfc/rfc6570#section-2.2">RFC 6570 Expressions</a>
   */
  static final Pattern EXPRESSION_PATTERN = Pattern.compile("^(\\{([+#./;?&=,!@|]?)(.+)\\})$");

  private static final String VARIABLE_NAME =
      "(?:[\\w-\\[\\]$]|%[0-9A-Fa-f]{2})(?:\\.?(?:[\\w-\\[\\]$]|%[0-9A-Fa-f]{2}))*+";

  private static final String VARIABLE_SPEC = VARIABLE_NAME + "\\*?";

  // Partially From:
  // https://stackoverflow.com/questions/29494608/regex-for-uri-templates-rfc-6570-wanted -- I
  // suspect much of the codebase could be refactored around the example regex there
  /**
   * A pattern for matching possible variable names.
   *
   * <p>This pattern accepts characters allowed in RFC 6570 Section 2.3 It also allows the
   * characters feign has allowed in the past "[]-$"
   *
   * <p>The RFC specifies that a variable name followed by a ':' should be a max-length
   * specification. Feign deviates from the rfc in that the ':' value modifier is used to mark a
   * regular expression.
   */
  static final Pattern VARIABLE_LIST_PATTERN =
      Pattern.compile("(?:" + VARIABLE_SPEC + ",)*+" + VARIABLE_NAME + "(?::.*|\\*)?");

  private static final Pattern OPERATOR_EXPRESSION_PATTERN =
      Pattern.compile("^\\{([+#./;?&]?)(" + VARIABLE_SPEC + "(?:," + VARIABLE_SPEC + ")*+)\\}$");

  static boolean isRfc6570OperatorsEnabled() {
    return Boolean.getBoolean(RFC6570_PROPERTY);
  }

  public static Expression create(final String value) {
    return create(value, false);
  }

  static Expression create(final String value, boolean operatorsEnabled) {

    /* remove the start and end braces */
    final String expression = stripBraces(value);
    if (expression == null || expression.isEmpty()) {
      throw new IllegalArgumentException("an expression is required.");
    }

    /*
     * Check if the expression is too long. The limit is configurable through the
     * "feign.template.expression.maxLength" system property and can be disabled by setting it to a
     * non-positive value.
     */
    final int maxExpressionLength =
        Integer.getInteger(MAX_EXPRESSION_LENGTH_PROPERTY, DEFAULT_MAX_EXPRESSION_LENGTH);
    if (maxExpressionLength > 0 && expression.length() > maxExpressionLength) {
      throw new IllegalArgumentException(
          "expression is too long. Max length: " + maxExpressionLength);
    }

    if (operatorsEnabled) {
      Expression operatorExpression = OperatorExpression.create(value);
      if (operatorExpression != null) {
        return operatorExpression;
      }
    }

    /* create a new regular expression matcher for the expression */
    String variableName = null;
    String variablePattern = null;
    String operator = null;
    Matcher matcher = EXPRESSION_PATTERN.matcher(value);
    if (matcher.matches()) {
      /* grab the operator */
      operator = matcher.group(2).trim();

      /* we have a valid variable expression, extract the name from the first group */
      variableName = matcher.group(3).trim();
      if (variableName.contains(":")) {
        /* split on the colon and ensure the size of parts array must be 2 */
        String[] parts = variableName.split(":", 2);
        variableName = parts[0];
        variablePattern = parts[1];
      }

      /* look for nested expressions */
      if (variableName.contains("{")) {
        /* nested, literal */
        return null;
      }
    }

    /*
     * The value modifier after the ':' is compiled as a regular expression. When the chunk is a
     * dynamic value (for example a header-map value that happens to contain '{' and ':') the
     * modifier is not a valid pattern, so treat the chunk as a literal instead of letting the
     * PatternSyntaxException escape.
     */
    try {
      /* check for an operator */
      if (PATH_STYLE_OPERATOR.equalsIgnoreCase(operator)) {
        return new PathStyleExpression(variableName, variablePattern);
      }

      /* default to simple */
      // Return null if it can't be validated as a Simple Expression -- Probably a Literal
      return SimpleExpression.isSimpleExpression(value)
          ? new SimpleExpression(variableName, variablePattern)
          : null;
    } catch (PatternSyntaxException e) {
      return null;
    }
  }

  private static String stripBraces(String expression) {
    if (expression == null) {
      return null;
    }
    if (expression.startsWith("{") && expression.endsWith("}")) {
      return expression.substring(1, expression.length() - 1);
    }
    return expression;
  }

  /**
   * Expression that adheres to Simple String Expansion as outlined in <a
   * href="https://tools.ietf.org/html/rfc6570#section-3.2.2>Simple String Expansion (Level 1)</a>
   */
  static class SimpleExpression extends Expression {

    private static final String DEFAULT_SEPARATOR = ",";
    protected String separator = DEFAULT_SEPARATOR;
    private boolean nameRequired = false;

    SimpleExpression(String name, String pattern) {
      super(name, pattern);
    }

    SimpleExpression(String name, String pattern, String separator, boolean nameRequired) {
      this(name, pattern);
      this.separator = separator;
      this.nameRequired = nameRequired;
    }

    protected String encode(Object value) {
      return UriUtils.encode(value.toString(), Util.UTF_8);
    }

    @Override
    String expand(Map<String, ?> variables, boolean encode, Charset charset) {
      Object value = variables.get(this.getName());
      return value == null ? null : this.expand(value, encode);
    }

    @SuppressWarnings("unchecked")
    protected String expand(Object variable, boolean encode) {
      StringBuilder expanded = new StringBuilder();
      if (Iterable.class.isAssignableFrom(variable.getClass())) {
        expanded.append(this.expandIterable((Iterable<?>) variable));
      } else if (variable.getClass().isArray()) {
        /* arrays, including arrays of primitives, are expanded like any other collection */
        expanded.append(this.expandIterable(valuesOf(variable)));
      } else if (Map.class.isAssignableFrom(variable.getClass())) {
        expanded.append(this.expandMap((Map<String, ?>) variable));
      } else if (Optional.class.isAssignableFrom(variable.getClass())) {
        Optional<?> optional = (Optional) variable;
        if (optional.isPresent()) {
          expanded.append(this.expand(optional.get(), encode));
        } else {
          if (!this.nameRequired) {
            return null;
          }
          expanded.append(this.encode(this.getName())).append("=");
        }
      } else {
        if (this.nameRequired) {
          expanded.append(this.encode(this.getName())).append("=");
        }
        expanded.append((encode) ? encode(variable) : variable);
      }

      /* return the string value of the variable */
      String result = expanded.toString();
      if (!this.matches(result)) {
        throw new IllegalArgumentException(
            "Value " + expanded + " does not match the expression pattern: " + this.getPattern());
      }
      return result;
    }

    protected String expandIterable(Iterable<?> values) {
      StringBuilder result = new StringBuilder();
      boolean first = true;
      for (Object value : values) {
        if (value == null) {
          /* skip */
          continue;
        }

        /* separate members, but never add a leading or trailing separator */
        if (!first) {
          result.append(this.separator);
        }
        first = false;

        if (this.nameRequired) {
          result.append(this.encode(this.getName())).append("=");
        }

        /* empty members expand to an empty string, they still count as a member */
        result.append(this.encode(value));
      }

      /* return the expanded value */
      return result.toString();
    }

    protected String expandMap(Map<String, ?> values) {
      StringBuilder result = new StringBuilder();

      for (Entry<String, ?> entry : values.entrySet()) {
        String name = this.encode(entry.getKey());
        for (Object value : valuesOf(entry.getValue())) {
          if (value != null) {
            this.appendNamedValue(result, name, value.toString());
          }
        }
      }
      return result.toString();
    }

    static Iterable<?> valuesOf(Object raw) {
      if (raw instanceof Iterable) {
        return (Iterable<?>) raw;
      }
      if (raw != null && raw.getClass().isArray()) {
        int length = Array.getLength(raw);
        List<Object> values = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
          values.add(Array.get(raw, i));
        }
        return values;
      }
      return Collections.singletonList(raw);
    }

    private void appendNamedValue(StringBuilder result, String encodedName, String value) {
      String encoded = this.encode(value);
      if (result.length() != 0) {
        result.append(this.separator);
      }
      result.append(encodedName).append("=");
      if (!encoded.isEmpty()) {
        result.append(encoded);
      }
    }

    protected static boolean isSimpleExpression(String expressionCandidate) {
      final Matcher matcher = EXPRESSION_PATTERN.matcher(expressionCandidate);
      return matcher.matches()
          && matcher.group(2).isEmpty() // Simple Expressions do not support any special operators
          && VARIABLE_LIST_PATTERN.matcher(matcher.group(3)).matches();
    }
  }

  public static class PathStyleExpression extends SimpleExpression implements Expander {

    public PathStyleExpression(String name, String pattern) {
      super(name, pattern, ";", true);
    }

    @Override
    protected String expand(Object variable, boolean encode) {
      return this.separator + super.expand(variable, encode);
    }

    @Override
    public String expand(Object value) {
      return this.expand(value, true);
    }

    @Override
    public String getValue() {
      if (this.getPattern() != null) {
        return "{" + this.separator + this.getName() + ":" + this.getPattern() + "}";
      }
      return "{" + this.separator + this.getName() + "}";
    }
  }

  /**
   * Expression using one of the <a href="https://www.rfc-editor.org/rfc/rfc6570#section-3.2">RFC
   * 6570 operators</a>, a variable list or the explode modifier. Single variable {@code {v}} and
   * {@code {;v}} expressions keep using {@link SimpleExpression} and {@link PathStyleExpression}.
   */
  static final class OperatorExpression extends Expression {

    private final String expressionLiteral;
    private final Operator operator;
    private final List<String> variableNames = new ArrayList<>();
    private final List<Boolean> explodeFlags = new ArrayList<>();

    private OperatorExpression(String expressionLiteral, Operator operator, String variableList) {
      super(null, null);
      this.expressionLiteral = expressionLiteral;
      this.operator = operator;
      for (String spec : variableList.split(",")) {
        boolean explode = spec.endsWith("*");
        this.variableNames.add(explode ? spec.substring(0, spec.length() - 1) : spec);
        this.explodeFlags.add(explode);
      }
    }

    static OperatorExpression create(String expressionLiteral) {
      Matcher matcher = OPERATOR_EXPRESSION_PATTERN.matcher(expressionLiteral);
      if (!matcher.matches()) {
        return null;
      }
      String operator = matcher.group(1);
      String variableList = matcher.group(2);
      boolean single = !variableList.contains(",") && !variableList.endsWith("*");
      if (single && (operator.isEmpty() || PATH_STYLE_OPERATOR.equals(operator))) {
        return null;
      }
      return new OperatorExpression(
          expressionLiteral, Operator.forPrefixOrSimple(operator), variableList);
    }

    @Override
    List<String> getVariableNames() {
      return Collections.unmodifiableList(this.variableNames);
    }

    @Override
    boolean expandsCollection(Map<String, ?> variables) {
      return false;
    }

    /**
     * Expand all variables of this expression.
     *
     * @return the expansion, or {@code null} when every variable is undefined.
     */
    @Override
    String expand(Map<String, ?> variables, boolean encode, Charset charset) {
      StringBuilder result = null;
      for (int i = 0; i < this.variableNames.size(); i++) {
        String variableName = this.variableNames.get(i);
        Object variableValue = variables.get(variableName);
        if (variableValue instanceof Optional) {
          variableValue = ((Optional<?>) variableValue).orElse(null);
        }
        if (variableValue == null) {
          continue;
        }
        String expanded =
            this.expandVariable(variableName, variableValue, this.explodeFlags.get(i), charset);
        if (expanded == null) {
          continue;
        }
        if (result == null) {
          result = new StringBuilder(this.operator.prefix);
        } else {
          result.append(this.operator.separator);
        }
        result.append(expanded);
      }
      return result == null ? null : result.toString();
    }

    private String expandVariable(
        String variableName, Object variableValue, boolean explode, Charset charset) {
      if (variableValue instanceof Map) {
        Map<?, ?> map = (Map<?, ?>) variableValue;
        return map.isEmpty() ? null : this.expandMap(variableName, map, explode, charset);
      }
      if (variableValue instanceof Iterable || variableValue.getClass().isArray()) {
        List<String> members = new ArrayList<>();
        for (Object member : SimpleExpression.valuesOf(variableValue)) {
          if (member != null) {
            members.add(member.toString());
          }
        }
        return members.isEmpty() ? null : this.expandList(variableName, members, explode, charset);
      }
      return this.expandScalar(variableName, variableValue.toString(), charset);
    }

    private String expandList(String name, List<String> members, boolean explode, Charset charset) {
      StringJoiner joiner = new StringJoiner(explode ? this.operator.separator : ",");
      for (String member : members) {
        joiner.add(
            explode ? this.expandScalar(name, member, charset) : this.encode(member, charset));
      }
      return (this.operator.named && !explode) ? name + "=" + joiner : joiner.toString();
    }

    private String expandMap(String name, Map<?, ?> map, boolean explode, Charset charset) {
      StringJoiner joiner = new StringJoiner(explode ? this.operator.separator : ",");
      boolean defined = false;
      for (Entry<?, ?> entry : map.entrySet()) {
        String key = this.encode(String.valueOf(entry.getKey()), charset);
        for (Object member : SimpleExpression.valuesOf(entry.getValue())) {
          if (member == null) {
            continue;
          }
          defined = true;
          if (explode) {
            joiner.add(this.expandNameValuePair(key, member.toString(), charset));
          } else {
            joiner.add(key).add(this.encode(member.toString(), charset));
          }
        }
      }
      if (!defined) {
        return null;
      }
      return (this.operator.named && !explode) ? name + "=" + joiner : joiner.toString();
    }

    private String expandScalar(String name, String value, Charset charset) {
      return this.operator.named
          ? this.expandNameValuePair(name, value, charset)
          : this.encode(value, charset);
    }

    private String expandNameValuePair(String name, String value, Charset charset) {
      if (value.isEmpty() && this.operator.named) {
        return name + this.operator.emptyValueSuffix;
      }
      return name + "=" + this.encode(value, charset);
    }

    private String encode(String value, Charset charset) {
      return this.operator.allowReserved
          ? UriUtils.encodeInternal(value, charset, true)
          : UriUtils.encode(value, charset);
    }

    @Override
    public String getValue() {
      return this.expressionLiteral;
    }
  }

  /**
   * Expansion policy of each operator, from <a
   * href="https://www.rfc-editor.org/rfc/rfc6570#appendix-A">RFC 6570 Appendix A</a>.
   */
  enum Operator {
    SIMPLE("", ",", false, "", false),
    RESERVED("", ",", false, "", true),
    FRAGMENT("#", ",", false, "", true),
    LABEL(".", ".", false, "", false),
    PATH_SEGMENT("/", "/", false, "", false),
    PATH_PARAMETER(";", ";", true, "", false),
    FORM_QUERY("?", "&", true, "=", false),
    FORM_QUERY_CONTINUATION("&", "&", true, "=", false);

    private final String prefix;
    private final String separator;
    private final boolean named;
    private final String emptyValueSuffix;
    private final boolean allowReserved;

    Operator(
        String prefix,
        String separator,
        boolean named,
        String emptyValueSuffix,
        boolean allowReserved) {
      this.prefix = prefix;
      this.separator = separator;
      this.named = named;
      this.emptyValueSuffix = emptyValueSuffix;
      this.allowReserved = allowReserved;
    }

    static Operator forPrefixOrSimple(String operatorPrefix) {
      switch (operatorPrefix) {
        case "+":
          return RESERVED;
        case "#":
          return FRAGMENT;
        case ".":
          return LABEL;
        case "/":
          return PATH_SEGMENT;
        case ";":
          return PATH_PARAMETER;
        case "?":
          return FORM_QUERY;
        case "&":
          return FORM_QUERY_CONTINUATION;
        default:
          return SIMPLE;
      }
    }
  }
}
