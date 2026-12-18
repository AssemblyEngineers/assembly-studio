package org.assemblyengine.studio.workspace.preview;

import java.util.function.Consumer;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// The conflict the preview draws, and what the status bar says when one cannot be drawn.
///
/// A shown conflict stays drawn while the preview's data still shows it, and is cleared when a
/// later read no longer does, so the preview never draws a conflict the design has lost.
public final class ConflictPreview {
  private final StatusBar status;
  private final PreviewData preview;
  private final View3dPane view3d;
  private final ElementSelection selection;
  private final Runnable revealPreview;
  private final Consumer<String> run;
  private String shown;

  /// @param revealPreview brings the preview forward to show a drawn conflict
  /// @param run runs a window action offered from the status bar
  public ConflictPreview(
      StatusBar status,
      PreviewData preview,
      View3dPane view3d,
      ElementSelection selection,
      Runnable revealPreview,
      Consumer<String> run) {
    this.status = status;
    this.preview = preview;
    this.view3d = view3d;
    this.selection = selection;
    this.revealPreview = revealPreview;
    this.run = run;
  }

  /// Draws the conflict on `element` and selects it, or says why it cannot be drawn.
  public void show(String element) {
    status.clearProblem("engine.settings");
    status.clearProblem("conflict-preview");
    switch (preview.conflictResult(element)) {
      case SHOWN -> {
        shown = element;
        status.message(null);
        view3d.showConflict(element, preview.conflictRuns(element));
        selection.select(element, null, ElementSelection.Origin.PICKED);
        revealPreview.run();
      }
      case LIMIT_EXCEEDED -> status.message("This conflict is too large to show in the preview.");
      case PENDING -> reading();
      case READ_FAILED -> offerRetry();
      case NOT_FOUND -> status.message("Conflict is not available in the current preview.");
      case NO_OVERLAP -> status.message("Studio found no overlapping cells in the checked design.");
      case UNAVAILABLE -> {
        if (preview.isPlanShowing())
          status.message("Show the live design to inspect this conflict.");
        else
          status.problem(
              "The engine is needed to show conflicts in the preview.",
              "engine.settings",
              Actions.get("engine.settings").name(),
              () -> run.accept("engine.settings"));
      }
    }
  }

  /// Clears a drawn conflict the preview's latest data no longer shows.
  public void previewChanged() {
    if (!preview.conflictReadFailed()) status.clearProblem("conflict-preview");
    if (shown != null && preview.conflictResult(shown) != PreviewData.ConflictResult.SHOWN) {
      shown = null;
      view3d.clearConflict();
    }
  }

  private void reading() {
    status.message("Reading the cells for this conflict. Try Show in view again when ready.");
  }

  private void offerRetry() {
    var retry = preview.conflictRetry();
    status.problem(
        "conflict-preview",
        "Studio couldn’t read the cells for this conflict.",
        "status.retry",
        "Retry",
        () -> {
          status.clearProblem("conflict-preview");
          if (retry.getAsBoolean()) reading();
        });
  }
}
