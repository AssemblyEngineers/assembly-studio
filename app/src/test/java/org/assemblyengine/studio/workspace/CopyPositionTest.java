package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Copy position puts the cell the pointer was last over on the clipboard as a design file writes a
/// position, from its key, the View menu and the palette.
final class CopyPositionTest {
  @TempDir Path temporaryDirectory;

  @Test
  void thePointedCellIsCopiedInTheDesignLanguagesFormAndTheStatusSaysWhichCell() throws Exception {
    Files.writeString(temporaryDirectory.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(temporaryDirectory);
    var runs = new MutationRuns();
    var copied = new ArrayList<String>();
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view =
          new WorkspaceView(
              site,
              path -> {},
              theme -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              WorkspaceEngine.none());
      view.clipboard(copied::add);
      viewRef.set(view);
    });
    var view = viewRef.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        var action = Actions.get("view.copy-position");
        assertEquals("Copy position", action.name());
        assertNotNull(action.keyStroke(), "a command with no keyboard path is unfinished");

        // Before the pointer has been over a cell there is nothing to copy, and it says so.
        assertEquals(
            "Point at a cell in the 3D, Top or Side view first.",
            view.unavailableReason("view.copy-position"));
        view.run("view.copy-position");
        assertEquals(java.util.List.of(), copied);

        var pane = view.view3dPane();
        pane.setSize(800, 520);
        pane.pointerCells(
            ray -> cancelled -> Optional.of(new View3dPane.Pointed(new Point(-14, 70, 99), null)));
        pane.dispatchEvent(
            new MouseEvent(
                pane,
                MouseEvent.MOUSE_MOVED,
                System.currentTimeMillis(),
                0,
                400,
                260,
                0,
                false,
                0));
        pane.restPointerForTest();
        // The pointer leaves the view to reach a menu or the palette, and the cell is kept.
        pane.dispatchEvent(
            new MouseEvent(
                pane,
                MouseEvent.MOUSE_EXITED,
                System.currentTimeMillis(),
                0,
                900,
                260,
                0,
                false,
                0));
        assertNull(view.unavailableReason("view.copy-position"));

        MenuBars.dispatch(view, "view.copy-position");
        assertEquals(java.util.List.of("[-14, 70, 99]"), copied);

        var status = new StringBuilder();
        texts(view.statusBar(), status);
        assertTrue(status.toString().contains("Copied [-14, 70, 99]."), status.toString());

        // Far ground has no level to copy, and the command says so in place of an older cell.
        pane.pointerCells(ray ->
            cancelled -> Optional.of(new View3dPane.Pointed(new Point(3, 200, 4), null, false)));
        pane.dispatchEvent(
            new MouseEvent(
                pane,
                MouseEvent.MOUSE_MOVED,
                System.currentTimeMillis(),
                0,
                410,
                260,
                0,
                false,
                0));
        pane.restPointerForTest();
        assertEquals(
            "Point at nearer ground to copy a position. Far ground is drawn without its"
                + " height.",
            view.unavailableReason("view.copy-position"));
        view.run("view.copy-position");
        assertEquals(java.util.List.of("[-14, 70, 99]"), copied);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void texts(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, text);
  }
}
