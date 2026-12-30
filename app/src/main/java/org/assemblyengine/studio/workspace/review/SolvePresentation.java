package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.proposal.SolverAcceptance.DesignText;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.View3dPane.ProposalSlices;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.jspecify.annotations.Nullable;

/// The event thread's presentation of a solve. A comparison belongs to both the admitted review and
/// the exact proposed data the extension prepared it from. Either lifetime can end first.
/// Acceptance progress belongs to the review, while the confirmation belongs to its history step.
final class SolvePresentation {
  interface Surface {
    ActionContext actions();

    void changed();

    Registration showProposalOverlay(Viewport.Overlay overlay, Consumer<Runnable> guard);

    void revealProposalOverlay(ProposalSlices slices);

    Registration showProposedBoxes(Viewport.Overlay overlay);

    /// Opens a proposed kit, read-only, from its text.
    Registration showProposedKit(Path staged, Path destination, String text);
  }

  private static final class Comparison {
    private final SolveReviews.Single owner;
    private final JobPreviews.Data data;
    private final Jobs.Preview preview;
    private Jobs.@Nullable PreviewSide side;
    private @Nullable Registration overlay;
    private @Nullable Registration onEnd;

    private Comparison(SolveReviews.Single owner, JobPreviews.Data data, Jobs.Preview preview) {
      this.owner = owner;
      this.data = data;
      this.preview = preview;
    }
  }

  private sealed interface Notice permits Progress, Accepted {}

  private record Progress(SolveReviews.Offer owner) implements Notice {}

  /// @param unchanged whether what was accepted is still what the files hold
  private record Accepted(
      DesignHistory.@Nullable Step step,
      long designGeneration,
      long publishedAt,
      JButton undo,
      BooleanSupplier unchanged)
      implements Notice {}

  private final SolveReviews reviews;
  private final ReviewPane pane;
  private final StatusBar status;
  private final Surface surface;
  private @Nullable Comparison comparison;
  private @Nullable Notice notice;
  private Viewport.@Nullable Overlay boxes;
  private @Nullable Registration boxesShown;
  private final List<Registration> kits = new ArrayList<>();

  SolvePresentation(SolveReviews reviews, ReviewPane pane, StatusBar status, Surface surface) {
    this.reviews = reviews;
    this.pane = pane;
    this.status = status;
    this.surface = surface;
  }

  Jobs.@Nullable Preview attachPreview(
      SolveReviews.Single owner, JobPreviews.@Nullable Data data, Jobs.@Nullable Preview preview) {
    clearPreview();
    if (data == null || preview == null || !data.pending() || reviews.single() != owner)
      return null;
    var next = new Comparison(owner, data, preview);
    comparison = next;
    next.onEnd = data.onPresentationEnd(() -> endPreview(next));
    return preview;
  }

  private boolean current(@Nullable Comparison expected) {
    return expected != null
        && comparison == expected
        && reviews.single() == expected.owner
        && expected.data.pending();
  }

  boolean canSwitchPreview() {
    return comparison != null && current(comparison) && comparison.side != null;
  }

  void togglePreview() {
    var current = comparison;
    if (current == null || !canSwitchPreview()) return;
    showSide(
        current,
        current.side == Jobs.PreviewSide.PROPOSED
            ? Jobs.PreviewSide.BEFORE
            : Jobs.PreviewSide.PROPOSED);
  }

  void reveal(SolveReviews.Single owner) {
    var next = comparison;
    if (next == null || !current(next) || next.owner != owner) return;
    showSide(next, Jobs.PreviewSide.PROPOSED);
    // The extension can release its job or close the workspace inside the shown callback.
    if (current(next))
      surface.revealProposalOverlay(
          new ProposalSlices(next.preview.before(), next.preview.proposed()));
  }

  private void showSide(Comparison target, Jobs.PreviewSide side) {
    if (target.overlay != null) target.overlay.close();
    var overlay =
        side == Jobs.PreviewSide.BEFORE ? target.preview.before() : target.preview.proposed();
    var component = target.owner.origin().component();
    target.overlay =
        surface.showProposalOverlay(
            overlay, picked -> ExtensionCalls.run(component, "action overlay pick", picked));
    target.side = side;
    // Before is the site as it is, without what the edits add.
    showBoxes(side == Jobs.PreviewSide.PROPOSED);
    pane.previewSide(side);
    var shown = "show " + target.owner.origin().kind() + " preview";
    ExtensionCalls.run(component, shown, () -> target.preview.shown().accept(side));
  }

  private void endPreview(Comparison ended) {
    if (comparison != ended) return;
    clearPreview();
    surface.changed();
  }

