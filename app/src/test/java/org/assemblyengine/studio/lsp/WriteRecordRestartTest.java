package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ManualEngineTimer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A new engine connection reads the whole site afresh, so nothing Studio recorded for an earlier
/// one may stand for what the new one knows. Otherwise a file that changed while no connection took
/// changes, and later changed back, would be dropped as Studio's own write.
class WriteRecordRestartTest {
  private static final Duration WAIT = Duration.ofSeconds(10);

  @TempDir Path directory;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private final List<ControlledServe> started = new CopyOnWriteArrayList<>();
  private LiveLanguageServer server;

  @AfterEach
  void endEveryProcess() {
    if (server != null) server.close();
    for (var process : started) process.exit(0);
  }

  @Test
  void aRestartForgetsTheWritesStudioRecorded() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# written\n");
    var writes = new SavedDocumentWrites();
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
            writes);
    launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS).initialize();
    EngineWaits.awaitReady(server);

    server.filesWritten(List.of(Path.of("notes.ae")));
    assertTrue(SiteWatchTestSupport.isOwnWrite(writes, site, notes), "the write is recorded");

    server.restart();
    assertFalse(
        SiteWatchTestSupport.isOwnWrite(writes, site, notes),
        "the next connection's view of the file is not Studio's record");
  }
}
