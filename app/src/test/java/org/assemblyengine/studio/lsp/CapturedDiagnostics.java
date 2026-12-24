package org.assemblyengine.studio.lsp;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;

/// What Studio's diagnostics write to standard error from now until closed.
public final class CapturedDiagnostics implements AutoCloseable {
  private static final Duration WAIT = Duration.ofSeconds(10);

  private final PrintStream before = System.err;
  private final ByteArrayOutputStream written = new ByteArrayOutputStream();

  public CapturedDiagnostics() {
    System.setErr(new PrintStream(written, true, StandardCharsets.UTF_8));
    StudioDiagnostics.start();
  }

  /// Waits for an entry that holds `part`, which the diagnostics' own thread writes.
  public void await(String part) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (!written.toString(StandardCharsets.UTF_8).contains(part)) {
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "No diagnostics entry holds " + part + ": " + written.toString(StandardCharsets.UTF_8));
      Thread.sleep(10);
    }
  }

  @Override
  public void close() {
    System.setErr(before);
  }
}
