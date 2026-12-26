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
package feign.httpclient;

import java.util.ArrayList;
import java.util.List;
import org.apache.http.Header;
import org.apache.http.HttpHost;
import org.apache.http.HttpRequest;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.client.utils.URIUtils;

/**
 * Keeps the {@code Authorization}, {@code Cookie} and {@code Proxy-Authorization} headers of a
 * Feign request on the origin they were addressed to. Apache HttpClient publishes the request of
 * every hop to its execution context before sending it; once a redirect has left the origin of the
 * first request, those headers are removed from every further hop. Headers HttpClient adds itself,
 * from its cookie store or credentials provider, carry other values and are left alone.
 */
final class OriginBoundCredentialsContext extends HttpClientContext {

  private static final String[] CREDENTIAL_HEADERS = {
    "Authorization", "Cookie", "Proxy-Authorization"
  };

  private final HttpHost origin;
  private final List<Header> credentials = new ArrayList<Header>();
  private HttpRequest inspected;
  private boolean leftOrigin;

  OriginBoundCredentialsContext(HttpUriRequest request) {
    this.origin = URIUtils.extractHost(request.getURI());
    for (String name : CREDENTIAL_HEADERS) {
      for (Header header : request.getHeaders(name)) {
        credentials.add(header);
      }
    }
  }

  @Override
  public void setAttribute(String id, Object obj) {
    super.setAttribute(id, obj);
    if (HTTP_REQUEST.equals(id) && obj instanceof HttpRequest && obj != inspected) {
      inspected = (HttpRequest) obj;
      HttpHost target = getTargetHost();
      if (target != null && origin != null && !sameOrigin(origin, target)) {
        leftOrigin = true;
      }
      if (leftOrigin) {
        removeCredentials(inspected);
      }
    }
  }

  private void removeCredentials(HttpRequest request) {
    for (Header credential : credentials) {
      for (Header header : request.getHeaders(credential.getName())) {
        if (credential.getValue().equals(header.getValue())) {
          request.removeHeader(header);
        }
      }
    }
  }

  static boolean sameOrigin(HttpHost first, HttpHost second) {
    return first.getSchemeName().equalsIgnoreCase(second.getSchemeName())
        && first.getHostName().equalsIgnoreCase(second.getHostName())
        && effectivePort(first) == effectivePort(second);
  }

  private static int effectivePort(HttpHost host) {
    if (host.getPort() > 0) {
      return host.getPort();
    }
    return "https".equalsIgnoreCase(host.getSchemeName()) ? 443 : 80;
  }
}
