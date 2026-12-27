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

import static feign.Util.UTF_8;
import static feign.Util.ensureClosed;

import feign.Experimental;
import feign.Response;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Decodes a {@code text/event-stream} body into a lazy {@code Iterator<SseEvent>}. Wrap it in a
 * {@link StreamDecoder} for methods returning {@code Stream<SseEvent>}.
 *
 * <p>Events are parsed as the caller asks for them, while the response is still open. The response
 * is closed when the stream ends or fails. A caller that stops earlier has to close the {@code
 * Stream}, or cast the iterator to {@link Closeable} and close it. Read and close from the same
 * thread: closing while another thread waits for an event may block until that read returns.
 *
 * <p>The body is parsed per the <a
 * href="https://html.spec.whatwg.org/multipage/server-sent-events.html">WHATWG event stream
 * format</a>, except that events without {@code data}, such as comments sent as heartbeats, are
 * returned too, with null {@link SseEvent#data()}. There is no reconnection.
 *
 * <p>Example: <br>
 *
 * <pre>
 * <code>
 * Feign.builder()
 *   .decoder(StreamDecoder.create(SseDecoder.create()))
 *   .doNotCloseAfterDecode() // Required for streaming
 *   .target(Chat.class, "https://api.example.com");
 * interface Chat {
 *  {@literal @}RequestLine("GET /events")
 *   Stream&lt;SseEvent&gt; events();
 * }</code>
 * </pre>
 */
@Experimental
public final class SseDecoder implements Decoder {

  SseDecoder() {}

  public static SseDecoder create() {
    return new SseDecoder();
  }

  @Override
  public Object decode(Response response, Type type) throws IOException {
    if (!isSseEventIterator(type)) {
      throw new IllegalArgumentException(
          "SseDecoder supports only Iterator<SseEvent>, or Stream<SseEvent> through StreamDecoder,"
              + " not "
              + typeName(type));
    }
    if (response.status() == 404 || response.status() == 204 || response.body() == null) {
      ensureClosed(response);
      return new SseIterator(response, null);
    }
    // the format is always UTF-8, whatever charset the Content-Type declares
    InputStream body = new NoReadAheadInputStream(response.body().asInputStream());
    return new SseIterator(response, new BufferedReader(new InputStreamReader(body, UTF_8)));
  }

  private static boolean isSseEventIterator(Type type) {
    if (!(type instanceof ParameterizedType)) {
      return false;
    }
    ParameterizedType parameterizedType = (ParameterizedType) type;
    return Iterator.class.equals(parameterizedType.getRawType())
        && SseEvent.class.equals(parameterizedType.getActualTypeArguments()[0]);
  }

  /** Spells out iterators, as the type made by {@link StreamDecoder} has no readable name. */
  private static String typeName(Type type) {
    if (type instanceof ParameterizedType) {
      ParameterizedType parameterizedType = (ParameterizedType) type;
      if (Iterator.class.equals(parameterizedType.getRawType())) {
        return "java.util.Iterator<"
            + parameterizedType.getActualTypeArguments()[0].getTypeName()
            + ">";
      }
    }
    return type.getTypeName();
  }

  /**
   * Reports no available bytes. {@link InputStreamReader} reads again while bytes are available,
   * and gzip and deflate streams claim they are until their end, so it would block with a complete
   * event already read.
   */
  private static final class NoReadAheadInputStream extends FilterInputStream {

    NoReadAheadInputStream(InputStream in) {
      super(in);
    }

    @Override
    public int available() {
      return 0;
    }
  }

  static final class SseIterator implements Iterator<SseEvent>, Closeable {

    private final Response response;
    private final BufferedReader reader;

    private boolean firstLine = true;
    private boolean done;
    private SseEvent current;

    /**
     * @param reader null when there is nothing to read
     */
    SseIterator(Response response, BufferedReader reader) {
      this.response = response;
      this.reader = reader;
      this.done = reader == null;
    }

    @Override
    public boolean hasNext() {
      if (current == null && !done) {
        try {
          current = readNext();
        } catch (IOException e) {
          ensureClosed(this);
          throw new DecodeException(response.status(), e.getMessage(), response.request(), e);
        }
        if (current == null) {
          ensureClosed(this);
        }
      }
      return current != null;
    }

    @Override
    public SseEvent next() {
      if (!hasNext()) {
        throw new NoSuchElementException();
      }
      SseEvent event = current;
      current = null;
      return event;
    }

    @Override
    public void close() throws IOException {
      done = true;
      current = null;
      response.close();
    }

    /** Reads up to the next blank line, or returns null at the end of the stream. */
    private SseEvent readNext() throws IOException {
      String data = null;
      String event = null;
      String id = null;
      Duration retry = null;
      String comment = null;

      // readLine accepts LF, CRLF and CR, and returns on a CR without waiting for a possible LF
      String line;
      while ((line = readLine()) != null) {
        if (line.isEmpty()) {
          if (data != null || event != null || id != null || retry != null || comment != null) {
            return new SseEvent(data, event, id, retry, comment);
          }
          continue;
        }

        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) {
          value = value.substring(1);
        }
        switch (field) {
          case "":
            comment = appendLine(comment, value);
            break;
          case "data":
            data = appendLine(data, value);
            break;
          case "event":
            event = value;
            break;
          case "id":
            // the format says to ignore an id containing NUL
            if (value.indexOf('\0') < 0) {
              id = value;
            }
            break;
          case "retry":
            Duration parsed = parseRetry(value);
            if (parsed != null) {
              retry = parsed;
            }
            break;
          default:
            // the format says to ignore unknown fields
        }
      }
      return null;
    }

    private String readLine() throws IOException {
      String line = reader.readLine();
      if (firstLine && line != null) {
        firstLine = false;
        if (line.startsWith("\uFEFF")) {
          return line.substring(1);
        }
      }
      return line;
    }

    private static String appendLine(String lines, String line) {
      return lines == null ? line : lines + "\n" + line;
    }

    /** Returns null unless the value is made of ASCII digits only and fits in a long. */
    private static Duration parseRetry(String value) {
      if (!value.matches("[0-9]+")) {
        return null;
      }
      try {
        return Duration.ofMillis(Long.parseLong(value));
      } catch (NumberFormatException e) {
        return null; // too large to be a delay, ignored like any other invalid value
      }
    }
  }
}
