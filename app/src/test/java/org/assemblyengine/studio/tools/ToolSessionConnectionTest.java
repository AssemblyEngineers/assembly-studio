package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolClient.Axis;
import org.assemblyengine.studio.serve.ToolClient.HandleSpec;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A tool session keeps to the engine connection it was opened on. After a crash the replacement
/// can hand out the same session ids, so a message from the old session must never reach it, even
/// before the tool panel has noticed the new connection.
class ToolSessionConnectionTest {
  private static final ToolClient.PickSpec PICK =
      new ToolClient.PickSpec("targets", List.of("route"), 1, 2);
  private static final ToolClient.RangeSpec RANGE = new ToolClient.RangeSpec("station");
  private static final ToolClient.ToolInfo TOOL =
      new ToolClient.ToolInfo(
          "fixture.gate",
          "drag",
          List.of("abutment"),
          List.of(new HandleSpec("corner", List.of(Axis.X, Axis.Z), 500)),
          List.of(PICK),
          List.of(RANGE));
  private static final ToolClient.ToolInfo DRAWING =
      new ToolClient.ToolInfo(
          "fixture.gate",
          "drag",
          List.of("abutment"),
          List.of(new HandleSpec("corner", List.of(Axis.X, Axis.Z), 500)),
          List.of(PICK),
          List.of(RANGE),
          java.util.Optional.of(new ToolClient.Sequence(1, 10, false)));
  private static final Target TARGET = Target.of("ends.ae", new WorkspaceEdit.Position(0, 0));

  @TempDir Path directory;
  private Path log;
  private LanguageServerSession engine;
  private ToolSession tools;

  @BeforeEach
  void connect() throws Exception {
    log = directory.resolve("received.log");
    var begun = directory.resolve("begun.json");
    Files.writeString(begun, Json.encode(begunWithControls()));
    var preview = directory.resolve("preview.json");
    Files.writeString(
        preview, Json.encode(recorded("notification", "ae/tool/preview").get("params")));
    var script = directory.resolve("engine.py");
    Files.writeString(
        script,
        """
        import json,sys,os
        log=open(sys.argv[1],'a'); begun=json.load(open(sys.argv[2]))
        preview=json.load(open(sys.argv[3]))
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
          log.write('%d %s\\n'%(os.getpid(),method)); log.flush()
          if method=='initialize': result={'capabilities':{'positionEncoding':'utf-16'}}
          elif method=='ae/elements':
            result={'elements':[],'versions':{},'stale':False,'snapshot':'a'*64}
          elif method=='ae/tool/begin': result=begun
          elif method=='test/pid': result=os.getpid()
          elif method=='test/preview':
            send({'jsonrpc':'2.0','method':'ae/tool/preview','params':preview}); result='sent'
          elif method=='test/crash': os._exit(2)
          elif method=='shutdown': result=None
          elif method=='exit': sys.exit(0)
          else: continue
          send({'jsonrpc':'2.0','id':request,'result':result})
        """);
    engine = new LanguageServerSession();
    engine.connect(
        List.of("python3", script.toString(), log.toString(), begun.toString(), preview.toString()),
        directory);
    EngineWaits.awaitReady(engine);
    edt(() -> {
      tools =
          new ToolSession(
              ServeChannel.over(engine),
              new ToolSession.Host() {
                @Override
                public String text(String path) {
                  return "original";
                }

                @Override
                public void apply(WorkspaceEdit edit, Consumer<String> done) {
                  done.accept(null);
                }
              });
    });
  }

  private void begin(ToolClient.ToolInfo info) throws Exception {
    edt(() -> tools.begin(info, TARGET));
    awaitTools(session -> session.session() != null);
    assertEquals("1", onEdt(() -> tools.session()));
  }

  private static Map<String, Object> begunWithControls() throws Exception {
    var state = new LinkedHashMap<>(Json.object(recorded("method", "ae/tool/begin").get("result")));
    state.put(
        "picks",
        List.of(
            Map.of(
                "name", PICK.name(),
                "kinds", PICK.kinds(),
                "min", PICK.min(),
                "max", PICK.max(),
                "elements", List.of())));
    state.put(
        "ranges", List.of(Map.of("name", RANGE.name(), "value", Map.of("from", "1", "to", "2"))));
    return state;
  }

  @AfterEach
  void close() throws Exception {
    if (tools != null) edt(tools::close);
    engine.close();
  }

  @Test
  void aMoveFromTheCrashedEnginesSessionNeverReachesItsReplacement() throws Exception {
    begin(TOOL);
    crashAndAwaitReplacement();
    long replacement = pid();

    // The host has not been told of the new connection, as before its next refresh.
    edt(() -> tools.move("corner", 0, new Point(3000, 5000, 10000)));
    awaitTools(session -> ToolSession.CONNECTION_CHANGED.equals(session.message()));

    assertNull(onEdt(() -> tools.session()));
    assertEquals(replacement, pid(), "the replacement read everything sent before this");
    assertEquals(List.of(), toolMessages(replacement));

    // A tool begun now belongs to the replacement, and its moves reach it.
    begin(TOOL);
    edt(() -> {
      tools.move("corner", 0, new Point(3000, 5000, 10000));
      // An insert sends the queued move first, so both are written before it returns.
      tools.insert("corner", 1, new Point(2000, 5000, 7000));
    });
    assertEquals(replacement, pid());
    assertEquals(
        List.of(
            replacement + " ae/tool/begin",
            replacement + " ae/tool/move",
            replacement + " ae/tool/insert"),
        toolMessages(replacement));
  }

