package org.assemblyengine.studio.serve;

import static org.assemblyengine.studio.serve.TestExtensionContractTest.COMPONENT;
import static org.assemblyengine.studio.serve.TestExtensionContractTest.assertContract;
import static org.assemblyengine.studio.serve.TestExtensionContractTest.assertStudioPart;
import static org.assemblyengine.studio.serve.TestExtensionContractTest.fixture;
import static org.assemblyengine.studio.serve.TestExtensionContractTest.get;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// All component parts are compiled only by the fixture's external javac process. The Studio part
/// sees only studio-api. Skipped when the pinned test extension runtime is absent.
class RealTestExtensionTest {
  private static final Target TARGET = Target.of("bay/piece.ae", new WorkspaceEdit.Position(0, 0));
  private static final Path RUNTIME = TestEngine.runtime();
  @TempDir Path temp;

  @Test
  void theRebuiltLockedExtensionCompilesAndAnswersMembersSettingsAndHandles() throws Exception {
    var ae = RUNTIME.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var site = rebuildLockedSite();
    var piece = site.resolve("bay/piece.ae");
    var original = Files.readString(piece);
    var exchanges = new ArrayList<String>();
    try (var server = WorldServeFixture.connect(ae, site)) {
      for (String name : List.of("world.ae", "bay/assembly.ae", "bay/piece.ae", "bay/settings.ae"))
        server.openDocument(Path.of(name), Files.readString(site.resolve(name)));
      EngineWaits.await(
          server,
          () ->
              server.designCurrent()
                  && server
                      .completedDesignCheck()
                      .filter(LanguageServer.DesignCheck::bound)
                      .isPresent()
                  && server
                      .elementVersions()
                      .equals(
                          Map.of(
                              "world.ae",
                              1,
                              "bay/assembly.ae",
                              1,
                              "bay/piece.ae",
                              1,
                              "bay/settings.ae",
                              1)),
          Duration.ofSeconds(90),
          () -> "Source compile did not pass: " + server.diagnostics());
      var channel = ServeChannel.over(server);
      var session = assertContract(recording(channel, exchanges), "bay/");
      var tools = new ToolClient(channel);
      assertPointEditsProposeAChange(tools, session);
      assertEquals(original, Files.readString(piece), "Commit proposes an edit without writing it");
      assertReshapePicksAndRanges(tools);
      assertHandlesOnlyResize(tools);
      assertEquals(original, Files.readString(piece), "Cancelled sessions leave the design intact");
    }
    if ("1".equals(System.getenv("AE_RECORD_TEST_EXTENSION"))) {
      var recordings = fixture().resolve("recordings/world");
      TestExtensionContractTest.writeWorldRecording(site, recordings, exchanges);
      assertContract(new RecordedServe(recordings), "bay/");
    }
  }

  private Path rebuildLockedSite() throws Exception {
    var site = temp.resolve("site");
    var log = temp.resolve("build.log");
    var build =
        new ProcessBuilder(
                "python3",
                fixture().resolve("build.py").toString(),
                "--runtime",
                RUNTIME.toString(),
                "--world",
                "--site",
                site.toString())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    try {
      assertTrue(
          build.waitFor(120, TimeUnit.SECONDS), () -> "Fixture build timed out\n" + read(log));
      assertEquals(0, build.exitValue(), () -> read(log));
    } finally {
      build.destroyForcibly();
    }
    assertEquals(
        Files.readString(fixture().resolve("site/ae.lock")),
        Files.readString(site.resolve("world.lock")),
        "rebuilding must reproduce the checked-in lock");
    assertStudioPart(site);
    return site;
  }

  private static void assertPointEditsProposeAChange(ToolClient tools, ToolClient.Session session)
      throws Exception {
    String id = session.session();
    var points = get(tools.insert(id, "points", 1, new Point(4000, 4000, 6000)));
    assertEquals(3, points.handles().size());
    assertEquals(new Point(4000, 4000, 6000), points.handles().get(1).position());
    assertTrue(tools.move(id, "points", 1, new Point(5000, 4000, 6000)));
    assertEquals(2, get(tools.remove(id, "points", 0)).handles().size());
    var edit = get(tools.commit(id));
    var file = assertInstanceOf(WorkspaceEdit.FileEdit.class, edit.changes().getFirst());
    assertTrue(file.edits().getFirst().newText().contains("[5, 4, 6]"));
  }

  private static void assertReshapePicksAndRanges(ToolClient tools) throws Exception {
    var session = get(tools.begin(COMPONENT, "reshape", TARGET));
    try {
      var picked = get(tools.pick(session.session(), "anchors", List.of("bay.sample")));
      assertEquals(List.of("bay.sample"), picked.picks().orElseThrow().getFirst().elements());
      assertEquals(ToolClient.OverlayStyle.GUIDE, picked.overlay().get(1).style());
      var ranged = get(tools.range(session.session(), "height", "3", "11/2"));
      assertEquals(
          List.of(
              new ToolClient.OverlayColumn(2, 4, 3, 6, ToolClient.OverlayStyle.WARNING),
              new ToolClient.OverlayColumn(6, 8, 3, 6, ToolClient.OverlayStyle.WARNING)),
          ranged.overlay().subList(2, 4));
    } finally {
      get(tools.cancel(session.session()));
    }
  }

  private static void assertHandlesOnlyResize(ToolClient tools) throws Exception {
    var resize = get(tools.begin(COMPONENT, "resize", TARGET));
    try {
      assertEquals(
          List.of(new Point(2000, 3000, 4000), new Point(6000, 3000, 8000)),
          resize.handles().stream().map(ToolClient.HandlePoint::position).toList());
      assertTrue(resize.overlay().isEmpty());
    } finally {
      get(tools.cancel(resize.session()));
    }
    var refused =
        assertThrows(
                ExecutionException.class,
                () ->
                    get(tools.scratch(COMPONENT, "resize", "bay/piece.ae", "test_piece", "draft")))
            .getCause();
    assertEquals(-32602, assertInstanceOf(ServeError.class, refused).code());
  }

  private static String read(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static ServeChannel recording(ServeChannel channel, List<String> exchanges) {
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        return channel
            .request(method, params)
            .thenApply(result -> {
              exchanges.add(
                  Json.encode(
                      Map.of(
                          "method",
                          method,
                          "params",
                          params == null ? Map.of() : params,
                          "result",
                          result,
                          "source",
                          "Engine runtime "
                              + RUNTIME.getFileName()
                              + "; disposable test_site world, assembly bay")));
              return result;
            });
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object key) {
        return channel.notify(method, params, key);
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
        return channel.subscribe(method, listener);
      }
    };
  }
}
