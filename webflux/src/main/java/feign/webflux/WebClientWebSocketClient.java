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
package feign.webflux;

import static feign.Util.checkNotNull;

import feign.Experimental;
import feign.Request;
import feign.Request.Options;
import feign.kotlin.WebSocketClose;
import feign.kotlin.WebSocketCloseStatus;
import feign.kotlin.WebSocketHandshakeException;
import feign.kotlin.WebSocketSession;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.reactivestreams.Publisher;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient;
import org.springframework.web.reactive.socket.client.WebSocketClient;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Feign {@link feign.kotlin.WebSocketClient WebSocketClient} that opens full-duplex sessions
 * through Spring's reactive {@link WebSocketClient}, so {@code @WebSocket} methods of a {@code
 * feign-kotlin} {@code CoroutineFeign} client connect without blocking any caller thread.
 *
 * <p>The default transport is Spring's {@link ReactorNettyWebSocketClient}; any Spring reactive
 * {@code WebSocketClient} (Jetty, Undertow, the standard JSR-356 client) can be supplied through
 * {@link Builder#delegate(WebSocketClient)}. To share event-loop resources with the {@link
 * org.springframework.web.reactive.function.client.WebClient} behind a {@link
 * WebClientAsyncClient}, construct {@code ReactorNettyWebSocketClient} from the same {@code
 * reactor.netty.http.client.HttpClient} that backs the WebClient's connector and pass it here; the
 * function-style WebClient itself cannot perform a WebSocket upgrade, so no WebClient instance is
 * accepted.
 *
 * <p>Settings are validated at construction time. When enabled, the health-check and idle timers
 * run as lightweight coroutines on kotlinx' shared delay scheduler; no thread is created per
 * connection. Of the per-request {@link Options}, no timeout is applied: a WebSocket connection has
 * no bounded read phase, so configure connect timeouts on the transport's underlying HTTP client.
 *
 * <p>Handshake failures are signalled as {@link WebSocketHandshakeException}, carrying the HTTP
 * status the server answered with when the transport can report it.
 */
@Experimental
public class WebClientWebSocketClient implements feign.kotlin.WebSocketClient {

  private final WebSocketClient delegate;
  private final Duration pingInterval;
  private final Duration maxIdleDuration;
  private final int inboundBufferCapacity;

  /** Creates a client backed by a default Reactor Netty transport with no timers enabled. */
  public WebClientWebSocketClient() {
    this(builder());
  }

  /** Creates a client backed by the supplied Spring reactive WebSocket client. */
  public WebClientWebSocketClient(WebSocketClient delegate) {
    this(builder().delegate(delegate));
  }

  private WebClientWebSocketClient(Builder builder) {
    this.delegate = builder.delegate != null ? builder.delegate : defaultDelegate();
    this.pingInterval = builder.pingInterval;
    this.maxIdleDuration = builder.maxIdleDuration;
    this.inboundBufferCapacity = builder.inboundBufferCapacity;
  }

  /** Returns a builder for the transport and its health-check and idle settings. */
  public static Builder builder() {
    return new Builder();
  }

  @Override
  public Publisher<WebSocketSession> connect(Request request, Options options) {
    URI uri;
    try {
      uri = toWebSocketUri(request.url());
    } catch (RuntimeException e) {
      return Flux.error(e);
    }
    HttpHeaders headers = toSpringHeaders(request);
    return Mono.<WebSocketSession>create(sink -> {
      AtomicReference<WebClientWebSocketSession> session = new AtomicReference<>();
      Mono<Void> lifecycle =
          delegate.execute(
              uri,
              headers,
              springSession -> {
                WebClientWebSocketSession wsSession =
                    new WebClientWebSocketSession(
                        springSession, pingInterval, maxIdleDuration, inboundBufferCapacity);
                session.set(wsSession);
                sink.success(wsSession);
                // completing when the session terminates releases the upgraded connection
                return wsSession.lifecycle();
              });
      Disposable subscription =
          lifecycle.subscribe(
              nil -> {},
              error -> {
                WebClientWebSocketSession wsSession = session.get();
                if (wsSession != null) {
                  // a failure after delivery terminates the live session, which also surfaces
                  // it through inbound and completion
                  wsSession.terminate(
                      new WebSocketClose(WebSocketCloseStatus.ABNORMAL_CLOSURE, null, error));
                } else {
                  sink.error(toHandshakeException(error));
                }
              });
      // cancelling before the first element aborts the handshake; the session stays open when
      // the handshake already delivered it
      sink.onCancel(subscription::dispose);
    });
  }

