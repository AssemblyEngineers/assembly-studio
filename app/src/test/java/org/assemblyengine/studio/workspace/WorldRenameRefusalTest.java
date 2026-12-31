package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldRenameRefusalTest {
  @Test
  void theCommandAndDirectOpenExplainTheRefusalWithoutChangingFiles(@TempDir Path temporary)
      throws Exception {
    var root = Files.createDirectory(temporary.resolve("project")).toRealPath();
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(root.resolve("bay"));
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [0,0,0] } }");
    var file = Path.of("bay/roads.ae");
    Files.writeString(root.resolve(file), "cells old {}");
    var point = new WorldInspection.Point(0, 0, 0);
    var site =
        DemoSite.openWorld(
            new WorldInspection.World(
                WorldFormat.read(root, "hall", "bay"),
                new WorldInspection.Assembly("bay", "minecraft:overworld", point, point),
                null));
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site).changeTheme(ignored -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var before = TreeSnapshot.of(root);
      var reason = "Renaming elements isn’t available in a world yet.";
      SwingUtilities.invokeAndWait(() -> {
        var action = ElementRenameWorkflow.ACTION;
        assertEquals(reason, view.unavailableReason(action));
        view.run(action);
        assertEquals(reason, view.statusBar().message());

        var selection = new ElementSelection();
        selection.select("bay.old", file);
        var messages = new ArrayList<String>();
        var rename =
            new ElementRenameWorkflow(
                site,
                selection,
                view.editorPanel(),
                () -> false,
                () -> false,
                new SessionOperations(),
                messages::add,
                dialog -> fail("Rename opened a dialog"));
        assertEquals(reason, rename.unavailableReason());
        rename.open(view, () -> true, () -> fail("Rename navigated"));
        assertEquals(List.of(reason), messages);
        assertTrue(view.editorPanel().openDesignText(file).isEmpty());
      });
      assertEquals(before, TreeSnapshot.of(root));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }
}
