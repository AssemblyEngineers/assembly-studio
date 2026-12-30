package org.assemblyengine.studio.workspace.preview;

import java.util.ArrayList;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.view3d.DesignLayer;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.jspecify.annotations.Nullable;

/// The design layer of one streamer's scene, joined to the rest of the workspace: the compile the
/// layer is built from, what the readout says about it, picking a cell and marking the cells of the
/// selected element.
///
/// A scene owns one of these for as long as it owns the streamer, so nothing here outlives the
/// design it describes. Everything runs on the event thread. Picking only reads the cells the
/// streamer's [DesignLayer] already holds, so a click does no I/O; the cells are read in the
/// background as the camera brings tiles into view.
final class SceneDesign {
  private final View3dPane pane;
  private final TileStreamer streamer;
  private final LanguageServer lsp;
  private final Consumer<@Nullable String> choose;
  private Runnable showWorld;
  private @Nullable ActionContext actions;
  private @Nullable SolveStatus solveStatus;
  private @Nullable Recovery shownRecovery;
  private boolean closed;

  private record Recovery(String message, @Nullable String actionId, @Nullable String label) {}

  /// @param choose selects an element and shows its source, as a click in the schematic does
  SceneDesign(
      View3dPane pane,
      TileStreamer streamer,
      LanguageServer lsp,
      Consumer<@Nullable String> choose) {
    this.pane = pane;
    this.streamer = streamer;
    this.lsp = lsp;
    this.choose = choose;
    this.showWorld = () -> toggle(Layer.WORLD);
    streamer.onChange(() -> javax.swing.SwingUtilities.invokeLater(this::note));
    pane.onDesignChanged(this::note);
  }

  void onShowWorld(Runnable action) {
    showWorld = action;
  }

  void attachActions(ActionContext context) {
    actions = context;
  }

  void solveStatus(@Nullable SolveStatus next) {
    solveStatus = next;
    note();
  }

  /// Takes the retained compile the service reports, which asks for the design tiles of a new one,
  /// and says what is true of the layer.
  void sync() {
    streamer.setCompile(lsp.elementsSnapshot());
    note();
  }

  /// Marks the cells of the selected element, or no cells for null.
  void highlight(@Nullable String element) {
    streamer.design().highlight(element);
  }

  /// Shows or hides the world or the design, and says which are hidden.
  void toggle(Layer layer) {
    streamer.setVisible(layer, !streamer.isVisible(layer));
    boolean world = actions != null && actions.worldWorkspace();
    if (!streamer.isVisible(Layer.WORLD) && !streamer.isVisible(Layer.DESIGN))
      pane.showEmpty(
          "No layers shown",
          world ? "Show the world to see the assembly." : "Show the world to see the site.",
          "Show world",
          "scene.toggle-world",
          () -> showWorld.run());
    else if (!streamer.isVisible(Layer.WORLD) && streamer.designMeshes().isEmpty())
      pane.showEmpty(
          "No cells to show",
          world ? "Show the world to see the assembly." : "Show the world to see the site.",
          "Show world",
          "scene.toggle-world",
          () -> showWorld.run());
    else if (streamer.worldProgress().loading())
      pane.showEmpty(
          world ? "Loading the assembly" : "Loading the site", "Loading the saved world snapshot.");
    else
      // The layers are shown and none of their cells is in view, so the camera has left them.
      pane.showEmpty(
          "No cells in view",
          world
              ? "Reset the camera to return to the assembly."
              : "Reset the camera to return to the site.",
          Actions.get("camera.reset").name(),
          "camera.reset",
          () -> {
            if (actions != null) MenuBars.dispatch(actions, "camera.reset");
            else pane.resetCamera();
          });
    note();
  }

  /// Shows or hides the world or the design to match a remembered view, saying what a toggle says.
  void show(Layer layer, boolean visible) {
    if (streamer.isVisible(layer) != visible) toggle(layer);
  }

  /// Selects the owner of the first drawn design cell unless the click missed all cells. A miss in
  /// or just beside a current declaration keeps the selection, as in Top and Side.
  void pick(Ray ray, boolean keepSelection, @Nullable String current) {
    if (!streamer.isVisible(Layer.DESIGN)) return;
    var cell = pickCell(ray).orElse(null);
    if (cell != null) {
      if (!keepSelection || !cell.owner().equals(current)) chosen(cell);
    } else if (!keepSelection && current != null) {
      choose.accept(null);
      pane.pickNote(null);
    }
  }

