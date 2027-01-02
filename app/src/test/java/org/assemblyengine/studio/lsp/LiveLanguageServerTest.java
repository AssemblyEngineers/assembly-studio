package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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
          if method=='initialize':
            hover_formats=m['params']['capabilities'].get('textDocument',{}).get('hover',{}).get('contentFormat')
            send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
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
          elif method=='test/hover-formats': send({'jsonrpc':'2.0','id':i,'result':hover_formats})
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
      assertEquals(
          List.of("markdown", "plaintext"),
          server.request("test/hover-formats", Map.of()).get(3, TimeUnit.SECONDS));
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
          () -> server.changeDocument(Path.of("test.ae"), "x".repeat(LspFrames.MAX_BODY)));
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertTrue(
          server.exit().orElseThrow().stderr().stream().anyMatch(line -> line.contains("64 MiB")));
    }
  }

  @Test
  void malformedFramingStopsTheProcess() throws Exception {
    Path script = dir.resolve("bad.py");
    Files.writeString(
        script,
        "import sys,time\n"
            + "sys.stdout.write('Content-Length: 999999999\\r\\n\\r\\n');sys.stdout.flush()\n"
            + "time.sleep(30)\n");
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertTrue(server.exit().isPresent());
    }
  }

  @Test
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
    var server =
        servers.track(
            new LiveLanguageServer(
                List.of(
                    "python3",
                    script.toString(),
                    log.toString(),
                    checking.toString(),
                    finishCheck.toString()),
                dir));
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

  private LiveLanguageServer cellsServer() throws Exception {
    Path script = dir.resolve("cells.py");
    Files.writeString(
        script,
        """
        import sys,json,os
        version=0; pending=[]; refreshes=[]; cancelled=[]
        mode='hold-elements' if os.path.exists('hold-elements') else 'normal'
        name='terrace'; line=2
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b);sys.stdout.buffer.flush()
        def reply(i,result):
          send({'jsonrpc':'2.0','id':i,'result':result})
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.stderr.write('stdin closed\\n'); sys.exit()
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1);h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        def element(name,line):
          span={'start':{'line':line,'character':1},'end':{'line':line,'character':2}}
          return dict(name=name,kind='cells',component='kernel',path='test.ae',range=span,lowered=True)
        def release_cells(index=0):
          j,snap,v=pending.pop(index)
          runs=[{'x':0,'y':0,'z':0,'length':1,'role':'invalid'}] if mode=='malformed' else []
          if mode in ('old','late'): runs=[{'x':0,'y':0,'z':0,'length':1,'role':'adopt'}]
          if mode=='version': v+=1
          if mode=='late': v=version
          reply(j,{'snapshot':snap,'versions':{'test.ae':v},'stale':False,'runs':runs})
        while True:
          m=recv(); method=m.get('method'); i=m.get('id'); params=m.get('params',{})
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method in ('textDocument/didOpen','textDocument/didChange'): version=params['textDocument']['version']
          elif method=='ae/elements':
            snap=('a' if version==1 else 'b')*64
            elements=[element('same',0),element('same',1),element(name,line)] if version else []
            result=dict(elements=elements,versions={'test.ae':version} if version else {},
                        stale=not bool(version),snapshot=snap if version else None)
            if mode=='hold-elements': refreshes.append((i,result))
            else: reply(i,result)
          elif method=='ae/elementCells': pending.append((i,params['snapshot'],version))
          elif method=='$/cancelRequest': cancelled.append(params['id'])
          elif method=='test/mode':
            mode=params['mode']; reply(i,None)
          elif method=='test/cell-reads': reply(i,len(pending))
          elif method=='test/cancelled-reads': reply(i,len(cancelled))
          elif method=='test/declaration':
            name=params['name']; line=params['line']
            send({'jsonrpc':'2.0','method':'ae/status','params':{'compile':2,'context':0,'checks':[]}})
            reply(i,None)
          elif method=='test/release-elements':
            j,result=refreshes.pop(params['index'])
            if params.get('alias'):
              result['elements'][-1]['path']='./test.ae'
              reply(i,None)
              reply(j,result)
            else:
              reply(j,result)
              reply(i,None)
          elif method=='test/release':
            release_cells(params.get('index',0))
            reply(i,None)
          elif method=='shutdown':
            while pending: release_cells()
            reply(i,None)
          elif method=='exit': sys.exit()
        """);
    return servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir));
  }

  @Test
  void backgroundCellsCancelOnTheWireAndRefuseAnOlderBinding() throws Exception {
    try (var server = cellsServer()) {
      var file = Path.of("test.ae");
      server.openDocument(file, "one");
      await(server::designCurrent);
      var binding = server.boundElementCells().orElseThrow();
      assertTrue(binding.read("same").get(3, TimeUnit.SECONDS).isEmpty());
      var cancelled = binding.read("terrace");
      assertEquals(1L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));
      assertTrue(cancelled.cancel(false));
      assertEquals(1L, server.request("test/cancelled-reads", Map.of()).get(3, TimeUnit.SECONDS));

      var late = binding.read("terrace");
      assertEquals(2L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));
      server.changeDocument(file, "two");
      await(server::designCurrent);
      assertFalse(binding.current());
      server.request("test/release", Map.of("index", 1)).get(3, TimeUnit.SECONDS);
      var discarded = assertThrows(ExecutionException.class, () -> late.get(3, TimeUnit.SECONDS));
      assertTrue(assertInstanceOf(ServeRefusal.class, discarded.getCause()).contentModified());
      assertThrows(
          ExecutionException.class, () -> binding.read("terrace").get(3, TimeUnit.SECONDS));

      var current = server.boundElementCells().orElseThrow();
      var read = current.read("terrace");
      server.request("test/release", Map.of("index", 1)).get(3, TimeUnit.SECONDS);
      var cells = read.get(3, TimeUnit.SECONDS).orElseThrow();
      assertEquals(Map.of("test.ae", 2), cells.versions());
      assertEquals("terrace", cells.element());
    }
  }

  @Test
  void oldCellsCannotReplaceANewerSnapshotAndDuplicateNamesAreUnavailable() throws Exception {
    try (var server = cellsServer()) {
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
      var discarded = assertThrows(ExecutionException.class, () -> old.get(3, TimeUnit.SECONDS));
      assertTrue(assertInstanceOf(ServeRefusal.class, discarded.getCause()).contentModified());
      assertTrue(server.elementCells("same").isEmpty());

      var sameKey = server.retainedTarget("terrace").orElseThrow();
      var priorVersion = server.elementCells(sameKey);
      server.changeDocument(Path.of("test.ae"), "three");
      await(() -> server.elementVersions().equals(Map.of("test.ae", 3)));
      assertEquals(sameKey, server.retainedTarget("terrace").orElseThrow());
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      var mismatch =
          assertThrows(ExecutionException.class, () -> priorVersion.get(3, TimeUnit.SECONDS));
      assertTrue(assertInstanceOf(ServeRefusal.class, mismatch.getCause()).contentModified());

      for (String mode : List.of("version", "malformed")) {
        server.request("test/mode", Map.of("mode", mode)).get(3, TimeUnit.SECONDS);
        var invalid = server.elementCells(server.elementKeys().getFirst());
        server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
        assertThrows(ExecutionException.class, () -> invalid.get(3, TimeUnit.SECONDS));
      }
    }
  }

  @Test
  void reacquiresCachedCellsWhenTheSameDigestReportsNewVersions() throws Exception {
    try (var server = cellsServer()) {
      var file = Path.of("test.ae");
      server.openDocument(file, "one");
      await(server::designCurrent);
      server.changeDocument(file, "two");
      await(server::designCurrent);
      var key = server.retainedTarget("terrace").orElseThrow();
      server.request("test/mode", Map.of("mode", "old")).get(3, TimeUnit.SECONDS);
      assertTrue(server.elementCells("terrace").isEmpty());
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      var cached = server.elementCells("terrace").orElseThrow();
      assertEquals(Map.of("test.ae", 2), cached.versions());
      assertEquals(1, cached.runs().size());

      server.changeDocument(file, "three");
      await(server::designCurrent);
      assertEquals(key, server.retainedTarget("terrace").orElseThrow());
      assertTrue(server.elementCells("terrace").isEmpty());
      server.request("test/mode", Map.of("mode", "normal")).get(3, TimeUnit.SECONDS);
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      var current = server.elementCells("terrace").orElseThrow();
      assertEquals(Map.of("test.ae", 3), current.versions());
      assertTrue(current.runs().isEmpty());
    }
  }

  @Test
  void anOutstandingNameReadDoesNotBlockTheSameKeyOnANewBinding() throws Exception {
    try (var server = cellsServer()) {
      var file = Path.of("test.ae");
      server.openDocument(file, "one");
      await(server::designCurrent);
      server.changeDocument(file, "two");
      await(server::designCurrent);
      var key = server.retainedTarget("terrace").orElseThrow();
      assertTrue(server.elementCells("terrace").isEmpty());
      assertEquals(1L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));

      server.changeDocument(file, "three");
      await(server::designCurrent);
      assertEquals(key, server.retainedTarget("terrace").orElseThrow());
      assertTrue(server.elementCells("terrace").isEmpty());
      assertEquals(2L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));
      server.request("test/release", Map.of("index", 1)).get(3, TimeUnit.SECONDS);
      var current = server.elementCells("terrace").orElseThrow();
      assertEquals(Map.of("test.ae", 3), current.versions());
      assertTrue(current.runs().isEmpty());

      // By the time the old request is answered the engine can report the newer versions.
      server.request("test/mode", Map.of("mode", "late")).get(3, TimeUnit.SECONDS);
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      assertEquals(current, server.elementCells("terrace").orElseThrow());
    }
  }

  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void pinnedEngineKeepsStaleCellsAndBindsAnUndoWithNewVersions() throws Exception {
    var fixture = EarthworksSite.copyTo(dir.resolve("site"));
    var site = fixture.site();
    var file = Path.of("bay", "old\\landing.ae");
    var original =
        """
        cells landing {
          box = { min = [1, -60, 1] max = [1, -60, 1] }
          block = "minecraft:stone"
        }
        """;
    WorldServeFixture.convert(fixture.engine(), site);
    Files.writeString(site.resolve(file), original);
    var engine = Engine.of(fixture.engine());
    var world = WorldServeFixture.scope(engine.executable(), site).inspection();
    var launch = new WorldLaunch(site, world, WorldInspect::new);
    try (var server =
        servers.track(
            new LiveLanguageServer(
                List.of(engine.executable().toString(), "serve"),
                site,
                engine.environment(),
                null,
                EngineTimer.wallClock(),
                new SavedDocumentWrites(),
                launch))) {
      EngineWaits.awaitResponsive(server, 30);
      server
          .setContext(
              LanguageContext.Change.select(
                  EarthworksSite.selector(site.resolve(".ae-world/snapshots"))),
              LanguageContext.Change.select(
                  EarthworksSite.selector(site.resolve(".ae-world/registry"))))
          .get(30, TimeUnit.SECONDS);
      server.openDocument(file, original);
      EngineWaits.await(server, server::designCurrent, "the original open design");

      var key = server.retainedTarget("bay.landing").orElseThrow();
      assertEquals(file.toString(), key.path());
      var originalCells = server.elementCells(key).get(30, TimeUnit.SECONDS);
      assertEquals(Map.of(key.path(), 1), originalCells.versions());
      assertEquals("minecraft:stone", originalCells.runs().getFirst().block());
      assertSame(originalCells, server.elementCells("bay.landing").orElseThrow());

      server.changeDocument(file, "cells landing {");
      EngineWaits.await(
          server,
          () ->
              server.elementsStale()
                  && !server.checkingDesign()
                  && server.diagnostics().stream()
                      .anyMatch(finding -> finding.file().equals(key.path())),
          "the retained binding after a syntax finding");
      assertEquals(key.snapshot(), server.elementsSnapshot().orElseThrow());
      assertSame(originalCells, server.elementCells("bay.landing").orElseThrow());

      server.changeDocument(file, original);
      EngineWaits.await(server, server::designCurrent, "the binding after undo");
      assertNotEquals(key.snapshot(), server.elementsSnapshot().orElseThrow());
      assertTrue(server.elementCells("bay.landing").isEmpty());
      EngineWaits.await(
          server, () -> server.elementCells("bay.landing").isPresent(), "the cells after undo");
      var current = server.elementCells("bay.landing").orElseThrow();
      assertEquals(Map.of(key.path(), 3), current.versions());
      assertEquals(originalCells.runs(), current.runs());
    }
  }

  @ParameterizedTest
  @CsvSource({"landing,2", "terrace,3"})
  void aChangedDeclarationCannotInheritCellsFromTheSameDigest(String name, int line)
      throws Exception {
    try (var server = cellsServer()) {
      server.openDocument(Path.of("test.ae"), "one");
      await(server::designCurrent);
      var key = server.retainedTarget("terrace").orElseThrow();
      server.request("test/mode", Map.of("mode", "old")).get(3, TimeUnit.SECONDS);
      var first = server.elementCells(key);
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      assertSame(first.get(3, TimeUnit.SECONDS), server.elementCells("terrace").orElseThrow());
      var pending = server.elementCells(key);

      server
          .request("test/declaration", Map.of("name", name, "line", line))
          .get(3, TimeUnit.SECONDS);
      await(() -> server.retainedTarget(name).map(target -> target.line() == line).orElse(false));
      assertEquals(key.snapshot(), server.retainedTarget(name).orElseThrow().snapshot());
      assertEquals(Map.of("test.ae", 1), server.elementVersions());
      assertTrue(server.elementCells(name).isEmpty());
      assertEquals(2L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));

      server.request("test/mode", Map.of("mode", "normal")).get(3, TimeUnit.SECONDS);
      server.request("test/release", Map.of("index", 1)).get(3, TimeUnit.SECONDS);
      var current = server.elementCells(name).orElseThrow();
      assertEquals(name, current.element());
      assertTrue(current.runs().isEmpty());

      server.request("test/mode", Map.of("mode", "old")).get(3, TimeUnit.SECONDS);
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      var obsolete = assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS));
      assertTrue(assertInstanceOf(ServeRefusal.class, obsolete.getCause()).contentModified());
      assertSame(current, server.elementCells(name).orElseThrow());
    }
  }

  @Test
  void theSameIdentityOnANewConnectionAcquiresItsOwnCells() throws Exception {
    try (var server = cellsServer()) {
      server.openDocument(Path.of("test.ae"), "terrace");
      await(server::designCurrent);
      var key = server.retainedTarget("terrace").orElseThrow();
      long original = server.connectionGeneration();
      server.request("test/mode", Map.of("mode", "old")).get(3, TimeUnit.SECONDS);
      var cells = server.elementCells(key);
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      assertEquals(1, cells.get(3, TimeUnit.SECONDS).runs().size());
      assertEquals(cells.get(), server.elementCells("terrace").orElseThrow());

      var pending = server.elementCells(key);
      assertEquals(1L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));
      long lastRefresh = server.elementsRevision();
      Files.createFile(dir.resolve("hold-elements"));
      server.restart();
      assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS));
      await(() -> server.elementsRevision() > lastRefresh && server.checkingDesign());
      assertEquals(key, server.elementKeys().getLast());
      assertTrue(server.elementCells("terrace").isEmpty());
      var refused =
          assertThrows(
              ExecutionException.class, () -> server.elementCells(key).get(3, TimeUnit.SECONDS));
      assertTrue(assertInstanceOf(ServeRefusal.class, refused.getCause()).contentModified());
      assertEquals(0L, server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS));
      server.request("test/release-elements", Map.of("index", 0)).get(3, TimeUnit.SECONDS);
      await(server::designCurrent);
      assertTrue(server.connectionGeneration() > original);
      assertEquals(key, server.retainedTarget("terrace").orElseThrow());
      assertTrue(server.elementCells("terrace").isEmpty());
      server.request("test/release", Map.of()).get(3, TimeUnit.SECONDS);
      var current = server.elementCells("terrace").orElseThrow();
      assertEquals(Map.of("test.ae", 1), current.versions());
      assertTrue(current.runs().isEmpty());
    }
  }

  @Test
  void onlyTheCurrentRefreshCanPublishAndMalformedElementsLeaveTheWholeViewIntact()
      throws Exception {
    try (var server = cellsServer()) {
      var file = Path.of("test.ae");
      server.openDocument(file, "one");
      await(server::designCurrent);
      server.request("test/mode", Map.of("mode", "hold-elements")).get(3, TimeUnit.SECONDS);
      server.changeDocument(file, "two");
      server.request("test/cell-reads", Map.of()).get(3, TimeUnit.SECONDS);
      server.changeDocument(file, "three");
      assertTrue(server.elementsStale());
      assertEquals(Map.of("test.ae", 1), server.elementVersions());
      assertTrue(server.retainedTarget("terrace").isEmpty());
      server.request("test/release-elements", Map.of("index", 1)).get(3, TimeUnit.SECONDS);
      await(server::designCurrent);
      var elements = server.elements();
      var keys = server.elementKeys();

      server.request("test/release-elements", Map.of("index", 0)).get(3, TimeUnit.SECONDS);
      assertEquals(Map.of("test.ae", 3), server.elementVersions());
      assertEquals(keys, server.elementKeys());
      server.changeDocument(file, "four");
      server
          .request("test/release-elements", Map.of("index", 0, "alias", true))
          .get(3, TimeUnit.SECONDS);
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertTrue(
          server.exit().orElseThrow().stderr().contains("Invalid elements response: Invalid path"));
      assertEquals(elements, server.elements());
      assertEquals(keys, server.elementKeys());
      assertEquals(Map.of("test.ae", 3), server.elementVersions());
      assertTrue(server.elementsStale());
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
  void anErrorTypedOverInAKitHoldsNoDesignErrorBack() throws Exception {
    try (var server = placedServer()) {
      Path kit = Path.of("data/kits/wall.aekit");
      server.openDocument(kit, "a");
      int opened = server.fileVersions().get("data/kits/wall.aekit");
      reportFindings(server, kit, opened, "unclosed");
      server.changeDocument(kit, "ab");
      server.changeDocument(kit, "abc");

      assertFalse(server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "data/kits/wall.aekit"));
    }
  }

  @Test
  void aLateEmptyListClearsTheFileButLateFindingsAreDropped() throws Exception {
    try (var server = placedServer()) {
      Path file = Path.of("test.ae");
      Path other = Path.of("other.ae");
      server.openDocument(file, "a");
      int firstOpen = server.fileVersions().get("test.ae");
      server.openDocument(other, "b");
      reportFindings(server, file, firstOpen, "unclosed");
      server.changeDocument(file, "ab");
      server.changeDocument(file, "abc");
      int current = server.fileVersions().get("test.ae");
      int earlier = current - 1;
      int otherVersion = server.fileVersions().get("other.ae");

      assertTrue(server.holdingBackErrors());
      reportFindings(server, file, earlier);
      assertFalse(server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "test.ae"));

      reportFindings(server, file, earlier, "stale");
      reportFindings(server, other, otherVersion, "marker");
      assertEquals(List.of(), messages(server, "test.ae"));

      reportFindings(server, file, current, "unclosed");
      long connection = server.connectionGeneration();
      String corrected = "corrected";
      server.changeDocument(file, corrected);
      int correctedVersion = server.fileVersions().get("test.ae");
      Files.writeString(dir.resolve(file), corrected);
      server.saveDocument(file, corrected);
      server.closeDocument(file);
      server.openDocument(file, corrected);

      reportFindings(server, file, firstOpen, "stale from first open");
      assertEquals(connection, server.connectionGeneration());
      assertEquals(List.of(), messages(server, "test.ae"));
      assertEquals(List.of("marker"), messages(server, "other.ae"));

      // A clearing list that was sent before reopening can still retire the held finding.
      assertTrue(server.holdingBackErrors());
      reportFindings(server, file, current);
      assertFalse(server.holdingBackErrors());

      int reopened = server.fileVersions().get("test.ae");
      assertTrue(reopened > correctedVersion);
      reportFindings(server, file, reopened, "current");
      reportFindings(server, file, correctedVersion);
      assertEquals(List.of("current"), messages(server, "test.ae"));

      server.changeDocument(file, "different");
      assertTrue(server.holdingBackErrors());
      int changed = server.fileVersions().get("test.ae");
      reportFindings(server, file, changed, "new");
      server.changeDocument(file, "corrected");
      reportFindings(server, file, reopened);
      assertTrue(server.holdingBackErrors());
    }
  }

  @Test
  void aDeferredDiskClearRequiresLaterStatusForTheCurrentTextAndInputs() throws Exception {
    try (var server = placedServer()) {
      var file = Path.of("platform.ae");
      var selection =
          server
              .setContext(LanguageContext.Change.select("snapshot-a"), LanguageContext.Change.KEEP)
              .get(3, TimeUnit.SECONDS);
      long context = selection.generation();
      reopenWithHeldFinding(server, file);
      var versions = server.fileVersions();
      var version = versions.get("platform.ae");
      reportStatus(server, context, versions);

      reportFindings(server, file, null);
      assertTrue(
          server.holdingBackErrors(), "the prior status cannot settle a newly deferred clear");
      reportFindings(server, Path.of("unrelated.ae"), null);
      reportStatus(server, context, Map.of());
      reportStatus(server, context, Map.of("platform.ae", version - 1));
      reportStatus(server, context, Map.of("platform.ae", version + (1L << 32)));
      reportStatus(server, context - 1, versions);
      assertTrue(server.holdingBackErrors(), "the check must name the exact text and inputs");

      reportStatus(server, context, versions);
      assertFalse(server.holdingBackErrors());
      assertEquals(List.of(), messages(server, "platform.ae"));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aDiskClearCannotEraseAReopenedOverlayFinding(boolean findingFirst) throws Exception {
    try (var server = placedServer()) {
      var file = Path.of("platform.ae");
      reopenWithHeldFinding(server, file);
      int reopened = server.fileVersions().get("platform.ae");
      if (!findingFirst) reportFindings(server, file, null);
      reportFindings(server, file, reopened, "Replacement error");
      if (findingFirst) reportFindings(server, file, null);

      reportStatus(server, 0, server.fileVersions());
      assertEquals(List.of("Replacement error"), messages(server, "platform.ae"));
    }
  }

  @Test
  void aDroppedOverlayFindingStillSupersedesTheDeferredDiskClear() throws Exception {
    try (var server = placedServer()) {
      var file = Path.of("platform.ae");
      reopenWithHeldFinding(server, file);
      reportFindings(server, file, null);

      int reopened = server.fileVersions().get("platform.ae");
      server.changeDocument(file, "newer unsaved text");
      reportFindings(server, file, reopened, "In earlier text");
      reportStatus(server, 0, server.fileVersions());
      assertEquals(List.of(), messages(server, "platform.ae"));
      assertTrue(server.holdingBackErrors(), "the engine owes another clearing list");
    }
  }

  @Test
  void aLaterSavedFileFindingSupersedesAnAmbiguousOverlayClear() throws Exception {
    try (var server = placedServer()) {
      var file = Path.of("platform.ae");
      server.openDocument(file, "unsaved text");
      int overlay = server.fileVersions().get("platform.ae");
      server.closeDocument(file);
      reportFindings(server, file, null, "Delayed saved-file error");

      reportFindings(server, file, overlay + 1);
      reportStatus(server, 0, Map.of());
      assertEquals(List.of("Delayed saved-file error"), messages(server, "platform.ae"));

      reportFindings(server, file, overlay);
      assertEquals(List.of("Delayed saved-file error"), messages(server, "platform.ae"));
      reportFindings(server, file, null, "New saved-file error");
      reportStatus(server, 0, Map.of());
      assertEquals(List.of("New saved-file error"), messages(server, "platform.ae"));
    }
  }

  @Test
  void aDelayedPublicationCannotBindARelatedNameToTheNewBuffer() throws Exception {
    try (var server = placedServer()) {
      var first = Path.of("a.ae");
      var second = Path.of("b.ae");
      var site = dir.toRealPath();
      server.openDocument(first, "amber");
      server.openDocument(second, "amber");
      var range =
          Map.of(
              "start", Map.of("line", 0, "character", 0), "end", Map.of("line", 0, "character", 5));
      var link =
          Map.of(
              "message",
              "Also named amber",
              "location",
              Map.of("uri", site.resolve(second).toUri().toString(), "range", range));
      var diagnostic =
          Map.of(
              "range",
              range,
              "code",
              "AE2005",
              "severity",
              1,
              "message",
              "Repeated name",
              "relatedInformation",
              List.of(link));
      var params =
          Map.of(
              "uri",
              dir.resolve(first).toUri().toString(),
              "version",
              1,
              "findings",
              List.of(diagnostic));
      server.changeDocument(second, "other");
      server.request("test/publish", params).get(3, TimeUnit.SECONDS);
      assertEquals(1, server.diagnostics().size(), server.diagnostics()::toString);
      assertEquals(
          1, server.diagnostics().getFirst().related().size(), server.diagnostics()::toString);
      var waiting = server.diagnostics().getFirst().related().getFirst();
      assertFalse(waiting.confirmed());
      assertFalse(waiting.matches("other"));
      reportStatus(server, 0, Map.of("a.ae", 1, "b.ae", 1));
      assertFalse(server.diagnostics().getFirst().related().getFirst().confirmed());
      reportStatus(server, 0, server.fileVersions());
      assertFalse(server.diagnostics().getFirst().related().getFirst().confirmed());
      server.changeDocument(second, "amber");
      server.request("test/publish", params).get(3, TimeUnit.SECONDS);
      assertFalse(server.diagnostics().getFirst().related().getFirst().confirmed());
      reportStatus(server, 0, server.fileVersions());
      assertTrue(server.diagnostics().getFirst().related().getFirst().matches("amber"));
      server.changeDocument(second, "other");
      assertFalse(server.diagnostics().getFirst().related().getFirst().confirmed());
    }
  }

  private LiveLanguageServer placedServer() throws Exception {
    Path script = dir.resolve("placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    var server = servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir));
    await(() -> server.state() == LanguageServer.State.READY);
    return server;
  }

  private void reopenWithHeldFinding(LiveLanguageServer server, Path file) throws Exception {
    server.openDocument(file, "broken text");
    reportFindings(server, file, 1, "Original error");
    server.closeDocument(file);
    server.openDocument(file, "corrected text");
    assertTrue(server.holdingBackErrors());
  }

  private void reportFindings(
      LiveLanguageServer server, Path file, Integer version, String... messages) throws Exception {
    var params = new LinkedHashMap<String, Object>();
    params.put("uri", dir.resolve(file).toUri().toString());
    params.put("findings", List.of(messages).stream().map(text -> List.of(text, 0, 0, 1)).toList());
    if (version != null) params.put("version", version);
    server.request("test/publish", params).get(3, TimeUnit.SECONDS);
  }

  private static void reportStatus(
      LiveLanguageServer server, long context, Map<String, ? extends Number> versions)
      throws Exception {
    server
        .request("test/status", Map.of("context", context, "versions", versions))
        .get(3, TimeUnit.SECONDS);
  }

  /// The old finding is hidden where its text was overwritten. Findings elsewhere stay visible
  /// until the next compile replaces the list.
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

  /// Separate edits leave findings between the changed ranges visible.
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

  /// A restarted engine can clear an inherited finding by omitting the file from its first compile
  /// of the current text and inputs.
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

  /// Even a dropped diagnostic list counts as a publication. The restarted engine must send another
  /// list for that file before its inherited findings can be cleared.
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

  /// A compile for older text or different inputs cannot clear inherited findings by omission.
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

  /// Replacing a refused snapshot leaves the block list pending. A compile without that list cannot
  /// clear inherited findings.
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

  /// Explicitly clearing a saved block list removes it from the inputs the next compile needs.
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

  /// A block list still pending after partial input selection survives another restart.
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

  /// Closing a file preserves the hold on overwritten findings until the engine checks its last
  /// open text or its saved text.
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
  void aSavedFileFindingSupersedesItsDiscardedOverlay() {
    var documents = new DocumentLifecycle();
    var file = Path.of("platform.ae");
    var disk =
        new LanguageServer.Diagnostic("platform.ae", 0, 0, 5, 1, "AE1", null, "test", "Disk error");
    var overlay = documents.open(file, "unsaved text");
    var versioned = documents.beginPublication(file, overlay.version());
    assertTrue(documents.finishPublication(versioned, List.of(disk)));
    documents.close(file);
    assertNotNull(documents.beginPublication(file, overlay.version()));

    var saved = documents.beginPublication(file, null);
    assertTrue(documents.finishPublication(saved, List.of(disk)));
    assertNull(documents.beginPublication(file, overlay.version()));

    var reopened = documents.open(file, "reopened text");
    assertFalse(documents.clearFindings(file, overlay.version()));
    assertEquals(List.of(disk), documents.findingView().findings());

    documents.close(file);
    assertTrue(documents.clearFindings(file, reopened.version()));
    assertNull(documents.beginPublication(file, reopened.version()));
    assertEquals(List.of(), documents.findingView().findings());
  }

  @Test
  void parsingAClosedFilesFindingsCannotOutlastAReopenAndClose() {
    var documents = new DocumentLifecycle();
    var file = Path.of("platform.ae");
    documents.open(file, "first overlay");
    documents.close(file);
    var publication = documents.beginPublication(file, null);
    assertNotNull(publication);
    documents.open(file, "second overlay");
    documents.close(file);

    var finding =
        new LanguageServer.Diagnostic("platform.ae", 0, 0, 5, 1, "AE1", null, "test", "Invalid");
    assertFalse(documents.finishPublication(publication, List.of(finding)));
  }

  @Test
  void theTextTouchedIsEachEditsAndNotWhatLiesBetween() {
    var history =
        List.of(
            DocumentLifecycle.Edit.between(1, "abcdefghij", 2, "aXcdefghij"),
            DocumentLifecycle.Edit.between(2, "aXcdefghij", 3, "aXcdefgYij"),
            DocumentLifecycle.Edit.between(3, "aXcdefgYij", 4, "12aXcdefgYij"));
    assertEquals(
        List.of(
            new DocumentLifecycle.TextSpan(1, 2),
            new DocumentLifecycle.TextSpan(7, 8),
            new DocumentLifecycle.TextSpan(0, 0)),
        DocumentLifecycle.touched(history, 1, 4, 10));
    // Edits that do not lead from the checked version to the current one say nothing.
    assertNull(DocumentLifecycle.touched(history.subList(1, 3), 1, 4, 10));
  }

  /// An engine that answers `initialize` with an error written for people and keeps running.
  private LiveLanguageServer refusingServer(boolean converted) throws Exception {
    Path script = dir.resolve("refusing.py");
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
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          if method=='initialize':
            if sys.argv[1]=='true':
              import os
              os.mkdir('.ae-world')
            send({'jsonrpc':'2.0','id':i,'error':{'code':-32602,'message':'This folder cannot be served. Your files are unchanged.'}})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
    return servers.track(
        new LiveLanguageServer(
            List.of("python3", script.toString(), Boolean.toString(converted)), dir));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anEngineThatRefusesToStartSaysWhyWithoutAnExceptionName(boolean converted) throws Exception {
    // A folder already converted is refused before launch. Here it changes during initialize.
    try (var server = refusingServer(converted)) {
      server.openDocument(Path.of("test.ae"), "one");
      await(() -> server.refusal().isPresent());
      var refusal = server.refusal().orElseThrow();
      assertEquals("This folder cannot be served. Your files are unchanged.", refusal.message());
      // Starting again can't change what a folder in the newer form is.
      assertEquals(!converted, refusal.restartCanHelp());
      var output = String.join("\n", server.exit().orElseThrow().stderr());
      assertTrue(output.contains("Error code -32602"), output);
      assertFalse(output.contains("ServeRefusal"), output);
    }
  }

  @Test
  void anEngineThatCrashedHasNoRefusal() throws Exception {
    Path script = dir.resolve("crash.py");
    Files.writeString(script, "import sys\nsys.exit(3)\n");
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir))) {
      server.openDocument(Path.of("test.ae"), "one");
      await(() -> server.exit().isPresent());
      assertEquals(Optional.empty(), server.refusal());
    }
  }

  @Test
  void noJobStartsInAFolderThatWasConverted() throws Exception {
    Path script = dir.resolve("jobs.py");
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
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method in ('ae/job/start','ae/job/discard','ae/job/cancel','shutdown'):
            send({'jsonrpc':'2.0','id':i,'result':method})
          elif method=='exit': sys.exit(0)
        """);
    var site = dir.resolve("hall");
    Files.createDirectories(site);
    try (var server =
        servers.track(new LiveLanguageServer(List.of("python3", script.toString()), site))) {
      await(() -> server.state() == LanguageServer.State.READY);
      assertEquals(
          "ae/job/start", server.request("ae/job/start", Map.of()).get(3, TimeUnit.SECONDS));

      ConvertedWorld.convert(site);

      for (var method : List.of("ae/job/start", "ae/job/discard")) {
        var refused =
            assertThrows(
                ExecutionException.class,
                () -> server.request(method, Map.of()).get(3, TimeUnit.SECONDS));
        assertEquals(NewerWorld.SENTENCE, refused.getCause().getMessage());
      }
      assertEquals(
          "ae/job/cancel", server.request("ae/job/cancel", Map.of()).get(3, TimeUnit.SECONDS));
    }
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
