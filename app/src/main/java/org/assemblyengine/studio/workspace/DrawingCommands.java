package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.view3d.HandleLayer;

/// A drawing command must read the current address when invoked. The Inspector and the preview can
/// change the active shape independently while a menu remains open.
record DrawingCommands(ToolPanel tools, ElementShapes shapes, HostShapeDrawing drawing) {
  void bindTools(CommandBindings commands, HandleLayer handles, Runnable focusPreview) {
    commands.bind(
        "tools.select",
        () -> {
          if (tools.unavailableReason("tools.cancel") == null) tools.run("tools.cancel");
          else focusPreview.run();
        });
    commands.delegate(
        tools::run,
        tools::unavailableReason,
        "tools.scratch",
        "tools.coordinates",
        "tools.insert",
        "tools.remove",
        "tools.box",
        "tools.pick",
        "tools.pick-selected",
        "tools.pick-remove",
        "tools.range",
        "tools.commit",
        "tools.cancel",
        "tools.draw",
        "tools.draw-add",
        "tools.draw-height",
        "tools.draw-remove",
        "tools.raise-box-top",
        "tools.lower-box-top",
        "tools.raise-box-bottom",
        "tools.lower-box-bottom",
        "tools.cancel-job");
    commands.delegate(
        handles::run,
        handles::unavailableReason,
        "handles.next",
        "handles.previous",
        "handles.cancel");
    commands.delegate(
        handles::run,
        id -> nudgeUnavailable(handles, id),
        "handles.left",
        "handles.right",
        "handles.forward",
        "handles.back",
        "handles.up",
        "handles.down");
    commands.bind(
        "handles.open-design-file", handles::openDesignFile, handles::openDesignFileUnavailable);
  }

  private String nudgeUnavailable(HandleLayer handles, String id) {
    var reason = handles.unavailableReason(id);
    var selected = tools.selection();
    if (reason == null || selected == null || selected.readOnly()) return reason;
    var unrecorded = selected.shapePrintUnavailable();
    return unrecorded == null || tools.namesHistory() ? reason : unrecorded;
  }

  void bindInspector(CommandBindings commands, ElementInspector inspector) {
    commands.delegate(
        inspector::runRecovery,
        inspector::recoveryUnavailable,
        "inspector.retry-settings",
        "inspector.retry-edit",
        "inspector.open-blocking-finding",
        "inspector.recover-setting",
        "inspector.open-settings-file");
    commands.delegate(
        inspector::runFormAction,
        inspector::formActionUnavailable,
        "inspector.addSetting",
        "inspector.cancelSettingDraft",
        "inspector.removeSetting",
        "inspector.removeField",
        "inspector.removeRow",
        "inspector.addRow",
        "inspector.addSiteSetting",
        "inspector.removeSiteSetting",
        "inspector.resetToSite",
        "inspector.addReference",
        "inspector.removeReference",
        "inspector.pickReference",
        "inspector.cancelPick",
        "inspector.saveRequiredSiteSettings",
        "inspector.cancelRequiredSiteSettings",
        "inspector.addShape");
    commands.bind(
        "inspector.redraw",
        () -> drawing.redraw(activeShape()),
        () -> drawing.pickReason(activeShape()));
    commands.bind(
        "inspector.addPoint",
        () -> drawing.addPoint(activeShape()),
        () -> drawing.addPointReason(activeShape()));
    commands.bind(
        "inspector.pickLevel",
        () -> drawing.pickLevel(activeLevel()),
        () -> drawing.pickLevelReason(activeLevel()));
    commands.bind("inspector.changeHeight", this::changeHeight, this::heightReason);
  }

  private void changeHeight() {
    if (tools.session().hasRedrawHeightOffer()) tools.changeRedrawnHeight();
    else drawing.changeHeight(activeShape());
  }

  private String heightReason() {
    return tools.session().hasRedrawHeightOffer()
        ? null
        : drawing.changeHeightReason(activeShape());
  }

  private ElementShapes.ShapeId activeShape() {
    return shapes
        .currentShape()
        .map(ElementShapes.Shape::id)
        .orElseGet(() -> shapes.current().orElse(null));
  }

  ElementShapes.LevelId activeLevel() {
    return shapes.currentLevel().map(ElementShapes.Level::id).orElseGet(drawing::currentLevel);
  }
}
