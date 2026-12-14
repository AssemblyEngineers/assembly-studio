package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;

/// A failed multi-file edit reverses only the writes it completed, in reverse order. Each operation
/// checks ownership again before reverting, since the files are shared with other tools.
final class EditTransaction {
  private EditTransaction() {}

  /// One reversible change. Apply and revert leave nothing behind when they fail.
  interface Write {
    void apply() throws IOException;

    void revert() throws IOException;

    /// The path the step changes, for what is said of it.
    String name();
  }

  /// Runs the steps in order, and if one fails puts back those already made in the opposite order.
  /// `forward` false runs [Write#revert] and puts back with [Write#apply].
  static Optional<Refused> run(List<? extends Write> order, boolean forward) {
    var done = new ArrayList<Write>();
    for (Write step : order) {
      try {
        if (forward) step.apply();
        else step.revert();
        done.add(step);
      } catch (IOException | RuntimeException e) {
        var stuck = new ArrayList<String>();
        for (int i = done.size() - 1; i >= 0; i--) {
          try {
            if (forward) done.get(i).revert();
            else done.get(i).apply();
          } catch (IOException | RuntimeException again) {
            stuck.add(done.get(i).name());
          }
        }
        var message =
            (forward ? "Studio couldn't apply the edit to " : "Studio couldn't undo the edit to ")
                + step.name()
                + ".";
        if (!stuck.isEmpty())
          message +=
              " Studio couldn't restore "
                  + String.join(", ", stuck)
                  + ". Check those files before trying again.";
        else
          message +=
              done.isEmpty()
                  ? " Nothing was changed."
                  : " Studio restored the files it had changed.";
        return Optional.of(new Refused(message, e.toString()));
      }
    }
    return Optional.empty();
  }
}
