package org.assemblyengine.studio.lsp;

import static org.assemblyengine.studio.lsp.EngineWaits.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/// Which compile has answered for the text open now.
class AnsweredCompileTest {
  private static final String SERVE =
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
      held=False
      while True:
        m=recv(); method=m.get('method'); i=m.get('id'); p=m.get('params') or {}
        if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16','experimental':{'ae':{'protocol':1,'status':True}}}}})
        elif method=='ae/elements':
          if not held: send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':{},'stale':False,'snapshot':'a'*64}})
        elif method=='test/status':
          send({'jsonrpc':'2.0','method':'ae/status','params':{'compile':p['compile'],'context':0,'versions':p['versions'],'checks':[]}})
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='test/hold':
          held=True
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='exit': sys.exit(0)
      """;

  @RegisterExtension final FakeServers servers = new FakeServers();
  @TempDir Path dir;

  @Test
  void aCompileAnswersForTheOpenTextOnlyOnceItCoversItAndNoCheckIsOut() throws Exception {
    Files.writeString(dir.resolve("site.ae"), "site demo {}\n");
    var script = Files.writeString(dir.resolve("serve.py"), SERVE);
    var server = servers.track(new LiveLanguageServer(List.of("python3", script.toString()), dir));
    try (server) {
      await(
          server,
          () -> server.state() != LanguageServer.State.RELOADING && !server.checkingDesign(),
          "the engine to start");
      report(server, 1, Map.of());
      await(server, () -> server.answeredCompile().equals(OptionalLong.of(1)), "compile 1");

      server.openDocument(Path.of("site.ae"), "site demo {}\n");
      // A compile that began before the text was opened reports once that is done.
      report(server, 2, Map.of());
      await(server, () -> !server.checkingDesign(), "the check to settle");
      assertEquals(OptionalLong.empty(), server.answeredCompile(), "older than the open text");
      report(server, 3, Map.of("site.ae", 1));
      await(server, () -> server.answeredCompile().equals(OptionalLong.of(3)), "compile 3");

      server.request("test/hold", Map.of()).get(5, TimeUnit.SECONDS);
      server.watchedFilesChanged();
      assertEquals(OptionalLong.empty(), server.answeredCompile(), "a check is out");
    }
  }

  private static void report(LiveLanguageServer server, int compile, Map<String, Integer> versions)
      throws Exception {
    server
        .request("test/status", Map.of("compile", compile, "versions", versions))
        .get(5, TimeUnit.SECONDS);
  }
}
