package org.assemblyengine.studio;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.lifecycle.MacApp;

/// Preserves a native reopen without letting a quitting instance recreate a window.
final class ReopenAfterQuit {
  /// The app that `tools/macos-app/install.sh` installs for a checkout.
  private static final String LOCAL_BUNDLE_ID = "io.assemblyengine.studio.local";

  private static final String WAIT_AND_OPEN =
      """
      trap '' HUP
      while /bin/kill -0 "$1" 2>/dev/null; do
        /bin/sleep 0.1
      done
      shift
      exec "$@"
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
        var helper = waitAndOpen(pid, "/usr/bin/open", MacApp.current()).start();
        StudioDiagnostics.record("reopen handed off by pid=" + pid + " helper=" + helper.pid());
      } catch (IOException failure) {
        StudioDiagnostics.record("reopen handoff failed for pid=" + pid + ": " + failure);
      }
    });
  }

  /// @param app the downloaded app to open again, by its place since a Mac can hold several
  static ProcessBuilder waitAndOpen(long pid, String open, Optional<MacApp> app) {
    // LaunchServices could address this same instance until its process has actually exited.
    var command =
        new ArrayList<>(
            List.of("/bin/sh", "-c", WAIT_AND_OPEN, "studio-reopen", Long.toString(pid), open));
    if (app.isPresent()) command.add(app.get().bundle().toString());
    else command.addAll(List.of("-b", LOCAL_BUNDLE_ID));
    return new ProcessBuilder(command)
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