  private static HttpHeaders toSpringHeaders(Request request) {
    HttpHeaders headers = new HttpHeaders();
    request.headers().forEach((name, values) -> headers.put(name, List.copyOf(values)));
    return headers;
  }

  /**
   * Feign targets speak {@code http(s)://}, so the handshake URI is normalized to the {@code
   * ws(s)://} scheme every Spring reactive WebSocket client expects.
   */
  private static URI toWebSocketUri(String url) {
    String normalized;
    if (url.regionMatches(true, 0, "http://", 0, 7)) {
      normalized = "ws://" + url.substring(7);
    } else if (url.regionMatches(true, 0, "https://", 0, 8)) {
      normalized = "wss://" + url.substring(8);
    } else {
      normalized = url;
    }
    return URI.create(normalized);
  }

  private static WebSocketHandshakeException toHandshakeException(Throwable error) {
    return new WebSocketHandshakeException(
        "WebSocket handshake failed (" + error.getClass().getSimpleName() + ")",
        handshakeStatusCode(error),
        null);
  }

  /**
   * Extracts the HTTP status from a failed WebSocket upgrade without compiling against the Netty
   * handshake exception type, which is not on this module's compile classpath.
   */
  private static Integer handshakeStatusCode(Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) {
      if (t.getClass()
          .getName()
          .equals("io.netty.handler.codec.http.websocketx.WebSocketClientHandshakeException")) {
        // the accessor changed from getResponse() to response() across Netty versions
        for (String accessor : new String[] {"response", "getResponse"}) {
          try {
            Object response = t.getClass().getMethod(accessor).invoke(t);
            Object status = response.getClass().getMethod("getStatus").invoke(response);
            Object code = status.getClass().getMethod("code").invoke(status);
            return code instanceof Integer ? (Integer) code : null;
          } catch (ReflectiveOperationException | RuntimeException e) {
            // try the next accessor
          }
        }
        return null;
      }
    }
    return null;
  }

  private static WebSocketClient defaultDelegate() {
    try {
      return new ReactorNettyWebSocketClient();
    } catch (LinkageError error) {
      throw new IllegalStateException(
          "No default WebSocket transport is available. Supply a Spring WebSocketClient delegate "
              + "or add reactor-netty-http to the runtime classpath.",
          error);
    }
  }

  /** Builds a {@link WebClientWebSocketClient} with validated settings. */
  public static class Builder {

    private WebSocketClient delegate;
    private Duration pingInterval;
    private Duration maxIdleDuration;
    private int inboundBufferCapacity = 128;

    /**
     * Uses the supplied Spring reactive WebSocket client as transport. Pass a {@code
     * ReactorNettyWebSocketClient} constructed from your own {@code HttpClient} to share event-loop
     * and connection resources with the WebClient behind a {@link WebClientAsyncClient}.
     */
    public Builder delegate(WebSocketClient delegate) {
      this.delegate = checkNotNull(delegate, "delegate must not be null");
      return this;
    }

    /**
     * Sends a WebSocket ping frame every given interval as a health check. The transport answers
     * received pings automatically; a dead connection surfaces as a send failure, and pongs that
     * the transport reports count as inbound activity for {@link #maxIdleDuration(Duration)}.
     * Disabled by default; passing null disables it.
     */
    public Builder pingInterval(Duration pingInterval) {
      if (pingInterval != null && (pingInterval.isZero() || pingInterval.isNegative())) {
        throw new IllegalArgumentException("pingInterval must be positive or null to disable");
      }
      this.pingInterval = pingInterval;
      return this;
    }

    /**
     * Closes a session that received no inbound frame for the given duration, with status 1001
     * (going away) and an explanatory reason. Disabled by default; passing null disables it.
     */
    public Builder maxIdleDuration(Duration maxIdleDuration) {
      if (maxIdleDuration != null && (maxIdleDuration.isZero() || maxIdleDuration.isNegative())) {
        throw new IllegalArgumentException("maxIdleDuration must be positive or null to disable");
      }
      this.maxIdleDuration = maxIdleDuration;
      return this;
    }

    /**
     * How many inbound messages are buffered while no collector is subscribed or while it lags.
     * Exceeding this terminates the session instead of dropping frames; the default is 128.
     */
    public Builder inboundBufferCapacity(int inboundBufferCapacity) {
      if (inboundBufferCapacity < 1) {
        throw new IllegalArgumentException("inboundBufferCapacity must be at least 1");
      }
      this.inboundBufferCapacity = inboundBufferCapacity;
      return this;
    }

    /** Creates the client. */
    public WebClientWebSocketClient build() {
      return new WebClientWebSocketClient(this);
    }
  }
}
