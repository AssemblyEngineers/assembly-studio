package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.FakeServers;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/// The clients over a real [LiveLanguageServer] connection, against a stand-in process that logs
/// what it receives and sends what the serve contract says it may.
class LiveServeClientsTest {
  private static final String JOB = "ab".repeat(32);
  @RegisterExtension final FakeServers servers = new FakeServers();
  @TempDir Path dir;
  private Path script;
  private Path log;

  @BeforeEach
  void standIn() throws Exception {
    log = dir.resolve("received.jsonl");
    script = dir.resolve("serve.py");
    Files.writeString(
        script,
        """
        import sys,json
        log=sys.argv[1]
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.stderr.write('stdin closed\\n'); sys.exit(0)
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1); h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        def error(i,code,message,data=None):
          e={'code':code,'message':message}
          if data is not None: e['data']=data
          send({'jsonrpc':'2.0','id':i,'error':e})
        while True:
          m=recv(); method=m.get('method'); i=m.get('id'); p=m.get('params') or {}
          with open(log,'a') as f: f.write(json.dumps(m)+'\\n')
          if method=='initialize':
            send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16','experimental':{'ae':{'protocol':1,'status':True,'serve':{'namespaces':['job','scene','tool','workspace'],'protocol':1}}}}}})
          elif method=='ae/elements':
            send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':{},'stale':True,'snapshot':None}})
          elif method=='ae/tool/list':
            send({'jsonrpc':'2.0','id':i,'result':{'tools':[{'component':'c','name':'drag','kinds':['deck'],'handles':[{'name':'h','axes':['x','y','z'],'snap':1000}],'picks':[],'ranges':[]}]}})
          elif method=='ae/tool/begin': error(i,-32803,'Session open',{'session':'7'})
          elif method=='ae/job/list': error(i,-32803,'Job running',{'job':'JOBID'})
          elif method=='ae/workspace/settings': error(i,-32801,'Content modified')
          elif method=='ae/tool/move': pass
          elif method=='test/emit':
            send({'jsonrpc':'2.0','method':p['kind'],'params':p['params']})
            send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """
            .replace("JOBID", JOB));
  }

  private LiveLanguageServer connect() {
    return servers.track(
        new LiveLanguageServer(List.of("python3", script.toString(), log.toString()), dir));
  }

  private List<Map<String, Object>> received() throws Exception {
    if (!Files.exists(log)) return List.of();
    return Files.readAllLines(log).stream().map(line -> Json.object(Json.parse(line))).toList();
  }

