package org.assemblyengine.studio.workspace.review;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.jspecify.annotations.Nullable;

/// Where the open review's comparison is shown: in the editor and the 3D view while Review is the
/// selected pane, or paused while the builder works in a file's source.
///
/// The diff and the decisions stay in the editor. Review lists what is left and resumes the paused
/// comparison. A pause lasts until Review shows the comparison again or the review ends.
final class ReviewComparison {
  private final ReviewPane pane;
  private final EditorPanel editor;
  private final ReviewScene scene;
  private final ReviewNavigation navigation;
  private final ReviewSession session;
  private final ProposalController.Links links;
  private final BooleanSupplier closed;
  // A reopened review shows decisions already made, whose after lines may be absent on disk.
  private final BooleanSupplier reopened;
  private final Supplier<String> returnReason;
  private final Consumer<Boolean> cellNotice;
  private boolean paused;
  // The cells the 3D view compares for an agent's review, or null for any other review.
  private @Nullable Review cells;

  ReviewComparison(
      ReviewPane pane,
      EditorPanel editor,
      ReviewScene scene,
      ReviewNavigation navigation,
      ReviewSession session,
      ProposalController.Links links,
      BooleanSupplier closed,
      BooleanSupplier reopened,
      Supplier<String> returnReason,
      Consumer<Boolean> cellNotice) {
    this.pane = pane;
    this.editor = editor;
    this.scene = scene;
    this.navigation = navigation;
    this.session = session;
    this.links = links;
    this.closed = closed;
    this.reopened = reopened;
    this.returnReason = returnReason;
    this.cellNotice = cellNotice;
  }

  /// Mounts the comparison where it belongs now, or unmounts it.
  void show() {
    boolean agentReview = pane.showingAgent();
    var source = source();
    boolean visible = reviewSelected() && !closed.getAsBoolean();
    refreshActions();
    editor.reviewDiff(visible && !paused ? source : null);
    pane.showResumeBar(visible && hasPaused(source));
    scene.compare(
        visible && !paused && agentReview ? cells : null,
        session.changes(),
        pane.proposalFiles.addresses().selected());
    cellNotice.accept(visible);
  }

  /// Shows the comparison again after a pause.
  void resume() {
    paused = false;
    show();
  }

  /// Leaves the comparison in Review and gives the editor back to the source.
  void pause() {
    paused = true;
    show();
    editor.focusText();
    links.changed();
  }

  boolean paused() {
    return paused;
  }

  /// Whether a paused comparison is waiting to be resumed.
  boolean resumable() {
    return hasPaused(source());
  }

  /// The cells of an agent's review for the 3D view, or null to compare none.
  void compareCells(@Nullable Review next) {
    cells = next;
  }

  /// The review ended. A new review starts mounted.
  void clear() {
    paused = false;
    cells = null;
  }

  boolean reviewSelected() {
    return pane.isShowing()
        || (GraphicsEnvironment.isHeadless() && "review".equals(links.selectedTaskPane()));
  }

  void refreshActions() {
    if (closed.getAsBoolean() || !reviewSelected() || !pane.showingAgent())
      pane.proposalFiles.cancelFilePresses();
    editor.comparisonAvailability(sourceReason(), returnReason.get(), pane.showingAgent());
  }

  /// Why the selected file's source cannot be opened, or null when it can.
  @Nullable String sourceReason() {
    var file = file();
    if (file == null) return "Select a file that needs review.";
    if (!file.text() || pane.showingAgent() && file.data())
      return "This file has no source to open.";
    if (file.after() == null) return "This file was removed.";
    if (reopened.getAsBoolean() && file.before() == null)
      return "Keep the file to open its source.";
    return null;
  }

  void openSource() {
    if (sourceReason() != null) return;
    // It gives a reason when no file is selected.
    var file = Objects.requireNonNull(file());
    openFile(file, () -> ReviewPane.firstChangedLine(file));
  }

  void openFile(Review.FileDiff file, IntSupplier firstChange) {
    var path = Path.of(file.path());
    // A reopened decision is historical. Its after lines can belong to bytes absent from disk.
    int line =
        reopened.getAsBoolean()
            ? 1
            : editor.comparisonAfterLine(file.path()).orElseGet(firstChange);
    navigation.revealSource(() -> openFile(path, line));
  }

  private void openFile(Path path, int line) {
    boolean agentReview = pane.showingAgent();
    if (agentReview) pause();
    links.showPane("editor");
    if (editor.dirtyFiles().contains(path) && editor.selectPath(path)) {
      if (agentReview) editor.focusText();
      else pause();
    } else editor.open(path, line, 1);
  }

  private @Nullable JComponent source() {
    return pane.showingAgent() ? pane.proposalFiles.diff() : pane.checkpointComparison();
  }

  private boolean hasPaused(@Nullable JComponent source) {
    return paused && source != null;
  }

  private Review.@Nullable FileDiff file() {
    return pane.showingAgent() ? pane.proposalFiles.selectedFile() : pane.checkpointFile();
  }
}
