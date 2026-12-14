package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs an installed Engine in a copy of the demo site.
class RealServeRuntimeTest {
  private static final Path RUNTIME = TestEngine.runtime();
  private static final Path AE = RUNTIME.resolve("ae");
  private static final List<String> NAMESPACES = List.of("job", "scene", "tool", "workspace");
  @TempDir Path temp;

  private Path site() throws IOException {
    return site("neotrains-east");
  }

  private Path site(String name) throws IOException {
    assumeTrue(Files.isExecutable(AE), "runtime candidate not present at " + AE);
    var root = Path.of(System.getProperty("studio.root", "."));
    var source = root.resolve("demo/sites/neotrains-east");
    var copy = temp.resolve(name);
    try (Stream<Path> files = Files.walk(source)) {
      for (Path file : (Iterable<Path>) files::iterator) {
        var target = copy.resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    return copy;
  }

  /// Capture this session's descendants before their parent can exit. An unrelated open site can
  /// legitimately have processes from the same installed runtime.
  private static final class ServeProcesses implements LiveLanguageServer.ProcessStarter {
    private final Set<ProcessHandle> seen = ConcurrentHashMap.newKeySet();

    @Override
    public Process start(ProcessBuilder builder) throws IOException {
      var process = builder.start();
      seen.add(process.toHandle());
      return process;
    }

    LiveLanguageServer connect(Path site) {
      return new LiveLanguageServer(
          List.of(AE.toString(), "serve"), site, null, null, Clock.systemUTC(), this, null);
    }

    boolean observeChildren() {
      for (var process : List.copyOf(seen)) process.descendants().forEach(seen::add);
      return seen.size() > 1;
    }

    void assertStopped() throws InterruptedException {
      assertFalse(seen.isEmpty(), "No process was launched");
      long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
      List<ProcessHandle> left;
      do {
        observeChildren();
        left = seen.stream().filter(ProcessHandle::isAlive).toList();
        if (left.isEmpty()) return;
        Thread.sleep(100);
      } while (System.nanoTime() < deadline);
      fail("Runtime processes still running: " + left);
    }
  }

  @Test
  void aServeProcessStartsChoosesContextPublishesStatusAndEndsCleanly() throws Exception {
    var site = site();
    var processes = new ServeProcesses();
    var process =
        processes.start(new ProcessBuilder(AE.toString(), "serve").directory(site.toFile()));
    var in = new BufferedInputStream(process.getInputStream());
    var out = process.getOutputStream();
    try {
      send(out, request(1, "initialize", initializeParams(site)));
      var init = reply(in, 1);
      var capabilities = obj(obj(init.get("result")).get("capabilities"));
      var ae = obj(obj(capabilities.get("experimental")).get("ae"));
      assertEquals(NAMESPACES, obj(ae.get("serve")).get("namespaces"));
      assertEquals("utf-16", capabilities.get("positionEncoding"));
      send(out, notification("initialized", Map.of()));

      var empty = reply(in, send(out, request(2, "ae/context", null)));
      assertEquals(0L, obj(empty.get("result")).get("generation"));
      assertNull(obj(empty.get("result")).get("snapshot"));

      // The demo site holds plans and receipts but no stored snapshot or registry dump, so the
      // store has nothing to select. The choices that need no stored file are still the contract's:
      // clearing is accepted without a new generation, and a selector that names nothing is
      // refused.
      assertFalse(Files.exists(site.resolve(".ae/snapshots")));
      var cleared =
          reply(in, send(out, request(3, "ae/setContext", nulls("snapshot", "registry"))));
      assertEquals(0L, obj(cleared.get("result")).get("generation"));
      var rejected =
          reply(in, send(out, request(4, "ae/setContext", Map.of("snapshot", "abcdef"))));
      var error = obj(rejected.get("error"));
      assertEquals(-32803L, error.get("code"));
      assertEquals("Context rejected", error.get("message"));

      var text = Files.readString(site.resolve("site.ae"));
      send(
          out,
          notification(
              "textDocument/didOpen",
              Map.of(
                  "textDocument",
                  Map.of(
                      "uri",
                      site.resolve("site.ae").toUri().toString(),
                      "languageId",
                      "ae",
                      "version",
                      1,
                      "text",
                      text))));
      var status = awaitNotification(in, "ae/status");
      assertInstanceOf(List.class, obj(status.get("params")).get("checks"));

      processes.observeChildren();
      send(out, request(5, "shutdown", null));
      assertNull(reply(in, 5).get("result"));
      send(out, notification("exit", null));
      assertTrue(process.waitFor(30, TimeUnit.SECONDS), "ae serve did not end after exit");
      assertEquals(0, process.exitValue());
    } finally {
      process.destroyForcibly();
    }
    processes.assertStopped();
  }

  @Test
  void theLiveServerConnectsToServeAndCloseLeavesNothingRunning() throws Exception {
    var site = site();
    var processes = new ServeProcesses();
    var adjacent = new ServeProcesses();
    try (var neighbor = adjacent.connect(site("neighbor"))) {
      awaitTrue(() -> neighbor.state() != LanguageServer.State.RELOADING);
      try (var server = processes.connect(site)) {
        server.openDocument(Path.of("site.ae"), Files.readString(site.resolve("site.ae")));
        awaitTrue(() -> server.state() != LanguageServer.State.RELOADING);
        assertEquals(NAMESPACES, server.serveNamespaces());
        awaitTrue(() -> server.status().isPresent());
        assertTrue(server.status().orElseThrow().compile() >= 1);

        var refused =
            assertThrows(
                ExecutionException.class,
                () ->
                    server
                        .setContext(
                            LanguageContext.Change.select("abcdef"), LanguageContext.Change.KEEP)
                        .get(60, TimeUnit.SECONDS));
        var refusal = assertInstanceOf(ServeRefusal.class, refused.getCause());
        assertEquals("Context rejected", refusal.getMessage());
        assertTrue(server.context().isEmpty());
        assertNotEquals(LanguageServer.State.STOPPED, server.state());
        processes.observeChildren();
      }
      processes.assertStopped();
      assertNotEquals(LanguageServer.State.STOPPED, neighbor.state());
      adjacent.observeChildren();
    }
    adjacent.assertStopped();
  }

  @Test
  void aForcedStopEndsTheCompileProcessAndWorkerToo() throws Exception {
    var site = site();
    var processes = new ServeProcesses();
    try (var server = processes.connect(site)) {
      awaitTrue(() -> server.state() != LanguageServer.State.RELOADING);
      awaitTrue(processes::observeChildren);
      // A buffer Studio cannot encode stops the service by force, not through shutdown and exit.
      server.openDocument(Path.of("site.ae"), "x");
      server.changeDocument(Path.of("site.ae"), String.valueOf((char) 0xd800));
      awaitTrue(() -> server.state() == LanguageServer.State.STOPPED);
      processes.assertStopped();
    }
  }

  private static void awaitTrue(java.util.function.BooleanSupplier condition) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(90),
        () -> {
          while (!condition.getAsBoolean()) Thread.sleep(50);
        });
  }

