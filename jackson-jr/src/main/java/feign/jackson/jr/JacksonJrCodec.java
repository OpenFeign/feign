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
import com.fasterxml.jackson.jr.ob.JacksonJrExtension;
import feign.Experimental;
import feign.codec.Codec;
import feign.codec.JsonCodec;
import feign.codec.JsonDecoder;
import feign.codec.JsonEncoder;

@Experimental
public class JacksonJrCodec implements Codec, JsonCodec {

  private final JacksonJrEncoder encoder;
  private final JacksonJrDecoder decoder;

  public JacksonJrCodec() {
    this.encoder = new JacksonJrEncoder();
    this.decoder = new JacksonJrDecoder();
  }

  public JacksonJrCodec(JSON mapper) {
    this.encoder = new JacksonJrEncoder(mapper);
    this.decoder = new JacksonJrDecoder(mapper);
  }

  public JacksonJrCodec(Iterable<JacksonJrExtension> iterable) {
    this.encoder = new JacksonJrEncoder(iterable);
    this.decoder = new JacksonJrDecoder(iterable);
  }

  @Override
  public JsonEncoder encoder() {
    return encoder;
  }

  @Override
  public JsonDecoder decoder() {
    return decoder;
  }
}
