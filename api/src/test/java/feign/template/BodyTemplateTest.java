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

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BodyTemplateTest {

  @Test
  void bodyTemplatesSupportJsonOnlyWhenEncoded() {
    String bodyTemplate =
        "%7B\"resize\": %7B\"method\": \"fit\",\"width\": {size},\"height\": {size}%7D%7D";
    BodyTemplate template = BodyTemplate.create(bodyTemplate);
    String expanded = template.expand(Collections.singletonMap("size", "100"));
    assertThat(expanded)
        .isEqualToIgnoringCase(
            "{\"resize\": {\"method\": \"fit\",\"width\": 100,\"height\": 100}}");
  }

  @Test
  void jsonBodyDecodesEncodedBracesInParameterValuesByDefault() {
    BodyTemplate template = BodyTemplate.create("%7B\"link\": \"{link}\"%7D");
    String link = "https://example.org/%7Bitem%7D%2Fdetails";
    assertThat(template.expand(Collections.singletonMap("link", link)))
        .isEqualTo("{\"link\": \"https://example.org/{item}/details\"}");
    assertThat(template.expand(Collections.singletonMap("link", link), false))
        .isEqualTo("{\"link\": \"https://example.org/{item}%2Fdetails\"}");
    assertThat(template.expand(Collections.singletonMap("link", link), false, true))
        .isEqualTo("{\"link\": \"https://example.org/{item}%2Fdetails\"}");
  }

  @Test
  void jsonBodyKeepsEncodedBracesInParameterValuesWhenAsked() {
    BodyTemplate template = BodyTemplate.create("%7B\"link\": \"{link}\"%7D");
    String link = "https://example.org/%7Bitem%7D%2Fdetails";
    assertThat(template.expand(Collections.singletonMap("link", link), true, false))
        .isEqualTo("{\"link\": \"https://example.org/%7Bitem%7D/details\"}");
    assertThat(template.expand(Collections.singletonMap("link", link), false, false))
        .isEqualTo("{\"link\": \"https://example.org/%7Bitem%7D%2Fdetails\"}");
  }

  @Test
  void jsonBodyRestoresTemplateBracesAroundKeptParameterValues() {
    BodyTemplate template =
        BodyTemplate.create("%7B\"outer\": %7B\"link\": \"{link}\", \"other\": \"{other}\"%7D%7D");
    assertThat(template.expand(Collections.singletonMap("link", "%7Ba%7D"), true, false))
        .isEqualTo("{\"outer\": {\"link\": \"%7Ba%7D\", \"other\": \"{other}\"}}");
  }

  @Test
  void jsonBodyRestoresBracesInCollectionMembersForBothSettings() {
    BodyTemplate template = BodyTemplate.create("%7B\"ids\": \"{ids}\"%7D");
    Map<String, Object> variables = Collections.singletonMap("ids", Arrays.asList("{a}", "b"));
    assertThat(template.expand(variables, true, true)).isEqualTo("{\"ids\": \"{a},b\"}");
    assertThat(template.expand(variables, true, false)).isEqualTo("{\"ids\": \"{a},b\"}");
  }

  @Test
  void bodyTemplatesKeepEncodedSlashesInExpandedValues() {
    /* body values are not uri encoded, so a %2F in a value is the caller's and is sent as is */
    BodyTemplate template = BodyTemplate.create("<path>{path}</path>");
    assertThat(template.expand(Collections.singletonMap("path", "a%2Fb"), false))
        .isEqualTo("<path>a%2Fb</path>");
  }

  @Test
  void bodyTemplatesDecodeEncodedSlashesInExpandedValuesByDefault() {
    BodyTemplate template = BodyTemplate.create("<path>{path}</path>");
    assertThat(template.expand(Collections.singletonMap("path", "a%2Fb")))
        .isEqualTo("<path>a/b</path>");
  }
}
