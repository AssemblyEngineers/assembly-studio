package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.SiteWatchTestSupport;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A design file Studio writes for a workspace edit, while no tab has it open, reaches the engine
/// when the edit completes. The site watcher would also see it, but only when it next polls (every
/// ten seconds or so on macOS), and the check it then starts withdraws whatever waits for the
/// design to be current. Nothing here waits for the watcher: what the test checks holds by the time
/// the edit's callback runs, however late or early the watcher is.
class AppliedEditReachesEngineTest {
  private static final Path OPEN = Path.of("site.ae");
  private static final Path CLOSED = Path.of("notes.ae");

  @TempDir Path temporary;

  @Test
  void anEditToAClosedDesignFileIsASourceEditTheEngineHearsAtOnce() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve(OPEN), "site\n");
    var notes = Files.writeString(root.resolve(CLOSED), "# before\n");
    var heard = temporary.resolve("engine.log");
    try (var server = new LiveLanguageServer(engine(heard), root)) {
      EngineWaits.awaitReady(server);
      var editor = StandaloneEditorFixture.open(root, OPEN, new SessionOperations(), server);
      try {
        long before = server.designSourceRevision();
        var done = new CompletableFuture<Long>();
        SwingUtilities.invokeAndWait(() ->
            editor
                .panel()
                .applyWorkspaceEdit(
                    replaceFirstLine(notes, "# before", "# after"),
                    outcome -> {
                      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome);
                      done.complete(server.designSourceRevision());
                    }));
        long after = done.get(5, TimeUnit.SECONDS);
        assertEquals("# after\n", Files.readString(notes));

        // An immediate watcher, such as inotify, can report the write first; Studio reports it too.
        assertTrue(after > before, "the edit is a source edit, known when it completes");
        assertTrue(
            SiteWatchTestSupport.isOwnWrite(server.savedDocumentWrites(), root, notes),
            "the watcher's later report of these bytes is already known");
        // The engine reads Studio's frames in order, so its answer follows every earlier one.
        server.request("ae/sync", Map.of()).get(5, TimeUnit.SECONDS);
        var told =
            Files.readAllLines(heard).stream()
                .filter(line -> line.startsWith("workspace/didChangeWatchedFiles "))
                .filter(line -> line.contains(notes.toUri().toString()))
                .count();
        assertTrue(told >= 1, "the engine is told of the write");
      } finally {
        editor.close();
      }
    }
  }

  private static WorkspaceEdit replaceFirstLine(Path file, String before, String after) {
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, before.length()));
    return new WorkspaceEdit(
        List.of(
            new WorkspaceEdit.FileEdit(
                file.toUri().toString(), null, List.of(new WorkspaceEdit.TextEdit(range, after)))));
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