  @Test
  void aRequestFromTheCrashedEnginesSessionNeverReachesItsReplacement() throws Exception {
    begin(TOOL);
    crashAndAwaitReplacement();
    long replacement = pid();

    edt(() -> tools.insert("corner", 1, new Point(2000, 5000, 7000)));
    awaitTools(session -> ToolSession.CONNECTION_CHANGED.equals(session.message()));

    assertNull(onEdt(() -> tools.session()));
    assertEquals(replacement, pid());
    assertEquals(List.of(), toolMessages(replacement));
  }

  @Test
  void aPreviewFromTheReplacementIsNotTakenForTheCrashedEnginesSession() throws Exception {
    begin(TOOL);
    var original = onEdt(() -> tools.handles());
    crashAndAwaitReplacement();

    // The replacement's session "1" is not the crashed engine's, though the id is the same.
    assertEquals("sent", engine.request("test/preview", Map.of()).get(5, TimeUnit.SECONDS));
    // The preview was handed to the event thread before the reply was read, so this runs after it.
    assertEquals(original, onEdt(() -> tools.handles()));
  }

  @Test
  void aToolBegunOnTheReplacementOutlastsTheHostsLateNoticeOfTheChange() throws Exception {
    begin(TOOL);
    crashAndAwaitReplacement();
    long replacement = pid();
    // The session finds the change itself, from the move it refused.
    edt(() -> tools.move("corner", 0, new Point(3000, 5000, 10000)));
    awaitTools(session -> ToolSession.CONNECTION_CHANGED.equals(session.message()));
    begin(TOOL);

    // The host's refresh comes later, about the change the session already handled.
    edt(() -> tools.connectionChanged(ToolSession.CONNECTION_CHANGED));
    assertEquals("1", onEdt(() -> tools.session()));
    assertNotNull(onEdt(() -> tools.tool()));
    assertEquals(replacement, pid());
    assertEquals(List.of(replacement + " ae/tool/begin"), toolMessages(replacement));
  }

  @Test
  void aConnectionChangeKeepsTheDrawnPointsAndOffersToReopenThem() throws Exception {
    begin(DRAWING);
    assertEquals(
        List.of(PICK.name()),
        onEdt(() -> tools.picks().stream().map(ToolClient.PickState::name).toList()));
    assertEquals(
        List.of(RANGE.name()),
        onEdt(() -> tools.ranges().stream().map(ToolClient.RangeState::name).toList()));
    edt(() -> tools.addCell(new Point(1000, 5000, 1000)));
    assertEquals(List.of(new Point(1000, 5000, 1000)), onEdt(() -> List.copyOf(tools.drawing())));
    crashAndAwaitReplacement();
    long replacement = pid();

    edt(() -> tools.connectionChanged(ToolSession.CONNECTION_CHANGED));
    assertNull(onEdt(() -> tools.session()));
    assertTrue(onEdt(() -> tools.handles().isEmpty()));
    assertTrue(onEdt(() -> tools.overlay().isEmpty()));
    assertTrue(onEdt(() -> tools.picks().isEmpty()));
    assertTrue(onEdt(() -> tools.ranges().isEmpty()));
    assertEquals(List.of(new Point(1000, 5000, 1000)), onEdt(() -> List.copyOf(tools.drawing())));
    assertEquals(
        "The engine connection changed. Your draft hasn’t been saved.",
        onEdt(() -> tools.message()));
    assertTrue(onEdt(() -> tools.canRetry()));

    edt(() -> tools.retry());
    awaitTools(session -> session.session() != null);
    assertEquals(List.of(new Point(1000, 5000, 1000)), onEdt(() -> List.copyOf(tools.drawing())));
    assertEquals(replacement, pid());
    assertEquals(List.of(replacement + " ae/tool/begin"), toolMessages(replacement));
  }

  private void crashAndAwaitReplacement() throws Exception {
    long before = engine.connectionGeneration();
    assertThrows(
        ExecutionException.class,
        () -> engine.request("test/crash", Map.of()).get(5, TimeUnit.SECONDS));
    EngineWaits.awaitReplacement(engine, before);
  }

  /// The replacement's process id. It reads in order, so its answer also means every message sent
  /// before it was read and logged.
  private long pid() throws Exception {
    return ((Number) engine.request("test/pid", Map.of()).get(5, TimeUnit.SECONDS)).longValue();
  }

  private List<String> toolMessages(long pid) throws Exception {
    return Files.readAllLines(log).stream()
        .filter(line -> line.startsWith(pid + " ae/tool/"))
        .toList();
  }

  private void awaitTools(Predicate<ToolSession> condition) throws Exception {
    var met = new CompletableFuture<Void>();
    edt(() -> {
      Runnable observe =
          () -> {
            if (condition.test(tools)) met.complete(null);
          };
      tools.onChange(observe);
      observe.run();
    });
    met.get(5, TimeUnit.SECONDS);
  }

  private static Map<String, Object> recorded(String kind, String method) throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    try (var lines = Files.lines(root.resolve("demo/serve/tool.jsonl"))) {
      return lines
          .map(line -> Json.object(Json.parse(line)))
          .filter(recording -> method.equals(recording.get(kind)))
          .findFirst()
          .orElseThrow();
    }
  }

  private static void edt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static <T> T onEdt(java.util.function.Supplier<T> read) throws Exception {
    var value = new java.util.concurrent.atomic.AtomicReference<T>();
    edt(() -> value.set(read.get()));
    return value.get();
  }
}
