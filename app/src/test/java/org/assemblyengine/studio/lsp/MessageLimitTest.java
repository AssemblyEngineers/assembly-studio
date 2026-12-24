package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The largest message Studio reads from and sends to `ae serve`, and what one past it costs.
class MessageLimitTest {
  // The Engine's bound on a message (`R-LSP-190`), written out so that a lower one in Studio fails.
  private static final int ENGINE_LIMIT = 64 * 1024 * 1024;
  private static final Duration WAIT = Duration.ofSeconds(60);
  // Well under the limit, and well over what reading a header and a few bytes takes.
  private static final long LITTLE = 4 * 1024 * 1024;
  private static final String BEFORE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"";
  private static final String AFTER = "\"}";

  @TempDir Path site;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private ControlledServe serve;
  private LiveLanguageServer server;

  @AfterEach
  void endTheProcess() throws Exception {
    if (server == null) return;
    server.close();
    if (serve != null) serve.exit(0);
    assertTrue(LiveLanguageServer.awaitClosed(WAIT), "every engine process ended");
  }

  @Test
  void aBodyAtTheEnginesLimitIsRead() throws Exception {
    int text = ENGINE_LIMIT - BEFORE.length() - AFTER.length();
    var body = new byte[ENGINE_LIMIT];
    Arrays.fill(body, (byte) 'a');
    var start = BEFORE.getBytes(StandardCharsets.US_ASCII);
    var end = AFTER.getBytes(StandardCharsets.US_ASCII);
    System.arraycopy(start, 0, body, 0, start.length);
    System.arraycopy(end, 0, body, body.length - end.length, end.length);

    var message = LspFrames.read(frame(body.length, new ByteArrayInputStream(body)));

    assertEquals(text, ((String) message.get("result")).length());
  }

  @Test
  void aLongerBodyIsRefusedBeforeAnyOfItIsRead() throws Exception {
    var body = new Counted(endless());
    var in = frame(ENGINE_LIMIT + 1, body);
    warm();

    long before = allocated();
    var refused = assertThrows(IOException.class, () -> LspFrames.read(in));

    assertTrue(allocated() - before < LITTLE, "allocated " + (allocated() - before));
    assertEquals("Invalid length", refused.getMessage());
    assertEquals(0, body.count);
  }

  @Test
  void aLengthThatIsClaimedAndNeverSentIsNotAllocated() throws Exception {
    var in = frame(ENGINE_LIMIT, new ByteArrayInputStream(new byte[10]));
    warm();

    long before = allocated();
    assertThrows(EOFException.class, () -> LspFrames.read(in));

    assertTrue(allocated() - before < LITTLE, "allocated " + (allocated() - before));
  }

  @Test
  void aReplyAtTheLimitReachesItsCaller() throws Exception {
    ready();
    var asked = server.request("ae/test", Map.of());
    var request = serve.next("ae/test");
    // The reply's body is the whole envelope, so the text takes what the envelope leaves.
    int envelope =
        ("{\"jsonrpc\":\"2.0\",\"id\":" + request.get("id") + ",\"result\":\"\"}").length();
    var text = "a".repeat(ENGINE_LIMIT - envelope);

    serve.reply(request, text);

    assertEquals(text, asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
  }

  @Test
  void aReplyThatClaimsMoreThanTheLimitEndsTheConnection() throws Exception {
    ready();
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");

    serve.write("Content-Length: " + (ENGINE_LIMIT + 1) + "\r\n\r\n");

    assertThrows(ExecutionException.class, () -> asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
    assertTrue(serve.awaitKilled());
  }

  /// Painting a kit sends every section's grid back, so a kit too large to read in the old limit is
  /// too large to paint in it.
  @Test
  void aMessageAsLargeAsTheEngineTakesIsSent() throws Exception {
    ready();
    // Nothing else asks for an id once the watch's requests are taken, so the next one is known.
    EngineWaits.elementsRequests(server, serve);
    server.request("ae/test", Map.of("text", ""));
    var probe = serve.next("ae/test");
    var next = new LinkedHashMap<>(probe);
    next.put("id", ((Number) probe.get("id")).longValue() + 1);
    var text = "a".repeat(ENGINE_LIMIT - encodedLength(next));

    var asked = server.request("ae/test", Map.of("text", text));
    var request = serve.next("ae/test");
    serve.reply(request, "taken");

    assertEquals(ENGINE_LIMIT, encodedLength(request), "the body is at the limit");
    assertEquals(Map.of("text", text), request.get("params"));
    assertEquals("taken", asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
  }

  private static int encodedLength(Map<String, Object> message) {
    return Json.encode(message).getBytes(StandardCharsets.UTF_8).length;
  }

  private void ready() throws Exception {
    server =
        new LiveLanguageServer(
            List.of("ae", "serve"),
            site,
            null,
            null,
            Clock.systemUTC(),
            builder -> {
              var process = new ControlledServe();
              launched.add(process);
              return process;
            },
            (slow, expired) -> () -> {},
            new ManualEngineTimer().timers().get(),
            new SavedDocumentWrites());
    serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    serve.initialize();
    EngineWaits.awaitReady(server);
  }

  private static InputStream frame(int length, InputStream body) {
    var header = "Content-Length: " + length + "\r\n\r\n";
    return new SequenceInputStream(
        new ByteArrayInputStream(header.getBytes(StandardCharsets.US_ASCII)), body);
  }

  private static InputStream endless() {
    return new InputStream() {
      @Override
      public int read() {
        return 'a';
      }
    };
  }

  /// Loads what reading a frame needs, so that only the read measured is counted.
  private static void warm() throws IOException {
    LspFrames.read(frame(2, new ByteArrayInputStream("{}".getBytes(StandardCharsets.US_ASCII))));
  }

  private static long allocated() {
    var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    return threads.getCurrentThreadAllocatedBytes();
  }

  private static final class Counted extends FilterInputStream {
    private long count;

    Counted(InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      count++;
      return super.read();
    }

    @Override
    public int read(byte[] into, int from, int length) throws IOException {
      int read = super.read(into, from, length);
      if (read > 0) count += read;
      return read;
    }
  }
}
