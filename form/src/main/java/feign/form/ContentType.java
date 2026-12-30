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

import static lombok.AccessLevel.PRIVATE;

import lombok.Getter;
import lombok.experimental.FieldDefaults;
import lombok.val;

/**
 * Supported content types.
 *
 * @author Artem Labazin
 */
@Getter
@FieldDefaults(level = PRIVATE, makeFinal = true)
public enum ContentType {

  /** Unknown content type. */
  UNDEFINED("undefined"),
  /** Url encoded content type. */
  URLENCODED("application/x-www-form-urlencoded"),
  /** Multipart form data content type. */
  MULTIPART("multipart/form-data");

  String header;

  ContentType(String header) {
    this.header = header;
  }

  /**
   * Parses string to content type.
   *
   * @param str string representation of content type.
   * @return {@link ContentType} instance or {@link ContentType#UNDEFINED}, if there is no such
   *     content type.
   */
  public static ContentType of(String str) {
    if (str == null) {
      return UNDEFINED;
    }

    val trimmed = str.trim();
    for (val type : values()) {
      val header = type.getHeader();
      /* media types are case-insensitive, and the match must end at a parameter
         separator so that e.g. multipart/form-dataXYZ is not multipart */
      if (trimmed.regionMatches(true, 0, header, 0, header.length())
          && (trimmed.length() == header.length()
              || trimmed.charAt(header.length()) == ';'
              || Character.isWhitespace(trimmed.charAt(header.length())))) {
        return type;
      }
    }
    return UNDEFINED;
  }
}
