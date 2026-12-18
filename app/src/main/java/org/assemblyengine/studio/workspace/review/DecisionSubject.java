package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.workspace.editor.EditorPanel;

/// What one review decision acts on, fixed when the builder presses Keep or Undo: the comparison on
/// screen, the saved bytes of the files it shows and the editor's revision of those files.
///
/// The subject travels unchanged through a confirmation and the proposal and editor queues. Each
/// hand-off asks whether it has [moved][Moved]. A moved subject ends the decision without writing,
/// and its [Moved#message()] tells the builder what moved and what to do next. The proposal's own
/// check of the saved bytes, under its lock at the front of the queue, stays the final word: this
/// type only names the file when that check refuses.
record DecisionSubject(
    Outcome outcome, List<FileDiff> files, long comparison, EditorPanel.ReviewedFiles editor) {

  /// What the decision would do to the files, in the words its refusal uses.
  enum Outcome {
    KEEP("Nothing was kept."),
    UNDO("Nothing was undone."),
    CHANGE_KEEP("Your earlier decision is unchanged.");

    private final String nothingWritten;

    Outcome(String nothingWritten) {
      this.nothingWritten = nothingWritten;
    }
  }

  DecisionSubject {
    files = List.copyOf(files);
  }

  static DecisionSubject capture(
      Outcome outcome, List<FileDiff> files, long comparison, EditorPanel editor) {
    return new DecisionSubject(
        outcome, files, comparison, editor.captureReviewedFiles(paths(files)));
  }

  static List<Path> paths(List<FileDiff> files) {
    return files.stream().map(file -> Path.of(file.path())).toList();
  }

  List<Path> paths() {
    return paths(files);
  }

  /// Why another decision must wait while this one is being carried out.
  String waitReason() {
    return files.size() == 1
        ? "Wait for the decision on " + files.getFirst().path() + " to finish."
        : "Wait for the decision on these changes to finish.";
  }

  /// Reads the site's files, so it runs on a worker, never on the event thread.
  Optional<Moved> movedOnDisk(Path site) throws IOException {
    for (var file : files) if (!file.savedIn(site)) return Optional.of(new SavedFile(this, file));
    return Optional.empty();
  }

  /// Runs a write whose own final check may refuse it. When it refuses because the saved bytes no
  /// longer match, the refusal names the file that moved. Other refusals pass through unchanged.
  <T> T explainRefusal(Path site, ProposalWork.Operation<T> write)
      throws IOException, InterruptedException {
    try {
      return write.run();
    } catch (SubjectMoved | CheckpointStore.BackupFailed known) {
      throw known;
    } catch (IOException refused) {
      var moved = movedOnDisk(site);
      if (moved.isEmpty()) throw refused;
      var named = new SubjectMoved(moved.orElseThrow());
      named.initCause(refused);
      throw named;
    }
  }

  Optional<Moved> movedOnScreen(long displayedComparison) {
    return displayedComparison == comparison ? Optional.empty() : Optional.of(new Comparison(this));
  }

  /// Compares the open tabs of the decided files with the revisions captured at the press, on the
  /// event thread.
  Optional<Moved> movedInEditor(EditorPanel current) {
    var tabs =
        current.openTabs().stream()
            .filter(tab -> editor.paths().contains(tab.editor.file()))
            .toList();
    return editor.revisions().matchesOpenTabs(tabs) ? Optional.empty() : Optional.of(editorMoved());
  }

  /// The editor refused the revision this subject captured.
  Moved editorMoved() {
    return new EditorText(this);
  }

  /// One cause that ends the decision without writing.
  sealed interface Moved permits Comparison, SavedFile, EditorText {
    DecisionSubject subject();

    String message();
  }

  /// A newer comparison replaced the one the builder decided on.
  record Comparison(DecisionSubject subject) implements Moved {
    @Override
    public String message() {
      return "Review changed after you decided. "
          + subject.outcome.nothingWritten
          + " Check the new comparison and decide again.";
    }
  }

  /// Another program, a save or an agent changed the bytes on disk after Review read them.
  record SavedFile(DecisionSubject subject, FileDiff file) implements Moved {
    @Override
    public String message() {
      return file.path()
          + " changed on disk after Review showed it. "
          + subject.outcome.nothingWritten
          + " Review the new version, then decide again.";
    }
  }

  /// Typing, an undo or a reload changed the editor's text of a decided file.
  record EditorText(DecisionSubject subject) implements Moved {
    @Override
    public String message() {
      var files = subject.files;
      var changed =
          files.size() == 1
              ? files.getFirst().path() + " changed in the editor"
              : "A file in this decision changed in the editor";
      return changed
          + " after you decided. "
          + subject.outcome.nothingWritten
          + " Review the file again.";
    }
  }

  /// Carries a moved subject out of a worker step to the step's failure handler.
  static final class SubjectMoved extends IOException {
    private final transient Moved moved;

    SubjectMoved(Moved moved) {
      super(moved.message());
      this.moved = moved;
    }

    Moved moved() {
      return moved;
    }
  }
}
