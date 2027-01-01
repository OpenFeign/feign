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
package feign.cache;

import feign.Experimental;
import java.time.Instant;

/**
 * Immutable cache record produced from a successful response with revalidation headers.
 *
 * @param vary request header names listed by the response's {@code Vary} header, or {@code null}
 *     when none were recorded
 * @param varyDigest SHA-256 digest of the values the original request had for those headers, or
 *     {@code null}. The values themselves are not kept because they may be credentials.
 */
@Experimental
public record CachedEntry(
    Object value,
    String etag,
    String lastModified,
    Instant storedAt,
    String vary,
    String varyDigest) {

  public CachedEntry(Object value, String etag, String lastModified, Instant storedAt) {
    this(value, etag, lastModified, storedAt, null, null);
  }
}
