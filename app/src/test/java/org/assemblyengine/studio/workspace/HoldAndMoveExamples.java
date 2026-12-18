package org.assemblyengine.studio.workspace;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.JComponent;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// Puts a window, or an Inspector on its own, into the held and partial-move states the screenshots
/// show.
public final class HoldAndMoveExamples {
  private HoldAndMoveExamples() {}

  /// Pins the Inspector, which holds its element, and moves the selection elsewhere when asked.
  public static void holdInspector(JComponent screen, boolean otherSelection) {
    var view = (WorkspaceView) screen;
    view.run("view.inspector");
    view.run("view.pin-inspector");
    if (otherSelection) view.reveal("old_shed");
  }

  /// Says above the editor tabs that a block move stopped after its first save.
  public static void stopMovePartway(JComponent screen) {
    var view = (WorkspaceView) screen;
    var partial = new BlockMove.Partial(Path.of("site.ae"), Path.of("platform.ae"));
    view.editorPanel()
        .moveStopped(partial.sourceNotSaved(new BlockMove.SaveStop.Failed("Disk full")));
  }

  /// An Inspector holding an element that has since left the design.
  public static JComponent heldMissingInspector() {
    var grade = new Element("grade", "cells", "kernel", "grade.ae", 0, 0, null);
    var elements = new ArrayList<Element>(List.of(grade));
    var selection = new ElementSelection();
    var inspector =
        new ElementInspector(
            language(elements), new SchematicView(), selection, null, null, id -> {}, true);
    selection.select("grade", Path.of("grade.ae"));
    inspector.hold();
    elements.clear();
    inspector.refresh();
    return inspector;
  }

  private static LanguageServer language(List<Element> elements) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elementsSnapshot", "elementCells" -> Optional.empty();
                  case "connectionGeneration", "elementsRevision", "designCheckRevision" -> 0L;
                  case "fileVersions" -> Map.of("grade.ae", 1);
                  case "checkingDesign" -> false;
                  case "elements" -> List.copyOf(elements);
                  case "components" ->
                      List.of(new LanguageServer.Component("kernel", "1.0", "kernel"));
                  case "diagnostics" -> List.of();
                  case "toString" -> "example language server";
                  default -> null;
                });
  }
}
