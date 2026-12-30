package org.assemblyengine.studio.workspace;

import java.awt.GraphicsEnvironment;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.plan.SavedPlanDisplay;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Frame selection brings the selected element into the preview, and Show plan in preview brings
/// the selected plan, each saying why it cannot.
///
/// They are two commands because one button that framed an element, or switched to Plan mode when
/// only a plan was selected, moved the camera somewhere the person did not expect. An element's
/// framing and the reveal that may follow it belong to [SelectionReveal]. A plan owns the camera
/// itself: it is shown before and after in 3D, or as cells where Top or Side is already up, after
/// its files have been read if they have not.
final class PreviewSelection {
  private static final String SHOW = "view.show-selection";
  static final String SHOW_PLAN = "plan.show-in-preview";

  private final ElementSelection selection;
  private final SavedPlanDisplay plans;
  private final PreviewData preview;
  private final View3dPane view;
  private final DockHost dock;
  private final PreviewCommands camera;
  private final SelectionReveal reveal;

  /// @param plans the selected plan, which Show plan in preview shows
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
    commands.bind(SHOW, reveal::showInView, this::unavailableReason);
    commands.bind(SHOW_PLAN, this::showPlan, this::planUnavailableReason);
  }

  private void showPlan() {
    show(() -> {
      if (!drawsPlans() || preview.isPlanUnlisted()) view.setMode(ViewMode.SCENE);
      if (view.mode() == ViewMode.SCENE) view.planChanges().goToAll();
    });
  }

  /// Goes to what the selected plan changes of `element` in the 3D view, or of no element for null.
  void showPlanElement(@Nullable String element) {
    show(() -> {
      view.setMode(ViewMode.SCENE);
      view.planChanges().goToElement(element);
    });
  }

  private void show(Runnable change) {
    Runnable showPlan =
        () -> {
          if (!previewShowing()) dock.revealPreview();
          camera.move(change);
        };
    var plan = plans.selectedPlanId();
    if (preview.isPlan(plan)) showPlan.run();
    else if (plan != null) plans.open(plan, showPlan);
  }

  private @Nullable String planUnavailableReason() {
    var plan = plans.selectedPlanId();
    if (plan == null) return "Open a plan to show in the preview.";
    // Only the 3D view draws a plan this large, and the command goes there.
    if (!preview.isPlan(plan) || preview.isPlanUnlisted()) return null;
    if (!preview.isPlanAvailable()) return "Studio couldn’t show this plan’s cells.";
    if (!preview.planReason().isEmpty()) return "This plan contains no cells.";
    // In 3D the command goes back to the plan's changes from wherever the camera is.
    return previewShowing() && drawsPlans() && view.mode() != ViewMode.SCENE
        ? "The plan is already in the preview."
        : null;
  }

  private @Nullable String unavailableReason() {
    if (selection.current() == null) return "Select an element to frame.";
    var blocked = view.selectionFramingUnavailable();
    if (blocked != null) return blocked;
    if (view.selectionOutOfView() != null || view.selectionObstruction() != null) return null;
    return previewShowing() ? "The selection is already in view." : "The preview is hidden.";
  }

  private boolean drawsPlans() {
    return switch (view.mode()) {
      case SCENE, PLAN, ELEVATION -> true;
      case RENDER, PROFILE -> false;
    };
  }

  private boolean previewShowing() {
    // Without a native peer the dock still tracks whether the pane is open and exposed.
    return view.isShowing()
        || (GraphicsEnvironment.isHeadless() && dock.isOpen("view3d") && !dock.bottomExpanded());
  }
}
