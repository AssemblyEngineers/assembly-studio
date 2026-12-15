package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// An edit sequence against an installed Engine: a valid file, an Undo that leaves it without its
/// closing brace, Redo, seven Backspaces and a save. The engine sends a file's non-empty list after
/// every compile but its empty list once, after the compile that cleared it, and it cancels only a
/// compile that a newer change supersedes. So the empty list of the finished compile of the Redo is
/// its last word on the file, even when Studio has moved past that version before it arrives.
/// Skipped where that build is absent.
class RealOutdatedDiagnosticsTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final Path FILE = Path.of("platform.ae");
  private static final String SAVED =
      """
      cells platform {
        box = { min = [14, 70, 99] max = [22, 70, 107] }
        block = "minecraft:stone_bricks"
      }
      """;
  @TempDir Path temp;

  enum TabState {
    OPEN,
    CLOSED,
    REOPENED
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(TabState.class)
  void theOnlyEmptyListReleasesAHeldError(TabState tab) throws Exception {
    assumeTrue(Files.isExecutable(AE), "runtime candidate not present at " + AE);
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(
        site.resolve("ae.lock"), "{\n  \"components\": {},\n  \"libraries\": {}\n}\n");
    Files.writeString(
        site.resolve("site.ae"),
        """
        site site7 {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [255, 319, 255] }
        }
        """);
    Files.writeString(site.resolve(FILE), SAVED);
    var gate = new ArrayList<HeldOutput>(1);
    try (var server =
        new LiveLanguageServer(
            List.of(AE.toString(), "serve"),
            site,
            null,
            null,
            Clock.systemUTC(),
            builder -> {
              var held = new HeldOutput(builder.start());
              gate.add(held);
              return held;
            },
            null)) {
      EngineWaits.awaitReady(server);
      var output = gate.getFirst();
      var opened = output.passed(statusOf(1));
      server.openDocument(FILE, SAVED);
      awaitStatus(server, opened);
      assertEquals(List.of(), server.diagnostics());

      // Put the missing brace at the end of the last line so the correction still covers the
      // finding when reopening compares the broken text with the saved file.
      String undone = SAVED.substring(0, SAVED.lastIndexOf('}')).stripTrailing();
      var broken = output.passed(statusOf(2));
      server.changeDocument(FILE, undone);
      awaitStatus(server, broken);
      assertTrue(
          server.diagnostics().stream().anyMatch(d -> d.message().contains("to close")),
          "the engine finds the missing brace: " + server.diagnostics());

      // Redo mends it. The engine's empty list for the mended file waits on the way to Studio
      // while seven Backspaces turn stone_bricks back into stone, and the file is saved.
      output.hold();
      server.changeDocument(FILE, SAVED);
      Predicate<Map<String, Object>> clear = frame -> emptyDiagnosticsFor(frame, 3);
      output.awaitHeld(clear);
      String text = SAVED;
      for (int i = 0; i < "_bricks".length(); i++) {
        int at = text.indexOf("\"\n");
        text = text.substring(0, at - 1) + text.substring(at);
        server.changeDocument(FILE, text);
      }
      assertTrue(text.contains("\"minecraft:stone\""), text);
      Files.writeString(site.resolve(FILE), text);
      server.saveDocument(FILE, text);
      int savedVersion = server.fileVersions().get(FILE.toString());
      var checked =
          output.passed(
              switch (tab) {
                case OPEN -> statusOf(savedVersion);
                case CLOSED -> closedStatus();
                case REOPENED -> statusOf(savedVersion + 1);
              });
      if (tab != TabState.OPEN) {
        server.closeDocument(FILE);
        assertTrue(server.holdingBackErrors(), "closing retains the held error");
      }
      if (tab == TabState.REOPENED) server.openDocument(FILE, text);
      assertTrue(server.holdingBackErrors(), "the error stays held until the empty list arrives");
      assertEquals(List.of(), server.diagnostics(), "the old finding stays hidden");
      output.releaseThrough(clear);
      EngineWaits.await(server, () -> !server.holdingBackErrors(), "the only clearing list");
      output.release();
      awaitStatus(server, checked);

      assertEquals("passed", server.status().orElseThrow().checks().get("source"));
      assertEquals(List.of(), server.diagnostics());
      assertFalse(server.holdingBackErrors(), "the engine completed the check");
    }
  }

  private static boolean emptyDiagnosticsFor(Map<String, Object> frame, int version) {
    if (!"textDocument/publishDiagnostics".equals(frame.get("method"))) return false;
    var params = Json.object(frame.get("params"));
    return String.valueOf(params.get("uri")).endsWith("/platform.ae")
        && params.get("version") instanceof Number n
        && n.intValue() == version
        && Json.array(params.get("diagnostics")).isEmpty();
  }

  private static Predicate<Map<String, Object>> closedStatus() {
    return frame ->
        "ae/status".equals(frame.get("method"))
            && Json.object(Json.object(frame.get("params")).get("versions")).isEmpty();
  }

  private static Predicate<Map<String, Object>> statusOf(int version) {
    return frame ->
        "ae/status".equals(frame.get("method"))
            && Json.object(Json.object(frame.get("params")).get("versions")).get("platform.ae")
                instanceof Number n
            && n.intValue() == version;
  }

  /// Waits until Studio has read the status the engine passed on.
  private static void awaitStatus(
      LiveLanguageServer server, CompletableFuture<Map<String, Object>> status) throws Exception {
    var compile = status.get(60, TimeUnit.SECONDS);
    long number = ((Number) Json.object(compile.get("params")).get("compile")).longValue();
    await(server, () -> server.status().filter(s -> s.compile() >= number).isPresent());
  }

  private static void await(LanguageServer server, BooleanSupplier condition) throws Exception {
    var met = new CompletableFuture<Void>();
    Runnable observe =
        () -> {
          if (condition.getAsBoolean()) met.complete(null);
        };
    var unsubscribe = server.onChange(observe);
    try {
      observe.run();
      met.get(60, TimeUnit.SECONDS);
    } finally {
      unsubscribe.run();
    }
  }

  /// The engine's process, with its output passed on frame by frame, or held back while the test
  /// asks. Holding it stands in for a Studio that reads the engine more slowly than the builder
  /// types.
  private static final class HeldOutput extends Process {
    private final Process delegate;
    private final PipedInputStream stdout = new PipedInputStream(1 << 20);
    private final ArrayDeque<byte[]> held = new ArrayDeque<>();
    private final List<Watch> watches = new ArrayList<>();
    private final PipedOutputStream sink;
    private boolean holding;

    private record Watch(
        Predicate<Map<String, Object>> match,
        boolean onHold,
        CompletableFuture<Map<String, Object>> seen) {}

    HeldOutput(Process delegate) throws IOException {
      this.delegate = delegate;
      sink = new PipedOutputStream(stdout);
      Thread.ofPlatform()
          .daemon()
          .name("held engine output")
          .start(() -> {
            try (var in = new java.io.BufferedInputStream(delegate.getInputStream())) {
              while (true) {
                byte[] frame = frame(in);
                if (frame == null) break;
                pass(frame);
              }
              sink.close();
            } catch (IOException ended) {
              // The engine or Studio closed its end.
            }
          });
    }

    private synchronized void pass(byte[] frame) throws IOException {
      var message = message(frame);
      if (holding) {
        held.add(frame);
        notice(message, true);
        return;
      }
      sink.write(frame);
      sink.flush();
      notice(message, false);
    }

    private void notice(Map<String, Object> message, boolean onHold) {
      for (var watch : List.copyOf(watches))
        if (watch.onHold() == onHold && watch.match().test(message)) {
          watches.remove(watch);
          watch.seen().complete(message);
        }
    }

    synchronized void hold() {
      holding = true;
    }

    void awaitHeld(Predicate<Map<String, Object>> match) throws Exception {
      CompletableFuture<Map<String, Object>> seen = new CompletableFuture<>();
      synchronized (this) {
        for (byte[] frame : held) if (match.test(message(frame))) return;
        watches.add(new Watch(match, true, seen));
      }
      seen.get(60, TimeUnit.SECONDS);
    }

    /// Completes with the first matching frame passed on to Studio from now.
    synchronized CompletableFuture<Map<String, Object>> passed(
        Predicate<Map<String, Object>> match) {
      var seen = new CompletableFuture<Map<String, Object>>();
      watches.add(new Watch(match, false, seen));
      return seen;
    }

    /// Passes the clear through while the status and every later frame still wait.
    synchronized void releaseThrough(Predicate<Map<String, Object>> match) throws IOException {
      while (!held.isEmpty()) {
        var frame = held.removeFirst();
        var message = message(frame);
        sink.write(frame);
        notice(message, false);
        if (match.test(message)) {
          sink.flush();
          return;
        }
      }
      throw new IllegalStateException("Expected a held engine frame");
    }

    /// Passes on the held frames in the order the engine wrote them, then stops holding.
    synchronized void release() throws IOException {
      for (byte[] frame : held) {
        sink.write(frame);
        notice(message(frame), false);
      }
      sink.flush();
      held.clear();
      holding = false;
    }

    private static Map<String, Object> message(byte[] frame) {
      String text = new String(frame, StandardCharsets.UTF_8);
      return Json.object(Json.parse(text.substring(text.indexOf("\r\n\r\n") + 4)));
    }

    private static byte[] frame(InputStream in) throws IOException {
      var header = new ByteArrayOutputStream();
      int length = -1;
      while (true) {
        var line = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') line.write(c);
        if (c == -1) return null;
        header.write(line.toByteArray());
        header.write('\n');
        String text = line.toString(StandardCharsets.US_ASCII).strip();
        if (text.isEmpty()) break;
        if (text.toLowerCase(Locale.ROOT).startsWith("content-length:"))
          length = Integer.parseInt(text.substring(15).strip());
      }
      byte[] body = in.readNBytes(length);
      var all = new ByteArrayOutputStream();
      all.write(("Content-Length: " + length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      all.write(body);
      return all.toByteArray();
    }

    @Override
    public OutputStream getOutputStream() {
      return delegate.getOutputStream();
    }

    @Override
    public InputStream getInputStream() {
      return stdout;
    }

    @Override
    public InputStream getErrorStream() {
      return delegate.getErrorStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      return delegate.waitFor();
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      return delegate.waitFor(timeout, unit);
    }

    @Override
    public int exitValue() {
      return delegate.exitValue();
    }

    @Override
    public void destroy() {
      delegate.destroy();
    }

    @Override
    public Process destroyForcibly() {
      return delegate.destroyForcibly();
    }

    @Override
    public boolean isAlive() {
      return delegate.isAlive();
    }

    @Override
    public long pid() {
      return delegate.pid();
    }

    @Override
    public ProcessHandle toHandle() {
      return delegate.toHandle();
    }

    @Override
    public CompletableFuture<Process> onExit() {
      return delegate.onExit().thenApply(p -> this);
    }
  }
}
