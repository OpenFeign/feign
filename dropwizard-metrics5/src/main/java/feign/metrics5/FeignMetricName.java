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
package feign.metrics5;

import feign.MethodMetadata;
import feign.Target;
import io.dropwizard.metrics5.MetricName;
import io.dropwizard.metrics5.MetricRegistry;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.Map;

final class FeignMetricName {

  private final Class<?> meteredComponent;
  private final Map<String, String> customTags;

  public FeignMetricName(Class<?> meteredComponent) {
    this.meteredComponent = meteredComponent;
    this.customTags = Collections.emptyMap();
  }

  public FeignMetricName(Class<?> meteredComponent, Map<String, String> customTags) {
    this.meteredComponent = meteredComponent;
    this.customTags = customTags;
  }

  public MetricName metricName(MethodMetadata methodMetadata, Target<?> target, String suffix) {
    return metricName(methodMetadata, target).resolve(suffix);
  }

  public MetricName metricName(MethodMetadata methodMetadata, Target<?> target) {
    return metricName(methodMetadata.targetType(), methodMetadata.method(), targetUrl(target));
  }

  public MetricName metricName(Class<?> targetType, Method method, String url) {
    MetricName name =
        MetricRegistry.name(meteredComponent)
            .tagged("client", targetType.getName())
            .tagged("method", method.getName())
            .tagged("host", extractHost(url));

    for (Map.Entry<String, String> entry : customTags.entrySet()) {
      name = name.tagged(entry.getKey(), entry.getValue());
    }
    return name;
  }

  /**
   * Returns the url of the target, or {@code null} when the target has none. {@link
   * feign.Target.EmptyTarget} throws an {@link UnsupportedOperationException} from {@code url()},
   * the metrics must simply carry no url related values in that case.
   */
  static String targetUrl(Target<?> target) {
    try {
      return target.url();
    } catch (UnsupportedOperationException e) {
      return null;
    }
  }

  private String extractHost(final String targetUrl) {
    if (targetUrl == null) {
      return null;
    }
    try {
      return new URI(targetUrl).getHost();
    } catch (final URISyntaxException e) {
      // can't get the host, in that case, just read first 20 chars from url
      return targetUrl.length() <= 20 ? targetUrl : targetUrl.substring(0, 20);
    }
  }
}