  private void clearPreview() {
    var old = comparison;
    if (old == null) return;
    comparison = null;
    if (old.onEnd != null) old.onEnd.close();
    pane.clearSolvePreview();
    if (old.overlay != null) old.overlay.close();
  }

  /// Outlines what the review's design edits add, until the review ends.
  void showProposed(List<DesignText> designs) {
    showBoxes(false);
    boxes = ProposedBoxes.overlay(ProposedBoxes.added(designs)).orElse(null);
    showBoxes(true);
  }

  /// Opens a kit the review proposes, until the review ends.
  void showKit(Path staged, Path destination, String text) {
    kits.add(surface.showProposedKit(staged, destination, text));
  }

  private void showBoxes(boolean on) {
    if (on && boxes != null && boxesShown == null) boxesShown = surface.showProposedBoxes(boxes);
    if (!on && boxesShown != null) {
      boxesShown.close();
      boxesShown = null;
    }
  }

  void waiting(SolveReviews.Deferred waiting) {
    pane.solveAcceptanceButton(ProposalController.CANCEL_ACCEPT, "Cancel accept");
    showProgress(waiting.review(), EditorPanel.SOLVE_ADMISSION_WAIT);
  }

  void saving(SolveReviews.Offer owner) {
    pane.solveAcceptanceButton(ProposalController.ACCEPT, "Saving");
    boolean survey = owner instanceof SolveReviews.Single single && single.survey();
    showProgress(owner, survey ? "Saving survey files." : "Saving solve files.");
  }

  private void showProgress(SolveReviews.Offer owner, String message) {
    var progress = Ui.small(message, "text-secondary");
    progress.setName("solveAcceptanceProgress");
    notice = new Progress(owner);
    status.setSolveConfirmation(progress);
  }

  void endProgress(SolveReviews.Offer owner) {
    if (!(notice instanceof Progress progress) || progress.owner() != owner) return;
    pane.solveAcceptanceButton(ProposalController.ACCEPT, "Accept");
    clearNotice();
  }

  /// Cancels a press of Accept that waits for the editor, and ends its progress.
  void cancelWaiting() {
    var waiting = reviews.cancelDeferred();
    if (waiting != null) endProgress(waiting.review());
  }

  void accepted(
      DesignHistory.@Nullable Step step,
      long designGeneration,
      boolean survey,
      BooleanSupplier unchanged) {
    var saved = Ui.small(survey ? "Survey accepted." : "Solve accepted.", "text-secondary");
    saved.setName("solveAcceptanceComplete");
    var undo =
        Buttons.link(survey ? "Undo Accept survey" : "Undo Accept solve", Buttons.Height.COMPACT);
    undo.setName("statusUndoSolve");
    undo.putClientProperty("studio.actionId", ProposalController.UNDO_ACCEPT);
    var accepted = new Accepted(step, designGeneration, System.nanoTime(), undo, unchanged);
    undo.addActionListener(event -> {
      if (notice instanceof Accepted now && now.undo() == undo && undo.isVisible())
        surface.actions().run(ProposalController.UNDO_ACCEPT);
    });
    notice = accepted;
    status.setSolveConfirmation(Ui.row(StudioTheme.px("space-4"), saved, undo));
  }

  boolean confirms(DesignHistory.@Nullable Step step) {
    return notice instanceof Accepted accepted && accepted.step() == step;
  }

  void refreshUndo(DesignHistory.@Nullable Step step, boolean acceptedSolve) {
    if (!(notice instanceof Accepted accepted)) return;
    if (!acceptedSolve || accepted.step() != step) {
      clearNotice();
      return;
    }
    var reason = Availability.of(surface.actions(), ProposalController.UNDO_ACCEPT).reason();
    Buttons.block(accepted.undo(), reason);
    accepted.undo().setVisible(reason == null);
  }

  void designEdited(long generation) {
    if (!(notice instanceof Accepted accepted) || accepted.designGeneration() == generation) return;
    if (accepted.unchanged().getAsBoolean())
      notice =
          new Accepted(
              accepted.step(),
              generation,
              accepted.publishedAt(),
              accepted.undo(),
              accepted.unchanged());
    else clearNotice();
  }

  void designFileChanged(long observedAt) {
    if (notice instanceof Accepted accepted
        && observedAt - accepted.publishedAt() >= 0
        && !accepted.unchanged().getAsBoolean()) clearNotice();
  }

  void clearAccepted() {
    if (notice instanceof Accepted) clearNotice();
  }

  void clear() {
    clearPreview();
    showProposed(List.of());
    kits.forEach(Registration::close);
    kits.clear();
    if (notice instanceof Progress progress) endProgress(progress.owner());
    else clearAccepted();
  }

  private void clearNotice() {
    notice = null;
    status.setSolveConfirmation(null);
  }
}
