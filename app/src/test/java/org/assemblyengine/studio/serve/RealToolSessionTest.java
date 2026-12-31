package org.assemblyengine.studio.serve;

import static org.assemblyengine.studio.serve.TestExtensionContractTest.COMPONENT;
import static org.assemblyengine.studio.serve.TestExtensionContractTest.fixture;
import static org.assemblyengine.studio.serve.TestExtensionContractTest.get;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Only the external fixture builder compiles component code. The clients see the pinned Engine
/// runtime through ae serve, never through Engine or authoring imports.
class RealToolSessionTest {
  private static final Target WORLD_TARGET =
      Target.of("bay/piece.ae", new WorkspaceEdit.Position(0, 0));
  private static final Target RECORDED_TARGET = TestExtensionContractTest.TARGET;
  private static final Path RUNTIME = TestEngine.runtime();
  @TempDir Path temp;

  @Test
  void pinnedRuntimePreviewsCommitsCancelsScratchesAndRefusesChangedText() throws Exception {
    var ae = RUNTIME.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var site = buildSite();
    var original = Files.readString(site.resolve("bay/piece.ae"));
    boolean capture = "1".equals(System.getenv("AE_RECORD_TOOL_LIFECYCLE"));
    var exchanges = Collections.synchronizedList(new ArrayList<String>());
    try (var server = WorldServeFixture.connect(ae, site)) {
      for (String name : List.of("world.ae", "bay/assembly.ae", "bay/piece.ae", "bay/settings.ae"))
        server.openDocument(Path.of(name), Files.readString(site.resolve(name)));
      awaitCompile(server, 1);
      var channel = ServeChannel.over(server);
      if (capture) {
        String lock =
            java.util.HexFormat.of()
                .formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                        .digest(Files.readAllBytes(site.resolve("world.lock"))));
        channel =
            recording(
                channel,
                exchanges,
                "Engine runtime "
                    + RUNTIME.getFileName()
                    + "; isolated test-extension tool lifecycle; lock file SHA-256 "
                    + lock);
      }
      var tools = new ToolClient(channel);
      var committed = lifecycle(tools, WORLD_TARGET, "bay.sample", () -> {});
      assertEquals(
          site.resolve("bay/piece.ae").toRealPath(),
          Path.of(java.net.URI.create(committed.uri())).toRealPath());
      assertEquals(original, Files.readString(site.resolve("bay/piece.ae")));
      assertEquals(original, server.buffer(Path.of("bay/piece.ae")).orElseThrow());

      var second = get(tools.begin(COMPONENT, "reshape", WORLD_TARGET));
      assertEquals("2", second.session());
      assertEquals(new Point(2000, 4000, 4000), second.handles().getFirst().position());
      get(tools.cancel(second.session()));

      // This fixture supports scratch with no initial points. Cancel must not append a block.
      var scratch = get(tools.scratch(COMPONENT, "reshape", "bay/piece.ae", "test_piece", "draft"));
      assertEquals("3", scratch.session());
      assertTrue(scratch.handles().isEmpty());
      get(tools.cancel(scratch.session()));
      assertEquals(original, server.buffer(Path.of("bay/piece.ae")).orElseThrow());

      handlesOnly(tools, WORLD_TARGET, "bay/piece.ae");

      var stale = get(tools.begin(COMPONENT, "reshape", WORLD_TARGET));
      assertEquals("5", stale.session());
      var changed = original + "\n# Unsaved local change\n";
      server.changeDocument(Path.of("bay/piece.ae"), changed);
      awaitCompile(server, 2);
      var modified =
          assertInstanceOf(
              ServeError.ContentModified.class, failure(tools.commit(stale.session())));
      assertEquals(-32801, modified.code());
      var ended =
          assertInstanceOf(ServeError.Unknown.class, failure(tools.cancel(stale.session())));
      assertEquals("Unknown session", ended.refusal().getMessage());
      assertEquals(Map.of("session", "5"), ended.data());
      assertEquals(changed, server.buffer(Path.of("bay/piece.ae")).orElseThrow());
      assertEquals(original, Files.readString(site.resolve("bay/piece.ae")));
    }
    if (capture) {
      var directory = fixture().resolve("recordings/world/tool-lifecycle");
      synchronized (exchanges) {
        TestExtensionContractTest.writeWorldRecording(site, directory, exchanges);
      }
      replayLifecycle(directory, WORLD_TARGET, "bay.sample");
    }
  }

  @Test
  void recordedLifecycleReplaysThroughTheSameValidatedClients() throws Exception {
    replayLifecycle(fixture().resolve("recordings/tool-lifecycle"), RECORDED_TARGET, "sample");
  }

  @Test
  void recordedWorldLifecycleReplaysThroughTheSameValidatedClients() throws Exception {
    replayLifecycle(
        fixture().resolve("recordings/world/tool-lifecycle"), WORLD_TARGET, "bay.sample");
  }

  private static void replayLifecycle(Path directory, Target target, String sample)
      throws Exception {
    var recording = new RecordedServe(directory);
    var tools = new ToolClient(recording);
    lifecycle(tools, target, sample, () -> assertEquals(1, recording.replay("ae/tool/preview")));
    get(tools.cancel("2"));
    var scratch = get(tools.scratch(COMPONENT, "reshape", target.path(), "test_piece", "draft"));
    assertEquals("3", scratch.session());
    assertTrue(scratch.handles().isEmpty());
    get(tools.cancel(scratch.session()));
    handlesOnly(tools, target, target.path());
    assertInstanceOf(ServeError.ContentModified.class, failure(tools.commit("5")));
    assertInstanceOf(ServeError.Unknown.class, failure(tools.cancel("5")));
  }

  // The Engine's own session for the BOX member: its corners keep each other in range, it draws
  // nothing, knows no pick, and cannot start a new element.
  private static void handlesOnly(ToolClient tools, Target target, String piece) throws Exception {
    var resize = get(tools.begin(COMPONENT, "resize", target));
    assertEquals("4", resize.session());
    assertEquals(
        List.of(new Point(2000, 3000, 4000), new Point(6000, 3000, 8000)),
        resize.handles().stream().map(ToolClient.HandlePoint::position).toList());
    assertEquals(
        new Point(6000, 3000, 8000), resize.handles().getFirst().range().orElseThrow().max());
    assertEquals(
        new Point(2000, 3000, 4000), resize.handles().getLast().range().orElseThrow().min());
    assertTrue(resize.overlay().isEmpty());
    assertTrue(resize.picks().isEmpty());
    assertTrue(resize.ranges().isEmpty());
    var unknown =
        assertInstanceOf(
            ServeError.Unknown.class,
            failure(tools.pick(resize.session(), "anchors", List.of("sample"))));
    assertEquals(Map.of("pick", "anchors"), unknown.data());
    get(tools.cancel(resize.session()));
    var scratch =
        assertInstanceOf(
            ServeError.Rejected.class,
            failure(tools.scratch(COMPONENT, "resize", piece, "test_piece", "draft")));
    assertEquals("Invalid params", scratch.refusal().getMessage());
  }

  // The base fixture recorder intentionally owns only members/settings/print and initial handles.
  // Keep the complete tool scenario separate so refreshing that fixture cannot erase its replies.
  private static ServeChannel recording(
      ServeChannel channel, List<String> exchanges, String source) {
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        return channel
            .request(method, params)
            .whenComplete((result, failure) -> {
              var exchange = new LinkedHashMap<String, Object>();
              exchange.put("method", method);
              exchange.put("params", params == null ? Map.of() : params);
              exchange.put("source", source);
              if (failure == null) exchange.put("result", result);
              else {
                while (failure instanceof CompletionException && failure.getCause() != null)
                  failure = failure.getCause();
                if (!(failure instanceof ServeRefusal refusal)) return;
                exchange.put(
                    "error",
                    Map.of(
                        "code",
                        refusal.code(),
                        "message",
                        refusal.getMessage(),
                        "data",
                        refusal.data()));
              }
              exchanges.add(Json.encode(exchange));
            });
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object key) {
        return channel.notify(method, params, key);
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
        return channel.subscribe(
            method,
            params -> {
              exchanges.add(
                  Json.encode(Map.of("notification", method, "params", params, "source", source)));
              listener.accept(params);
            });
      }
    };
  }

  private Path buildSite() throws Exception {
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
      assertTrue(build.waitFor(120, TimeUnit.SECONDS), "fixture build timed out");
      assertEquals(0, build.exitValue(), () -> read(log));
    } finally {
      build.destroyForcibly();
    }
    return site;
  }

  private static WorkspaceEdit.FileEdit lifecycle(
      ToolClient tools, Target target, String sample, Runnable previewArrives) throws Exception {
    var listed = get(tools.list());
    assertEquals(
        List.of("reshape", "resize", "span"),
        listed.stream().map(ToolClient.ToolInfo::name).toList());
    var tool = listed.getFirst();
    assertEquals(COMPONENT, tool.component());
    assertEquals("reshape", tool.name());
    assertEquals(List.of("test_piece"), tool.kinds());
    assertEquals(
        List.of(
            new ToolClient.HandleSpec(
                "points", List.of(ToolClient.Axis.X, ToolClient.Axis.Z), 1000)),
        tool.handles());
    assertEquals(
        List.of(new ToolClient.PickSpec("anchors", List.of("test_piece"), 1, 2)), tool.picks());
    assertEquals(List.of(new ToolClient.RangeSpec("height")), tool.ranges());
    var begun = get(tools.begin(COMPONENT, "reshape", target));
    assertEquals("1", begun.session());
    assertPositions(begun.handles(), new Point(2000, 4000, 4000), new Point(6000, 4000, 8000));
    assertEquals(ToolClient.OverlayStyle.PROPOSED, begun.overlay().get(1).style());
    // An accepted pick and range replace the selections and redraw; refusals change nothing.
    var picked = get(tools.pick(begun.session(), "anchors", List.of(sample)));
    assertEquals(
        List.of(new ToolClient.PickState("anchors", List.of("test_piece"), 1, 2, List.of(sample))),
        picked.picks().orElseThrow());
    assertEquals(ToolClient.OverlayStyle.GUIDE, picked.overlay().get(1).style());
    var count =
        assertInstanceOf(
            ServeError.Rejected.class, failure(tools.pick(begun.session(), "anchors", List.of())));
    assertEquals("Pick count", count.refusal().getMessage());
    var ranged = get(tools.range(begun.session(), "height", "3", "11/2"));
    assertEquals(
        List.of(
            new ToolClient.RangeState(
                "height", java.util.Optional.of(new ToolClient.RangeValue("3", "11/2")))),
        ranged.ranges().orElseThrow());
    assertEquals(
        List.of(
            new ToolClient.OverlayColumn(2, 4, 3, 6, ToolClient.OverlayStyle.WARNING),
            new ToolClient.OverlayColumn(6, 8, 3, 6, ToolClient.OverlayStyle.WARNING)),
        ranged.overlay().subList(2, 4));
    var refused =
        assertInstanceOf(
            ServeError.Rejected.class, failure(tools.range(begun.session(), "height", "2", "2")));
    assertEquals("Input refused", refused.refusal().getMessage());
    assertEquals(Map.of("range", "height"), refused.data());
    var previews = new LinkedBlockingQueue<Object>();
    var unsubscribe = tools.subscribePreview(previews::add, previews::add);
    try {
      // Both half ties round toward positive infinity; the disabled Y axis stays at 4000.
      assertTrue(tools.move(begun.session(), "points", 0, new Point(3500, 99000, -1500)));
      previewArrives.run();
      var preview =
          assertInstanceOf(ToolClient.Preview.class, previews.poll(120, TimeUnit.SECONDS));
      assertEquals(begun.session(), preview.session());
      assertPositions(preview.handles(), new Point(4000, 4000, -1000), new Point(6000, 4000, 8000));
      assertCanonical(preview.edit(), "[[4, 4, -1], [6, 4, 8]]");
      var inserted = get(tools.insert(begun.session(), "points", 1, new Point(5000, 4000, 6000)));
      assertPositions(
          inserted.handles(),
          new Point(4000, 4000, -1000),
          new Point(5000, 4000, 6000),
          new Point(6000, 4000, 8000));
      var removed = get(tools.remove(begun.session(), "points", 2));
      assertPositions(removed.handles(), new Point(4000, 4000, -1000), new Point(5000, 4000, 6000));
      return assertCanonical(get(tools.commit(begun.session())), "[[4, 4, -1], [5, 4, 6]]");
    } finally {
      unsubscribe.run();
    }
  }

  private static void assertPositions(List<ToolClient.HandlePoint> handles, Point... positions) {
    assertEquals(positions.length, handles.size());
    for (int index = 0; index < positions.length; index++) {
      var point = handles.get(index);
      assertEquals("points", point.handle());
      assertEquals(index, point.index());
      assertEquals(positions[index], point.position());
      assertTrue(point.range().isEmpty());
    }
  }

  private static WorkspaceEdit.FileEdit assertCanonical(WorkspaceEdit edit, String points) {
    assertEquals(1, edit.changes().size());
    var file = assertInstanceOf(WorkspaceEdit.FileEdit.class, edit.changes().getFirst());
    assertTrue(file.uri().endsWith("/piece.ae"));
    assertEquals(Long.valueOf(1), file.version());
    assertEquals(1, file.edits().size());
    var replacement = file.edits().getFirst();
    assertEquals(
        new WorkspaceEdit.Range(new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(9, 1)),
        replacement.range());
    assertEquals(
        """
        test_piece sample {
          box = { min = [2, 3, 4] max = [6, 3, 8] }
          points = %s
          mode = bridge
          grade = 1/6
          supports = [
            { height = 2 style = plain },
            { height = 4 style = ribbed }
          ]
        }\
        """
            .formatted(points),
        replacement.newText());
    return file;
  }

  private static void awaitCompile(LanguageServer server, int pieceVersion) throws Exception {
    var ready = new CompletableFuture<Void>();
    Runnable observe =
        () -> {
          if (server.state() == LanguageServer.State.READY
              && server.completedDesignCheck().filter(LanguageServer.DesignCheck::bound).isPresent()
              && server.designCurrent()
              && !server.elementsStale()
              && server
                  .elementVersions()
                  .equals(
                      Map.of(
                          "world.ae",
                          1,
                          "bay/assembly.ae",
                          1,
                          "bay/piece.ae",
                          pieceVersion,
                          "bay/settings.ae",
                          1))) ready.complete(null);
        };
    var unsubscribe = server.onChange(observe);
    try {
      observe.run();
      ready.get(120, TimeUnit.SECONDS);
    } finally {
      unsubscribe.run();
    }
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> get(future)).getCause();
  }

  private static String read(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }
}
