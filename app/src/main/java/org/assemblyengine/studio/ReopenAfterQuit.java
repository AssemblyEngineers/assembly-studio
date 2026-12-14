package org.assemblyengine.studio;

import java.io.File;
import java.io.IOException;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;

/// Preserves a native reopen without letting a quitting instance recreate a window.
final class ReopenAfterQuit {
  private static final String BUNDLE_ID = "io.assemblyengine.studio.local";
  private static final String WAIT_AND_OPEN =
      """
      trap '' HUP
      while /bin/kill -0 "$1" 2>/dev/null; do
        /bin/sleep 0.1
      done
      exec "$2" -b "$3"
      """;

  private enum State {
    RUNNING,
    QUITTING,
    REOPEN_PENDING,
    EXITING,
    HANDED_OFF
  }

  private final Runnable startHelper;
  private State state = State.RUNNING;

  ReopenAfterQuit(Runnable startHelper) {
    this.startHelper = startHelper;
  }

  static ReopenAfterQuit forDesktop() {
    return new ReopenAfterQuit(() -> {
      if (!System.getProperty("os.name").startsWith("Mac")) return;
      long pid = ProcessHandle.current().pid();
      try {
        var helper = waitAndOpen(pid, "/usr/bin/open").start();
        StudioDiagnostics.record("reopen handed off by pid=" + pid + " helper=" + helper.pid());
      } catch (IOException failure) {
        StudioDiagnostics.record("reopen handoff failed for pid=" + pid + ": " + failure);
      }
    });
  }

  static ProcessBuilder waitAndOpen(long pid, String open) {
    // LaunchServices could address this same instance until its process has actually exited.
    return new ProcessBuilder(
            "/bin/sh", "-c", WAIT_AND_OPEN, "studio-reopen", "" + pid, open, BUNDLE_ID)
        .redirectInput(new File("/dev/null"))
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD);
  }

  synchronized boolean quitting() {
    return state != State.RUNNING;
  }

  synchronized void beginQuit() {
    state = State.QUITTING;
  }

  synchronized boolean cancelQuit() {
    boolean pending = state == State.REOPEN_PENDING;
    state = State.RUNNING;
    return pending;
  }

  synchronized boolean deferReopen() {
    if (state == State.RUNNING) return false;
    if (state == State.QUITTING) state = State.REOPEN_PENDING;
    else if (state == State.EXITING) handOff();
    return true;
  }

  synchronized void exiting() {
    if (state == State.REOPEN_PENDING) handOff();
    else if (state == State.QUITTING) state = State.EXITING;
  }

  private void handOff() {
    // The exit watchdog must not halt this process while the helper is being started.
    state = State.HANDED_OFF;
    startHelper.run();
  }
}
