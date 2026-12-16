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
import feign.Util;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
  private static final String TCK_RESOURCE_DIRECTORY = "/uritemplate-test/";
  private static final List<String> SUITES =
      Arrays.asList(
          "spec-examples.json",
          "spec-examples-by-section.json",
          "extended-tests.json",
          "negative-tests.json");
  private static final JsonNode EXPECTATIONS = readUriTemplateTestJson("feign-expectations.json");

  enum Deviation {
    PREFIX_IS_REGEX,
    MAP_AS_PAIRS,
    PATH_STYLE_REPEATS_NAME,
    PRE_ENCODED_VALUES,
    EMPTY_EXPANSION_IS_NULL,
    LENIENT_VARIABLE_NAMES,
    MALFORMED_IS_LITERAL
  }

  @AfterEach
  void clearRfc6570Property() {
    System.clearProperty(Expressions.RFC6570_PROPERTY);
  }

  static Stream<TckCase> readTckCases() {
    List<TckCase> tckCases = new ArrayList<>();
    for (String suite : SUITES) {
      streamFields(readUriTemplateTestJson(suite))
          .forEach(group -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> variables =
                MAPPER.convertValue(group.getValue().get("variables"), LinkedHashMap.class);
            for (JsonNode testCase : group.getValue().get("testcases")) {
              tckCases.add(
                  new TckCase(
                      suite, group.getKey(), testCase.get(0).asText(), testCase.get(1), variables));
            }
          });
    }
    return tckCases.stream();
  }

  @ParameterizedTest
  @MethodSource("readTckCases")
  void expansionMatchesSuiteExpectationOrPinnedDeviation(TckCase tckCase) {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    UriTemplate template = UriTemplate.create(tckCase.template, true, StandardCharsets.UTF_8);

    Optional<JsonNode> deviation = tckCase.findPinnedExpectation("deviations");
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
      assertThat(tckCase.isExpectedOutput(output))
          .as("deviation is RFC compliant, remove it")
          .isFalse();
      return;
    }

    assertThat(tckCase.expected.isBoolean()).as("negative case needs a pinned deviation").isFalse();
    String expected = tckCase.expected.asText();
    if (tckCase.expected.isArray()) {
      expected =
          tckCase
              .findPinnedExpectation("orderings")
              .orElseThrow(() -> new AssertionError("ordering not pinned for " + tckCase))
              .asText();
      assertThat(tckCase.isExpectedOutput(expected))
          .as("pinned ordering is not acceptable")
          .isTrue();
    }
    assertThat(template.expand(tckCase.variables)).isEqualTo(expected);
  }

  @Test
  void pinnedExpectationsMatchSuiteCases() {
    List<String> suiteCaseKeys = new ArrayList<>();
    readTckCases().forEach(tckCase -> suiteCaseKeys.add(tckCase.getSuiteGroupTemplateKey()));
    for (String section : Arrays.asList("orderings", "deviations")) {
      streamFields(EXPECTATIONS.get(section))
          .forEach(suite ->
              streamFields(suite.getValue())
                  .forEach(group ->
                      streamFields(group.getValue())
                          .forEach(template ->
                              assertThat(suiteCaseKeys)
                                  .contains(
                                      suite.getKey()
                                          + " | "
                                          + group.getKey()
                                          + " | "
                                          + template.getKey()))));
    }
  }

  @Test
  void operatorsAndVariableListsAreNotExpandedWhenDisabled() {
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
  void operatorQueryNameIsUnresolvedOnlyWhenEveryVariableIsUndefined() {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    QueryTemplate template = QueryTemplate.create("{&q,r}", Collections.emptyList(), Util.UTF_8);

    assertThat(template.expand(Collections.singletonMap("q", Collections.emptyList()))).isNull();
    assertThat(template.expand(Collections.singletonMap("r", Collections.emptyList()))).isNull();
    assertThat(template.expand(Collections.emptyMap())).isEqualTo("%7B&q,r%7D");
  }

  @Test
  void mapWithOnlyUndefinedValuesIsUndefined() {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("keys", Collections.singletonMap("unused", null));
    variables.put("x", "1");

    assertThat(UriTemplate.create("/a{;keys*,x}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a;x=1");
    assertThat(UriTemplate.create("/a{;keys,x}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a;x=1");
    assertThat(UriTemplate.create("/a{?keys*,x}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a?x=1");
    assertThat(UriTemplate.create("/a{/keys*,x}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a/1");
  }

  @Test
  void mapExpandsOnlyItsDefinedValues() {
    System.setProperty(Expressions.RFC6570_PROPERTY, "true");
    Map<String, Object> keys = new LinkedHashMap<>();
    keys.put("a", null);
    keys.put("b", "2");
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("keys", keys);
    variables.put("x", "1");

    assertThat(UriTemplate.create("/a{;keys*,x}", StandardCharsets.UTF_8).expand(variables))
        .isEqualTo("/a;b=2;x=1");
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

  private static JsonNode readUriTemplateTestJson(String fileName) {
    try (InputStream input =
        UriTemplateRfc6570Test.class.getResourceAsStream(TCK_RESOURCE_DIRECTORY + fileName)) {
      return MAPPER.readTree(input);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Stream<Entry<String, JsonNode>> streamFields(JsonNode node) {
    List<Entry<String, JsonNode>> fieldEntries = new ArrayList<>();
    Iterator<Entry<String, JsonNode>> iterator = node.fields();
    iterator.forEachRemaining(fieldEntries::add);
    return fieldEntries.stream();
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

    String getSuiteGroupTemplateKey() {
      return suite + " | " + group + " | " + template;
    }

    Optional<JsonNode> findPinnedExpectation(String section) {
      return Optional.ofNullable(EXPECTATIONS.get(section).get(suite))
          .map(groups -> groups.get(group))
          .map(templates -> templates.get(template));
    }

    boolean isExpectedOutput(String output) {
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
      return getSuiteGroupTemplateKey();
    }
  }
}
