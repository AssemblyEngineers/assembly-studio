package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The Engine sends a file's nonempty list after every compile and its empty list once, when the
/// file becomes clean. Hold those publications while Studio edits, closes or reopens the tab.
class RealOutdatedDiagnosticsTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final Path FILE = Path.of("bay/platform.ae");
  private static final Path SITE_FILE = FILE;
  private static final String LEGACY =
      """
      site site7 {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -64, 0] max = [255, 319, 255] }
      }
      """;
  private static final String SAVED =
      """
      cells platform {
        box = { min = [14, 70, 99] max = [22, 70, 107] }
        block = "minecraft:stone_bricks"
      }
      """;
  private static final String UNCLOSED = withoutClosingBrace(SAVED);
  @TempDir Path temp;

  enum TabState {
    OPEN,
    CLOSED,
    REOPENED
  }

  @Test
  void aDuplicateInAnUnsavedSecondFileHasOneFindingAndClearsWithTheEdit() throws Exception {
    var site = createSite(SAVED);
    var other = Path.of("bay/second.ae");
    var saved = SAVED.replace("platform", "other");
    Files.writeString(site.resolve(other), saved);
    var duplicate = "# 😀\r\n" + SAVED;
    try (var server = WorldServeFixture.connect(AE, site)) {
      EngineWaits.awaitReady(server);
      server.openDocument(FILE, SAVED);
      server.openDocument(other, duplicate);
      EngineWaits.await(
          server,
          () ->
              duplicates(server).stream()
                  .anyMatch(d -> d.related().stream().anyMatch(FindingPlace::confirmed)),
          "one duplicate finding");
      assertEquals(1, duplicates(server).size());
      var finding = duplicates(server).getFirst();
      assertFalse(finding.primaryLabel().isBlank());
      assertEquals(1, finding.related().size());
      var link = finding.related().getFirst();
      assertFalse(link.label().isBlank());
      var primary = Path.of(finding.file());
      assertEquals(Set.of(FILE, other), Set.of(primary, link.file()));
      assertName(server.buffer(primary).orElseThrow(), finding.primaryRange());
      var source = server.buffer(link.file()).orElseThrow();
      assertTrue(link.matches(source));
      assertName(source, link.range());
      server.changeDocument(other, saved);
      EngineWaits.await(server, () -> duplicates(server).isEmpty(), "the duplicate to clear");
      assertEquals(saved, Files.readString(site.resolve(other)));
    }
  }

  @Test
  void openingAChangedRelatedFileRechecksItsNewBytes() throws Exception {
    var site = createSite(SAVED);
    var other = Path.of("bay/second.ae");
    Files.writeString(site.resolve(other), SAVED);
    try (var server = WorldServeFixture.connect(AE, site)) {
      EngineWaits.awaitReady(server);
      EngineWaits.await(
          server,
          () ->
              duplicates(server).stream()
                  .anyMatch(d -> d.related().stream().anyMatch(FindingPlace::confirmed)),
          "a duplicate in closed files");
      var link = duplicates(server).getFirst().related().getFirst();
      var edited = SAVED.replace("platform", "other");
      Files.writeString(site.resolve(link.file()), edited);
      assertFalse(link.matches(edited));
      server.openDocument(link.file(), edited);
      EngineWaits.await(
          server,
          () -> duplicates(server).isEmpty() && server.designCurrent(),
          "the check after opening the changed file");
    }
  }

  private static List<LanguageServer.Diagnostic> duplicates(LanguageServer server) {
    return server.diagnostics().stream().filter(d -> d.code().equals("AE2005")).toList();
  }

  private static void assertName(String text, LanguageServer.Diagnostic.SourceRange range) {
    assertEquals("platform", text.substring(range.offsetIn(text), range.endOffsetIn(text)));
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(TabState.class)
  void theOnlyEmptyListReleasesAHeldError(TabState tab) throws Exception {
    var site = createSite(SAVED);
    var output = new HeldOutput(temp);
    var model = DemoSite.openWorld(WorldServeFixture.scope(AE, site).inspection());
    try (var server = (LanguageServerSession) model.lsp()) {
      WorldServeFixture.scope(AE, site).connect(server, Engine.of(output.launcher));
      EngineWaits.awaitReady(server);
      var opened = output.passed(statusOf(FILE, 1));
      server.openDocument(FILE, SAVED);
      awaitStatus(server, opened);
      assertEquals(List.of(), server.diagnostics());

      // Put the missing brace at the end of the last line so the correction still covers the
      // finding when reopening compares the broken text with the saved file.
      var broken = output.passed(statusOf(FILE, 2));
      server.changeDocument(FILE, UNCLOSED);
      awaitStatus(server, broken);
      assertTrue(
          server.diagnostics().stream().anyMatch(d -> d.message().contains("to close")),
          "the engine finds the missing brace: " + server.diagnostics());

      // Redo mends it. The engine's empty list for the mended file waits on the way to Studio
      // while seven Backspaces turn stone_bricks back into stone, and the file is saved.
      output.hold();
      server.changeDocument(FILE, SAVED);
      var clear = awaitClear(output, FILE, 3);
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
                case OPEN -> statusOf(FILE, savedVersion);
                case CLOSED -> closedStatus();
                case REOPENED -> statusOf(FILE, savedVersion + 1);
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

      assertTrue(server.completedDesignCheck().orElseThrow().bound());
      assertEquals(List.of(), server.diagnostics());
      assertFalse(server.holdingBackErrors(), "the engine completed the check");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theOnlyOverlayClearOfASavedFileFindingMakesPlanAvailableAfterClose(boolean delayedDiskList)
      throws Exception {
    var site = createSite();
    var brokenText = withoutClosingBrace(SAVED);
    Files.writeString(site.resolve(SITE_FILE), brokenText);
    var output = new HeldOutput(temp);
    var model = DemoSite.openWorld(WorldServeFixture.scope(AE, site).inspection());
    try (var server = (LanguageServerSession) model.lsp()) {
      WorldServeFixture.scope(AE, site).connect(server, Engine.of(output.launcher));
      EngineWaits.await(
          server,
          () ->
              server.completedDesignCheck().isPresent()
                  && server.diagnostics().stream()
                      .anyMatch(d -> d.file().equals(SITE_FILE.toString())),
          "the check reporting the saved file finding");
      // Close the initial world header before holding the design overlay.
      var preferences = FixtureSite.preferences(temp.resolve("state"), site, null, List.of());
      var openWorkspace =
          new FutureTask<>(() -> {
            StudioTheme.install(Theme.DARK);
            return WorkspaceView.of(model)
                .preferences(preferences)
                .changeTheme(theme -> {})
                .build();
          });
      SwingUtilities.invokeAndWait(openWorkspace);
      var view = openWorkspace.get();
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        SwingUtilities.invokeAndWait(() -> view.run("file.close-tab"));
        EngineWaits.await(
            server,
            () -> server.fileVersions().isEmpty() && !server.checkingDesign(),
            "the closed world header");
        output.hold();
        if (delayedDiskList) holdFreshDiskFinding(server, output);
        SwingUtilities.invokeAndWait(
            () -> WorkspaceTestSupport.component(view, EditorPanel.class).open(SITE_FILE));
        WorkspaceTestSupport.awaitLoaded(view);
        int opened = server.fileVersions().get(SITE_FILE.toString());
        output.awaitHeld("the original overlay's status", statusOf(SITE_FILE, opened));
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(
              "Fix design errors before creating a plan.", view.unavailableReason("plan.again"));
          var editor = WorkspaceTestSupport.component(view, RSyntaxTextArea.class);
          assertEquals(brokenText, editor.getText(), "the workspace opened the saved design");
          editor.append("\n}\n");
        });
        assertEquals(
            SAVED, server.buffer(SITE_FILE).orElseThrow(), "the editor sent the correction");
        int corrected = server.fileVersions().get(SITE_FILE.toString());
        var clear = awaitClear(output, SITE_FILE, corrected);
        SwingUtilities.invokeAndWait(() -> {
          assertNull(view.unavailableReason("file.save"));
          view.run("file.save");
        });
        WorkspaceTestSupport.awaitLoaded(view);
        assertEquals(SAVED, Files.readString(site.resolve(SITE_FILE)));
        SwingUtilities.invokeAndWait(() -> view.run("file.close-tab"));
        assertTrue(server.fileVersions().isEmpty(), "the workspace closed its only tab");

        assertPlanAfterClear(server, output, view, clear, corrected, delayedDiskList);
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static void holdFreshDiskFinding(LanguageServerSession server, HeldOutput output)
      throws Exception {
    server.watchedFileChanged(SITE_FILE, LanguageServer.FileEvent.CHANGED);
    output.awaitHeld("the repeated saved-file check", closedStatus());
    output.requireHeldBefore(
        frame -> diagnosticsFor(frame, SITE_FILE, null) && !diagnosticEntries(frame).isEmpty(),
        closedStatus(),
        "a second saved-file finding");
  }

  private static void assertPlanAfterClear(
      LanguageServerSession server,
      HeldOutput output,
      WorkspaceView view,
      Predicate<Map<String, Object>> clear,
      int corrected,
      boolean delayedDiskList)
      throws Exception {
    output.releaseThrough(clear);
    if (delayedDiskList) {
      var overlayStatus = statusOf(SITE_FILE, corrected);
      var checkedOverlay = output.passed(overlayStatus);
      output.releaseThrough(overlayStatus);
      awaitStatus(server, checkedOverlay);
      assertFalse(
          server.diagnostics().isEmpty(), "the overlay status did not check the saved file");
    } else {
      EngineWaits.await(server, () -> server.diagnostics().isEmpty(), "the only overlay clear");
      SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));
    }
    output.awaitHeld("the final saved-file status", cleanClosedStatus());
    var checked = output.passed(cleanClosedStatus());
    output.release();
    awaitStatus(server, checked);
    assertEquals(List.of(), server.diagnostics());
    SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));
  }

  @Test
  void aDiskClearWaitsForTheCheckOfTheReopenedFile() throws Exception {
    var site = createSite(SAVED);
    var output = new HeldOutput(temp);
    var model = DemoSite.openWorld(WorldServeFixture.scope(AE, site).inspection());
    try (var server = (LanguageServerSession) model.lsp()) {
      WorldServeFixture.scope(AE, site).connect(server, Engine.of(output.launcher));
      EngineWaits.awaitReady(server);
      var broken = output.passed(statusOf(FILE, 1));
      server.openDocument(FILE, UNCLOSED);
      awaitStatus(server, broken);
      assertFalse(server.diagnostics().isEmpty());

      output.hold();
      server.closeDocument(FILE);
      awaitClear(output, FILE, null);
      server.openDocument(FILE, SAVED);
      assertTrue(server.holdingBackErrors());
      var reopenedStatus = statusOf(FILE, server.fileVersions().get(FILE.toString()));
      output.awaitHeld("the reopened overlay's status", reopenedStatus);

      var closed = output.passed(closedStatus());
      output.releaseThrough(closedStatus());
      awaitStatus(server, closed);
      assertTrue(server.holdingBackErrors(), "the disk check did not see the reopened text");

      var reopened = output.passed(reopenedStatus);
      output.release();
      awaitStatus(server, reopened);
      assertEquals(List.of(), server.diagnostics());
      assertFalse(server.holdingBackErrors(), "the check of the reopened file found no error");
    }
  }

  private static String withoutClosingBrace(String source) {
    return source.substring(0, source.lastIndexOf('}')).stripTrailing();
  }

  private static Predicate<Map<String, Object>> awaitClear(
      HeldOutput output, Path file, Integer version) throws Exception {
    var label = version == null ? "the saved file" : "overlay " + version;
    var status = version == null ? closedStatus() : statusOf(file, version);
    output.awaitHeld("status for " + file + " at " + label, status);
    Predicate<Map<String, Object>> clear =
        frame -> diagnosticsFor(frame, file, version) && diagnosticEntries(frame).isEmpty();
    output.requireHeldBefore(clear, status, "a clear for " + file + " at " + label);
    return clear;
  }

  private Path createSite(String initialText) throws IOException {
    var site = createSite();
    Files.writeString(site.resolve(FILE), initialText);
    return site;
  }

  private Path createSite() throws IOException {
    assumeTrue(Files.isExecutable(AE), "runtime candidate not present at " + AE);
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(
        site.resolve("ae.lock"), "{\n  \"components\": {},\n  \"libraries\": {}\n}\n");
    Files.writeString(site.resolve("site.ae"), LEGACY);
    return WorldServeFixture.convert(AE, site);
  }

  private static boolean diagnosticsFor(Map<String, Object> frame, Path file, Integer version) {
    if (!"textDocument/publishDiagnostics".equals(frame.get("method"))) return false;
    var params = Json.object(frame.get("params"));
    return String.valueOf(params.get("uri")).endsWith("/" + file)
        && (version == null
            ? params.get("version") == null
            : params.get("version") instanceof Number n && n.intValue() == version);
  }

  private static List<?> diagnosticEntries(Map<String, Object> frame) {
    return Json.array(Json.object(frame.get("params")).get("diagnostics"));
  }

  private static Predicate<Map<String, Object>> closedStatus() {
    return frame ->
        "ae/status".equals(frame.get("method"))
            && Json.object(Json.object(frame.get("params")).get("versions")).isEmpty();
  }

  private static Predicate<Map<String, Object>> cleanClosedStatus() {
    return closedStatus()
        .and(frame ->
            Json.array(Json.object(frame.get("params")).get("checks")).stream()
                .map(Json::object)
                .anyMatch(check ->
                    "source".equals(check.get("name")) && "passed".equals(check.get("state"))));
  }

  private static Predicate<Map<String, Object>> statusOf(Path file, int version) {
    return frame ->
        "ae/status".equals(frame.get("method"))
            && Json.object(Json.object(frame.get("params")).get("versions")).get(file.toString())
                instanceof Number n
            && n.intValue() == version;
  }

  /// Waits until Studio has read the status the engine passed on.
  private static void awaitStatus(
      LanguageServerSession server, CompletableFuture<Map<String, Object>> status)
      throws Exception {
    Map<String, Object> compile;
    try {
      compile = status.get(60, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      throw new AssertionError(
          "No matching Engine status was released. Last status: "
              + server.completedDesignCheck()
              + ". Open versions: "
              + server.fileVersions()
              + ". Findings: "
              + server.diagnostics(),
          timeout);
    }
    long number = ((Number) Json.object(compile.get("params")).get("compile")).longValue();
    EngineWaits.await(
        server,
        () -> server.completedDesignCheck().filter(s -> s.compile() >= number).isPresent(),
        "Studio to process " + Json.encode(compile));
  }

  /// The engine's process, with its output passed on frame by frame, or held back while the test
  /// asks. Holding it stands in for a Studio that reads the engine more slowly than the builder
  /// types.
  private static final class HeldOutput {
    private final Path launcher;
    private final ArrayDeque<byte[]> held = new ArrayDeque<>();
    private final List<Watch> watches = new ArrayList<>();
    private OutputStream sink;
    private boolean holding;

    private record Watch(
        Predicate<Map<String, Object>> match,
        boolean onHold,
        CompletableFuture<Map<String, Object>> seen) {}

    HeldOutput(Path scratch) throws IOException, InterruptedException {
      launcher = scratch.resolve("ae");
      var incoming = scratch.resolve("incoming");
      var outgoing = scratch.resolve("outgoing");
      var pipes = new ProcessBuilder("mkfifo", incoming.toString(), outgoing.toString()).start();
      assertEquals(0, pipes.waitFor());
      Files.writeString(
          launcher,
          """
          #!/bin/sh
          export AE_LOG=off
          if [ "$1" != serve ]; then exec %1$s "$@"; fi
          exec 3<&0
          %1$s "$@" <&3 > %2$s &
          engine=$!
          cat %3$s
          wait "$engine"
          """
              .formatted(quoted(AE), quoted(incoming), quoted(outgoing)));
      assertTrue(launcher.toFile().setExecutable(true));
      Thread.ofPlatform()
          .daemon()
          .name("held engine output")
          .start(() -> {
            try (var in = new java.io.BufferedInputStream(Files.newInputStream(incoming));
                var out = Files.newOutputStream(outgoing)) {
              sink = out;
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

    private static String quoted(Path path) {
      return "'" + path.toAbsolutePath().toString().replace("'", "'\\''") + "'";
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

    void awaitHeld(String expected, Predicate<Map<String, Object>> match) throws Exception {
      CompletableFuture<Map<String, Object>> seen = new CompletableFuture<>();
      var watch = new Watch(match, true, seen);
      synchronized (this) {
        for (byte[] frame : held) if (match.test(message(frame))) return;
        watches.add(watch);
      }
      try {
        seen.get(60, TimeUnit.SECONDS);
      } catch (TimeoutException timeout) {
        throw new AssertionError(
            "Timed out waiting for " + expected + ". " + heldReceipt(), timeout);
      } finally {
        synchronized (this) {
          watches.remove(watch);
        }
      }
    }

    synchronized void requireHeldBefore(
        Predicate<Map<String, Object>> match,
        Predicate<Map<String, Object>> boundary,
        String expected) {
      for (var frame : held) {
        var received = message(frame);
        if (boundary.test(received)) break;
        if (match.test(received)) return;
      }
      throw new AssertionError("Expected " + expected + " before its status. " + heldReceipt());
    }

    private synchronized String heldReceipt() {
      var receipts =
          held.stream()
              .map(HeldOutput::message)
              .filter(frame -> frame.containsKey("method"))
              .map(Json::encode)
              .toList();
      return "Held notifications: " + receipts;
    }

    /// Completes with the first matching frame passed on to Studio from now.
    synchronized CompletableFuture<Map<String, Object>> passed(
        Predicate<Map<String, Object>> match) {
      var seen = new CompletableFuture<Map<String, Object>>();
      watches.add(new Watch(match, false, seen));
      return seen;
    }

    /// Passes frames up to the requested boundary while every later frame waits.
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
      throw new IllegalStateException("Expected a held engine frame. " + heldReceipt());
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
  }
}