  private static void await(BooleanSupplier condition) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(20),
        () -> {
          while (!condition.getAsBoolean()) Thread.sleep(20);
        });
  }

  private static void emit(LiveLanguageServer server, String kind, Map<String, Object> params)
      throws Exception {
    server.request("test/emit", Map.of("kind", kind, "params", params)).get(5, TimeUnit.SECONDS);
  }

  private static Throwable failure(java.util.concurrent.CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS)).getCause();
  }

  @Test
  void requestsUseTheConnectionAndRefusalsComeBackTyped() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var channel = ServeChannel.over(server);

      var tools = new ToolClient(channel).list().get(5, TimeUnit.SECONDS);
      assertEquals("drag", tools.get(0).name());

      var open =
          assertInstanceOf(
              ServeError.SessionOpen.class,
              failure(
                  new ToolClient(channel)
                      .begin("c", "drag", Target.of("a.ae", new Position(0, 0)))));
      assertEquals("7", open.session().orElseThrow());
      assertEquals(-32803, open.refusal().code());

      var running =
          assertInstanceOf(ServeError.JobRunning.class, failure(new JobClient(channel).list()));
      assertEquals(JOB, running.job().orElseThrow());

      assertInstanceOf(
          ServeError.ContentModified.class, failure(new WorkspaceClient(channel).settings()));
    }
  }

  private static final String PREVIEW =
      """
      {"session":"1","overlay":[],"handles":[{"name":"h","index":0,"position":[1000,0,0],"range":null}],
       "edit":{"documentChanges":[{"textDocument":{"uri":"file:///site/a.ae","version":null},
         "edits":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},
                   "newText":"x"}]}]}}
      """;

  @Test
  void aPreviewAndProgressArriveInOrderOnTheReaderThreadAndNotTheEventThread() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var channel = ServeChannel.over(server);
      var previews = new CopyOnWriteArrayList<ToolClient.Preview>();
      var progress = new CopyOnWriteArrayList<JobClient.Progress>();
      var threads = new CopyOnWriteArrayList<Boolean>();
      var malformed = new CopyOnWriteArrayList<MalformedReply>();
      new ToolClient(channel)
          .subscribePreview(
              p -> {
                threads.add(SwingUtilities.isEventDispatchThread());
                previews.add(p);
              },
              malformed::add);
      new JobClient(channel)
          .subscribeProgress(
              p -> {
                threads.add(SwingUtilities.isEventDispatchThread());
                progress.add(p);
              },
              malformed::add);
      // A listener that fails must not end the connection or stop the one after it.
      server.subscribe(
          "ae/job/progress",
          params -> {
            throw new IllegalStateException("a listener's fault");
          });

      emit(server, "ae/tool/preview", Json.object(Json.parse(PREVIEW)));
      emit(server, "ae/job/progress", Map.of("job", JOB, "done", 2L, "total", 5L));
      emit(server, "ae/job/progress", Map.of("job", JOB, "done", 5L, "total", 5L));

      await(() -> progress.size() == 2 && previews.size() == 1);
      assertEquals("1", previews.get(0).session());
      assertEquals(List.of(2L, 5L), progress.stream().map(JobClient.Progress::done).toList());
      assertEquals(List.of(false, false, false), threads);
      assertTrue(malformed.isEmpty());
      assertNotEquals(LanguageServer.State.STOPPED, server.state());
    }
  }

  @Test
  void aNotificationThatBreaksTheSchemaIsReportedAndTheConnectionStays() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var previews = new CopyOnWriteArrayList<ToolClient.Preview>();
      var malformed = new CopyOnWriteArrayList<MalformedReply>();
      new ToolClient(ServeChannel.over(server)).subscribePreview(previews::add, malformed::add);

      emit(server, "ae/tool/preview", Map.of("session", "1"));

      await(() -> !malformed.isEmpty());
      assertTrue(previews.isEmpty());
      assertEquals("ae/tool/preview", malformed.get(0).method());
      assertNotEquals(LanguageServer.State.STOPPED, server.state());
      assertEquals(
          "drag",
          new ToolClient(ServeChannel.over(server)).list().get(5, TimeUnit.SECONDS).get(0).name());
    }
  }

  @Test
  void aMoveIsSentAsANotificationThroughTheOutbox() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var tools = new ToolClient(ServeChannel.over(server));

      assertTrue(tools.move("1", "h", 0, new Point(3000, 0, 1000)));

      await(() -> {
        try {
          return received().stream().anyMatch(m -> "ae/tool/move".equals(m.get("method")));
        } catch (Exception e) {
          return false;
        }
      });
      var move =
          received().stream()
              .filter(m -> "ae/tool/move".equals(m.get("method")))
              .findFirst()
              .orElseThrow();
      assertFalse(move.containsKey("id"));
      assertEquals(
          Map.of("session", "1", "handle", "h", "index", 0L, "position", List.of(3000L, 0L, 1000L)),
          move.get("params"));
    }
  }

  @Test
  void aNotificationOutsideTheToolNamespaceAndAnUnknownSubscriptionAreRefused() throws Exception {
    try (var server = connect()) {
      assertThrows(
          IllegalArgumentException.class, () -> server.notify("ae/job/start", Map.of(), null));
      assertThrows(
          IllegalArgumentException.class, () -> server.subscribe("ae/status", params -> {}));
    }
  }
}
