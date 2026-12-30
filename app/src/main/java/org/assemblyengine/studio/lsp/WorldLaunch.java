package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.lsp.LanguageServerSession.Inspection;
import org.jspecify.annotations.Nullable;

/// A session is bound to its original selection. Every generation asks the same executable to
/// inspect it afresh, including after an unexpected process exit.
record WorldLaunch(
    Path selected, WorldInspection.World expected, Supplier<Inspection> inspections) {
  WorldInspection.Read inspect(
      ServeTransport target, List<String> argv, @Nullable Map<String, String> environment)
      throws IOException {
    // Invocation normalizes the inspection path. A symlink followed by .. could otherwise make
    // the original serve command run a different executable.
    var executable = Path.of(argv.getFirst());
    if (argv.size() != 2
        || !"serve".equals(argv.get(1))
        || !executable.isAbsolute()
        || !executable.normalize().toString().equals(argv.getFirst()))
      throw new Closed("Expected a normalized absolute Engine path followed by serve.", false);
    var command = inspections.get();
    target.inspecting(command);
    try {
      if (target.closing()) throw new IOException("The connection closed.");
      long started = System.nanoTime();
      var reply = command.read(executable, selected, environment);
      long finished = System.nanoTime();
      return switch (reply) {
        case WorldInspection.World world ->
            new WorldInspection.Read(verify(world), started, finished);
        case WorldInspection.Newer newer ->
            throw new Closed(newer.path() + ": " + NewerWorld.SENTENCE, false);
        case WorldInspection.Interrupted interrupted ->
            throw new Closed(
                interrupted.path()
                    + ": "
                    + interrupted.reason()
                    + " Run "
                    + interrupted.recovery()
                    + ".",
                true);
        case WorldInspection.Invalid invalid ->
            throw new Closed(invalid.path() + ": " + invalid.reason(), true);
        case WorldInspection.Convertible site -> throw new Closed(site.reason(), false);
      };
    } finally {
      target.inspecting(null);
    }
  }

  private WorldInspection.World verify(WorldInspection.World world) throws IOException {
    if (!expected.sameScope(world))
      throw new Closed("The inspected world or assembly changed: " + selected, false);
    return world;
  }

  static final class Closed extends IOException {
    final boolean retry;

    Closed(String message, boolean retry) {
      super(message);
      this.retry = retry;
    }
  }
}