  /// Selects the element at the camera's target, the cell under the middle of the view, for a user
  /// who is not using the pointer. Unlike a click it says when there is none.
  void pickAtTarget() {
    var cell = pickCell(pane.camera().targetRay());
    if (cell.isPresent()) chosen(cell.get());
    else pane.pickNote("No cell at the camera target.");
  }

  Optional<DesignLayer.Picked> pickCell(Ray ray) {
    // Cells that are not drawn are not picked.
    if (!streamer.isVisible(Layer.DESIGN)) return Optional.empty();
    return streamer.design().pick(ray, pane.cutRegion());
  }

  private void chosen(DesignLayer.Picked cell) {
    choose.accept(cell.owner());
    pane.pickNote(describe(cell));
  }

  /// What a pick found, in a sentence: the element chosen and, for a conflict, who else claims the
  /// cell.
  static String describe(DesignLayer.Picked cell) {
    var place = "X " + cell.x() + ", Y " + cell.y() + ", Z " + cell.z();
    if (cell.role() == Role.CONFLICT)
      return "Selected "
          + cell.owner()
          + ". It overlaps "
          + String.join(", ", cell.others())
          + " at "
          + place
          + ".";
    var state =
        cell.held()
            ? " This cell is held back from the plan."
            : cell.inPlace() ? " The matching block is in the world snapshot." : "";
    return "Selected " + cell.owner() + " at " + place + "." + state;
  }

  /// The readout names hidden layers and genuine refusals. Captions tell when visible cells are
  /// old.
  private String text(@Nullable Recovery recovery) {
    var parts = new ArrayList<String>();
    if (!streamer.isVisible(Layer.WORLD)) parts.add("Hiding the world.");
    if (!streamer.isVisible(Layer.DESIGN)) parts.add("Hiding the design.");
    if (recovery != null && (actions == null || recovery.actionId() == null))
      parts.add(recovery.message());
    return String.join(" ", parts);
  }

  private @Nullable Recovery recovery() {
    if (!streamer.isVisible(Layer.DESIGN)
        || streamer.designRefusal().orElse(null) != TileStreamer.DesignRefusal.NO_DESIGN
        || streamer.designCells() != DesignCells.NONE) return null;
    var state = pane.designState();
    // Every sentence comes from the design's state, so this one agrees with the preview and the
    // Inspector; only the step that follows from it is chosen here.
    var sentence = state.preview().orElse(null);
    return sentence == null ? null : recoveryFor(state, sentence);
  }

  private Recovery recoveryFor(DesignState state, String sentence) {
    if (state.standing() == DesignState.Standing.BROKEN_SOURCE) {
      boolean canOpen =
          actions != null && actions.unavailableReason("scene.open-blocking-finding") == null;
      return canOpen
          ? new Recovery(sentence, "scene.open-blocking-finding", "Open finding")
          : new Recovery(sentence, "view.findings", "All findings");
    }
    if (state.standing().wantsSolve()) {
      var action = availableSolveAction();
      return action == null
          ? new Recovery(sentence, "view.findings", "Elements to solve")
          : new Recovery(sentence, action.id(), action.name());
    }
    if (state.wantsFirstElement() && actions != null && !actions.demo())
      return new Recovery(sentence, "file.new-design", Actions.get("file.new-design").name());
    return new Recovery(sentence, null, null);
  }

  private @Nullable StudioAction availableSolveAction() {
    if (solveStatus == null || actions == null) return null;
    String id = solveStatus.solveAction().orElse(null);
    if (id == null || actions.unavailableReason(id) != null) return null;
    for (var action : actions.siteActions().actions()) {
      if (action.id().equals(id)) return action;
    }
    return null;
  }

  void close() {
    closed = true;
    clearRecovery();
  }

  private void clearRecovery() {
    var actionId = shownRecovery == null ? null : shownRecovery.actionId();
    if (actionId == null) return;
    pane.clearNoticeAction(actionId);
    shownRecovery = null;
  }

  private void note() {
    if (closed) return;
    var next = recovery();
    pane.designNote(text(next));
    var context = actions;
    if (context == null) return;
    if (java.util.Objects.equals(shownRecovery, next)) return;
    clearRecovery();
    shownRecovery = next;
    var actionId = next == null ? null : next.actionId();
    if (next != null && actionId != null)
      pane.noticeAction(
          next.message(), next.label(), actionId, () -> MenuBars.dispatch(context, actionId));
  }
}
