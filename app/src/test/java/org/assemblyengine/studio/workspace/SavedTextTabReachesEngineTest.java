package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.kits.KitDetails;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.kits.KitPainting;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.SiteWatchTestSupport;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A file saved in a plain text tab, such as the lock, has no open document to send `didSave` for,
/// and the save's write record makes the site watcher drop it. So the save itself has to tell the
/// engine, once. The save of a design file or a kit, which are open documents, is told by `didSave`
/// alone.
class SavedTextTabReachesEngineTest {
  private static final String WATCHED = "workspace/didChangeWatchedFiles ";

  @TempDir Path temporary;

  @Test
  void aSavedKitOutsideTheDataFolderIsReportedToTheEngineOnce() throws Exception {
    var told = save(Path.of("kits/bad.aekit"), "kit bad {\n", "kit bad {}\n");

    assertEquals(1, told.watched(), "the engine hears of the saved file once");
    assertEquals(0, told.saved(), "the engine reads no kit there, so it has no open document");
  }

  @Test
  void aKitSavedFromItsTextTabIsNotAlsoReportedAsAChangedFile() throws Exception {
    var told = save(Path.of("data/kits/bad.aekit"), "kit bad {\n", "kit bad {}\n");

    assertEquals(0, told.watched(), "a second report would start a second check");
    assertEquals(1, told.saved());
  }

  @Test
  void aSavedDesignFileIsNotAlsoReportedAsAChangedFile() throws Exception {
    var told = save(Path.of("site.ae"), "# before\n", "# after\n");

    assertEquals(0, told.watched(), "a second report would start a second check");
    assertEquals(1, told.saved());
  }

  @Test
  void aKitSavedFromItsGridIsReportedToTheEngineOnce() throws Exception {
    var root = site();
    var file = root.resolve("data/kits/wall.aekit");
    Files.createDirectories(file.getParent());
    Files.writeString(file, "before\n");
    var log = temporary.resolve("engine.log");
    var kit =
        new EngineKits.Grids(
            new Contributions.Kit(
                List.of(new Contributions.Fill("stone", "stone", "cad-role-1")),
                List.of(new Contributions.Section("wall", 1, 1, 1, List.of("")))),
            new KitDetails(
                List.of(new KitDetails.Paint("stone", false, List.of("minecraft:stone"))),
                List.of(new KitDetails.Letter("s", "stone")),
                List.of(new KitDetails.Spot(0, 0))));
    try (var server = new LiveLanguageServer(engine(log), root)) {
      EngineWaits.awaitReady(server);
      var document = StudioDocument.openInSite(root, Path.of("data/kits/wall.aekit"));
      var watched = SiteWatchTestSupport.nextObservation(server, file);
      long sources = server.designSourceRevision();
      var saved =
          onEdt(() -> {
            var editor =
                new KitEditor(
                    document,
                    "data/kits/wall.aekit",
                    kit,
                    (original, painted) ->
                        CompletableFuture.completedFuture(
                            new KitPainting.Painted("after\n", painted.details(), null)));
            editor.reportSavesTo(server);
            editor.chooseFill("stone");
            editor.paintCell();
            return editor.save();
          });
      assertEquals(Optional.empty(), saved.get(10, TimeUnit.SECONDS));
      watched.get(30, TimeUnit.SECONDS);
      server.request("ae/sync", Map.of()).get(5, TimeUnit.SECONDS);
      var lines = Files.readAllLines(log);
      assertEquals(1, count(lines, WATCHED, file.toUri().toString()));
      assertEquals(sources + 1, server.designSourceRevision(), "one save is one source edit");
      assertEquals("after\n", Files.readString(file));
    }
  }

