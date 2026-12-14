package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Closing a workspace ends every process of its engine that could still write the site's scene
/// tiles, and the next engine of the same site starts only once they have ended. The stand-in
/// answers a tile request the way a stuck engine would: a process of its own holds the write until
/// the test releases it, and outlives the stand-in when it exits.
class TileWritersTest {
  private static final Duration CLOSED = Duration.ofSeconds(5);

  @TempDir Path temporary;
  private Path site;
  private List<String> engine;

  @BeforeEach
  void standIn() throws IOException {
    site = Files.createDirectories(temporary.resolve("site"));
    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    var writer = temporary.resolve("writer.py");
    Files.writeString(
        writer,
        """
        import os,time
        os.makedirs('writers',exist_ok=True)
        open(os.path.join('writers',str(os.getpid())),'w').close()
        with open('held.tmp','w') as f: f.write(str(os.getpid()))
        os.replace('held.tmp','held')
        while not os.path.exists('release'): time.sleep(.01)
        os.makedirs('.ae/scene/tiles',exist_ok=True)
        scratch='.ae/scene/scratch-%d'%os.getpid()
        with open(scratch,'w') as f: f.write('{}')
        os.replace(scratch,'.ae/scene/tiles/'+'a'*64+'.json')
        """);
    var serve = temporary.resolve("serve.py");
    Files.writeString(
        serve,
        """
        import os,sys,json,subprocess
        for name in (os.listdir('writers') if os.path.isdir('writers') else []):
          try:
            os.kill(int(name),0)
            with open('overlap','a') as f: f.write(name+'\\n')
          except OSError: pass
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.exit(0)
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1); h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        while True:
          m=recv(); method=m.get('method'); i=m.get('id')
          if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
          elif method=='ae/elements': send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':{},'stale':True,'snapshot':None}})
          elif method=='ae/scene/tiles':
            subprocess.Popen([sys.executable,sys.argv[1]],stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
    engine = List.of("python3", serve.toString(), writer.toString());
  }

  @Test
  void closingAWorkspaceEndsAHeldTileWriteBeforeItLands() throws Exception {
    var workspace = new LanguageServerSession();
    workspace.connect(engine, site);
    long writer = holdTileWrite(workspace);

    workspace.close();
    assertTrue(LiveLanguageServer.awaitClosed(CLOSED), "the closed engine did not end");
    assertFalse(alive(writer), "the tile writer outlived its workspace");

    Files.createFile(site.resolve("release"));
    assertNoTileLands();
    deleteTree(site.resolve(".ae"));
    assertFalse(Files.exists(site.resolve(".ae")));
  }

  @Test
  void aSiteReopenedAtOnceStartsItsEngineOnlyAfterTheClosedOneEnded() throws Exception {
    var first = new LanguageServerSession();
    first.connect(engine, site);
    long writer = holdTileWrite(first);

    first.close();
    var second = new LanguageServerSession();
    try {
      second.connect(engine, site);
      awaitReady(second);
      assertFalse(
          Files.exists(site.resolve("overlap")),
          "the reopened site's engine started while the closed one was still writing");
      assertFalse(alive(writer));
      Files.createFile(site.resolve("release"));
      assertNoTileLands();
    } finally {
      second.close();
    }
    assertTrue(LiveLanguageServer.awaitClosed(CLOSED));
  }

  @Test
  void reconnectingASiteStartsTheNewEngineOnlyAfterTheOldOneEnded() throws Exception {
    var workspace = new LanguageServerSession();
    try {
      workspace.connect(engine, site);
      long writer = holdTileWrite(workspace);

      workspace.connect(engine, site);
      awaitReady(workspace);
      assertFalse(
          Files.exists(site.resolve("overlap")),
          "the new engine started while the old one was still writing");
      assertFalse(alive(writer));
      Files.createFile(site.resolve("release"));
      assertNoTileLands();
    } finally {
      workspace.close();
    }
    assertTrue(LiveLanguageServer.awaitClosed(CLOSED));
  }

  /// Asks for tiles and returns the process id of the write the stand-in holds.
  private long holdTileWrite(LanguageServer server) throws Exception {
    awaitReady(server);
    var tiles = server.request("ae/scene/tiles", Map.of());
    var held = site.resolve("held");
    await(
        () -> Files.exists(held),
        () -> "the stand-in did not start its tile write: " + tiles + " " + server.state());
    long writer = Long.parseLong(Files.readString(held).strip());
    assertTrue(alive(writer));
    return writer;
  }

  private void assertNoTileLands() throws Exception {
    // The writer is dead, so nothing can land; the pause shows a released write would have.
    Thread.sleep(300);
    var tiles = site.resolve(".ae/scene/tiles");
    assertFalse(
        Files.exists(tiles.resolve("a".repeat(64) + ".json")),
        "a tile landed after its workspace closed");
  }

  private static boolean alive(long pid) {
    return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
  }

  private static void awaitReady(LanguageServer server) throws Exception {
    await(
        () ->
            server.state() == LanguageServer.State.READY
                || server.state() == LanguageServer.State.PAUSED,
        () ->
            "the engine did not start: " + server.state() + " " + server.exit() + server.notice());
  }

  private static void await(BooleanSupplier condition, Supplier<String> failure) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) fail(failure.get());
      Thread.sleep(10);
    }
  }

  private static void deleteTree(Path root) throws IOException {
    if (!Files.exists(root)) return;
    try (var paths = Files.walk(root)) {
      for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
    }
  }
}
