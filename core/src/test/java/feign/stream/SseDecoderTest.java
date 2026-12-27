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
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.type.TypeReference;
import feign.AsyncClient;
import feign.DefaultAsyncClient;
import feign.Feign;
import feign.Request;
import feign.Request.HttpMethod;
import feign.Request.Options;
import feign.RequestLine;
import feign.Response;
import feign.codec.DecodeException;
import feign.core.DefaultClient;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SseDecoderTest {

  /** How long the server stays silent after the first event. */
  private static final int SILENCE_SECONDS = 4;

  /** Clearly below both the silence and the read timeout. */
  private static final Duration PROMPTLY = Duration.ofSeconds(2);

  private static final int READ_TIMEOUT_SECONDS = 30;

  private static final String FIRST = "data: first\n\n";
  private static final String SECOND = "data: other\n\n";

  private final MockWebServer server = new MockWebServer();

  interface Events {
    @RequestLine("GET /")
    Stream<SseEvent> stream();

    @RequestLine("GET /")
    Iterator<SseEvent> iterator();
  }

  interface AsyncEvents {
    @RequestLine("GET /")
    CompletableFuture<Stream<SseEvent>> stream();
  }

  interface Unsupported {
    @RequestLine("GET /")
    Iterator<String> strings();

    @RequestLine("GET /")
    Stream<String> stringStream();
  }

  @BeforeEach
  void startServer() throws IOException {
    server.start();
  }

  @AfterEach
  void stopServer() throws IOException {
    server.close();
  }

  @Test
  void deliversFirstEventBeforeServerSendsSecond() {
    server.enqueue(firstEventThenSilence("text/event-stream"));

    long start = System.nanoTime();
    try (Stream<SseEvent> stream = client(READ_TIMEOUT_SECONDS).stream()) {
      Iterator<SseEvent> events = stream.iterator();
      assertThat(events.next()).isEqualTo(data("first"));
      assertThat(elapsedSince(start)).isLessThan(PROMPTLY);

      assertThat(events.next()).isEqualTo(data("other"));
      assertThat(elapsedSince(start)).isGreaterThan(PROMPTLY);
      assertThat(events.hasNext()).isFalse();
    }
  }

  @Test
  void closingStreamEarlyDoesNotWaitForServer() {
    server.enqueue(firstEventThenSilence("Text/Event-Stream;charset=UTF-8"));

    Stream<SseEvent> stream = client(READ_TIMEOUT_SECONDS).stream();
    assertThat(stream.iterator().next()).isEqualTo(data("first"));

    long start = System.nanoTime();
    stream.close();
    assertThat(elapsedSince(start)).isLessThan(PROMPTLY);
  }

  @Test
  void closingIteratorEarlyDoesNotWaitForServer() throws IOException {
    server.enqueue(firstEventThenSilence("text/event-stream"));

    Iterator<SseEvent> events = client(READ_TIMEOUT_SECONDS).iterator();
    assertThat(events.next()).isEqualTo(data("first"));

    long start = System.nanoTime();
    ((Closeable) events).close();
    assertThat(elapsedSince(start)).isLessThan(PROMPTLY);
    assertThat(events.hasNext()).isFalse();
  }

  @Test
  void closingAsyncStreamEarlyDoesNotWaitForServer() throws Exception {
    server.enqueue(firstEventThenSilence("text/event-stream ; charset=utf-8"));
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      AsyncClient asyncClient = new DefaultAsyncClient(new DefaultClient(null, null), executor);
      AsyncEvents api =
          Feign.builder()
              .asyncClient(asyncClient)
              .decoder(StreamDecoder.create(SseDecoder.create()))
              .doNotCloseAfterDecode()
              .options(options(READ_TIMEOUT_SECONDS))
              .target(AsyncEvents.class, server.url("/").toString());

      Stream<SseEvent> stream = api.stream().get(READ_TIMEOUT_SECONDS, SECONDS);
      assertThat(stream.iterator().next()).isEqualTo(data("first"));

      long start = System.nanoTime();
      stream.close();
      assertThat(elapsedSince(start)).isLessThan(PROMPTLY);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void readTimeoutBetweenEventsFailsAndClosesIterator() {
    server.enqueue(firstEventThenSilence("text/event-stream"));

    Iterator<SseEvent> events = client(1).iterator();
    assertThat(events.next()).isEqualTo(data("first"));

    assertThatThrownBy(events::hasNext)
        .isExactlyInstanceOf(DecodeException.class)
        .hasCauseExactlyInstanceOf(SocketTimeoutException.class);
    assertThat(events.hasNext()).isFalse();
  }

  @Test
  void readsGzippedStream() throws IOException {
    ByteArrayOutputStream gzipped = new ByteArrayOutputStream();
    try (GZIPOutputStream out = new GZIPOutputStream(gzipped)) {
      out.write((FIRST + SECOND).getBytes(UTF_8));
    }
    server.enqueue(
        new MockResponse.Builder()
            .addHeader("Content-Type", "text/event-stream")
            .addHeader("Content-Encoding", "gzip")
            .chunkedBody(new Buffer().write(gzipped.toByteArray()), 8)
            .build());

    try (Stream<SseEvent> stream = client(READ_TIMEOUT_SECONDS).stream()) {
      assertThat(stream.collect(Collectors.toList())).containsExactly(data("first"), data("other"));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"gzip", "deflate"})
  void deliversFirstCompressedEventBeforeServerSendsSecond(String encoding) throws IOException {
    ByteArrayOutputStream compressed = new ByteArrayOutputStream();
    int firstLength;
    try (OutputStream out =
        "gzip".equals(encoding)
            ? new GZIPOutputStream(compressed, true)
            : new DeflaterOutputStream(compressed, true)) {
      out.write(FIRST.getBytes(UTF_8));
      out.flush();
      firstLength = compressed.size();
      out.write(SECOND.getBytes(UTF_8));
    }
    server.enqueue(
        firstChunkThenSilence(
                "text/event-stream", new Buffer().write(compressed.toByteArray()), firstLength)
            .addHeader("Content-Encoding", encoding)
            .build());

    long start = System.nanoTime();
    try (Stream<SseEvent> stream = client(READ_TIMEOUT_SECONDS).stream()) {
      assertThat(stream.iterator().next()).isEqualTo(data("first"));
      assertThat(elapsedSince(start)).isLessThan(PROMPTLY);
    }
  }

  @Test
  void noContentIsAnEmptyCloseableIterator() throws IOException {
    server.enqueue(new MockResponse.Builder().code(204).build());

    Iterator<SseEvent> events = client(READ_TIMEOUT_SECONDS).iterator();

    assertThat(events.hasNext()).isFalse();
    ((Closeable) events).close();
  }

  @Test
  void rejectsOtherElementTypes() {
    server.enqueue(new MockResponse.Builder().body(FIRST).build());
    Unsupported api =
        Feign.builder()
            .decoder(SseDecoder.create())
            .doNotCloseAfterDecode()
            .target(Unsupported.class, server.url("/").toString());

    assertThatThrownBy(api::strings)
        .isExactlyInstanceOf(DecodeException.class)
        .hasMessage(
            "SseDecoder supports only Iterator<SseEvent>, or Stream<SseEvent> through"
                + " StreamDecoder, not java.util.Iterator<java.lang.String>");
  }

  @Test
  void rejectsOtherStreamElementTypes() {
    server.enqueue(new MockResponse.Builder().body(FIRST).build());
    Unsupported api =
        Feign.builder()
            .decoder(StreamDecoder.create(SseDecoder.create()))
            .doNotCloseAfterDecode()
            .target(Unsupported.class, server.url("/").toString());

    assertThatThrownBy(api::stringStream)
        .isExactlyInstanceOf(DecodeException.class)
        .hasMessage(
            "SseDecoder supports only Iterator<SseEvent>, or Stream<SseEvent> through"
                + " StreamDecoder, not java.util.Iterator<java.lang.String>");
  }

  @Test
  void readsAllFields() throws IOException {
    assertThat(parse(": hi\n:there\nevent: add\nid: 7\nretry: 1500\ndata: a\ndata: b\n\n"))
        .containsExactly(new SseEvent("a\nb", "add", "7", Duration.ofMillis(1500), "hi\nthere"));
  }

  @Test
  void createdEventEqualsDecodedEvent() throws IOException {
    SseEvent created = SseEvent.create("a", "add", "7", Duration.ofMillis(1500), "hi");

    assertThat(created.data()).isEqualTo("a");
    assertThat(created.event()).isEqualTo("add");
    assertThat(created.id()).isEqualTo("7");
    assertThat(created.retry()).isEqualTo(Duration.ofMillis(1500));
    assertThat(created.comment()).isEqualTo("hi");
    assertThat(parse(": hi\nevent: add\nid: 7\nretry: 1500\ndata: a\n\n")).containsExactly(created);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\n", "\r\n", "\r"})
  void acceptsEveryLineEnding(String eol) throws IOException {
    String body = String.join(eol, "data: a", "data: b", "", "data: c", "", "");

    assertThat(parse(body)).containsExactly(data("a\nb"), data("c"));
  }

  @Test
  void ignoresOneLeadingByteOrderMark() throws IOException {
    assertThat(parse("\uFEFFdata: a\n\n\uFEFFdata: b\n\ndata: c\n\n"))
        .containsExactly(data("a"), data("c"));
  }

  @Test
  void removesOnlyOneSpaceAfterColon() throws IOException {
    assertThat(parse("data:a\n\ndata:  b: c \n\ndata\n\n"))
        .containsExactly(data("a"), data(" b: c "), data(""));
  }

  @Test
  void ignoresUnknownFieldsAndInvalidValues() throws IOException {
    assertThat(
            parse(
                "foo: x\nData: x\nretry: 1s\nretry: -1\nretry:\nretry: 99999999999999999999\n"
                    + "id: 1\0\ndata: a\n\nfoo: only\n\n\n"))
        .containsExactly(data("a"));
  }

  @Test
  void returnsEventsWithoutData() throws IOException {
    assertThat(parse(": ping\n\nid: 3\n\n"))
        .containsExactly(
            new SseEvent(null, null, null, null, "ping"),
            new SseEvent(null, null, "3", null, null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"data: b", "data: b\n", "event: x\ndata: b\r\n"})
  void dropsIncompleteLastEvent(String incomplete) throws IOException {
    assertThat(parse("data: a\n\n" + incomplete)).containsExactly(data("a"));
  }

  @Test
  void decodesUtf8WhateverTheDeclaredCharset() throws IOException {
    Response response =
        response(new ByteArrayInputStream("data: Citroën €\n\n".getBytes(UTF_8))).toBuilder()
            .headers(
                Collections.singletonMap(
                    "Content-Type",
                    Collections.singletonList("text/event-stream;charset=ISO-8859-1")))
            .build();

    assertThat(decode(response).next()).isEqualTo(data("Citroën €"));
  }

  @Test
  void closesResponseAtEndOfStream() throws IOException {
    CloseRecordingBody body = new CloseRecordingBody(FIRST);
    Iterator<SseEvent> events = decode(response(body));

    assertThat(events.next()).isEqualTo(data("first"));
    assertThat(body.closed).isFalse();
    assertThatThrownBy(events::next).isExactlyInstanceOf(NoSuchElementException.class);
    assertThat(body.closed).isTrue();
  }

  private Events client(int readTimeoutSeconds) {
    return Feign.builder()
        .client(new DefaultClient(null, null))
        .decoder(StreamDecoder.create(SseDecoder.create(), SseDecoder.create()))
        .doNotCloseAfterDecode()
        .options(options(readTimeoutSeconds))
        .target(Events.class, server.url("/").toString());
  }

  private static Options options(int readTimeoutSeconds) {
    return new Options(10, SECONDS, readTimeoutSeconds, SECONDS, true);
  }

  /** Chunked, so without Content-Length. Both events have the same size, one chunk each. */
  private static MockResponse firstEventThenSilence(String contentType) {
    return firstChunkThenSilence(
            contentType, new Buffer().writeUtf8(FIRST + SECOND), FIRST.length())
        .build();
  }

  private static MockResponse.Builder firstChunkThenSilence(
      String contentType, Buffer body, int chunkLength) {
    int framedChunk = Integer.toHexString(chunkLength).length() + 2 + chunkLength + 2;
    return new MockResponse.Builder()
        .addHeader("Content-Type", contentType)
        .chunkedBody(body, chunkLength)
        .throttleBody(framedChunk, SILENCE_SECONDS, SECONDS);
  }

  private static Duration elapsedSince(long start) {
    return Duration.ofNanos(System.nanoTime() - start);
  }

  private static SseEvent data(String data) {
    return new SseEvent(data, null, null, null, null);
  }

  private static List<SseEvent> parse(String body) throws IOException {
    List<SseEvent> events = new ArrayList<>();
    decode(response(new ByteArrayInputStream(body.getBytes(UTF_8)))).forEachRemaining(events::add);
    return events;
  }

  @SuppressWarnings("unchecked")
  private static Iterator<SseEvent> decode(Response response) throws IOException {
    return (Iterator<SseEvent>)
        SseDecoder.create().decode(response, new TypeReference<Iterator<SseEvent>>() {}.getType());
  }

  private static Response response(InputStream body) {
    return Response.builder()
        .status(200)
        .headers(Collections.emptyMap())
        .request(Request.create(HttpMethod.GET, "/", Collections.emptyMap(), null, null))
        .body(body, null)
        .build();
  }

  static class CloseRecordingBody extends ByteArrayInputStream {
    boolean closed;

    CloseRecordingBody(String body) {
      super(body.getBytes(UTF_8));
    }

    @Override
    public void close() {
      closed = true;
    }
  }
}
