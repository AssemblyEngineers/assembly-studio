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
import java.util.List;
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
  private static final String COPY_POSITION = "view.copy-position";
  private static final String COPIED_POSITION = "[-14, 70, 99]";

  @TempDir Path temporaryDirectory;

  @Test
  void thePointedCellIsCopiedInTheDesignLanguagesFormAndTheStatusSaysWhichCell() throws Exception {
    var copied = new ArrayList<String>();
    var view = openWorkspace(copied);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        var action = Actions.get(COPY_POSITION);
        assertEquals("Copy position", action.name());
        assertNotNull(action.keyStroke(), "a command with no keyboard path is unfinished");
        assertEquals(
            "Point at a cell in the 3D, Top or Side view first.",
            view.unavailableReason(COPY_POSITION));
        view.run(COPY_POSITION);
        assertEquals(List.of(), copied);

        var pane = view.view3dPane();
        pane.setSize(800, 520);
        WorkspaceModesTest.layoutAll(pane);
        var hit = new AtomicReference<>(new View3dPane.Pointed(new Point(-14, 70, 99), null));
        pane.pointerCells(ray -> {
          var answer = hit.get();
          return cancelled -> Optional.of(answer);
        });
        pointAt(pane, 400);
        assertCopyFromMenu(view, copied);
        hit.set(new View3dPane.Pointed(new Point(3, 200, 4), null, false));
        assertFarGroundCannotReplaceCopiedCell(view, copied);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView openWorkspace(List<String> copied) throws Exception {
    Files.writeString(temporaryDirectory.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(temporaryDirectory);
    var runs = new MutationRuns();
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
    return viewRef.get();
  }

  private static void assertCopyFromMenu(WorkspaceView view, List<String> copied) {
    // The pointer leaves the view to reach the menu, so the last pointed cell must be retained.
    pointerEvent(view.view3dPane(), MouseEvent.MOUSE_EXITED, 900);
    assertNull(view.unavailableReason(COPY_POSITION));
    MenuBars.dispatch(view, COPY_POSITION);
    assertEquals(List.of(COPIED_POSITION), copied);

    var status = new StringBuilder();
    texts(view.statusBar(), status);
    assertTrue(status.toString().contains("Copied " + COPIED_POSITION + "."), status.toString());
  }

  private static void assertFarGroundCannotReplaceCopiedCell(
      WorkspaceView view, List<String> copied) {
    pointAt(view.view3dPane(), 410);
    assertEquals(
        "Point at nearer ground to copy a position. Far ground is drawn without its height.",
        view.unavailableReason(COPY_POSITION));
    view.run(COPY_POSITION);
    assertEquals(List.of(COPIED_POSITION), copied);
  }

  private static void pointAt(View3dPane pane, int x) {
    assertTrue(pane.editBounds().contains(x, 260), pane.editBounds().toString());
    pointerEvent(pane, MouseEvent.MOUSE_MOVED, x);
    pane.restPointerForTest();
  }

  private static void pointerEvent(View3dPane pane, int type, int x) {
    pane.dispatchEvent(
        new MouseEvent(pane, type, System.currentTimeMillis(), 0, x, 260, 0, false, 0));
  }

  private static void texts(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, text);
  }
}
