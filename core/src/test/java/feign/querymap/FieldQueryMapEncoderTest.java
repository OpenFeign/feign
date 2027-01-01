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
package feign.querymap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import feign.Param;
import feign.QueryMapEncoder;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Test for {@link FieldQueryMapEncoder} */
class FieldQueryMapEncoderTest {

  private final QueryMapEncoder encoder = new FieldQueryMapEncoder();

  @Test
  void defaultEncoder_acceptNullValue() {
    assertThat(encoder.encode(null))
        .as("Empty map should be returned")
        .isEqualTo(Collections.EMPTY_MAP);
  }

  @Test
  void defaultEncoder_recordComponentsWithValues() {
    final RecordPojo recordPojo = new RecordPojo("alice", "s3cret");

    final Map<String, Object> encodedMap = encoder.encode(recordPojo);

    assertThat(encodedMap)
        .as("Unexpected encoded query map")
        .containsOnly(entry("username", "alice"), entry("password", "s3cret"));
  }

  record RecordPojo(String username, String password) {}

  @Test
  void defaultEncoder_normalClassWithValues() {
    final Map<String, Object> expected = new HashMap<>();
    expected.put("foo", "fooz");
    expected.put("bar", "barz");
    final NormalObject normalObject = new NormalObject("fooz", "barz");

    final Map<String, Object> encodedMap = encoder.encode(normalObject);

    assertThat(encodedMap).as("Unexpected encoded query map").isEqualTo(expected);
  }

  @Test
  void defaultEncoder_normalClassWithOutValues() {
    final NormalObject normalObject = new NormalObject(null, null);

    final Map<String, Object> encodedMap = encoder.encode(normalObject);

    assertThat(encodedMap.isEmpty())
        .as("Non-empty map generated from null getter: " + encodedMap)
        .isTrue();
  }

  @Test
  void defaultEncoder_withOverriddenParamName() {
    HashSet<Object> expectedNames = new HashSet<>();
    expectedNames.add("fooAlias");
    expectedNames.add("bar");
    final NormalObjectWithOverriddenParamName normalObject =
        new NormalObjectWithOverriddenParamName("fooz", "barz");

    final Map<String, Object> encodedMap = encoder.encode(normalObject);

    assertThat(encodedMap.keySet()).as("@Param ignored").isEqualTo(expectedNames);
  }

  @Test
  void defaultEncoder_withParamExpander() {
    final ObjectWithParamExpander object =
        new ObjectWithParamExpander("fooz", Arrays.asList("a", null, "b"), "barz", "bazz");

    final Map<String, Object> encodedMap = encoder.encode(object);

    assertThat(encodedMap)
        .as("@Param expander ignored")
        .containsOnly(
            entry("fooAlias", "FOOZ"),
            entry("list", Arrays.asList("A", null, "B")),
            entry("bar", "barz"));
  }

  @Test
  void defaultEncoder_ignoresStaticNonnullFields() {
    final StaticFieldObject object = new StaticFieldObject("presentValue", null, "aliasedValue");

    final Map<String, Object> encodedMap = encoder.encode(object);

    assertThat(encodedMap)
        .as("Non-null static fields must not be encoded")
        .doesNotContainKeys("serialVersionUID", "staticMutable", "staticAlias")
        .containsOnly(entry("present", "presentValue"), entry("instanceAlias", "aliasedValue"));
  }

  @Test
  void defaultEncoder_ignoresInheritedStaticConstant() {
    final SubClassWithStaticConstant object =
        new SubClassWithStaticConstant("inheritedValue", "own");
    assertThat(encoder.encode(object))
        .as("Inherited static constant must not be encoded")
        .doesNotContainKey("INHERITED_STATIC")
        .containsOnly(entry("inheritedInstance", "inheritedValue"), entry("ownAlias", "own"));

    object.own = "changed";

    assertThat(encoder.encode(object))
        .as("Re-encoding must reflect changed instance values")
        .containsOnly(entry("inheritedInstance", "inheritedValue"), entry("ownAlias", "changed"));
  }

  class NormalObject {

    private NormalObject(String foo, String bar) {
      this.foo = foo;
      this.bar = bar;
    }

    private final String foo;
    private final String bar;
  }

  class NormalObjectWithOverriddenParamName {

    private NormalObjectWithOverriddenParamName(String foo, String bar) {
      this.foo = foo;
      this.bar = bar;
    }

    @Param("fooAlias")
    private final String foo;

    private final String bar;
  }

  class ObjectWithParamExpander {

    private ObjectWithParamExpander(String foo, List<String> list, String bar, String baz) {
      this.foo = foo;
      this.list = list;
      this.bar = bar;
      this.baz = baz;
    }

    @Param(value = "fooAlias", expander = UpperCaseExpander.class)
    private final String foo;

    @Param(expander = UpperCaseExpander.class)
    private final List<String> list;

    private final String bar;

    @Param(expander = NullExpander.class)
    private final String baz;
  }

  static class UpperCaseExpander implements Param.Expander {

    @Override
    public String expand(Object value) {
      return value.toString().toUpperCase();
    }
  }

  static class NullExpander implements Param.Expander {

    @Override
    public String expand(Object value) {
      return null;
    }
  }

  private static class StaticFieldObject {

    private static final long serialVersionUID = 1L;
    private static String staticMutable = "staticValue";

    @Param("staticAlias")
    private static String staticAlias = "staticAliasValue";

    private final String present;

    private final String absent;

    @Param("instanceAlias")
    private final String aliased;

    private StaticFieldObject(String present, String absent, String aliased) {
      this.present = present;
      this.absent = absent;
      this.aliased = aliased;
    }
  }

  private static class BaseClassWithStaticConstant {

    private static final String INHERITED_STATIC = "inheritedStaticValue";

    private final String inheritedInstance;

    private BaseClassWithStaticConstant(String inheritedInstance) {
      this.inheritedInstance = inheritedInstance;
    }
  }

  private static class SubClassWithStaticConstant extends BaseClassWithStaticConstant {

    @Param("ownAlias")
    private String own;

    private SubClassWithStaticConstant(String inheritedInstance, String own) {
      super(inheritedInstance);
      this.own = own;
    }
  }
}
