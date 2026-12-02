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

/**
 * @deprecated will be removed in Feign 14, together with the {@link AsyncClient} context type
 *     parameter. Use {@link Feign.Builder#asyncClient(AsyncClient)} and keep per-client state in
 *     the {@link AsyncClient}, for example with the {@code feign-hc5} {@code
 *     AsyncApacheHttp5Client(CloseableHttpAsyncClient, Supplier<HttpClientContext>)} constructor.
 */
@Deprecated
public interface AsyncContextSupplier<C> {

  C newContext();
}
