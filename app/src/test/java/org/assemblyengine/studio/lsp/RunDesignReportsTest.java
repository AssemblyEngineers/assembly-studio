package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ManualEngineTimer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The engine answers a solve of one element from the compile it holds, so as a run starts it is
/// told of the design files and kits it may not have as they are, and of no other.
class RunDesignReportsTest {
  private static final Duration WAIT = Duration.ofSeconds(10);

  @TempDir Path directory;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private final List<ControlledServe> started = new CopyOnWriteArrayList<>();
  private Path site;
  private Path kit;
  private Path panels;
  private LiveLanguageServer server;
  private ControlledServe serve;
  private int marks;

  @BeforeEach
  void start() throws Exception {
    site = directory.toRealPath();
    kit = Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit");
    Files.writeString(kit, "# first\n");
    panels = Files.writeString(site.resolve("panels.ae"), "# first\n");
    server =
        new LiveLanguageServer(
            List.of("ae", "serve"),
            site,
            null,
            null,
            Clock.systemUTC(),
            builder -> {
              var process = new ControlledServe();
              started.add(process);
              launched.add(process);
              return process;
            },
            (slow, expired) -> () -> {},
            new ManualEngineTimer().timers().get(),
            new SavedDocumentWrites());
    connect();
  }

  @AfterEach
  void endEveryProcess() {
    if (server != null) server.close();
    for (var process : started) process.exit(0);
  }

  private void connect() throws Exception {
    serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    serve.initialize();
    EngineWaits.awaitReady(server);
    // The new watch asks for a fresh read of the site, which is not one of the reports below.
    server.watchedBatchProcessedForTest((observed, forwarded) -> {}).get(10, TimeUnit.SECONDS);
    told();
  }

  /// What the engine was sent of changed files since the last call, by site path, with the kind of
  /// each change. A report of a file of the test's own marks the end.
  private Map<String, Integer> told() throws Exception {
    var mark = "mark" + ++marks + ".txt";
    Files.writeString(site.resolve(mark), "");
    server.filesWritten(List.of(Path.of(mark)));
    var named = new TreeMap<String, Integer>();
    while (true) {
      var params = (Map<?, ?>) serve.next("workspace/didChangeWatchedFiles").get("params");
      var marked = false;
      for (var entry : (List<?>) params.get("changes")) {
        var change = (Map<?, ?>) entry;
        var file = site.relativize(Path.of(URI.create((String) change.get("uri")))).toString();
        marked |= file.equals(mark);
        if (file.endsWith(".ae") || file.endsWith(".aekit"))
          named.put(file, ((Number) change.get("type")).intValue());
      }
      if (marked) return named;
    }
  }

  private Set<String> run() throws Exception {
    return Set.copyOf(server.dateDesigns().get(10, TimeUnit.SECONDS));
  }

  @Test
  void aRunReportsNothingThatTheEngineReadAsItConnected() throws Exception {
    assertEquals(Set.of(), run());
    assertEquals(Map.of(), told());
  }

  @Test
  void aRunReportsWhatChangedSinceAndOnce() throws Exception {
    Files.writeString(kit, "# saved elsewhere\n");

    assertEquals(Set.of("data/kits/wall.aekit"), run());

    // Sent before the run's start was answered, so ahead of any request made after that.
    assertEquals(Map.of("data/kits/wall.aekit", 2), told());
    assertEquals(Set.of(), run());
    assertEquals(Map.of(), told());
  }

  @Test
  void aRunReportsANewFileAndAGoneOne() throws Exception {
    Files.writeString(site.resolve("extra.ae"), "# new\n");
    Files.delete(panels);

    assertEquals(Set.of("extra.ae", "panels.ae"), run());

    // Before anything else is made in the folder, which the date of a removal rests on.
    assertFalse(server.savedDocumentWrites().writtenAt(panels).isEmpty(), "the removal is dated");
    assertEquals(Map.of("extra.ae", 2, "panels.ae", 3), told());
    assertEquals(Set.of(), run());
  }

  @Test
  void theFilesOfARemovedFolderAreReportedOnce() throws Exception {
    Files.delete(kit);
    Files.delete(kit.getParent());

    assertEquals(Set.of("data/kits/wall.aekit"), run());
    assertEquals(Set.of(), run());
  }

  @Test
  void aRestartedEngineIsToldOfNothingItReadAsItConnected() throws Exception {
    Files.writeString(kit, "# saved while the first engine ran\n");

    server.restart();
    connect();

    assertEquals(Set.of(), run());
    assertEquals(Map.of(), told());
  }

  @Test
  void aSaveOfStudiosIsNotReportedAgain() throws Exception {
    server.openDocument(panels, "# first\n");
    try (var recording = server.savedDocumentWrites().beginWrite(panels)) {
      Files.writeString(panels, "# saved in Studio\n");
      recording.saved("# saved in Studio\n");
    }
    server.publishDocumentSave(panels, "# saved in Studio\n");

    assertEquals(Set.of(), run());
  }

  // Run starts from the event thread, and the walk takes as long as the site is large. The report
  // needs the server's lock, so a walk on the calling thread would be over when the call returns.
  @Test
  void theSiteIsWalkedOffTheCallingThread() throws Exception {
    CompletableFuture<List<String>> dated;
    synchronized (server) {
      dated = server.dateDesigns();
      assertFalse(dated.isDone());
    }
    dated.get(10, TimeUnit.SECONDS);
  }
}
