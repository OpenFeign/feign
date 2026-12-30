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
package feign.form;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ContentTypeTest {

  @Test
  void mediaTypeMatchingIgnoresCase() {
    assertThat(ContentType.of("Multipart/Form-Data; boundary=abc"))
        .isEqualTo(ContentType.MULTIPART);
    assertThat(ContentType.of("APPLICATION/X-WWW-FORM-URLENCODED; charset=UTF-8"))
        .isEqualTo(ContentType.URLENCODED);
  }

  @Test
  void mediaTypeMatchMustEndAtParameterSeparator() {
    assertThat(ContentType.of("multipart/form-dataXYZ")).isEqualTo(ContentType.UNDEFINED);
    assertThat(ContentType.of("application/x-www-form-urlencoded2"))
        .isEqualTo(ContentType.UNDEFINED);
    assertThat(ContentType.of("multipart/form-data ; boundary=abc"))
        .isEqualTo(ContentType.MULTIPART);
  }
}