  private static Map<String, Object> initializeParams(Path site) {
    var params = new LinkedHashMap<String, Object>();
    params.put("processId", ProcessHandle.current().pid());
    params.put("rootUri", site.toUri().toString());
    params.put(
        "capabilities",
        Map.of(
            "general",
            Map.of("positionEncodings", List.of("utf-16")),
            "experimental",
            Map.of("ae", Map.of("status", true))));
    return params;
  }

  private static Map<String, Object> nulls(String... names) {
    var map = new LinkedHashMap<String, Object>();
    for (String name : names) map.put(name, null);
    return map;
  }

  private static Map<String, Object> request(long id, String method, Object params) {
    var message = new LinkedHashMap<String, Object>();
    message.put("jsonrpc", "2.0");
    message.put("id", id);
    message.put("method", method);
    if (params != null) message.put("params", params);
    return message;
  }

  private static Map<String, Object> notification(String method, Object params) {
    var message = new LinkedHashMap<String, Object>();
    message.put("jsonrpc", "2.0");
    message.put("method", method);
    if (params != null) message.put("params", params);
    return message;
  }

  /// Writes one framed message and returns the id it carried, or 0 for a notification.
  private static long send(java.io.OutputStream out, Map<String, Object> message)
      throws IOException {
    byte[] body = Json.encode(message).getBytes(StandardCharsets.UTF_8);
    out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    out.write(body);
    out.flush();
    return message.get("id") instanceof Long id ? id : 0;
  }

  /// Reads until the response to `id`, which comes with a bound on how long Studio will wait.
  private static Map<String, Object> reply(BufferedInputStream in, long id) throws Exception {
    return assertTimeoutPreemptively(
        Duration.ofSeconds(90),
        () -> {
          var skipped = new ArrayList<String>();
          while (true) {
            var message = LspFrames.read(in);
            if (message.containsKey("method")) {
              skipped.add(String.valueOf(message.get("method")));
              continue;
            }
            if (Long.valueOf(id).equals(message.get("id"))) return message;
          }
        });
  }

  private static Map<String, Object> awaitNotification(BufferedInputStream in, String method)
      throws Exception {
    return assertTimeoutPreemptively(
        Duration.ofSeconds(90),
        () -> {
          while (true) {
            var message = LspFrames.read(in);
            if (method.equals(message.get("method")) && !message.containsKey("id")) return message;
          }
        });
  }

  private static Map<String, Object> obj(Object value) {
    return org.assemblyengine.studio.json.Json.object(value);
  }
}
