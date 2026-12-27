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
package feign.jackson3;

import static feign.Util.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Request;
import feign.Request.HttpMethod;
import feign.Response;
import feign.Util;
import feign.jackson3.Jackson3IteratorDecoder.Jackson3Iterator;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class Jackson3IteratorTest {

  @Test
  void decodesArraysAsElements() throws IOException {
    assertThat(iterator(int[].class, "[[1,2],[],[3]]"))
        .toIterable()
        .containsExactly(new int[] {1, 2}, new int[0], new int[] {3});
  }

  @Test
  void keepsNullElements() throws IOException {
    assertThat(iterator(Integer.class, "[null,1,null,3,null]"))
        .toIterable()
        .containsExactly(null, 1, null, 3, null);
  }

  @Test
  void nullBodyDecodesToEmptyIterator() throws IOException {
    assertThat(iterator(Integer.class, "null")).toIterable().isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "[1,2]", "[null]"})
  void staysExhaustedAfterResponseIsClosed(String json) throws IOException {
    InputStream inputStream =
        new BufferedInputStream(new ByteArrayInputStream(json.getBytes(UTF_8)));
    Jackson3Iterator<Integer> iterator = iterator(Integer.class, inputStream);

    iterator.forEachRemaining(_ -> {});

    assertThatThrownBy(inputStream::read).isInstanceOf(IOException.class);
    assertThat(iterator.hasNext()).isFalse();
    assertThat(iterator.hasNext()).isFalse();
    assertThatThrownBy(iterator::next).isInstanceOf(NoSuchElementException.class);
  }

  private <T> Jackson3Iterator<T> iterator(Class<T> type, String json) throws IOException {
    return iterator(type, new ByteArrayInputStream(json.getBytes(UTF_8)));
  }

  private <T> Jackson3Iterator<T> iterator(Class<T> type, InputStream body) throws IOException {
    Response response =
        Response.builder()
            .status(200)
            .reason("OK")
            .headers(Collections.emptyMap())
            .request(
                Request.create(HttpMethod.GET, "/api", Collections.emptyMap(), null, Util.UTF_8))
            .body(body, null)
            .build();
    return new Jackson3Iterator<>(
        type,
        JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build(),
        response,
        response.body().asReader(UTF_8));
  }
}
