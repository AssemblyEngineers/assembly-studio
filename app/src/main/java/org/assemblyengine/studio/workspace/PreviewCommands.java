package org.assemblyengine.studio.workspace;

import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.ui.CameraActions;
import org.assemblyengine.studio.view3d.PlanChangesView;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.SceneMarks;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.jspecify.annotations.Nullable;

/// Moving the camera brings the preview forward, even when it is behind another pane. Switching to
/// saved renders reveals the preview without moving keyboard focus to the scene.
record PreviewCommands(
    View3dPane view, DockHost dock, @Nullable SiteMemory memory, PreviewWait waiting) {
  PreviewCommands(View3dPane view, DockHost dock, @Nullable SiteMemory memory) {
    this(view, dock, memory, new PreviewWait(view));
  }

  void move(Runnable change) {
    move(change, () -> {});
  }

  /// Makes a change to the preview, at once unless the preview has never had a size or other
  /// changes are still waiting for it. `dropped` runs instead when the preview is hidden, or the
  /// site closes, before a waiting change is made.
  void move(Runnable change, Runnable dropped) {
    Runnable made =
        () -> {
          change.run();
          remember();
        };
    if (waiting.holding()) {
      waiting.add(made, dropped);
      return;
    }
    if (!view.isShowing()) {
      dock.focusPane("view3d");
      if (waiting.unsized()) {
        waiting.add(made, dropped);
        return;
      }
    }
    made.run();
  }

  /// Runs `work` once the changes still waiting for the preview have been made, and at once when
  /// none are. Work that depends on a change `move` was given comes through here.
  void after(Runnable work) {
    if (waiting.holding()) waiting.add(work, () -> {});
    else work.run();
  }

  void drop() {
    waiting.drop();
  }

  private void remember() {
    if (memory != null) memory.changed();
  }

  private @Nullable String renderCameraUnavailable(String id) {
    if (view.mode() != ViewMode.RENDER)
      return "Show the Render view to move the camera of a render.";
    return view.renders().cameraUnavailable(id);
  }

  private void renderMode() {
    if (!view.isShowing()) dock.revealPreview();
    after(() -> {
      view.setMode(ViewMode.RENDER);
      remember();
    });
  }

  private void bindOverlays(CommandBindings commands) {
    commands.bind("scene.retry-overlay", view::retryOverlay, view::overlayRetryUnavailable);
    commands.bind(
        "view.overlay-layers",
        overPreview(view::chooseOverlayLayers),
        view::overlayLayersUnavailableReason);
    commands.bind(
        "view.pick-overlay-item",
        overPreview(view::chooseOverlayItem),
        view::overlayPickUnavailableReason);
  }

  // A menu or a picker opens over the preview, which a narrow window can hold behind the source.
  // A revealed pane takes its size on a later turn, and the menu is placed by that size.
  private Runnable overPreview(Runnable open) {
    return () -> {
      if (view.isShowing()) {
        open.run();
        return;
      }
      dock.revealPreview();
      SwingUtilities.invokeLater(() -> {
        if (view.isShowing()) open.run();
      });
    };
  }

  void bind(CommandBindings commands, boolean demo, Runnable arrangementChanged) {
    bindCamera(commands);
    commands.bind("view.zoom-in", moving(view::zoomIn));
    commands.bind("view.zoom-out", moving(view::zoomOut));
    commands.bind("view.zoom-reset", moving(view::zoomFit));
    commands.bind(
        "view.nearest-design-layer",
        moving(view::showNearestDesignLayer),
        () ->
            view.hasNearestDesignLayer()
                ? null
                : "The current layer or section does not need to move.");
    commands.bind(
        "view.nearest-changed-layer",
        moving(view::showNearestChangedLayer),
        () ->
            view.hasNearestChangedLayer()
                ? null
                : "Open a solve result, then move to a layer or section with no changes.");
    commands.bind(
        "view.show-new-elements", moving(view::showNewElements), view::newElementsUnavailable);
    commands.bind(
        "view.dismiss-new-elements", view::dismissNewElements, view::dismissNewElementsUnavailable);
    commands.bind("scene.mode-3d", moving(() -> view.setMode(ViewMode.SCENE)));
    commands.bind("scene.mode-plan", moving(() -> view.setMode(ViewMode.PLAN)));
    commands.bind("scene.mode-elevation", moving(() -> view.setMode(ViewMode.ELEVATION)));
    commands.bind("scene.mode-render", this::renderMode);
    commands.bind(
        "scene.mode-profile",
        moving(() -> view.setMode(ViewMode.PROFILE)),
        () ->
            demo || view.hasExtensionProfiles()
                ? null
                : "No extension supplies a profile for this site.");
    bindSeeThrough(commands, arrangementChanged);
    commands.bind("scene.toggle-outlines", moving(view::toggleOutlines));
    commands.delegate(
        id -> move(() -> view.runSliceFilter(id)),
        id -> null,
        "slice.toggle-world",
        "slice.toggle-write",
        "slice.toggle-clear",
        "slice.toggle-adopt",
        "slice.toggle-held",
        "slice.toggle-taken",
        "slice.toggle-conflict",
        "slice.toggle-below",
        "slice.reset-filters");
    commands.delegate(
        view::runPreviewProgress,
        view::previewProgressUnavailable,
        "scene.cancel-loading",
        "scene.retry-loading",
        "scene.loading-details");
    commands.delegate(
        id -> view.renders().runRecovery(id),
        id -> view.renders().recoveryUnavailable(id),
        "scene.retry-renders",
        "scene.render-details");
    // A camera move draws the saved render the Render view shows, so it waits for that view.
    commands.delegate(
        id -> view.renders().runCamera(id),
        this::renderCameraUnavailable,
        CameraActions.ids().toArray(String[]::new));
    bindOverlays(commands);
    commands.bind(
        "scene.open-blocking-finding", view::openBlockingFinding, view::blockingFindingUnavailable);
    commands.bind(
        "scene.plan-cell-details", view::showPlanCellDetails, view::planCellDetailsUnavailable);
  }

  private void bindSeeThrough(CommandBindings commands, Runnable arrangementChanged) {
    commands.bind(
        "scene.toggle-see-through",
        () ->
            move(() -> {
              view.setSeeThrough(!view.isSeeThrough());
              arrangementChanged.run();
            }));
    commands.bind(
        "scene.see-through-selection",
        () ->
            move(() -> {
              view.seeThroughSelection();
              arrangementChanged.run();
            }),
        view::seeThroughSelectionUnavailable);
  }

  void bindLayers(CommandBindings commands, SceneMarks marks, AnnotationsPanel annotations) {
    commands.bind(
        "scene.finding-source", marks::goToFindingSource, marks::findingSourceUnavailable);
    commands.bind("scene.toggle-plan", moving(marks::togglePlan));
    commands.bind(
        "scene.close-comparison",
        moving(marks::closeComparison),
        marks::closeComparisonUnavailable);
    commands.bind("scene.toggle-findings", moving(marks::toggleFindings));
    bindPlanChanges(commands);
    commands.delegate(
        id -> move(() -> annotations.run(id)),
        annotations::unavailableReason,
        "scene.toggle-annotations",
        "annotations.toggle-through-terrain",
        "annotations.add-by-click",
        "annotations.add-box");
    commands.delegate(
        annotations::run,
        annotations::unavailableReason,
        "annotations.add-at",
        "annotations.copy",
        "annotations.edit",
        "annotations.relink",
        "annotations.remove",
        "annotations.mark-done",
        "annotations.reopen",
        "annotations.refresh");
  }

  private void bindPlanChanges(CommandBindings commands) {
    var bindings =
        Map.<String, Consumer<PlanChangesView>>of(
            "scene.show-before", changes -> changes.choose(PlanChangesView.Side.BEFORE),
            "scene.show-after", changes -> changes.choose(PlanChangesView.Side.AFTER),
            "scene.show-split", changes -> changes.choose(PlanChangesView.Side.SPLIT),
            "scene.flip-plan", PlanChangesView::flip,
            "scene.toggle-highlight", PlanChangesView::toggleHighlight);
    bindings.forEach((id, run) -> bindChanges(commands, id, run, PlanChangesView::unavailable));
    bindChanges(
        commands, "scene.next-change", PlanChangesView::next, PlanChangesView::stepUnavailable);
    bindChanges(
        commands,
        "scene.previous-change",
        PlanChangesView::previous,
        PlanChangesView::stepUnavailable);
  }

  private void bindChanges(
      CommandBindings commands,
      String id,
      Consumer<PlanChangesView> run,
      Function<PlanChangesView, @Nullable String> unavailable) {
    commands.bind(
        id,
        moving(() -> {
          // A review covers the whole preview, whichever mode is under it.
          if (!view.comparisonShowing()) view.setMode(ViewMode.SCENE);
          run.accept(view.comparedChanges());
        }),
        () -> unavailable.apply(view.comparedChanges()));
  }

  void bindTerrain(CommandBindings commands, @Nullable LocalScene scene) {
    if (scene == null) {
      commands.unavailable(
          "Open a local site to retry loading its preview.", "scene.retry-preview");
      commands.unavailable(
          "Choosing an asset archive requires a local site.",
          "scene.choose-assets",
          "scene.clear-assets");
      commands.unavailable("No asset archive hint is shown.", "scene.dismiss-asset-hint");
      commands.unavailable(
          "Open a local site to use this preview action.",
          "scene.toggle-world",
          "scene.toggle-design",
          "scene.select-at-target");
      return;
    }
    commands.bind("scene.retry-preview", scene::retry);
    commands.bind("scene.choose-assets", scene::chooseArchive);
    commands.bind("scene.clear-assets", scene::clearArchive);
    commands.bind(
        "scene.dismiss-asset-hint",
        scene::dismissAssetHint,
        () -> scene.offeringAssets() ? null : "No asset archive hint is shown.");
    commands.bind(
        "scene.toggle-world",
        moving(scene::toggleWorld),
        () -> scene.layerUnavailable(Layer.WORLD));
    commands.bind(
        "scene.toggle-design",
        moving(scene::toggleDesign),
        () -> scene.layerUnavailable(Layer.DESIGN));
    commands.bind(
        "scene.select-at-target", moving(scene::selectAtTarget), scene::selectAtTargetUnavailable);
  }

  private Runnable moving(Runnable action) {
    return () -> move(action);
  }

  private void bindCamera(CommandBindings commands) {
    commands.bind("camera.orbit-left", moving(() -> view.orbitSteps(-1, 0)));
    commands.bind("camera.orbit-right", moving(() -> view.orbitSteps(1, 0)));
    commands.bind("camera.orbit-up", moving(() -> view.orbitSteps(0, 1)));
    commands.bind("camera.orbit-down", moving(() -> view.orbitSteps(0, -1)));
    commands.bind("camera.pan-left", moving(() -> view.panSteps(-1, 0)));
    commands.bind("camera.pan-right", moving(() -> view.panSteps(1, 0)));
    commands.bind("camera.pan-up", moving(() -> view.panSteps(0, 1)));
    commands.bind("camera.pan-down", moving(() -> view.panSteps(0, -1)));
    commands.bind("camera.zoom-in", moving(view::zoomIn));
    commands.bind("camera.zoom-out", moving(view::zoomOut));
    commands.bind("camera.fly-forward", moving(() -> view.flySteps(1, 0, 0)));
    commands.bind("camera.fly-back", moving(() -> view.flySteps(-1, 0, 0)));
    commands.bind("camera.fly-left", moving(() -> view.flySteps(0, -1, 0)));
    commands.bind("camera.fly-right", moving(() -> view.flySteps(0, 1, 0)));
    commands.bind("camera.fly-up", moving(() -> view.flySteps(0, 0, 1)));
    commands.bind("camera.fly-down", moving(() -> view.flySteps(0, 0, -1)));
    // Leaving walking is always possible, so the toggle is unavailable only where walking cannot
    // start.
    commands.bind(
        "camera.toggle-walk",
        moving(view::toggleWalk),
        () -> view.isWalking() ? null : view.walkUnavailable());
    commands.bind("camera.walk-from-here", moving(view::walkFromHere), view::walkUnavailable);
    commands.bind(
        "camera.walk-inside-selection",
        moving(view::walkInsideSelection),
        view::walkInsideUnavailable);
    commands.bind("camera.go-to", moving(view::promptGoTo));
    commands.bind("camera.reset", moving(view::resetCamera));
    commands.bind("camera.cut-above", moving(view::promptCut));
    commands.bind("camera.cut-raise", moving(() -> view.stepCut(1)));
    commands.bind("camera.cut-lower", moving(() -> view.stepCut(-1)));
    commands.bind("camera.cut-clear", moving(() -> view.cutRegion(null)));
    commands.bind("camera.cut-selection", moving(view::cutToSelection));
    commands.bind("camera.cut-section", moving(view::cutSection));
  }
}
