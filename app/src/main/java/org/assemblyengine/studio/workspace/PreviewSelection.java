package org.assemblyengine.studio.workspace;

import java.awt.GraphicsEnvironment;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.plan.SavedPlanDisplay;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// Show in view: brings the selected element, or the selected plan when no element is selected,
/// into the preview, and says why it cannot.
///
/// An element's framing and the reveal that may follow it belong to [SelectionReveal]. A plan owns
/// the camera itself: it is shown in Plan mode, after its files have been read if they have not.
final class PreviewSelection {
  private static final String SHOW = "view.show-selection";

  private final ElementSelection selection;
  private final SavedPlanDisplay plans;
  private final PreviewData preview;
  private final View3dPane view;
  private final DockHost dock;
  private final PreviewCommands camera;
  private final SelectionReveal reveal;

  /// @param plans the selected plan, which is shown when no element is selected
  /// @param preview whether the preview already draws that plan's cells
  /// @param camera moves the view, bringing the preview forward first
  /// @param reveal frames the selected element
  PreviewSelection(
      ElementSelection selection,
      SavedPlanDisplay plans,
      PreviewData preview,
      View3dPane view,
      DockHost dock,
      PreviewCommands camera,
      SelectionReveal reveal) {
    this.selection = selection;
    this.plans = plans;
    this.preview = preview;
    this.view = view;
    this.dock = dock;
    this.camera = camera;
    this.reveal = reveal;
  }

  void bind(CommandBindings commands) {
    commands.bind(SHOW, this::show, this::unavailableReason);
  }

  /// Whether Show in view would show the selected plan rather than an element.
  boolean planSelected() {
    return plans.selectedPlanId() != null && selection.current() == null;
  }

  private void show() {
    // New elements have their own framing command. Here the selected plan owns the camera.
    if (!planSelected()) {
      reveal.showInView();
      return;
    }
    Runnable showPlan =
        () -> {
          if (!previewShowing()) dock.revealPreview();
          camera.move(() -> {
            if (!inPlanMode()) view.setMode(ViewMode.PLAN);
          });
        };
    var plan = plans.selectedPlanId();
    if (preview.isPlan(plan)) showPlan.run();
    else plans.open(plan, showPlan);
  }

  private String unavailableReason() {
    if (planSelected()) {
      if (!preview.isPlan(plans.selectedPlanId())) return null;
      if (!preview.isPlanAvailable()) return "Studio couldn’t show this plan’s cells.";
      if (!preview.planReason().isEmpty()) return "This plan contains no cells.";
      return previewShowing() && inPlanMode() ? "The plan is already in the preview." : null;
    }
    if (selection.current() == null) return "Select an element or plan to show in the preview.";
    var blocked = view.selectionFramingUnavailable();
    if (blocked != null) return blocked;
    if (view.selectionOutOfView() != null || view.selectionObstruction() != null) return null;
    return previewShowing() ? "The selection is already in view." : "The preview is hidden.";
  }

  private boolean inPlanMode() {
    return view.mode() == ViewMode.PLAN || view.mode() == ViewMode.ELEVATION;
  }

  private boolean previewShowing() {
    // Without a native peer the dock still tracks whether the pane is open and exposed.
    return view.isShowing()
        || (GraphicsEnvironment.isHeadless() && dock.isOpen("view3d") && !dock.bottomExpanded());
  }
}
