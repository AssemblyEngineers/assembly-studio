package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A change the site watcher sees to a design file is a new source edit only when the file now
/// differs from what Studio has open for it.
class WatchedSourceChangeTest {
  @TempDir Path directory;

  /// A stand-in `ae serve` that answers only what a connection needs.
  static List<String> command(Path directory) throws Exception {
    var script = directory.resolve("serve.py");
    Files.writeString(
        script,
        """
        import json,sys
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
          if method=='initialize':
            result={'capabilities':{'positionEncoding':'utf-16'}}
          elif method=='ae/elements':
            result={'elements':[],'versions':{},'stale':False,'snapshot':'a'*64}
          elif method=='shutdown': result=None
          elif method=='exit': sys.exit(0)
          else: continue
          send({'jsonrpc':'2.0','id':request,'result':result})
        """);
    return List.of("python3", script.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"site.ae", "data/kits/wall.aekit"})
  void diskTextEqualToTheOpenBufferIsNotASourceChange(String path) throws Exception {
    var design = directory.resolve(path);
    Files.createDirectories(design.getParent());
    Files.writeString(design, "site before\n");
    var heard = new AtomicInteger();
    try (var server = new LiveLanguageServer(command(directory), directory)) {
      server.onDesignChange(heard::incrementAndGet);
      EngineWaits.awaitReady(server);
      server.openDocument(design, "site checked\n");
      long before = server.designSourceRevision();

      var same = observed(server, design);
      Files.writeString(design, "site checked\n");
      same.get(15, TimeUnit.SECONDS);
      assertEquals(before, server.designSourceRevision(), "saving the open text is no new edit");
      assertEquals(0, heard.get());

      var different = observed(server, design);
      Files.writeString(design, "site edited elsewhere\n");
      different.get(15, TimeUnit.SECONDS);
      assertTrue(server.designSourceRevision() > before);
      assertTrue(heard.get() > 0);
    }
  }

  /// Completes after the watcher has processed a batch that names `file`.
  private static CompletableFuture<Void> observed(LiveLanguageServer server, Path file)
      throws Exception {
    var result = new CompletableFuture<Void>();
    var real = file.toRealPath();
    server
        .watchedBatchProcessedForTest((seen, forwarded) -> {
          if (seen.stream()
              .map(change -> Path.of(URI.create((String) change.get("uri"))))
              .anyMatch(path -> path.equals(real) || path.equals(file))) result.complete(null);
        })
        .get(15, TimeUnit.SECONDS);
    return result;
  }
}
