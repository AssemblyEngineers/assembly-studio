package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.serve.WorkspaceEdit.LocalFile;
import org.jspecify.annotations.Nullable;

/// A failed multi-file edit reverses only the writes it completed, in reverse order. Each operation
/// checks ownership again before reverting, since the files are shared with other tools.
final class EditTransaction {
  private EditTransaction() {}

  /// One reversible change. Apply and revert leave nothing behind when they fail.
  interface Write {
    /// A raw input and its referring designs must share the world lock through rollback.
    default @Nullable WorldDesigns dataScope() {
      return null;
    }

    default void collectLocal(Map<Path, LocalFile> files) {}

    void apply(DiskWrites diskWrites) throws IOException;

    void revert(DiskWrites diskWrites) throws IOException;

    /// The path the step changes, for what is said of it.
    String name();
  }

  /// Records site-relative file and directory changes at the point they reach disk.
  static final class DiskWrites {
    private final LinkedHashSet<Path> paths = new LinkedHashSet<>();

    void changed(Path path) {
      paths.add(path);
    }

    private List<Path> paths() {
      return List.copyOf(paths);
    }
  }

  /// Paths describe a completed transaction. A refusal can leave disk changes if rollback fails.
  record Result(Optional<Refused> refusal, List<Path> diskWrites) {}

  /// Runs the steps in order, and if one fails puts back those already made in the opposite order.
  /// `forward` false runs [Write#revert] and puts back with [Write#apply].
  static Result run(List<? extends Write> order, boolean forward) {
    for (var step : order) {
      var scope = step.dataScope();
      if (scope == null) continue;
      try {
        return scope.lock().locked(() -> runChecked(scope, order, forward));
      } catch (IOException failure) {
        return new Result(
            Optional.of(
                new Refused("Studio couldn’t lock this world for the edit.", failure.toString())),
            List.of());
      }
    }
    return runSteps(order, forward);
  }

  /// Redo is another publication. A design outside the edit may have lost the last reference while
  /// the edit was undone. Undo itself restores the previous state without this check.
  private static Result runChecked(
      WorldDesigns scope, List<? extends Write> order, boolean forward) {
    if (forward) {
      var files = new LinkedHashMap<Path, LocalFile>();
      for (var step : order) step.collectLocal(files);
      try {
        scope.checkCoverage(files);
      } catch (IOException failure) {
        return new Result(
            Optional.of(
                new Refused(
                    "Studio couldn’t verify the proposed data files.", failure.getMessage())),
            List.of());
      }
    }
    return runSteps(order, forward);
  }

  private static Result runSteps(List<? extends Write> order, boolean forward) {
    var done = new ArrayList<Write>();
    var diskWrites = new DiskWrites();
    for (Write step : order) {
      try {
        if (forward) step.apply(diskWrites);
        else step.revert(diskWrites);
        done.add(step);
      } catch (IOException | RuntimeException e) {
        var stuck = new ArrayList<String>();
        var converted = NewerWorld.stopped(e);
        for (int i = done.size() - 1; i >= 0; i--) {
          try {
            if (forward) done.get(i).revert(diskWrites);
            else done.get(i).apply(diskWrites);
          } catch (IOException | RuntimeException again) {
            converted |= NewerWorld.stopped(again);
            stuck.add(done.get(i).name());
          }
        }
        // The refusal of a converted world says it all, when nothing had been written.
        if (e instanceof NewerWorld.Refused && done.isEmpty() && diskWrites.paths().isEmpty())
          return new Result(Optional.of(new Refused(NewerWorld.SENTENCE, e.toString())), List.of());
        var message =
            (forward ? "Studio couldn’t apply the edit to " : "Studio couldn’t undo the edit to ")
                + step.name()
                + ".";
        if (!stuck.isEmpty())
          message +=
              " Studio couldn’t restore "
                  + String.join(", ", stuck)
                  + ". Check those files before trying again.";
        else
          message +=
              done.isEmpty()
                  ? " Nothing was changed."
                  : " Studio restored the files it had changed.";
        if (converted) message += " " + NewerWorld.ADVICE;
        return new Result(Optional.of(new Refused(message, e.toString())), List.of());
      }
    }
    return new Result(Optional.empty(), diskWrites.paths());
  }
}
