package org.assemblyengine.studio.workspace.review;

import java.util.Objects;
import javax.swing.JComponent;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.jspecify.annotations.Nullable;

/// The comparison of one published file. Keeping the same component for equal file revisions
/// preserves the reader's caret and folds when findings or cells arrive independently of the files.
final class ReviewFileComparison {
  private @Nullable FileDiff file;
  private @Nullable JComponent body;

  boolean select(@Nullable FileDiff next) {
    if (Objects.equals(file, next)) return false;
    body = next == null ? null : create(next);
    file = next;
    return true;
  }

  @Nullable JComponent body() {
    return body;
  }

  @Nullable DiffView text() {
    return body instanceof DiffView diff ? diff : null;
  }

  private static JComponent create(FileDiff file) {
    if (file.text()) {
      var diff = new DiffView(file.path(), file.before(), file.after());
      diff.setName("reviewDiff");
      return diff;
    }
    var change =
        switch (file.kind()) {
          case ADDED -> " was added.";
          case DELETED -> " was deleted.";
          case CHANGED -> " changed.";
        };
    var why =
        file.lost()
            ? " Studio couldn’t read its own stored copy, so it can’t show"
            : " This file isn’t text, so Studio can’t show";
    var note =
        Prose.of(file.path() + change + why + " a line-by-line comparison.", "text-secondary");
    note.setName("reviewNoDiff");
    return PaneContent.top(note);
  }
}
