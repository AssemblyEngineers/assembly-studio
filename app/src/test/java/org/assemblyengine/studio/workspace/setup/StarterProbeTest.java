package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.ColumnProbeClient;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.ServeError;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(20)
final class StarterProbeTest {
  private static final String PROBE = "ae/scene/probeColumns";
  private static final String SNAPSHOT = "sha256:" + "a".repeat(64);
  private static final String REGISTRY = "sha256:" + "b".repeat(64);
  private static final String STONE = "minecraft:stone";
  private static final ColumnProbeClient.Column COLUMN =
      new ColumnProbeClient.Column(-3_000_000_004L, 9, 82, 87);
  private static final ColumnProbeClient.Query QUERY =
      new ColumnProbeClient.Query(SNAPSHOT, REGISTRY, List.of(COLUMN), List.of(STONE));

  @TempDir Path temporary;
  private Path site;
  private Path log;

  @BeforeEach
  void useSeparateSiteAndEngineDirectories() throws IOException {
    site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    log = temporary.resolve("engine/wire.jsonl");
  }

  @Test
  void readsOnlyFromTheSelectedServeConnectionAndRetiresIt() throws Exception {
    var engine = install("answer");
    var result = StarterProbe.local().read(engine, site, QUERY);
    assertEquals(SNAPSHOT, result.snapshot());
    assertEquals(REGISTRY, result.registry());
    assertEquals("minecraft:overworld", result.dimension());
    var column = result.columns().getFirst();
    assertEquals(COLUMN, column.column());
    assertEquals(ColumnProbeClient.Status.STURDY, column.status());
    assertEquals(new ColumnProbeClient.Hit(87, STONE), column.hit().orElseThrow());
    assertEquals(List.of(new ColumnProbeClient.Block(STONE, true)), result.blocks());

    var traffic = retiredTraffic();
    assertEquals(site.toString(), traffic.getFirst().get("cwd"));
    assertEquals("UTC", traffic.getFirst().get("tz"));
    assertEquals(site, Path.of(URI.create((String) params(traffic, "initialize").get("rootUri"))));
    assertEquals(
        Map.of(
            "snapshot",
            SNAPSHOT,
            "registry",
            REGISTRY,
            "columns",
            List.of(Map.of("x", COLUMN.x(), "z", 9L, "minY", 82L, "maxY", 87L)),
            "blockIds",
            List.of(STONE)),
        params(traffic, PROBE));
    assertEquals(
        List.of("initialize", "initialized", PROBE, "shutdown", "exit"),
        methods(traffic).stream().filter(method -> !method.equals("ae/elements")).toList());
    try (var contents = Files.list(site)) {
      assertTrue(contents.findAny().isEmpty());
    }
  }

  @Test
  void preservesTheOlderEngineRefusal() throws Exception {
    var engine = install("unsupported");
    var refusal =
        assertThrows(ServeError.class, () -> StarterProbe.local().read(engine, site, QUERY));
    assertEquals(-32601, assertInstanceOf(ServeRefusal.class, refusal.getCause()).code());
    assertTrue(methods(retiredTraffic()).contains("exit"));
  }

  @Test
  void rejectsAMismatchedReplyAndRetiresTheConnection() throws Exception {
    var engine = install("malformed");
    assertThrows(MalformedReply.class, () -> StarterProbe.local().read(engine, site, QUERY));
    assertTrue(methods(retiredTraffic()).contains("exit"));
  }

  @Test
  void rejectsInvalidInputWithoutSendingTheProbe() throws Exception {
    var engine = install("answer");
    var invalid = new ColumnProbeClient.Query("a", REGISTRY, List.of(COLUMN), List.of());
    var failure =
        assertThrows(IOException.class, () -> StarterProbe.local().read(engine, site, invalid));
    assertInstanceOf(IllegalArgumentException.class, failure.getCause());
    assertFalse(methods(retiredTraffic()).contains(PROBE));
  }

  @Test
  void launchFailureDoesNotWaitForTheHandshakeDeadline() {
    var absent = new Engine(temporary.resolve("missing-ae").toAbsolutePath());
    var failure =
        assertThrows(IOException.class, () -> StarterProbe.local().read(absent, site, QUERY));
    assertFalse(failure.getCause() instanceof TimeoutException);
    assertTrue(LiveLanguageServer.awaitClosed(Duration.ofSeconds(5)));
    assertFalse(Files.exists(log));
  }

