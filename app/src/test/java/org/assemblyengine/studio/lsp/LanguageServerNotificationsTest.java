package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LanguageServerNotificationsTest {
  @TempDir Path directory;

  private List<String> command() throws Exception {
    var script = directory.resolve("notifications.py");
    Files.writeString(
        script,
        """
        import json,sys,os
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
        def notify(method,params):
          send({'jsonrpc':'2.0','method':method,'params':params})
        calls=0
        while True:
          message=receive(); method=message.get('method'); request=message.get('id')
          if method=='initialize':
            result={'capabilities':{'positionEncoding':'utf-16'}}
          elif method=='ae/elements':
            result={'elements':[],'versions':{},'stale':False,'snapshot':'a'*64}
          elif method=='ae/tool/move':
            params=message['params']
            notify('ae/tool/preview',{'session':params['session'],'overlay':[],'handles':[
              {'name':params['handle'],'index':params['index'],'position':params['position'],'range':None}],
              'edit':{'documentChanges':[]}})
            continue
          elif method=='test/events':
            notify('ae/job/progress',{'job':'b'*64,'done':1,'total':2})
            notify('ae/worker/stopped',{'reason':'exited','sessions':['1'],'jobs':[]})
            result='sent'
          elif method=='test/barrier': result='received'
          elif method=='test/record': calls+=1; result=calls
          elif method=='test/count': result=calls
          elif method=='test/crash': os._exit(2)
          elif method=='shutdown': result=None
          elif method=='exit': sys.exit(0)
          else: continue
          send({'jsonrpc':'2.0','id':request,'result':result})
        """);
    return List.of("python3", script.toString());
  }

  @Test
  void subscriptionsAndMovesSurviveConnectRestartAndReconnectAndCloseIndependently()
      throws Exception {
    var command = command();
    var previews = new LinkedBlockingQueue<Map<String, Object>>();
    var progress = new LinkedBlockingQueue<Map<String, Object>>();
    var stopped = new LinkedBlockingQueue<Map<String, Object>>();
    try (var session = new LanguageServerSession()) {
      assertThrows(
          IllegalArgumentException.class,
          () -> session.subscribe("ae/status", value -> fail("Not a public subscription")));
      var unsubscribePreview = session.subscribe("ae/tool/preview", previews::add);
      var unsubscribeProgress = session.subscribe("ae/job/progress", progress::add);
      var unsubscribeStopped = session.subscribe("ae/worker/stopped", stopped::add);
      assertFalse(session.notify("ae/tool/move", Map.of(), "disconnected"));
      session.connect(command, directory);
      EngineWaits.awaitReady(session);
      assertMove(session, previews, 1);
      assertEvents(session, progress, stopped);
      assertEquals(
          "The engine stopped this task because its worker ended. Start it again.",
          session.notice().orElseThrow());
      long generation = session.connectionGeneration();
      session.restart();
      EngineWaits.awaitReady(session);
      assertTrue(session.connectionGeneration() > generation);
      assertMove(session, previews, 2);
      assertEvents(session, progress, stopped);
      long beforeCrash = session.connectionGeneration();
      var seen = seenWhenItFails(session, session.request("test/crash", Map.of()));
      assertTrue(
          seen.generation() > beforeCrash,
          "an automatic process replacement invalidates worker session ids before the caller"
              + " hears that its request failed, but it saw "
              + seen);
      EngineWaits.awaitReplacement(session, beforeCrash);
      assertMove(session, previews, 20);
      session.disconnect();
      assertFalse(session.notify("ae/tool/move", Map.of(), "disconnected"));
      session.connect(command, directory);
      EngineWaits.awaitReady(session);
      assertMove(session, previews, 3);
      unsubscribePreview.run();
      unsubscribePreview.run();
      sendMove(session, 4);
      assertEquals("received", session.request("test/barrier", Map.of()).get(5, TimeUnit.SECONDS));
      assertTrue(previews.isEmpty(), "a closed subscription does not return on reconnect");
      assertEvents(session, progress, stopped);
      unsubscribeProgress.run();
      unsubscribeStopped.run();
      session.disconnect();
      session.connect(command, directory);
      EngineWaits.awaitReady(session);
      assertEquals("sent", session.request("test/events", Map.of()).get(5, TimeUnit.SECONDS));
      assertTrue(progress.isEmpty());
      assertTrue(stopped.isEmpty());
    }
  }

  @Test
  void aNotificationNamesTheConnectionItWasReadFrom() throws Exception {
    var heard = new LinkedBlockingQueue<Long>();
    try (var session = new LanguageServerSession()) {
      session.subscribeWithGeneration(
          "ae/tool/preview", (params, generation) -> heard.add(generation));
      session.connect(command(), directory);
      EngineWaits.awaitReady(session);
      sendMove(session, 1);
      long first = heard.poll(5, TimeUnit.SECONDS);
      assertEquals(session.connectionGeneration(), first);
      session.restart();
      EngineWaits.awaitReady(session);
      sendMove(session, 2);
      long second = heard.poll(5, TimeUnit.SECONDS);
      assertEquals(session.connectionGeneration(), second);
      assertTrue(second > first);
    }
  }

  @Test
  void aFailingListenerStopsNeitherTheNextOneNorTheConnection() throws Exception {
    var heard = new LinkedBlockingQueue<Map<String, Object>>();
    try (var server = new LiveLanguageServer(command(), directory)) {
      assertThrows(
          IllegalArgumentException.class,
          () -> server.subscribe("ae/status", value -> fail("Not a public subscription")));
      server.subscribe(
          "ae/job/progress",
          value -> {
            throw new IllegalStateException("listener fault");
          });
      server.subscribe("ae/job/progress", heard::add);
      EngineWaits.awaitReady(server);
      long generation = server.connectionGeneration();
      assertEquals("sent", server.request("test/events", Map.of()).get(5, TimeUnit.SECONDS));
      var progress = heard.poll(5, TimeUnit.SECONDS);
      assertNotNull(progress);
      assertThrows(
          UnsupportedOperationException.class, () -> progress.put("added", "by a listener"));
      assertEquals("received", server.request("test/barrier", Map.of()).get(5, TimeUnit.SECONDS));
      assertEquals(generation, server.connectionGeneration());
    }
  }

  @Test
  void delayedRequestsCannotCrossATransportRestart() throws Exception {
    try (var server = new LiveLanguageServer(command(), directory)) {
      EngineWaits.awaitReady(server);
      assertRequestsStayWithTheirConnection(server, server::restart);
    }
  }

  @Test
  void delayedRequestsCannotCrossASessionRestartOrReconnect() throws Exception {
    var command = command();
    try (var session = new LanguageServerSession()) {
      session.connect(command, directory);
      EngineWaits.awaitReady(session);
      assertRequestsStayWithTheirConnection(session, session::restart);
      assertRequestsStayWithTheirConnection(session, () -> session.connect(command, directory));
    }
  }

  private static void assertRequestsStayWithTheirConnection(
      LanguageServer server, Runnable replaceEngine) throws Exception {
    long observed = server.connectionGeneration();
    assertEquals(
        "received", server.request("test/barrier", Map.of(), observed).get(5, TimeUnit.SECONDS));

    var release = new CompletableFuture<Void>();
    var delayed = release.thenCompose(ignored -> server.request("test/record", Map.of(), observed));
    replaceEngine.run();
    EngineWaits.awaitReady(server);
    release.complete(null);

    // A tool session id from the replaced connection must not reach the new one either.
    assertFalse(
        server.notify(
            "ae/tool/move",
            Map.of(
                "session", "1", "handle", "points", "index", 0L, "position", List.of(1L, 2L, 3L)),
            "point",
            observed));
    var failure = assertThrows(ExecutionException.class, () -> delayed.get(5, TimeUnit.SECONDS));
    var restarted =
        assertInstanceOf(LanguageServer.EngineRestartedException.class, failure.getCause());
    assertEquals("The engine restarted, so Studio didn’t send this.", restarted.getMessage());
    long replacement = server.connectionGeneration();
    assertEquals(0L, server.request("test/count", Map.of(), replacement).get(5, TimeUnit.SECONDS));
    assertEquals(1L, server.request("test/record", Map.of(), replacement).get(5, TimeUnit.SECONDS));
  }

  private static void sendMove(LanguageServerSession session, long x) {
    assertTrue(
        session.notify(
            "ae/tool/move",
            Map.of(
                "session",
                "1",
                "handle",
                "points",
                "index",
                0L,
                "position",
                List.of(x, 4000L, 8000L)),
            "point"));
  }

  private static void assertMove(
      LanguageServerSession session, LinkedBlockingQueue<Map<String, Object>> previews, long x)
      throws Exception {
    sendMove(session, x);
    var preview = previews.poll(5, TimeUnit.SECONDS);
    assertNotNull(preview);
    var handles = Json.array(preview.get("handles"));
    assertEquals(List.of(x, 4000L, 8000L), Json.object(handles.getFirst()).get("position"));
  }

  private static void assertEvents(
      LanguageServerSession session,
      LinkedBlockingQueue<Map<String, Object>> progress,
      LinkedBlockingQueue<Map<String, Object>> stopped)
      throws Exception {
    assertEquals("sent", session.request("test/events", Map.of()).get(5, TimeUnit.SECONDS));
    assertNotNull(progress.poll(5, TimeUnit.SECONDS));
    var stop = stopped.poll(5, TimeUnit.SECONDS);
    assertNotNull(stop);
    assertEquals("exited", stop.get("reason"));
  }

  /// What a caller sees of the connection at the moment its request fails.
  record Seen(LanguageServer.State state, long generation) {}

  private static Seen seenWhenItFails(LanguageServer server, CompletableFuture<Object> request)
      throws Exception {
    // Read in the completion itself, which is the earliest a caller can act on the failure.
    var seen =
        request.handle((value, failure) -> {
          assertNotNull(failure, "the request fails with its process");
          return new Seen(server.state(), server.connectionGeneration());
        });
    return seen.get(5, TimeUnit.SECONDS);
  }
}
