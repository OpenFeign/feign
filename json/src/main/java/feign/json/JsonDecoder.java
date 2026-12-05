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
package feign.json;

import static java.lang.String.format;

import feign.Response;
import feign.Util;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import feign.codec.PredicatedDecoder;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Decodes responses using JSON-java.
 *
 * <p>Basic example with {@link feign.Feign.Builder}:
 *
 * <pre>
 *   interface GitHub {
 *
 *     {@literal @}RequestLine("GET /repos/{owner}/{repo}/contributors")
 *     JSONArray contributors({@literal @}Param("owner") String owner, {@literal @}Param("repo") String repo);
 *
 *   }
 *
 *   GitHub github = Feign.builder()
 *                      .decoder(new JsonDecoder())
 *                      .target(GitHub.class, "https://api.github.com");
 *
 *   JSONArray contributors = github.contributors("openfeign", "feign");
 *
 *   System.out.println(contributors.getJSONObject(0).getString("login"));
 * </pre>
 */
public class JsonDecoder implements Decoder, PredicatedDecoder, feign.codec.JsonDecoder {

  @Override
  public Object decode(Response response, Type type) throws IOException, DecodeException {
    if (response.status() == 404 || response.status() == 204)
      if (isMap(type)) return null;
      else if (isSubtypeOf(type, JSONObject.class)) return new JSONObject();
      else if (isSubtypeOf(type, JSONArray.class)) return new JSONArray();
      else if (String.class.equals(type)) return null;
      else
        throw new DecodeException(
            response.status(),
            format("%s is not a type supported by this decoder.", type),
            response.request());
    if (response.body() == null) return null;
    try (Reader reader = response.body().asReader(response.charset())) {
      Reader bodyReader = (reader.markSupported()) ? reader : new BufferedReader(reader);
      bodyReader.mark(1);
      if (bodyReader.read() == -1) {
        return null; // Empty body
      }
      bodyReader.reset();
      return decodeBody(response, type, bodyReader);
    } catch (JSONException jsonException) {
      if (jsonException.getCause() != null && jsonException.getCause() instanceof IOException) {
        throw (IOException) jsonException.getCause();
      }
      throw new DecodeException(
          response.status(), jsonException.getMessage(), response.request(), jsonException);
    }
  }

  private Object decodeBody(Response response, Type type, Reader reader) throws IOException {
    if (String.class.equals(type)) return Util.toString(reader);
    JSONTokener tokenizer = new JSONTokener(reader);
    if (isMap(type)) return new JSONObject(tokenizer).toMap();
    else if (isSubtypeOf(type, JSONObject.class)) return new JSONObject(tokenizer);
    else if (isSubtypeOf(type, JSONArray.class)) return new JSONArray(tokenizer);
    else
      throw new DecodeException(
          response.status(),
          format("%s is not a type supported by this decoder.", type),
          response.request());
  }

  /**
   * Whether {@code type} is a {@link Map} that {@link JSONObject#toMap()} can produce: a raw {@code
   * Map}, {@code Map<String, Object>} or a wildcard variant like {@code Map<String, ?>}.
   */
  private static boolean isMap(Type type) {
    if (Map.class.equals(type)) return true;
    if (!(type instanceof ParameterizedType)) return false;
    ParameterizedType parameterized = (ParameterizedType) type;
    Type[] arguments = parameterized.getActualTypeArguments();
    return Map.class.equals(parameterized.getRawType())
        && (String.class.equals(arguments[0]) || acceptsAnyValue(arguments[0]))
        && acceptsAnyValue(arguments[1]);
  }

  private static boolean acceptsAnyValue(Type type) {
    if (Object.class.equals(type)) return true;
    if (!(type instanceof WildcardType)) return false;
    WildcardType wildcard = (WildcardType) type;
    return wildcard.getLowerBounds().length == 0
        && Arrays.equals(wildcard.getUpperBounds(), new Type[] {Object.class});
  }

  private static boolean isSubtypeOf(Type type, Class<?> superclass) {
    return type instanceof Class && superclass.isAssignableFrom((Class<?>) type);
  }

  @Override
  public Object convert(Object object, Type type) throws IOException {
    if (object instanceof Map) {
      if (isMap(type)) {
        return object;
      }
      if (isSubtypeOf(type, JSONObject.class)) {
        return new JSONObject((Map<?, ?>) object);
      }
      if (String.class.equals(type)) {
        return new JSONObject((Map<?, ?>) object).toString();
      }
    }
    if (object instanceof List) {
      if (isSubtypeOf(type, JSONArray.class)) {
        return new JSONArray((List<?>) object);
      }
      if (String.class.equals(type)) {
        return new JSONArray((List<?>) object).toString();
      }
    }
    if (object instanceof String && String.class.equals(type)) {
      return object;
    }
    throw new IOException(format("%s is not a type supported by this decoder.", type));
  }

  @Override
  public boolean canDecode(Response response, Type type) {
    return Util.isJsonContentType(response);
  }
}
