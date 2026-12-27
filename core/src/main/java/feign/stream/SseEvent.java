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
package feign.stream;

import feign.Experimental;
import java.time.Duration;
import java.util.Objects;

/**
 * A single server-sent event. A field the server did not send is {@code null}.
 *
 * @see SseDecoder
 */
@Experimental
public final class SseEvent {

  private final String data;
  private final String event;
  private final String id;
  private final Duration retry;
  private final String comment;

  SseEvent(String data, String event, String id, Duration retry, String comment) {
    this.data = data;
    this.event = event;
    this.id = id;
    this.retry = retry;
    this.comment = comment;
  }

  /** Creates an event, for example to stub a client in tests. Any argument may be null. */
  public static SseEvent create(
      String data, String event, String id, Duration retry, String comment) {
    return new SseEvent(data, event, id, retry, comment);
  }

  /**
   * The {@code data} lines joined with a newline, or null when the event carried none, for example
   * a comment sent as a heartbeat.
   */
  public String data() {
    return data;
  }

  /** The {@code event} field, or null when the server did not name the event. */
  public String event() {
    return event;
  }

  /** The {@code id} field of this event, or null. It is not carried over from earlier events. */
  public String id() {
    return id;
  }

  /** The reconnection delay sent by the server, or null. Feign does not reconnect. */
  public Duration retry() {
    return retry;
  }

  /** The comment lines joined with a newline, or null. */
  public String comment() {
    return comment;
  }

  @Override
  public boolean equals(Object obj) {
    if (!(obj instanceof SseEvent)) {
      return false;
    }
    SseEvent other = (SseEvent) obj;
    return Objects.equals(data, other.data)
        && Objects.equals(event, other.event)
        && Objects.equals(id, other.id)
        && Objects.equals(retry, other.retry)
        && Objects.equals(comment, other.comment);
  }

  @Override
  public int hashCode() {
    return Objects.hash(data, event, id, retry, comment);
  }

  @Override
  public String toString() {
    return "SseEvent[data="
        + data
        + ", event="
        + event
        + ", id="
        + id
        + ", retry="
        + retry
        + ", comment="
        + comment
        + "]";
  }
}
