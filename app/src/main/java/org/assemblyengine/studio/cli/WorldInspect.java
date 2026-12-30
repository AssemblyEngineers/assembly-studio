package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.lsp.LanguageServerSession.Inspection;
import org.jspecify.annotations.Nullable;

/// One bounded, read-only inspection. The selected folder can be the assembly, but the command
/// always runs at the root. Both pipes must be complete before the reply can authorize a session.
public final class WorldInspect implements Inspection {
  private static final int LIMIT = 1_048_576;
  private static final Duration TIMEOUT = Duration.ofSeconds(15);
  // Name the first compatible release here once it has a version.
  private static final String REQUIRED = "Use an Engine that reads and writes world format 2.";

  private enum Selection {
    WORLD,
    ORIGINAL_ALLOWED,
    PROBE
  }

  private final ProcessRunner runner = new ProcessRunner(LIMIT);

  public WorldInspection.Result read(Engine engine, Path selected) throws IOException {
    return read(engine.executable(), selected, engine.environment());
  }

  /// Use exactly the executable and environment of the proposed serve process.
  @Override
  public WorldInspection.Result read(
      Path executable, Path selected, @Nullable Map<String, String> environment)
      throws IOException {
    var root =
        NewerWorld.inspectionRoot(selected)
            .orElseThrow(() -> new IOException("No world found at " + selected));
    return read(executable, selected, root, environment, Selection.WORLD);
  }

  /// Conversion explicitly inspects an original site as well as a world or interruption.
  public WorldInspection.Result readRoot(Engine engine, Path root) throws IOException {
    return read(engine.executable(), root, root, engine.environment(), Selection.ORIGINAL_ALLOWED);
  }

  /// The Engine reports its capabilities even for a folder with no headers. Probe away from the
  /// destination so an unsupported Engine never sees a partially published world.
  public void checkSupport(Engine engine) throws IOException {
    var empty = Files.createTempDirectory("studio-world-inspection-");
    try {
      var root = empty.toRealPath();
      var reply = read(engine.executable(), root, root, engine.environment(), Selection.PROBE);
      if (!(reply instanceof WorldInspection.Invalid))
        throw new IOException(REQUIRED + " Unexpected inspection of an empty folder.");
    } finally {
      Files.delete(empty);
    }
  }

  static boolean empty(Path root) throws IOException {
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return false;
    try (var entries = Files.list(root)) {
      return entries.findAny().isEmpty();
    }
  }

  static boolean isRoot(Path root) {
    var candidate = NewerWorld.inspectionRoot(root);
    return candidate.equals(Optional.of(root))
        || candidate.isEmpty()
            && Files.isRegularFile(root.resolve(SiteFile.NAME), LinkOption.NOFOLLOW_LINKS);
  }

  private WorldInspection.Result read(
      Path executable,
      Path selected,
      Path root,
      @Nullable Map<String, String> environment,
      Selection selection)
      throws IOException {
    var deadline = Thread.ofVirtual().start(this::cancelAfterTimeout);
    try {
      var result = runner.inspect(executable, root, environment, selection == Selection.PROBE);
      if (!(result instanceof ProcessRunner.Completed completed)
          || !completed.stderr().isEmpty()
          || !completed.lifecycle().terminationConfirmed())
        throw new IOException("The inspection did not finish with a clean reply.");
      boolean current =
          switch (selection) {
            case ORIGINAL_ALLOWED -> isRoot(root);
            case WORLD -> NewerWorld.inspectionRoot(selected).equals(Optional.of(root));
            case PROBE -> empty(root);
          };
      if (!current) throw new IOException("The selected folder changed during inspection.");
      return WorldInspection.read(selected, completed.stdout().getBytes(StandardCharsets.UTF_8));
    } catch (IOException failure) {
      throw new IOException(
          root + ": ae world inspect --json failed. " + REQUIRED + " " + failure.getMessage(),
          failure);
    } finally {
      deadline.interrupt();
    }
  }

  private void cancelAfterTimeout() {
    try {
      Thread.sleep(TIMEOUT);
      cancel();
    } catch (InterruptedException done) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void cancel() {
    runner.cancel();
  }
}