  @Test
  void aCrashDoesNotReplayTheProbeOnAReplacementConnection() throws Exception {
    var engine = install("crash");
    var failure =
        assertThrows(IOException.class, () -> StarterProbe.local().read(engine, site, QUERY));
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure.getCause());
    assertEquals(1, methods(retiredTraffic()).stream().filter(PROBE::equals).count());
  }

  @ParameterizedTest
  @ValueSource(strings = {"initialize", PROBE})
  void interruptCancelsTheReadAndRetiresTheProcess(String phase) throws Exception {
    var engine = install("hold:" + phase);
    var task = new FutureTask<>(() -> readCancelled(engine));
    var worker = Thread.ofVirtual().start(task);
    try {
      awaitMethod(phase);
      worker.interrupt();
      assertTrue(task.get(5, TimeUnit.SECONDS));
    } finally {
      worker.interrupt();
      worker.join(Duration.ofSeconds(5));
    }
    var methods = methods(retiredTraffic());
    assertEquals(phase.equals(PROBE), methods.contains(PROBE));
  }

  @Test
  void anAlreadyInterruptedWorkerDoesNotStartAnEngine() throws Exception {
    var engine = install("answer");
    var task =
        new FutureTask<>(() -> {
          Thread.currentThread().interrupt();
          return readCancelled(engine);
        });
    Thread.ofVirtual().start(task);
    assertTrue(task.get(5, TimeUnit.SECONDS));
    assertFalse(Files.exists(log));
  }

  @Test
  void timesOutWhenTheEngineNeverInitializes() throws Exception {
    var engine = install("hold:initialize");
    var probe = StarterProbe.local(Duration.ofSeconds(3));
    var failure = assertThrows(IOException.class, () -> probe.read(engine, site, QUERY));
    assertInstanceOf(TimeoutException.class, failure.getCause());
    assertEquals(List.of("initialize"), methods(retiredTraffic()));
  }

  @Test
  void startupAndReplySpendOneDeadline() throws Exception {
    var engine = install("slow-both");
    var probe = StarterProbe.local(Duration.ofSeconds(3));
    var failure = assertThrows(IOException.class, () -> probe.read(engine, site, QUERY));
    assertInstanceOf(TimeoutException.class, failure.getCause());
    assertTrue(methods(retiredTraffic()).contains(PROBE));
  }

  @Test
  void timeoutAlsoEndsAnEngineThatIgnoresShutdown() throws Exception {
    var engine = install("ignore-shutdown");
    var probe = StarterProbe.local(Duration.ofSeconds(3));
    var failure = assertThrows(IOException.class, () -> probe.read(engine, site, QUERY));
    assertInstanceOf(TimeoutException.class, failure.getCause());
    var methods = methods(retiredTraffic());
    assertTrue(methods.containsAll(List.of(PROBE, "shutdown")));
    assertFalse(methods.contains("exit"));
  }

  @Test
  void eventThreadCannotStartTheProcess() throws Exception {
    var engine = install("answer");
    SwingUtilities.invokeAndWait(() ->
        assertThrows(
            IllegalStateException.class, () -> StarterProbe.local().read(engine, site, QUERY)));
    assertFalse(Files.exists(log));
  }

  private boolean readCancelled(Engine engine) {
    assertThrows(
        InterruptedIOException.class, () -> StarterProbe.local().read(engine, site, QUERY));
    return Thread.currentThread().isInterrupted();
  }

  private Engine install(String mode) throws IOException {
    var folder = Files.createDirectory(log.getParent());
    var executable = folder.resolve("ae");
    try (var fixture = getClass().getResourceAsStream("starter-probe-ae.py")) {
      Files.copy(fixture, executable);
    }
    assertTrue(executable.toFile().setExecutable(true));
    Files.writeString(folder.resolve("mode"), mode);
    return Engine.of(executable);
  }

  private List<Map<String, Object>> retiredTraffic() throws IOException {
    assertTrue(
        LiveLanguageServer.awaitClosed(Duration.ofSeconds(8)), "serve process still running");
    var traffic = Files.readAllLines(log).stream().map(Json::parse).map(Json::object).toList();
    for (var entry : traffic) {
      if (entry.get("pid") instanceof Long pid) {
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
      }
    }
    return traffic;
  }

  private void awaitMethod(String method) throws IOException, InterruptedException {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
    var wireMethod = "\"method\": \"" + method + "\"";
    while (System.nanoTime() < deadline) {
      if (Files.exists(log) && Files.readString(log).contains(wireMethod)) return;
      Thread.sleep(10);
    }
    throw new AssertionError("The fixture did not receive " + method);
  }

  private static List<String> methods(List<Map<String, Object>> traffic) {
    return traffic.stream()
        .map(entry -> entry.get("method"))
        .filter(String.class::isInstance)
        .map(String.class::cast)
        .toList();
  }

  private static Map<String, Object> params(List<Map<String, Object>> traffic, String method) {
    var message =
        traffic.stream()
            .filter(entry -> method.equals(entry.get("method")))
            .findFirst()
            .orElseThrow();
    return Json.object(message.get("params"));
  }
}
