package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/// Observes the processes launched by one test connection, including any replacement launches.
public final class ServeProcessTree {
  private static final Duration STOP_TIMEOUT = Duration.ofSeconds(15);
  private static final Duration POLL_INTERVAL = Duration.ofMillis(100);

  private final Set<ProcessHandle> servers = ConcurrentHashMap.newKeySet();
  private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();

  /// The world session owns its launcher. Record each serve PID before exec so the test can follow
  /// the actual process tree independently, including children that outlive their parent.
  public LanguageServerSession connectWorld(Path executable, Path world, Path scratch)
      throws IOException {
    var launcher = scratch.resolve("ae");
    var pids = scratch.resolve("serve-pids");
    Files.writeString(
        launcher,
        """
        #!/bin/sh
        export AE_LOG=off
        if [ "$1" = serve ]; then echo "$$" >> %s || exit 1; fi
        exec %s "$@"
        """
            .formatted(quoted(pids), quoted(executable)));
    if (!launcher.toFile().setExecutable(true)) throw new IOException("Cannot run " + launcher);
    var session = WorldServeFixture.connect(launcher, world);
    session.onChange(() -> observeWorldProcesses(pids));
    return session;
  }

  private static String quoted(Path path) {
    return "'" + path.toAbsolutePath().toString().replace("'", "'\\''") + "'";
  }

  private void observeWorldProcesses(Path pids) {
    if (!Files.exists(pids)) return;
    try {
      for (var pid : Files.readAllLines(pids))
        ProcessHandle.of(Long.parseLong(pid)).ifPresent(servers::add);
      observeDescendants();
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  public LiveLanguageServer connect(Path executable, Path site) {
    return new LiveLanguageServer(
        List.of(executable.toString(), "serve"),
        site,
        null,
        null,
        Clock.systemUTC(),
        this::start,
        null);
  }

  Process start(ProcessBuilder builder) throws IOException {
    var process = builder.start();
    servers.add(process.toHandle());
    return process;
  }

  /// Call before initiating shutdown. The saved handles remain usable after a parent exits and its
  /// descendants can no longer be found through it. Returns whether a descendant is alive.
  public boolean observeDescendants() {
    for (var process : observedProcesses().filter(ProcessHandle::isAlive).toList()) {
      try (var children = process.descendants()) {
        children.forEach(descendants::add);
      }
    }
    return descendants.stream().anyMatch(ProcessHandle::isAlive);
  }

  public void assertStopped() throws InterruptedException {
    assertFalse(servers.isEmpty(), "No ae serve process was launched");
    long deadline = System.nanoTime() + STOP_TIMEOUT.toNanos();
    while (true) {
      observeDescendants();
      var running = observedProcesses().filter(ProcessHandle::isAlive).sorted().toList();
      if (running.isEmpty()) return;
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) {
        fail(
            "ae serve process tree still running after "
                + STOP_TIMEOUT.toSeconds()
                + " seconds (server PIDs "
                + servers.stream().map(ProcessHandle::pid).sorted().toList()
                + "): "
                + running.stream().map(ServeProcessTree::describe).toList());
      }
      TimeUnit.NANOSECONDS.sleep(Math.min(remaining, POLL_INTERVAL.toNanos()));
    }
  }

  private Stream<ProcessHandle> observedProcesses() {
    return Stream.concat(servers.stream(), descendants.stream());
  }

  private static String describe(ProcessHandle process) {
    return "pid "
        + process.pid()
        + " ("
        + process.info().command().orElse("command unavailable")
        + ")";
  }
}
