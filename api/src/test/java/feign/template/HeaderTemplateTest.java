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
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HeaderTemplateTest {

  @Test
  void it_should_throw_exception_when_name_is_null() {
    IllegalArgumentException exception =
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> HeaderTemplate.create(null, Collections.singletonList("test")))
            .actual();
    assertThat(exception.getMessage()).isEqualTo("name is required.");
  }

  @Test
  void it_should_throw_exception_when_name_is_empty() {
    IllegalArgumentException exception =
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> HeaderTemplate.create("", Collections.singletonList("test")))
            .actual();
    assertThat(exception.getMessage()).isEqualTo("name is required.");
  }

  @Test
  void it_should_throw_exception_when_value_is_null() {
    IllegalArgumentException exception =
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> HeaderTemplate.create("test", null))
            .actual();
    assertThat(exception.getMessage()).isEqualTo("values are required");
  }

  @Test
  void it_should_return_name() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("test", Arrays.asList("test 1", "test 2"));
    assertThat(headerTemplate.getName()).isEqualTo("test");
  }

  @Test
  void it_should_return_expanded() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("hello", Arrays.asList("emre", "savci", "{name}", "{missing}"));
    assertThat(headerTemplate.expand(Collections.emptyMap())).isEqualTo("emre, savci");
    assertThat(headerTemplate.expand(Collections.singletonMap("name", "firsts")))
        .isEqualTo("emre, savci, firsts");
  }

  @Test
  void it_should_return_expanded_literals() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("hello", Arrays.asList("emre", "savci", "{replace_me}"));
    assertThat(headerTemplate.expand(Collections.singletonMap("replace_me", "{}")))
        .isEqualTo("emre, savci, {}");
  }

  @Test
  void it_should_keep_encoded_slashes_in_expanded_values() {
    /* header values are not uri encoded, so a %2F in a value is the caller's and is sent as is */
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("location", Collections.singletonList("{url}"));
    assertThat(
            headerTemplate.expand(
                Collections.singletonMap("url", "https://example.com/a%2Fb"), false))
        .isEqualTo("https://example.com/a%2Fb");
  }

  @Test
  void it_should_decode_encoded_slashes_in_expanded_values_by_default() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("location", Collections.singletonList("{url}"));
    assertThat(headerTemplate.expand(Collections.singletonMap("url", "https://example.com/a%2Fb")))
        .isEqualTo("https://example.com/a/b");
  }

  @Test
  void it_should_keep_decoding_slashes_in_expanded_collections() {
    /* collection members are pct-encoded and their slashes decoded again, as before */
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("tags", Collections.singletonList("{tags}"));
    Map<String, ?> variables = Collections.singletonMap("tags", Arrays.asList("a/b", "c d"));
    assertThat(headerTemplate.expand(variables, false)).isEqualTo("a/b,c%20d");
    assertThat(headerTemplate.expand(variables)).isEqualTo("a/b,c%20d");
  }

  @Test
  void create_should_preserve_order() {
    /*
     * Since Java 7, HashSet order is stable within a since JVM process, so one of these assertions
     * should fail if a HashSet is used.
     */
    HeaderTemplate headerTemplateWithFirstOrdering =
        HeaderTemplate.create("hello", Arrays.asList("test 1", "test 2"));
    assertThat(new ArrayList<>(headerTemplateWithFirstOrdering.getValues()))
        .containsExactlyElementsOf(Arrays.asList("test 1", "test 2"));

    HeaderTemplate headerTemplateWithSecondOrdering =
        HeaderTemplate.create("hello", Arrays.asList("test 2", "test 1"));
    assertThat(new ArrayList<>(headerTemplateWithSecondOrdering.getValues()))
        .containsExactlyElementsOf(Arrays.asList("test 2", "test 1"));
  }

  @Test
  void append_should_preserve_order() {
    /*
     * Since Java 7, HashSet order is stable within a since JVM process, so one of these assertions
     * should fail if a HashSet is used.
     */
    HeaderTemplate headerTemplateWithFirstOrdering =
        HeaderTemplate.append(
            HeaderTemplate.create("hello", Collections.emptyList()),
            Arrays.asList("test 1", "test 2"));
    assertThat(new ArrayList<>(headerTemplateWithFirstOrdering.getValues()))
        .containsExactlyElementsOf(Arrays.asList("test 1", "test 2"));

    HeaderTemplate headerTemplateWithSecondOrdering =
        HeaderTemplate.append(
            HeaderTemplate.create("hello", Collections.emptyList()),
            Arrays.asList("test 2", "test 1"));
    assertThat(new ArrayList<>(headerTemplateWithSecondOrdering.getValues()))
        .containsExactlyElementsOf(Arrays.asList("test 2", "test 1"));
  }

  @Test
  void it_should_support_http_date() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("Expires", Collections.singletonList("{expires}"));
    assertThat(
            headerTemplate.expand(
                Collections.singletonMap("expires", "Wed, 4 Jul 2001 12:08:56 -0700")))
        .isEqualTo("Wed, 4 Jul 2001 12:08:56 -0700");
  }

  @Test
  void it_should_strip_crlf_from_expanded_values() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("X-Custom", Collections.singletonList("{value}"));
    assertThat(
            headerTemplate.expand(Collections.singletonMap("value", "legit\r\nX-Injected: evil")))
        .isEqualTo("legitX-Injected: evil");
  }

  @Test
  void it_should_strip_crlf_from_literal_values() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("X-Custom", Collections.singletonList("legit\r\nX-Injected: evil"));
    assertThat(new ArrayList<>(headerTemplate.getValues()))
        .containsExactly("legitX-Injected: evil");
    assertThat(headerTemplate.expand(Collections.emptyMap())).isEqualTo("legitX-Injected: evil");
  }

  @Test
  void it_should_reject_names_that_are_not_tokens() {
    for (String name :
        Arrays.asList(
            "Injected: evil",
            ":authority",
            "X-Test\r\nInjected: evil",
            "X\tTest",
            "X-Test\u0000",
            "X-Test\u007f",
            " X-Test",
            "X Test",
            "X-Test ",
            "X-{name}",
            "X/Y",
            "X[0]",
            "X@Y",
            "X(Y)",
            "X-\u00dcber")) {
      assertThatExceptionOfType(IllegalArgumentException.class)
          .isThrownBy(() -> HeaderTemplate.create(name, Collections.singletonList("v")))
          .withMessage("invalid header name: " + name);
      assertThatExceptionOfType(IllegalArgumentException.class)
          .isThrownBy(() -> HeaderTemplate.literal(name, Collections.singletonList("v")))
          .withMessage("invalid header name: " + name);
    }
  }

  @Test
  void it_should_accept_names_that_are_tokens() {
    for (String name : Arrays.asList("X-Custom_1.2", "!#$%&'*+-.^_`|~", "Content-Type")) {
      assertThat(HeaderTemplate.create(name, Collections.singletonList("v")).getName())
          .isEqualTo(name);
      assertThat(HeaderTemplate.literal(name, Collections.singletonList("v")).getName())
          .isEqualTo(name);
    }
  }

  @Test
  void it_should_support_json_literal_values() {
    HeaderTemplate headerTemplate =
        HeaderTemplate.create("CustomHeader", Collections.singletonList("{jsonParam}"));

    assertThat(
            headerTemplate.expand(
                Collections.singletonMap(
                    "jsonParam",
                    "{\"string\": \"val\", \"string2\": \"this should not be truncated\"}")))
        .isEqualTo("{\"string\": \"val\", \"string2\": \"this should not be truncated\"}");
  }

  @Test
  void append_keeps_existing_literals_literal() {
    HeaderTemplate literal = HeaderTemplate.literal("X-Custom", Arrays.asList("{name}", "{}"));

    HeaderTemplate appended = HeaderTemplate.append(literal, Arrays.asList("{name}", "{other}"));

    assertThat(appended.getVariables()).containsExactly("other");
    assertThat(appended.expand(Collections.singletonMap("name", "secret"))).isEqualTo("{name}, {}");
  }
}
