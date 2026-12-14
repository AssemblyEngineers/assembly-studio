package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class LocalWriteUncertaintyTest {
  @Test
  void incompleteProcessOutcomesRetainEvidenceAndAdviseInspectionForEveryLocalWriter() {
    var evidence =
        new ProcessRunner.Evidence(OptionalInt.of(3), new byte[] {'o'}, new byte[] {'e'});
    List<ProcessRunner.Result> outcomes =
        List.of(
            new ProcessRunner.IoFailure(
                new IOException("read failed"), evidence, ProcessLifecycleFixtures.exited()),
            new ProcessRunner.LimitExceeded(evidence, ProcessLifecycleFixtures.exited()),
            new ProcessRunner.InvalidUtf8(
                new MalformedInputException(1), evidence, ProcessLifecycleFixtures.exited()),
            new ProcessRunner.Cancelled(evidence, ProcessLifecycleFixtures.exited()),
            new ProcessRunner.DrainTimeout(evidence, ProcessLifecycleFixtures.exited()));
    List<Function<ProcessRunner.Result, CommandReport>> writers =
        List.of(
            result -> PlanGeneration.report(result, "a", "b"),
            result -> RenderGeneration.report(result, "p-0123456789abcdef", "iso", "change"),
            result -> ReceiptNote.report(result, "p-0123456789abcdef"));
    for (var writer : writers) {
      for (var outcome : outcomes) {
        var report = writer.apply(outcome);
        assertTrue(report.summary().contains("may have been partially changed"), report.summary());
        assertTrue(report.summary().contains("before retrying"), report.summary());
        assertTrue(report.summary().contains("exit 3"), report.summary());
        assertEquals("o", report.stdout());
        assertEquals("e", report.stderr());
      }
      // Closing stdin can fail after start, so this result cannot prove no disk effects.
      var stdinFailure =
          writer.apply(
              new ProcessRunner.IoFailure(
                  new IOException("stdin failed"),
                  new ProcessRunner.Evidence(
                      OptionalInt.empty(), new byte[] {'o'}, new byte[] {'e'}),
                  ProcessLifecycleFixtures.unknown()));
      assertTrue(stdinFailure.summary().contains("The command may still be running"));
      assertFalse(stdinFailure.summary().contains("Startup failure"));
      assertTrue(stdinFailure.summary().contains("may have been partially changed"));
      assertTrue(stdinFailure.summary().contains("The main process may still be running"));
      assertEquals(ProcessLifecycleFixtures.unknown(), stdinFailure.lifecycle());
      assertEquals("o", stdinFailure.stdout());
      assertEquals("e", stdinFailure.stderr());
      var claimedCompletion =
          writer.apply(
              new ProcessRunner.Completed(
                  "untrusted terminal", "diagnostic", ProcessLifecycleFixtures.unknown()));
      assertTrue(claimedCompletion.summary().contains("The command may still be running"));
      assertTrue(claimedCompletion.summary().contains("may have been partially changed"));
      assertEquals("untrusted terminal", claimedCompletion.stdout());
      assertTrue(claimedCompletion.lifecycle().releaseBlocked());
    }
  }
}
