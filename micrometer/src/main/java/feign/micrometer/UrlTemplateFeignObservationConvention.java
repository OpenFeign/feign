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

import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * A {@link DefaultFeignObservationConvention} that additionally emits the OpenTelemetry {@code
 * url.template} key, carrying the same unexpanded URL template as {@code http.url}.
 *
 * <p>This convention is strictly opt-in via {@link
 * MicrometerObservationCapability#MicrometerObservationCapability(ObservationRegistry,
 * FeignObservationConvention)}. The {@link DefaultFeignObservationConvention} and its output remain
 * unchanged.
 *
 * @see DefaultFeignObservationConvention
 * @since 13.21
 */
public class UrlTemplateFeignObservationConvention extends DefaultFeignObservationConvention {

  /** Singleton instance of this convention. */
  public static final UrlTemplateFeignObservationConvention INSTANCE =
      new UrlTemplateFeignObservationConvention();

  protected UrlTemplateFeignObservationConvention() {}

  @Override
  public boolean supportsContext(Observation.Context context) {
    return context instanceof FeignContext;
  }

  @Override
  public KeyValues getLowCardinalityKeyValues(FeignContext context) {
    return super.getLowCardinalityKeyValues(context)
        .and(
            FeignObservationDocumentation.HttpClientTags.URL_TEMPLATE.withValue(
                context.getCarrier().requestTemplate().methodMetadata().template().url()));
  }
}
