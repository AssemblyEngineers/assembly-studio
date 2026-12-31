package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldLaunchTest {
  private static final String FORMAT = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
  private static final String ENGINE =
      "\"engine\":{\"features\":[],\"read\":[2],\"write\":[2]},\"features\":[]";
  private static final String WORLD =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],\
      """
          + ENGINE
          + """
          ,"kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
          """;
  private static final String INVALID =
      "{\"assemblies\":[],"
          + ENGINE
          + """
          ,"kind":"invalid","operation":null,"path":".ae-world/format.json","reason":"Bad declaration.","settlement":null,"world":null}
          """;
  private static final String INSPECT = "world inspect --json";

  @TempDir Path temp;
  private Path root;
  private Path assembly;
  private Path declaration;
  private Path reply;
  private Path log;
  private Engine engine;
  private WorldInspection.World expected;
  private final LanguageServerSession session = new LanguageServerSession();

  @BeforeEach
  void createWorld() throws IOException {
    root = Files.createDirectory(temp.toRealPath().resolve("hall"));
    assembly = Files.createDirectory(root.resolve("bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        assembly.resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,-1,0] max = [15,15,15] } }");
    declaration =
        Files.writeString(
            Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"), FORMAT);
    reply = Files.writeString(root.resolve("reply"), WORLD);
    log = root.resolve("log");
    expected =
        assertInstanceOf(
            WorldInspection.World.class,
            WorldInspection.read(assembly, WORLD.getBytes(StandardCharsets.UTF_8)));
    var executable =
        Files.writeString(
            temp.resolve("ae"),
            """
            #!/usr/bin/env python3
            import sys,os,json
            from pathlib import Path
            assert os.environ['LC_ALL']=='C'
            with open('log','a') as log: log.write(' '.join(sys.argv[1:])+'\\n')
            if sys.argv[1:] == ['world','inspect','--json']:
              sys.stdout.buffer.write(Path('reply').read_bytes())
              if Path('warning').exists(): print('warning',file=sys.stderr)
              if Path('missing').exists(): sys.exit(2)
              sys.exit(0)
            assert sys.argv[1:] == ['serve']
            def send(i, **reply):
              data = json.dumps(dict(jsonrpc='2.0',id=i,**reply)).encode()
              sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(data)).encode()+data)
              sys.stdout.buffer.flush()
            while True:
              headers = {}
              while True:
                line = sys.stdin.buffer.readline()
                if not line: sys.exit(0)
                if line == b'\\r\\n': break
                key,value = line.decode().split(':',1)
                headers[key.lower()] = value.strip()
              message = json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
              method,i = message['method'],message.get('id')
              if method == 'initialize':
                Path('init').write_text(json.dumps(message['params']))
                if Path('reject').exists():
                  send(i,error={'code':-32602,'message':'World identity mismatch.'})
                else:
                  send(i,result={'capabilities':{'positionEncoding':'utf-16'}})
              elif method == 'workspace/didChangeWatchedFiles':
                Path('watched').write_text(json.dumps(message['params']['changes']))
              elif method in ('ae/job/start','ae/job/discard'): send(i,result=method)
              elif method == 'shutdown': send(i,result=None)
              elif method == 'test/stop': sys.exit(1)
              elif method == 'exit': sys.exit(0)
            """);
    assertTrue(executable.toFile().setExecutable(true));
    engine = new Engine(executable);
  }

  @AfterEach
  void close() {
    session.close();
    assertTrue(LiveLanguageServer.awaitClosed(Duration.ofSeconds(6)));
  }

  private List<String> argv() {
    return List.of(engine.executable().toString(), "serve");
  }

  private void connect(Path selected) {
    session.connectWorld(argv(), selected, engine.environment(), expected, WorldInspect::new);
    awaitLaunch();
  }

  private void awaitLaunch() {
    assertTimeoutPreemptively(
        Duration.ofSeconds(8),
        () -> {
          while (session.state() == LanguageServer.State.RELOADING) Thread.sleep(10);
        });
  }

  private String refused() {
    assertEquals(LanguageServer.State.STOPPED, session.state());
    assertTrue(session.world().isEmpty());
    assertTrue(session.connection().isEmpty());
    return session.refusal().orElseThrow().message();
  }

  @Test
  void rescanReportsBothWorldHeadersAndTheLock() throws Exception {
    connect(assembly);
    session.watchedFilesChanged();
    session.request("ae/job/start", Map.of()).get(3, TimeUnit.SECONDS);
    var changes = Json.array(Json.read(root.resolve("watched")));
    assertEquals(
        List.of("world.lock", "world.ae", "bay/assembly.ae"),
        changes.stream()
            .map(change -> {
              var uri = (String) Json.object(change).get("uri");
              return root.relativize(Path.of(java.net.URI.create(uri))).toString();
            })
            .toList());
  }

  @Test
  void anAssemblySelectionInspectsAtTheRootAndRestartsWithFreshSettlement() throws Exception {
    Files.writeString(
        reply,
        WORLD
            .replace("\"operation\":null", "\"operation\":\"index\"")
            .replace("\"path\":\"world.ae\"", "\"path\":\".ae-world/ownership/pending.json\"")
            .replace("\"settlement\":null", "\"settlement\":\"ae world settle\""));
    connect(assembly);
    assertEquals(LanguageServer.State.READY, session.state());
    assertEquals(root, session.connection().orElseThrow().site());
    assertEquals("ae world settle", session.world().orElseThrow().pending().settlement());
    assertEquals(List.of(INSPECT, "serve"), Files.readAllLines(log));
    var init = Json.object(Json.read(root.resolve("init")));
    assertEquals(root.toUri().toString(), init.get("rootUri"));
    assertEquals(
        Map.of(
            "worldFormat",
            2L,
            "world",
            "hall",
            "assembly",
            "bay",
            "serve",
            Map.of("compileLimit", 120L)),
        Json.object(init.get("initializationOptions")).get("ae"));
    session.openDocument(Path.of("bay/door.ae"), "door");
    assertEquals(
        "ae/job/start", session.request("ae/job/start", Map.of()).get(3, TimeUnit.SECONDS));
    Files.writeString(reply, WORLD);
    session.restart();
    awaitLaunch();
    assertEquals(LanguageServer.State.READY, session.state());
    assertNull(session.world().orElseThrow().pending());
    assertEquals(List.of(INSPECT, "serve", INSPECT, "serve"), Files.readAllLines(log));
  }

  @Test
  void changingTheIdentityBetweenLaunchesNeverReopensTheOldDocuments() throws Exception {
    connect(root);
    assertTrue(session.world().isPresent());
    Files.writeString(declaration, FORMAT.replace("hall", "other"));
    Files.writeString(root.resolve("world.ae"), "world other { format = 2 language = 1 }");
    Files.writeString(reply, WORLD.replace("hall", "other"));
    for (var method : List.of("ae/job/start", "ae/job/discard")) {
      var blocked =
          assertThrows(
              ExecutionException.class,
              () -> session.request(method, Map.of()).get(3, TimeUnit.SECONDS));
      assertInstanceOf(IOException.class, blocked.getCause());
    }
    session.restart();
    awaitLaunch();
    assertTrue(refused().contains("changed"));
    assertEquals(List.of(INSPECT, "serve", INSPECT), Files.readAllLines(log));
    connect(root);
    assertTrue(refused().contains("changed"));
    assertEquals(List.of(INSPECT, "serve", INSPECT, INSPECT), Files.readAllLines(log));
  }

  @Test
  void aCrashCannotRestartIntoAnUninspectedWorld() throws Exception {
    connect(root);
    assertTrue(session.world().isPresent());
    long generation = session.connectionGeneration();
    Files.writeString(reply, INVALID);
    session.request("test/stop", Map.of());
    assertTimeoutPreemptively(
        Duration.ofSeconds(8),
        () -> {
          while (session.connectionGeneration() == generation) Thread.sleep(10);
        });
    awaitLaunch();
    assertTrue(refused().contains("Bad declaration."));
    assertEquals(List.of(INSPECT, "serve", INSPECT), Files.readAllLines(log));
  }

  @Test
  void malformedOrMissingInspectionNeverStartsServe() throws Exception {
    for (var bad : List.of("", "{}", WORLD + WORLD, WORLD.replace("[2]", "[1]"))) {
      Files.writeString(reply, bad);
      connect(root);
      assertTrue(refused().contains("world format 2"));
    }
    Files.writeString(reply, WORLD);
    for (var flag : List.of("warning", "missing")) {
      Files.createFile(root.resolve(flag));
      connect(root);
      assertTrue(refused().contains("world format 2"));
      Files.delete(root.resolve(flag));
    }
    assertEquals(java.util.Collections.nCopies(6, INSPECT), Files.readAllLines(log));
  }

  @Test
  void closedWorldsReportTheReasonAndNeverStartServe() throws Exception {
    Files.writeString(reply, INVALID);
    connect(root);
    assertTrue(refused().contains("Bad declaration."));
    Files.writeString(declaration, FORMAT.replace(":2", ":3"));
    connect(root);
    assertTrue(refused().contains(NewerWorld.TITLE));
    Files.createFile(root.resolve(".ae-conversion"));
    Files.writeString(
        reply,
        INVALID
            .replace("invalid", "interrupted")
            .replace(".ae-world/format.json", ".ae-conversion")
            .replace("\"operation\":null", "\"operation\":\"undo\"")
            .replace("\"settlement\":null", "\"settlement\":\"ae world recover\""));
    connect(root);
    assertTrue(refused().contains("ae world recover"));
    assertEquals(List.of(INSPECT, INSPECT, INSPECT), Files.readAllLines(log));
  }

  @Test
  void inspectionAndServeCannotResolveDifferentExecutables() throws Exception {
    var other = Files.createDirectory(temp.resolve("other"));
    var second = Files.writeString(other.resolve("ae"), "#!/bin/sh\ntouch second-started\n");
    assertTrue(second.toFile().setExecutable(true));
    var alias =
        Files.createSymbolicLink(
            temp.resolve("alias"), Files.createDirectory(other.resolve("child")));
    var ambiguous = alias.resolve("../ae");
    assertEquals(engine.executable(), ambiguous.normalize());
    assertTrue(Files.isSameFile(second, ambiguous));
    session.connectWorld(
        List.of(ambiguous.toString(), "serve"),
        root,
        engine.environment(),
        expected,
        WorldInspect::new);
    awaitLaunch();
    assertTrue(refused().contains("normalized absolute Engine path"));
    assertFalse(Files.exists(log));
    assertFalse(Files.exists(root.resolve("second-started")));
  }

  @Test
  void aRejectedHandshakePublishesNoWorldAndDoesNotRetry() throws Exception {
    Files.createFile(root.resolve("reject"));
    connect(root);
    assertEquals("World identity mismatch.", refused());
    assertEquals(List.of(INSPECT, "serve"), Files.readAllLines(log));
  }

  @Test
  void onlyTheDedicatedInspectionCanReadAnUnopenedWorld() throws Exception {
    var command =
        new Invocation(engine.executable(), root, List.of("world", "inspect", "--json"), engine);
    var refused =
        assertInstanceOf(ProcessRunner.StartupFailure.class, new ProcessRunner(1024).run(command));
    assertInstanceOf(NewerWorld.Refused.class, refused.cause());
    session.connect(argv(), assembly, engine.environment());
    awaitLaunch();
    assertEquals(NewerWorld.SENTENCE, refused());
    assertFalse(Files.exists(log));
    var inspected =
        assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(engine, assembly));
    assertTrue(expected.sameScope(inspected));
    assertEquals(List.of(INSPECT), Files.readAllLines(log));
  }

  @Test
  void aLegacySiteWithOrdinaryDesignNamesNeedsNoInspection() throws Exception {
    Files.delete(declaration);
    Files.delete(root.resolve(".ae-world"));
    Files.writeString(root.resolve("site.ae"), "site hall {}");
    Files.writeString(root.resolve("assembly.ae"), "design one {}");
    session.connect(argv(), root, engine.environment());
    awaitLaunch();
    assertEquals(LanguageServer.State.READY, session.state());
    assertTrue(session.world().isEmpty());
    assertEquals(List.of("serve"), Files.readAllLines(log));
    var init = Json.object(Json.read(root.resolve("init")));
    assertEquals(
        Map.of("serve", Map.of("compileLimit", 120L)),
        Json.object(init.get("initializationOptions")).get("ae"));
  }
}