  // The lock stands for the files the engine reads and Studio opens as text. A broken one is a
  // finding only the engine can withdraw.
  @Test
  void theEngineChecksAgainAfterTheLockIsMendedInItsTab() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = site();
    var lock = Files.writeString(root.resolve("ae.lock"), "{");
    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root)) {
      EngineWaits.await(server, () -> found(server, "AE8005"), "the broken lock's finding");
      var editor =
          StandaloneEditorFixture.open(root, Path.of("ae.lock"), new SessionOperations(), server);
      try {
        replaceAndSave(editor, "{\"components\":{},\"libraries\":{}}\n");
        assertEquals("{\"components\":{},\"libraries\":{}}\n", Files.readString(lock));

        EngineWaits.await(
            server,
            () -> !found(server, "AE8005") && server.state() == LanguageServer.State.READY,
            "the finding to clear and checks to resume");
      } finally {
        editor.close();
      }
    }
  }

  private record Told(long watched, long saved) {}

  /// What a stand-in engine was told of `file` after a tab wrote `after` over `before`, counted
  /// once the site watcher has also seen the write.
  private Told save(Path file, String before, String after) throws Exception {
    var root = site();
    var target = root.resolve(file);
    Files.createDirectories(target.getParent());
    Files.writeString(target, before);
    var log = temporary.resolve("engine.log");
    try (var server = new LiveLanguageServer(engine(log), root)) {
      EngineWaits.awaitReady(server);
      var editor = StandaloneEditorFixture.open(root, file, new SessionOperations(), server);
      try {
        var watched = SiteWatchTestSupport.nextObservation(server, target);
        replaceAndSave(editor, after);
        watched.get(30, TimeUnit.SECONDS);
        // The engine reads Studio's frames in order, so its answer follows every earlier one.
        server.request("ae/sync", Map.of()).get(5, TimeUnit.SECONDS);
        var lines = Files.readAllLines(log);
        var uri = target.toUri().toString();
        return new Told(count(lines, WATCHED, uri), count(lines, "textDocument/didSave ", uri));
      } finally {
        editor.close();
      }
    }
  }

  private static long count(List<String> lines, String method, String uri) {
    return lines.stream()
        .filter(line -> line.startsWith(method) && line.contains("\"" + uri + "\""))
        .count();
  }

  private static void replaceAndSave(StandaloneEditorFixture editor, String text) throws Exception {
    var done = new CompletableFuture<SaveResult>();
    SwingUtilities.invokeAndWait(() -> editor.source().setText(text));
    onEdt(() -> {
      editor.panel().saveCurrent(outcome -> done.complete(outcome.result()));
      return null;
    });
    assertEquals(SaveResult.SAVED, done.get(10, TimeUnit.SECONDS));
  }

  private static boolean found(LiveLanguageServer server, String code) {
    return server.diagnostics().stream().anyMatch(finding -> code.equals(finding.code()));
  }

  private Path site() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        """
        site text_tabs {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    return root;
  }

  /// A stand-in `ae serve` that answers what Studio asks and writes each notification it is sent to
  /// `log`, one line each: the method, then its parameters.
  private List<String> engine(Path log) throws Exception {
    var script = temporary.resolve("serve.py");
    Files.writeString(
        script,
        """
        import json,sys
        log=open(sys.argv[1],'a')
        def send(message):
          body=json.dumps(message).encode()
          sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(body)).encode()+body)
          sys.stdout.buffer.flush()
        def receive():
          headers={}
          while True:
            line=sys.stdin.buffer.readline()
            if not line: sys.exit(0)
            if line in (b'\\r\\n',b'\\n'): break
            key,value=line.decode().split(':',1)
            headers[key.lower()]=value.strip()
          return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
        while True:
          message=receive(); method=message.get('method'); request=message.get('id')
          if request is None:
            log.write(method+' '+json.dumps(message.get('params'))+'\\n'); log.flush()
            if method=='exit': sys.exit(0)
            continue
          if method=='initialize':
            result={'capabilities':{'positionEncoding':'utf-16'}}
          elif method=='ae/elements':
            result={'elements':[],'versions':{},'stale':False,'snapshot':'a'*64}
          else: result=None
          send({'jsonrpc':'2.0','id':request,'result':result})
        """);
    return List.of("python3", script.toString(), log.toString());
  }
}
