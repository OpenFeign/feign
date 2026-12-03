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
package feign;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class CompositeExchangeListener implements ExchangeListener {

  private final List<ExchangeListener> listeners;

  private CompositeExchangeListener(List<ExchangeListener> listeners) {
    this.listeners = listeners;
  }

  static ExchangeListener combineIntoSingleListener(
      ExchangeListener primaryListener, List<ExchangeListener> additionalListeners) {
    if (additionalListeners.isEmpty()) {
      return primaryListener;
    }
    List<ExchangeListener> listeners = new ArrayList<>(additionalListeners.size() + 1);
    listeners.add(primaryListener);
    listeners.addAll(additionalListeners);
    return new CompositeExchangeListener(List.copyOf(listeners));
  }

  @Override
  public void onRequest(String configKey, Request request) {
    for (ExchangeListener listener : listeners) {
      listener.onRequest(configKey, request);
    }
  }

  @Override
  public Response onResponse(String configKey, Response response, long elapsedTime)
      throws IOException {
    for (ExchangeListener listener : listeners) {
      response = listener.onResponse(configKey, response, elapsedTime);
    }
    return response;
  }

  @Override
  public void onRetry(String configKey) {
    for (ExchangeListener listener : listeners) {
      listener.onRetry(configKey);
    }
  }

  @Override
  public void onIOException(String configKey, IOException e, long elapsedTime) {
    for (ExchangeListener listener : listeners) {
      listener.onIOException(configKey, e, elapsedTime);
    }
  }
}
