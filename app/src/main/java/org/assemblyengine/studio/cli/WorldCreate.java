package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.jspecify.annotations.Nullable;

/// One confirmed publication into a newly claimed, empty folder. A failed or interrupted process
/// cannot authorize cleanup of its output.
public final class WorldCreate {
  private static final Duration TIMEOUT = Duration.ofSeconds(15);
  private final ProcessRunner runner;
  private final Invocation invocation;
  private final String expected;
  private boolean terminationConfirmed = true;

  public WorldCreate(Engine engine, Path root, String world, Assembly assembly) {
    this(engine, root, world, assembly, new ProcessRunner(1_048_576));
  }

  public WorldCreate(
      Engine engine, Path root, String world, Assembly assembly, ProcessRunner runner) {
    this.runner = runner;
    WorldFormat.newDeclaration(world, assembly.name());
    invocation = new Invocation(engine.executable(), root, arguments(world, assembly), engine);
    expected = "{\"assembly\":\"" + assembly.name() + "\",\"world\":\"" + world + "\"}\n";
  }

  public static List<String> arguments(String world, Assembly assembly) {
    return List.of(
        "world",
        "create",
        world,
        "--assembly",
        assembly.name(),
        "--dimension",
        assembly.dimension(),
        "--min",
        corner(assembly.min()),
        "--max",
        corner(assembly.max()),
        "--json");
  }

  private static String corner(Point point) {
    return point.x() + "," + point.y() + "," + point.z();
  }

  Invocation invocation() {
    return invocation;
  }

  public void run(StreamingRunner.@Nullable Listener listener) throws IOException {
    var deadline = Thread.ofVirtual().start(this::cancelAfterTimeout);
    try {
      terminationConfirmed = false;
      var result = runner.create(this);
      // The wizard needs the original termination stage even when the process returned a reply.
      if (listener != null) SwingUtilities.invokeLater(() -> listener.finished(result));
      terminationConfirmed = result.lifecycle().terminationConfirmed();
      if (result.lifecycle().releaseBlocked())
        throw new IOException(
            "The creation command may still be running: " + invocation.directory());
      if (result instanceof ProcessRunner.Nonzero refused)
        throw new IOException(
            "ae world create --json failed (exit "
                + refused.exitCode()
                + "). "
                + refused.stdout()
                + refused.stderr());
      if (!(result instanceof ProcessRunner.Completed completed)
          || !completed.stderr().isEmpty()
          || !expected.equals(completed.stdout()))
        throw new IOException("ae world create --json did not confirm the requested world.");
    } finally {
      deadline.interrupt();
    }
  }

  public boolean terminationConfirmed() {
    return terminationConfirmed;
  }

  public void cancel() {
    runner.cancel();
  }

  private void cancelAfterTimeout() {
    try {
      Thread.sleep(TIMEOUT);
      cancel();
    } catch (InterruptedException done) {
      Thread.currentThread().interrupt();
    }
  }
}
