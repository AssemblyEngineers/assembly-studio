package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StreamedTerminationTest {
  @Test
  void terminalOutputCannotEstablishAnOutcomeWhileAChildIsHeld(@TempDir Path site)
      throws Exception {
    try (var process = new LateProcess(HeldSnapshotLauncher.OUTPUT)) {
      var runner = new StreamingRunner(process.runner(), SwingUtilities::invokeLater);
      var invocation = new Invocation(Path.of("/bin/sh"), site, List.of());
      var report = new CompletableFuture<ProcessRunner.Result>();
      var listener =
          new StreamingRunner.Listener() {
            @Override
            public void event(StreamingRunner.Event event) {}

            @Override
            public void finished(ProcessRunner.Result result) {
              report.complete(result);
            }
          };

      var outcome =
          Streamed.run(runner, invocation, listener, (out, exit) -> fail("parsed output"));

      var completed =
          assertInstanceOf(ProcessRunner.Completed.class, report.get(5, TimeUnit.SECONDS));
      assertInstanceOf(
          FetchSnapshotEvents.Stored.class,
          FetchSnapshotEvents.parse(completed.stdout(), 0, "main", true));
      assertTrue(completed.lifecycle().releaseBlocked());
      process.exitFirst();
      process.exitLast();
      completed
          .lifecycle()
          .terminationConfirmation()
          .orElseThrow()
          .toCompletableFuture()
          .get(5, TimeUnit.SECONDS);
      assertTrue(completed.lifecycle().terminationConfirmed());
      assertTrue(completed.lifecycle().releaseBlocked());
      assertEquals(EngineOutcome.NotRun.terminationUnconfirmed(), outcome);
    }
  }
}
