package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.jspecify.annotations.Nullable;

/// A restore stopped at a target whose approved version could no longer be verified. The paths
/// already applied can be reconciled with the editor, and the saved copy can be recovered.
public final class RestoreConflict extends IOException {
  private final String path;
  private final List<String> paths;
  private final @Nullable Checkpoint source;
  private final Restoration completed;
  private final long backup;
  private final transient @Nullable Resolution resolution;

  @FunctionalInterface
  interface Resolution {
    Map<String, Path> resolve(boolean keepCopy) throws IOException;
  }

  RestoreConflict(
      String path,
      @Nullable Checkpoint source,
      Restoration completed,
      long backup,
      @Nullable IOException cause) {
    this(path, source, completed, backup, cause, List.of(path), null);
  }

  RestoreConflict(
      String path,
      @Nullable Checkpoint source,
      Restoration completed,
      long backup,
      @Nullable IOException cause,
      List<String> paths,
      @Nullable Resolution resolution) {
    super(
        "The restore stopped because Studio couldn’t verify the reviewed version of "
            + String.join(", ", paths)
            + "."
            + (resolution == null
                ? ""
                : " Keep a copy of the changed files or put the earlier versions back. "
                    + "Reopen the assembly to finish the restore."),
        cause);
    this.resolution = resolution;
    this.path = Objects.requireNonNull(path);
    this.paths = List.copyOf(paths);
    this.source = source;
    this.completed = Objects.requireNonNull(completed);
    this.backup = backup;
  }

  /// The site-relative path where the restore stopped.
  public String path() {
    return path;
  }

  /// Every conflicting file that must be reviewed together.
  public List<String> paths() {
    return paths;
  }

  /// A partial world restore must settle the solved files and their bindings together.
  public boolean canResolve() {
    return resolution != null;
  }

  /// After confirmation, finish the restore, optionally keeping the changed bytes in Studio’s saved
  /// copies. The choice applies only to the exact version reported by this conflict.
  public Optional<Path> resolve(boolean keepCopy) throws IOException {
    if (paths.size() != 1) throw new IOException("Review all the changed files together.");
    return Optional.ofNullable(resolveAll(keepCopy).get(path));
  }

  /// One confirmation for the listed versions. A later edit invalidates the entire choice.
  public Map<String, Path> resolveAll(boolean keepCopy) throws IOException {
    if (resolution == null) throw new IOException("Reopen the site to check the restore again.");
    return resolution.resolve(keepCopy);
  }

  /// The parts of the restore completed before the conflict.
  public Restoration completed() {
    return completed;
  }

  /// Only the session that discovered the conflict can publish the completed files. A saved
  /// conflict describes old writes and must never replace the editor's current baseline.
  public Optional<AppliedRestore> applied() {
    return Optional.ofNullable(source).map(checkpoint -> new AppliedRestore(checkpoint, completed));
  }

  /// The number of the saved copy from before this restore, when the operation made one.
  public OptionalLong backup() {
    return backup == 0 ? OptionalLong.empty() : OptionalLong.of(backup);
  }
}
