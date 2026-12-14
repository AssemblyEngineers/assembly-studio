package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

class LiveLanguageServerTest {
  @RegisterExtension final FakeServers servers = new FakeServers();
  @TempDir Path dir;

  @Test
  void communicatesWithUnicodeAndReopensDocumentsAfterResync() throws Exception {
    Path script = dir.resolve("server.py");
    Files.writeString(
        script,
        """
        import sys,json
        def send(v):
          b=json.dumps(v,ensure_ascii=False).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        def recv():
          headers={}
          while True:
            line=sys.stdin.buffer.readline()
            if not line: sys.stderr.write('stdin closed\\n'); sys.exit(0)
            if line in (b'\\r\\n',b'\\n'): break
            k,v=line.decode().split(':',1); headers[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method=='textDocument/didOpen': send({'jsonrpc':'2.0','method':'ae/resync'})
          elif method=='textDocument/didChange':
            d=m['params']['textDocument']; t=m['params']['contentChanges'][0]['text']
            send({'jsonrpc':'2.0','method':'textDocument/publishDiagnostics','params':{'uri':d['uri'],'version':d['version'],'diagnostics':[{'range':{'start':{'line':0,'character':0},'end':{'line':0,'character':2}},'severity':1,'code':'AE1','message':t,'data':{'cause':'test','member':None}}]}})
          elif method=='ae/elements': send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':{},'stale':False,'snapshot':'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}})
          elif method=='test/slow': slow=i; open('slow-seen','w').close()
          elif method=='test/release':
            send({'jsonrpc':'2.0','id':slow,'result':'late'})
            send({'jsonrpc':'2.0','id':i,'result':'released'})
          elif method=='test/echo': send({'jsonrpc':'2.0','id':i,'result':m['params']})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      server.openDocument(Path.of("test.ae"), "😀 café");
      await(() -> !server.diagnostics().isEmpty());
      assertEquals("😀 café", server.diagnostics().getFirst().message());
      assertEquals(2, server.fileVersions().get("test.ae"));
      Object echoed =
          server.request("test/echo", Map.of("text", "😀 café")).get(3, TimeUnit.SECONDS);
      assertEquals("😀 café", ((Map<?, ?>) echoed).get("text"));
      var slow = server.request("test/slow", Map.of());
      // A request cancelled before the writer thread reaches it is never sent, so the stand-in
      // would answer test/release for a request it never saw. Cancel only once it has seen this
      // one.
      await(() -> Files.exists(dir.resolve("slow-seen")));
      assertTrue(slow.cancel(false));
      assertEquals("released", server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS));
      assertTrue(slow.isCancelled());
      String invalid = String.valueOf((char) 0xd800);
      assertDoesNotThrow(() -> server.changeDocument(Path.of("test.ae"), invalid));
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertEquals(invalid, server.buffer(Path.of("test.ae")).orElseThrow());
      assertTrue(
          server.exit().orElseThrow().stderr().stream()
              .anyMatch(line -> line.contains("invalid Unicode")));
      server.changeDocument(Path.of("test.ae"), "valid");
      server.restart();
      await(() -> server.state() == LanguageServer.State.READY);
      assertDoesNotThrow(
          () -> server.changeDocument(Path.of("test.ae"), "x".repeat(8 * 1024 * 1024)));
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertTrue(
          server.exit().orElseThrow().stderr().stream().anyMatch(line -> line.contains("8 MiB")));
    }
  }

  @Test
  void malformedFramingStopsTheProcess() throws Exception {
    Path script = dir.resolve("bad.py");
    Files.writeString(
        script,
        "import sys,time\nsys.stdout.write('Content-Length: 999999999\\r\\n\\r\\n');sys.stdout.flush()\ntime.sleep(30)\n");
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertTrue(server.exit().isPresent());
    }
  }

  @Test
  @SuppressWarnings("try")
  void restartShutsDownAndReopensDocuments() throws Exception {
    Path log = dir.resolve("events");
    Path script = dir.resolve("restart.py");
    Path checking = dir.resolve("checking");
    Path finishCheck = dir.resolve("finish-check");
    Files.writeString(
        script,
        """
        import sys,json,time,pathlib
        hold=False
        def send(v):
          b=json.dumps(v).encode();sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b);sys.stdout.buffer.flush()
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.stderr.write('stdin closed\\n'); sys.exit()
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1);h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          with open(sys.argv[1],'a') as f: f.write(str(method)+'\\n')
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method=='textDocument/didChange': hold=True
          elif method=='ae/elements':
            if hold:
              pathlib.Path(sys.argv[2]).touch()
              while not pathlib.Path(sys.argv[3]).exists(): time.sleep(.01)
              hold=False
            send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':{},'stale':True,'snapshot':None}})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit()
        """);
    try (var server =
        servers.track(
            new LiveLanguageServer(
                List.of(
                    "python3",
                    script.toString(),
                    log.toString(),
                    checking.toString(),
                    finishCheck.toString()),
                dir))) {
      server.openDocument(Path.of("test.ae"), "😀");
      await(() -> server.state() == LanguageServer.State.PAUSED);
      await(() -> !server.checkingDesign());
      server.changeDocument(Path.of("test.ae"), "😀 edit");
      await(() -> Files.exists(checking));
      assertEquals(LanguageServer.State.PAUSED, server.state());
      assertTrue(server.checkingDesign());
      Files.createFile(finishCheck);
      await(() -> !server.checkingDesign());
      assertTrue(server.elementsStale());
      server.restart();
      await(() -> {
        try {
          return Files.readString(log).split("textDocument/didOpen", -1).length >= 3;
        } catch (java.io.IOException e) {
          return false;
        }
      });
      String events = Files.readString(log);
      assertTrue(events.indexOf("shutdown") < events.indexOf("exit"));
      assertEquals("😀 edit", server.buffer(Path.of("test.ae")).orElseThrow());
      server.close();
      await(() -> server.state() == LanguageServer.State.STOPPED);
    }
  }

  @Test
  void oldCellsCannotReplaceANewerSnapshotAndDuplicateNamesAreUnavailable() throws Exception {
    Path script = dir.resolve("cells.py");
    Files.writeString(
        script,
        """
        import sys,json
        version=0; pending=None; mode="normal"
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b);sys.stdout.buffer.flush()
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.stderr.write('stdin closed\\n'); sys.exit()
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1);h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        while True:
          m=recv(); method=m.get('method'); i=m.get('id'); params=m.get('params',{})
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method in ('textDocument/didOpen','textDocument/didChange'): version=params['textDocument']['version']
          elif method=='ae/elements':
            snap=('a' if version==1 else 'b')*64
            elements=[{'name':'same' if line < 2 else 'terrace','kind':'cells','component':'kernel','path':'test.ae','range':{'start':{'line':line,'character':1},'end':{'line':line,'character':2}},'lowered':True} for line in (0,1,2)] if version else []
            send({'jsonrpc':'2.0','id':i,'result':{'elements':elements,'versions':{'test.ae':version} if version else {},'stale':not bool(version),'snapshot':snap if version else None}})
          elif method=='ae/elementCells': pending=(i,params['snapshot'],version)
          elif method=='test/mode':
            mode=params['mode']; send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='test/release':
            j,snap,v=pending
            runs=[{'x':0,'y':0,'z':0,'length':1,'role':'invalid'}] if mode=='malformed' else []
            send({'jsonrpc':'2.0','id':j,'result':{'snapshot':snap,'versions':{'test.ae':v+1 if mode=='version' else v},'stale':False,'runs':runs}})
            send({'jsonrpc':'2.0','id':i,'result':'released'})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit()
        """);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      server.openDocument(Path.of("test.ae"), "one");
      await(() -> server.elementKeys().size() == 3);
      assertTrue(server.retainedTarget("same").isEmpty());
      assertTrue(server.retainedTarget("missing").isEmpty());
      var target = server.retainedTarget("terrace").orElseThrow();
      assertEquals("test.ae", target.path());
      assertEquals(2, target.line());
      assertEquals(1, target.character());
      assertEquals("a".repeat(64), target.snapshot());
      assertTrue(server.elementCells("same").isEmpty());
      var old = server.elementCells(server.elementKeys().getFirst());
      server.changeDocument(Path.of("test.ae"), "two");
      await(() ->
          server.elementKeys().size() == 3
              && server.elementKeys().getFirst().snapshot().startsWith("b"));
      assertEquals("b".repeat(64), server.retainedTarget("terrace").orElseThrow().snapshot());
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      var discarded =
          assertThrows(
              java.util.concurrent.ExecutionException.class, () -> old.get(3, TimeUnit.SECONDS));
      assertTrue(assertInstanceOf(ServeRefusal.class, discarded.getCause()).contentModified());
      assertTrue(server.elementCells("same").isEmpty());
      for (String mode : List.of("version", "malformed")) {
        server.request("test/mode", Map.of("mode", mode)).get(3, TimeUnit.SECONDS);
        var invalid = server.elementCells(server.elementKeys().getFirst());
        server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
        assertThrows(
            java.util.concurrent.ExecutionException.class, () -> invalid.get(3, TimeUnit.SECONDS));
      }
    }
  }

  @Test
  void findingsLeaveTheRetainedTargetButACheckInFlightWithholdsIt() throws Exception {
    Path script = dir.resolve("findings.py");
    Path checking = dir.resolve("checking");
    Path finishCheck = dir.resolve("finish-check");
    Files.writeString(
        script,
        """
        import sys,json,time,pathlib
        version=0; hold=False
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b);sys.stdout.buffer.flush()
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.exit()
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1);h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        while True:
          m=recv(); method=m.get('method'); i=m.get('id'); params=m.get('params',{})
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method in ('textDocument/didOpen','textDocument/didChange'): version=params['textDocument']['version']
          elif method=='test/hold': hold=True; send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='ae/elements':
            if hold:
              pathlib.Path(sys.argv[1]).touch()
              while not pathlib.Path(sys.argv[2]).exists(): time.sleep(.01)
              hold=False
            element={'name':'terrace','kind':'earthwork','component':'earthworks','path':'pad.ae','range':{'start':{'line':3,'character':0},'end':{'line':5,'character':1}},'lowered':False}
            # Another file's finding marks every settled compile stale; the binding is current.
            send({'jsonrpc':'2.0','id':i,'result':{'elements':[element],'versions':{'pad.ae':version},'stale':True,'snapshot':'c'*64}})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit()
        """);
    try (var server =
        servers.track(
            new LiveLanguageServer(
                List.of("python3", script.toString(), checking.toString(), finishCheck.toString()),
                dir))) {
      server.openDocument(Path.of("pad.ae"), "terrace");
      await(() -> server.elementKeys().size() == 1 && !server.checkingDesign());
      assertEquals(LanguageServer.State.PAUSED, server.state());
      var target = server.retainedTarget("terrace").orElseThrow();
      assertEquals(new LanguageServer.ElementKey("pad.ae", 3, 0, "c".repeat(64)), target);

      server.request("test/hold", Map.of()).get(3, TimeUnit.SECONDS);
      server.changeDocument(Path.of("pad.ae"), "terrace again");
      await(() -> Files.exists(checking));
      assertTrue(server.checkingDesign());
      assertTrue(server.retainedTarget("terrace").isEmpty());
      Files.createFile(finishCheck);
      await(() -> !server.checkingDesign());
      assertTrue(server.retainedTarget("terrace").isPresent());
    }
  }

  @Test
  void aResultThatNeedsNoChangeIsAnOutcomeNotAFinding() throws Exception {
    Path script = dir.resolve("outcome.py");
    Files.writeString(
        script,
        """
        import sys,json
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        def recv():
          headers={}
          while True:
            line=sys.stdin.buffer.readline()
            if not line: sys.exit(0)
            if line in (b'\\r\\n',b'\\n'): break
            k,v=line.decode().split(':',1); headers[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
        def at(line, code, severity, cause):
          return {'range':{'start':{'line':line,'character':0},'end':{'line':line,'character':2}},'severity':severity,'code':code,'message':code,'data':{'cause':cause}}
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method=='textDocument/didOpen':
            d=m['params']['textDocument']
            send({'jsonrpc':'2.0','method':'textDocument/publishDiagnostics','params':{'uri':d['uri'],'version':d['version'],'diagnostics':[at(0,'AE5007',2,'nothing_written'),at(1,'AE5007',2,'sets_no_cells'),at(2,'AE1001',1,'unexpected_character')]}})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      server.openDocument(Path.of("test.ae"), "a\nb\nc\n");
      await(() -> server.diagnostics().size() == 2);
      assertEquals(
          List.of("sets_no_cells", "unexpected_character"),
          server.diagnostics().stream().map(LanguageServer.Diagnostic::cause).toList(),
          "a warning that is a real problem stays a finding");
      assertEquals(
          List.of("nothing_written"),
          server.outcomes().stream().map(LanguageServer.Diagnostic::cause).toList(),
          "the cells already in place is not a problem, so it is never counted or marked");
    }
  }

  @Test
  void aLateEmptyListClearsTheFileButLateFindingsAreDropped() throws Exception {
    // The stand-in publishes what the test asks for, for any version, the way the engine publishes
    // the result of a compile that finished before Studio's newer change reached it.
    Path script = dir.resolve("late.py");
    Files.writeString(
        script,
        """
        import sys,json
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        def recv():
          headers={}
          while True:
            line=sys.stdin.buffer.readline()
            if not line: sys.exit(0)
            if line in (b'\\r\\n',b'\\n'): break
            k,v=line.decode().split(':',1); headers[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
        def finding(text):
          return {'range':{'start':{'line':0,'character':0},'end':{'line':0,'character':1}},'severity':1,'code':'AE1','message':text,'data':{'cause':'test','member':None}}
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method=='test/publish':
            p=m['params']
            send({'jsonrpc':'2.0','method':'textDocument/publishDiagnostics','params':{'uri':p['uri'],'version':p['version'],'diagnostics':[finding(t) for t in p['messages']]}})
            send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      Path file = Path.of("test.ae");
      Path other = Path.of("other.ae");
      server.openDocument(file, "a");
      server.openDocument(other, "b");
      server.changeDocument(file, "ab");
      server.changeDocument(file, "abc");
      int current = server.fileVersions().get("test.ae");
      int earlier = current - 1;
      String uri = dir.resolve(file).toUri().toString();
      String otherUri = dir.resolve(other).toUri().toString();
      int otherVersion = server.fileVersions().get("other.ae");

      publish(server, uri, current, List.of("unclosed"));
      await(() -> messages(server, "test.ae").equals(List.of("unclosed")));

      publish(server, uri, earlier, List.of());
      await(() -> messages(server, "test.ae").isEmpty());

      publish(server, uri, earlier, List.of("stale"));
      // Publications are handled in the order they arrive, so once the other file's marker shows,
      // the late findings before it have been handled.
      publish(server, otherUri, otherVersion, List.of("marker"));
      await(() -> messages(server, "other.ae").equals(List.of("marker")));
      assertEquals(List.of(), messages(server, "test.ae"));
    }
  }

  /// Journey 9: "Expected } to close platform" stayed beside the `}` just typed for the three
  /// seconds the engine took to check the new text. A finding at text the builder has since typed
  /// over is left out until the engine says what it makes of the new text; one elsewhere in the
  /// file stays, and the check of the new text brings back one that still holds.
  @Test
  void aFindingWhoseTextWasTypedOverWaitsForTheCheckOfTheNewText() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      Path file = Path.of("platform.ae");
      String uri = dir.resolve(file).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      var elsewhere = List.<Object>of("Unknown kind", 0, 0, 5);
      server.openDocument(file, typing);
      server
          .request(
              "test/publish",
              Map.of("uri", uri, "version", 1, "findings", List.of(unclosed, elsewhere)))
          .get(3, TimeUnit.SECONDS);
      await(() ->
          messages(server, "platform.ae")
              .equals(List.of("Expected } to close platform", "Unknown kind")));

      assertFalse(server.holdingBackErrors());
      // The builder types the closing brace. Nothing has been checked of the new text yet.
      server.changeDocument(file, typing + "}");
      assertEquals(List.of("Unknown kind"), messages(server, "platform.ae"));
      // An error is left out that nothing yet says is gone.
      assertTrue(server.holdingBackErrors());

      // The check of the new text finds only the other one, which is all it says.
      int closed = server.fileVersions().get("platform.ae");
      server
          .request(
              "test/publish", Map.of("uri", uri, "version", closed, "findings", List.of(elsewhere)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").equals(List.of("Unknown kind")));
      await(() -> !server.holdingBackErrors());

      // A real error at the place typed over is said again once the new text is checked.
      server.changeDocument(file, typing);
      server.changeDocument(file, typing + "x");
      assertEquals(List.of("Unknown kind"), messages(server, "platform.ae"));
      int again = server.fileVersions().get("platform.ae");
      server
          .request(
              "test/publish",
              Map.of(
                  "uri",
                  uri,
                  "version",
                  again,
                  "findings",
                  List.of(List.of("Expected } to close platform", 2, 0, 1), elsewhere)))
          .get(3, TimeUnit.SECONDS);
      await(() ->
          messages(server, "platform.ae")
              .equals(List.of("Expected } to close platform", "Unknown kind")));
    }
  }

  /// Journey 9 review: two edits far apart held back every finding between them until the check
  /// came back, as if the text between had been typed over too. Only a finding where the builder
  /// typed waits.
  @Test
  void onlyTheFindingsWhereTheBuilderTypedWaitForTheCheck() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      Path file = Path.of("rows.ae");
      String uri = dir.resolve(file).toUri().toString();
      String text = "first row\nmiddle row\nlast row\n";
      var first = List.<Object>of("At the first row", 0, 0, 5);
      var middle = List.<Object>of("At the middle row", 1, 0, 6);
      var last = List.<Object>of("At the last row", 2, 0, 4);
      server.openDocument(file, text);
      server
          .request(
              "test/publish",
              Map.of("uri", uri, "version", 1, "findings", List.of(first, middle, last)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "rows.ae").size() == 3);

      // The builder types over the first row, then over the last, in two edits.
      server.changeDocument(file, "FIRST row\nmiddle row\nlast row\n");
      server.changeDocument(file, "FIRST row\nmiddle row\nLAST row\n");
      assertEquals(List.of("At the middle row"), messages(server, "rows.ae"));

      // An edit that only adds lines above keeps the middle finding where it was.
      server.changeDocument(file, "added\nFIRST row\nmiddle row\nLAST row\n");
      assertEquals(List.of("At the middle row"), messages(server, "rows.ae"));
    }
  }

  /// Journey 10 review: an error typed over just before the engine restarted stayed held back for
  /// good, and Create plan with it, since the new process sends nothing for a file it finds clean.
  /// Until the new process's first check is over, the old findings stay as they were; then what it
  /// did not find is gone.
  @Test
  void aRestartedEnginesFirstCheckClearsWhatItDidNotFind() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      Path file = Path.of("platform.ae");
      Path other = Path.of("other.ae");
      String uri = dir.resolve(file).toUri().toString();
      String otherUri = dir.resolve(other).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      var elsewhere = List.<Object>of("Unknown kind", 0, 0, 5);
      var still = List.<Object>of("Still there", 0, 0, 1);
      server.openDocument(file, typing);
      server.openDocument(other, "b");
      server
          .request(
              "test/publish",
              Map.of("uri", uri, "version", 1, "findings", List.of(unclosed, elsewhere)))
          .get(3, TimeUnit.SECONDS);
      server
          .request(
              "test/publish", Map.of("uri", otherUri, "version", 1, "findings", List.of(still)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").size() == 2);
      await(() -> messages(server, "other.ae").equals(List.of("Still there")));
      server.changeDocument(file, typing + "}");
      assertTrue(server.holdingBackErrors());

      // The engine stops before it checks the new text, and Studio starts it again.
      long stopped = server.connectionGeneration();
      server.request("test/stop", Map.of());
      await(() ->
          server.connectionGeneration() != stopped && server.state() == LanguageServer.State.READY);
      // Nothing the new process has said yet clears or brings back an old finding.
      assertTrue(server.holdingBackErrors());
      assertEquals(List.of("Unknown kind"), messages(server, "platform.ae"));
      assertEquals(List.of("Still there"), messages(server, "other.ae"));

      // Its first check finds the other file's finding and nothing in the one typed in, which it
      // never mentions, as it published nothing there before.
      server
          .request(
              "test/publish",
              Map.of(
                  "uri",
                  otherUri,
                  "version",
                  server.fileVersions().get("other.ae"),
                  "findings",
                  List.of(still)))
          .get(3, TimeUnit.SECONDS);
      server
          .request("test/status", Map.of("versions", server.fileVersions()))
          .get(3, TimeUnit.SECONDS);
      await(() -> !server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));
      assertEquals(List.of("Still there"), messages(server, "other.ae"));
    }
  }

  /// Journey 10 review, round 2: a restarted engine whose first list for a file was of an older
  /// text, and so dropped, had still published the file. Its first status then took the file as
  /// clean and dropped the earlier process's error, showing nothing while the error was still in
  /// the text.
  @Test
  void aRestartedEnginesDroppedListStillKeepsTheOldFindingsPastItsFirstStatus() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      Path file = Path.of("platform.ae");
      String uri = dir.resolve(file).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      server.openDocument(file, typing);
      server
          .request("test/publish", Map.of("uri", uri, "version", 1, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").size() == 1);

      long stopped = server.connectionGeneration();
      server.request("test/stop", Map.of());
      await(() ->
          server.connectionGeneration() != stopped && server.state() == LanguageServer.State.READY);
      // The builder types while the new process checks the text it was given.
      int given = server.fileVersions().get("platform.ae");
      server.changeDocument(file, typing + " ");
      assertTrue(server.holdingBackErrors());

      // Its first check, of the text before the keystroke, still finds the error.
      server
          .request(
              "test/publish", Map.of("uri", uri, "version", given, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      // Notifications are handled in order before the answer that follows them, so the status is
      // over here: the error is still awaited, not gone.
      server
          .request("test/status", Map.of("versions", Map.of("platform.ae", given)))
          .get(3, TimeUnit.SECONDS);
      assertTrue(server.holdingBackErrors());

      // The check of the keystroke brings the error back as current.
      server
          .request(
              "test/publish",
              Map.of(
                  "uri",
                  uri,
                  "version",
                  server.fileVersions().get("platform.ae"),
                  "findings",
                  List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").equals(List.of("Expected } to close platform")));
      assertFalse(server.holdingBackErrors());
    }
  }

  /// Journey 10 review, round 2: the first status of a restarted engine was taken as its word on
  /// every file, though its compile may be of text Studio has since changed, or may have run before
  /// the stored files were chosen again. Its silence on a file then says nothing of the file as it
  /// is, so the earlier process's findings stay until a status of the text and files Studio holds.
  @Test
  void aRestartedEnginesFirstStatusOfOtherTextOrFilesKeepsTheOldFindings() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      server
          .setContext(LanguageContext.Change.select("snapshot-a"), LanguageContext.Change.KEEP)
          .get(3, TimeUnit.SECONDS);
      Path file = Path.of("platform.ae");
      String uri = dir.resolve(file).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      server.openDocument(file, typing);
      server
          .request("test/publish", Map.of("uri", uri, "version", 1, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").size() == 1);

      long stopped = server.connectionGeneration();
      server.request("test/stop", Map.of());
      // The new process chooses the snapshot again: its generation 1.
      await(() ->
          server.connectionGeneration() != stopped
              && server.state() == LanguageServer.State.READY
              && server.context().map(LanguageContext::generation).orElse(0L) == 1L);
      int given = server.fileVersions().get("platform.ae");
      server.changeDocument(file, typing + "}");
      assertTrue(server.holdingBackErrors());

      // A compile of the text before the brace says nothing of the file now.
      server
          .request("test/status", Map.of("context", 1, "versions", Map.of("platform.ae", given)))
          .get(3, TimeUnit.SECONDS);
      assertTrue(server.holdingBackErrors());
      // Nor does one of the text now that ran before the snapshot was chosen again.
      server
          .request("test/status", Map.of("context", 0, "versions", server.fileVersions()))
          .get(3, TimeUnit.SECONDS);
      assertTrue(server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"), "the typed-over error is held");

      // A compile of the text and the files Studio holds found nothing in the file.
      server
          .request("test/status", Map.of("context", 1, "versions", server.fileVersions()))
          .get(3, TimeUnit.SECONDS);
      await(() -> !server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));
    }
  }

  /// Journey 11 review, round 2: after a restarted engine refused the saved world snapshot,
  /// choosing another snapshot left the block list unchosen in the new process, and the first
  /// status of a check with no block list was taken as its word on every file and dropped a held
  /// error. A status counts only once every file the last process had is chosen again.
  @Test
  void aCheckWithoutEverySavedFileChosenAgainKeepsTheOldFindings() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      server
          .setContext(
              LanguageContext.Change.select("snapshot-a"),
              LanguageContext.Change.select("registry-a"))
          .get(3, TimeUnit.SECONDS);
      Path file = Path.of("platform.ae");
      String uri = dir.resolve(file).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      server.openDocument(file, typing);
      server
          .request("test/publish", Map.of("uri", uri, "version", 1, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").size() == 1);

      // The saved snapshot has gone, so the next process refuses it.
      server
          .request("test/refuse-snapshot", Map.of("selector", "snapshot-a"))
          .get(3, TimeUnit.SECONDS);
      long stopped = server.connectionGeneration();
      server.request("test/stop", Map.of());
      await(() ->
          server.connectionGeneration() != stopped
              && server.state() == LanguageServer.State.READY
              && server.savedInputFailure().isPresent());
      server.changeDocument(file, typing + "}");
      assertTrue(server.holdingBackErrors());

      // Choose world snapshot picks another snapshot and keeps the block list, which this process
      // has never had.
      server
          .setContext(LanguageContext.Change.select("snapshot-b"), LanguageContext.Change.KEEP)
          .get(3, TimeUnit.SECONDS);
      assertNull(server.context().orElseThrow().registry());
      long snapshotOnly = server.context().orElseThrow().generation();
      server
          .request(
              "test/status", Map.of("context", snapshotOnly, "versions", server.fileVersions()))
          .get(3, TimeUnit.SECONDS);
      assertTrue(server.holdingBackErrors(), "a check with no block list cleared the held error");
      assertEquals(List.of(), messages(server, "platform.ae"), "the typed-over error is held");

      // With the block list chosen again, a check of the text found nothing in the file.
      server
          .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.select("registry-a"))
          .get(3, TimeUnit.SECONDS);
      long both = server.context().orElseThrow().generation();
      server
          .request("test/status", Map.of("context", both, "versions", server.fileVersions()))
          .get(3, TimeUnit.SECONDS);
      await(() -> !server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));
    }
  }

  /// Journey 12 review: a block list the builder cleared on purpose after a restart is not one
  /// still to be chosen again. Waiting for it held the error typed over for good.
  @Test
  void aSavedInputTheBuilderClearsIsNoLongerWaitedFor() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      server
          .setContext(
              LanguageContext.Change.select("snapshot-a"),
              LanguageContext.Change.select("registry-a"))
          .get(3, TimeUnit.SECONDS);
      Path file = Path.of("platform.ae");
      String uri = dir.resolve(file).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      server.openDocument(file, typing);
      server
          .request("test/publish", Map.of("uri", uri, "version", 1, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").size() == 1);

      server
          .request("test/refuse-snapshot", Map.of("selector", "snapshot-a"))
          .get(3, TimeUnit.SECONDS);
      long stopped = server.connectionGeneration();
      server.request("test/stop", Map.of());
      await(() ->
          server.connectionGeneration() != stopped
              && server.state() == LanguageServer.State.READY
              && server.savedInputFailure().isPresent());
      server.changeDocument(file, typing + "}");
      server
          .setContext(LanguageContext.Change.select("snapshot-b"), LanguageContext.Change.KEEP)
          .get(3, TimeUnit.SECONDS);
      assertEquals(
          java.util.Optional.of(LanguageServer.SavedInput.BLOCK_LIST), server.unchosenSavedInput());

      // The builder clears the block list: nothing is left to choose again, and the next check of
      // the text is the engine's word on the file.
      server
          .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.CLEAR)
          .get(3, TimeUnit.SECONDS);
      assertEquals(java.util.Optional.empty(), server.unchosenSavedInput());
      server
          .request("test/status", Map.of("versions", server.fileVersions()))
          .get(3, TimeUnit.SECONDS);
      await(() -> !server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));
    }
  }

  /// Journey 12 review: after a restart that refused the snapshot, the builder chose another and
  /// not the block list. A second restart then chose only that snapshot again, and forgot the block
  /// list still waiting to be chosen, so a check without it could clear a held error.
  @Test
  void aSecondRestartStillChoosesTheBlockListAgain() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      server
          .setContext(
              LanguageContext.Change.select("snapshot-a"),
              LanguageContext.Change.select("registry-a"))
          .get(3, TimeUnit.SECONDS);
      server
          .request("test/refuse-snapshot", Map.of("selector", "snapshot-a"))
          .get(3, TimeUnit.SECONDS);
      long first = server.connectionGeneration();
      server.request("test/stop", Map.of());
      await(() ->
          server.connectionGeneration() != first
              && server.state() == LanguageServer.State.READY
              && server.savedInputFailure().isPresent());
      server
          .setContext(LanguageContext.Change.select("snapshot-b"), LanguageContext.Change.KEEP)
          .get(3, TimeUnit.SECONDS);
      assertEquals(
          java.util.Optional.of(LanguageServer.SavedInput.BLOCK_LIST), server.unchosenSavedInput());

      long second = server.connectionGeneration();
      server.request("test/stop", Map.of());
      await(() ->
          server.connectionGeneration() != second
              && server.state() == LanguageServer.State.READY
              && server.context().isPresent());
      var chosen = server.context().orElseThrow();
      assertEquals("snapshot-b", chosen.snapshot().selector());
      assertNotNull(chosen.registry(), "the block list waiting to be chosen again was forgotten");
      assertEquals("registry-a", chosen.registry().selector());
      assertEquals(java.util.Optional.empty(), server.unchosenSavedInput());
    }
  }

  /// Journey 10 review: a design file closed with an error typed over, before its check came back,
  /// kept Create plan waiting, as the check of its last text was dropped for a file no longer open;
  /// and the next findings published showed the old error as current. The error stays held until
  /// the engine says what it makes of the file, which may be in the check of the last text.
  @Test
  void anErrorTypedOverInAFileClosedBeforeItsCheckWaitsForThatCheck() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.READY);
      Path file = Path.of("platform.ae");
      Path other = Path.of("other.ae");
      String uri = dir.resolve(file).toUri().toString();
      String otherUri = dir.resolve(other).toUri().toString();
      String typing = "cells platform {\n  block = \"minecraft:stone\"\n";
      var unclosed = List.<Object>of("Expected } to close platform", 2, 0, 0);
      server.openDocument(file, typing);
      server.openDocument(other, "b");
      server
          .request("test/publish", Map.of("uri", uri, "version", 1, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").size() == 1);
      server.changeDocument(file, typing + "}");
      int last = server.fileVersions().get("platform.ae");
      assertTrue(server.holdingBackErrors());

      // The builder saves and closes the tab before the check comes back.
      server.closeDocument(file);
      assertTrue(server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));
      // Findings published for another file leave the closed file's error held, not current.
      server
          .request(
              "test/publish",
              Map.of(
                  "uri",
                  otherUri,
                  "version",
                  1,
                  "findings",
                  List.of(List.<Object>of("Marker", 0, 0, 1))))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "other.ae").equals(List.of("Marker")));
      assertEquals(List.of(), messages(server, "platform.ae"));
      assertTrue(server.holdingBackErrors());

      // The check of the last text comes back clean, and after it the engine has nothing more to
      // say of the file, since its list is already empty.
      server
          .request("test/publish", Map.of("uri", uri, "version", last, "findings", List.of()))
          .get(3, TimeUnit.SECONDS);
      await(() -> !server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));

      // The check of the saved file after the close still says what it finds there.
      server
          .request("test/publish", Map.of("uri", uri, "findings", List.of(unclosed)))
          .get(3, TimeUnit.SECONDS);
      await(() -> messages(server, "platform.ae").equals(List.of("Expected } to close platform")));
    }
  }

  @Test
  void theTextTouchedIsEachEditsAndNotWhatLiesBetween() {
    var history =
        List.of(
            LiveLanguageServer.Edit.between(1, "abcdefghij", 2, "aXcdefghij"),
            LiveLanguageServer.Edit.between(2, "aXcdefghij", 3, "aXcdefgYij"),
            LiveLanguageServer.Edit.between(3, "aXcdefgYij", 4, "12aXcdefgYij"));
    var touched = LiveLanguageServer.touched(history, 1, 4);
    assertEquals(3, touched.size());
    assertEquals(List.of(1, 2), List.of(touched.get(0)[0], touched.get(0)[1]));
    assertEquals(List.of(7, 8), List.of(touched.get(1)[0], touched.get(1)[1]));
    assertEquals(List.of(0, 0), List.of(touched.get(2)[0], touched.get(2)[1]));
    // Edits that do not lead from the checked version to the current one say nothing.
    assertNull(LiveLanguageServer.touched(history.subList(1, 3), 1, 4));
  }

  private static void publish(
      LiveLanguageServer server, String uri, int version, List<String> messages) throws Exception {
    server
        .request("test/publish", Map.of("uri", uri, "version", version, "messages", messages))
        .get(3, TimeUnit.SECONDS);
  }

  private static List<String> messages(LiveLanguageServer server, String file) {
    return server.diagnostics().stream()
        .filter(d -> d.file().equals(file))
        .map(LanguageServer.Diagnostic::message)
        .toList();
  }

  private static void await(java.util.function.BooleanSupplier condition) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          while (!condition.getAsBoolean()) Thread.sleep(10);
        });
  }
}
