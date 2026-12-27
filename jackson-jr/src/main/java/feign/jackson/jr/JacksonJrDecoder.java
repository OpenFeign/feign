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
package feign.jackson.jr;

import com.fasterxml.jackson.jr.ob.JSON;
import com.fasterxml.jackson.jr.ob.JSONObjectException;
import com.fasterxml.jackson.jr.ob.JacksonJrExtension;
import feign.Response;
import feign.Util;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import feign.codec.JsonDecoder;
import feign.codec.PredicatedDecoder;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;

/**
 * A {@link JsonDecoder} that uses Jackson Jr to convert objects to String or byte representation.
 */
public class JacksonJrDecoder extends JacksonJrMapper
    implements Decoder, PredicatedDecoder, JsonDecoder {

  @FunctionalInterface
  protected interface Transformer {
    Object apply(JSON mapper, Reader reader) throws IOException;
  }

  public JacksonJrDecoder() {
    super();
  }

  /**
   * Construct with a custom {@link JSON} to use for decoding
   *
   * @param mapper the mapper to use
   */
  public JacksonJrDecoder(JSON mapper) {
    super(mapper);
  }

  /**
   * Construct with a series of {@link JacksonJrExtension} objects that are registered into the
   * {@link JSON}
   *
   * @param iterable the source of the extensions
   */
  public JacksonJrDecoder(Iterable<JacksonJrExtension> iterable) {
    super(iterable);
  }

  @Override
  public Object decode(Response response, Type type) throws IOException {

    Transformer transformer = findTransformer(response, type);

    if (response.status() == 404 || response.status() == 204) {
      return Util.emptyValueOf(type);
    }
    if (response.body() == null) {
      return null;
    }
    Reader reader = response.body().asReader(response.charset());
    if (!reader.markSupported()) {
      reader = new BufferedReader(reader, 1);
    }
    try {
      // Read the first byte to see if we have any data
      reader.mark(1);
      if (reader.read() == -1) {
        return null; // Eagerly returning null avoids "No content to map due to end-of-input"
      }
      reader.reset();
      return transformer.apply(mapper, reader);
    } catch (JSONObjectException e) {
      if (e.getCause() instanceof IOException) {
        throw (IOException) e.getCause();
      }
      throw e;
    } finally {
      Util.ensureClosed(reader);
    }
  }

  protected Transformer findTransformer(Response response, Type type) {
    if (type instanceof ParameterizedType) {
      Type rawType = ((ParameterizedType) type).getRawType();
      Type[] parameterType = ((ParameterizedType) type).getActualTypeArguments();
      if (rawType.equals(List.class)) {
        return (mapper, reader) -> mapper.listOfFrom((Class<?>) parameterType[0], reader);
      }
      if (rawType.equals(Map.class)) {
        return (mapper, reader) -> mapper.mapOfFrom((Class<?>) parameterType[1], reader);
      }
      type = rawType;
    }
    if (type instanceof Class) {
      Class<?> clazz = (Class<?>) type;
      // jackson-jr 2.23.0 throws exception when calling `beanFrom` with raw Map
      // See https://github.com/FasterXML/jackson-jr/issues/229
      if (clazz.equals(Map.class)) {
        return JSON::mapFrom;
      }
      return (mapper, reader) -> mapper.beanFrom(clazz, reader);
    }
    throw new DecodeException(500, "Cannot decode type: " + type.getTypeName(), response.request());
  }

  @Override
  public Object convert(Object object, Type type) throws IOException {
    String json = mapper.asString(object);
    if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      Type rawType = pt.getRawType();
      Type[] args = pt.getActualTypeArguments();
      if (rawType.equals(List.class)) {
        return mapper.listOfFrom((Class<?>) args[0], json);
      }
      if (rawType.equals(Map.class)) {
        return mapper.mapOfFrom((Class<?>) args[1], json);
      }
      type = rawType;
    }
    if (type instanceof Class) {
      Class<?> clazz = (Class<?>) type;
      // jackson-jr 2.23.0 throws exception when calling `beanFrom` with raw Map
      // See https://github.com/FasterXML/jackson-jr/issues/229
      if (clazz.equals(Map.class)) {
        return mapper.mapFrom(json);
      }
      return mapper.beanFrom(clazz, json);
    }
    throw new IOException("Cannot convert to type: " + type.getTypeName());
  }

  @Override
  public boolean canDecode(Response response, Type type) {
    return Util.isJsonContentType(response);
  }
}
