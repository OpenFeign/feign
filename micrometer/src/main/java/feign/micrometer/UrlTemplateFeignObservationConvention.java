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
package feign.micrometer;

import feign.Request;
import feign.RequestTemplate;
import io.micrometer.common.KeyValues;

/**
 * Adds the Feign method's unexpanded path as {@code url.template} for tracing. The template has
 * bounded cardinality, but is registered as a high-cardinality key so that Micrometer's default
 * meter handler keeps the existing metric tags.
 *
 * @see MicrometerObservationCapability
 * @since 13.20
 */
public class UrlTemplateFeignObservationConvention extends DefaultFeignObservationConvention {

  /** Singleton instance of this convention. */
  public static final UrlTemplateFeignObservationConvention INSTANCE =
      new UrlTemplateFeignObservationConvention();

  protected UrlTemplateFeignObservationConvention() {}

  @Override
  public KeyValues getHighCardinalityKeyValues(FeignContext context) {
    Request request = context.getCarrier();
    RequestTemplate template = request != null ? request.requestTemplate() : null;
    if (template == null || template.methodMetadata() == null) {
      return KeyValues.empty();
    }
    String path = template.methodMetadata().template().requestUriTemplate();
    if (path.isEmpty() && template.methodMetadata().urlIndex() != null) {
      // The entire URL comes from a URI argument. There is no declared path to report.
      return KeyValues.empty();
    }
    return KeyValues.of(
        FeignObservationDocumentation.HttpClientHighCardinalityTags.URL_TEMPLATE.withValue(
            path.startsWith("/") ? path : "/" + path));
  }
}
