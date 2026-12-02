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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs the <a href="https://github.com/uri-templates/uritemplate-test">uritemplate-test</a> suite
 * against {@link UriTemplate} with {@link Expressions#RFC6570_PROPERTY} enabled.
 *
 * <p>{@code uritemplate-test/feign-expectations.json} pins the result of every case the suite
 * leaves open: {@code orderings} holds the single output feign produces where the suite accepts
 * several map orderings, and {@code deviations} holds the output of every case where feign
 * intentionally differs from the RFC, tagged with a {@link Deviation}.
 */
class UriTemplateRfc6570Test {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String DIRECTORY = "/uritemplate-test/";
  private static final List<String> SUITES =
      Arrays.asList(
          "spec-examples.json",
          "spec-examples-by-section.json",
          "extended-tests.json",
          "negative-tests.json");
  private static final JsonNode EXPECTATIONS = read("feign-expectations.json");

  enum Deviation {
    /** {@code :} introduces a feign regular expression, so {@code {v:3}} is not a prefix. */
    PREFIX_IS_REGEX,
    /** A single variable {@code {m}} or {@code {;m}} expands maps as {@code k=v} pairs. */
    MAP_AS_PAIRS,
    /** {@code {;list}} repeats the name for every member and {@code {;empty}} keeps the '='. */
    PATH_STYLE_REPEATS_NAME,
    /** Values that are already pct-encoded are not encoded again by {@code {v}}. */
    PRE_ENCODED_VALUES,
    /** A template whose expressions are all undefined expands to {@code null}. */
    EMPTY_EXPANSION_IS_NULL,
    /** Variable names may also contain {@code -}, {@code $}, {@code [} and {@code ]}. */
    LENIENT_VARIABLE_NAMES,
    /** Malformed expressions are kept as pct-encoded literals instead of failing. */
    MALFORMED_IS_LITERAL
  }

  @AfterEach
  void disableRfc6570() {
    System.clearProperty(Expressions.RFC6570_PROPERTY);
  }

  static Stream<TckCase> cases() {
    List<TckCase> cases = new ArrayList<>();
    for (String suite : SUITES) {
      fields(read(suite))
          .forEach(
              group -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> variables =
                    MAPPER.convertValue(group.getValue().get("variables"), LinkedHashMap.class);
                for (JsonNode testCase : group.getValue().get("testcases")) {
                  cases.add(
                      new TckCase(
                          suite,
                          group.getKey(),
                          testCase.get(0).asText(),
                          testCase.get(1),
                          variables));
                }
              });
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("cases")
  void tck(TckCase tckCase) {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    UriTemplate template = UriTemplate.create(tckCase.template, true, StandardCharsets.UTF_8);

    Optional<JsonNode> deviation = tckCase.pinned("deviations");
    if (deviation.isPresent()) {
      JsonNode pinned = deviation.get();
      assertThat(Deviation.valueOf(pinned.get("reason").asText())).isNotNull();
      if (pinned.has("throws")) {
        assertThatThrownBy(() -> template.expand(tckCase.variables))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not match the expression pattern");
        assertThat(pinned.get("throws").asText()).isEqualTo("IllegalArgumentException");
        return;
      }
      String output = pinned.get("output").isNull() ? null : pinned.get("output").asText();
      assertThat(template.expand(tckCase.variables)).isEqualTo(output);
      assertThat(tckCase.accepts(output)).as("deviation is RFC compliant, remove it").isFalse();
      return;
    }

    assertThat(tckCase.expected.isBoolean()).as("negative case needs a pinned deviation").isFalse();
    String expected = tckCase.expected.asText();
    if (tckCase.expected.isArray()) {
      expected =
          tckCase
              .pinned("orderings")
              .orElseThrow(() -> new AssertionError("ordering not pinned for " + tckCase))
              .asText();
      assertThat(tckCase.accepts(expected)).as("pinned ordering is not acceptable").isTrue();
    }
    assertThat(template.expand(tckCase.variables)).isEqualTo(expected);
  }

  @Test
  void pinnedExpectationsMatchSuiteCases() {
    List<String> known = new ArrayList<>();
    cases().forEach(tckCase -> known.add(tckCase.key()));
    for (String section : Arrays.asList("orderings", "deviations")) {
      fields(EXPECTATIONS.get(section))
          .forEach(
              suite ->
                  fields(suite.getValue())
                      .forEach(
                          group ->
                              fields(group.getValue())
                                  .forEach(
                                      template ->
                                          assertThat(known)
                                              .contains(
                                                  suite.getKey()
                                                      + " | "
                                                      + group.getKey()
                                                      + " | "
                                                      + template.getKey()))));
    }
  }

  @Test
  void operatorsAreLiteralsWhenDisabled() {
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("path", "foo/bar");
    variables.put("q", "1");
    variables.put("x", "1");
    variables.put("y", "2");

    assertThat(UriTemplate.create("/a/{+path}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a/%7B+path%7D");
    assertThat(UriTemplate.create("/a{?q,r}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a%7B?q,r%7D");
    assertThat(UriTemplate.create("/a/{x,y}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a/");
  }

  @Test
  void variableListAndExplodeResolveWhenEnabled() {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("x", "1");
    variables.put("y", "2");
    variables.put("list", Arrays.asList("a", "b"));

    UriTemplate template = UriTemplate.create("/a/{x,y}/{list*}{?list*}", StandardCharsets.UTF_8);

    assertThat(template.expand(variables)).isEqualTo("/a/1,2/a,b?list=a&list=b");
    assertThat(template.getVariables()).containsExactly("x", "y", "list", "list");
  }

  @Test
  void slashesFollowEncodeSlash() {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("segment", "a/b");

    assertThat(UriTemplate.create("{/segment}", false, StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a/b");
    assertThat(UriTemplate.create("{/segment}", true, StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a%2Fb");
  }

  @Test
  void headerTemplatesIgnoreOperators() {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");

    assertThat(HeaderTemplate.create("X-Path", Arrays.asList("{+path}")).getVariables()).isEmpty();
  }

  private static JsonNode read(String name) {
    try (InputStream input = UriTemplateRfc6570Test.class.getResourceAsStream(DIRECTORY + name)) {
      return MAPPER.readTree(input);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Stream<Entry<String, JsonNode>> fields(JsonNode node) {
    List<Entry<String, JsonNode>> fields = new ArrayList<>();
    Iterator<Entry<String, JsonNode>> iterator = node.fields();
    iterator.forEachRemaining(fields::add);
    return fields.stream();
  }

  static final class TckCase {

    private final String suite;
    private final String group;
    private final String template;
    private final JsonNode expected;
    private final Map<String, Object> variables;

    TckCase(
        String suite,
        String group,
        String template,
        JsonNode expected,
        Map<String, Object> variables) {
      this.suite = suite;
      this.group = group;
      this.template = template;
      this.expected = expected;
      this.variables = variables;
    }

    String key() {
      return suite + " | " + group + " | " + template;
    }

    Optional<JsonNode> pinned(String section) {
      return Optional.ofNullable(EXPECTATIONS.get(section).get(suite))
          .map(groups -> groups.get(group))
          .map(templates -> templates.get(template));
    }

    boolean accepts(String output) {
      if (expected.isArray()) {
        for (JsonNode candidate : expected) {
          if (candidate.asText().equals(output)) {
            return true;
          }
        }
        return false;
      }
      return expected.isTextual() && expected.asText().equals(output);
    }

    @Override
    public String toString() {
      return key();
    }
  }
}
