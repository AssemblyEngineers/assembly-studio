package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Undo is a command of the window, not of a text field: the Edit menu, the key and the Undo link
/// beside a status message all undo the last design edit from wherever focus is, except inside a
/// text editor, which keeps its own history.
class UndoEverywhereTest {
  @TempDir Path temporary;
  private Path root;
  private final SessionOperations operations = new SessionOperations();

  @BeforeEach
  void realRoot() throws Exception {
    root = temporary.toRealPath();
  }

  private WorkspaceView open(Path file) throws Exception {
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(file, "before\n");
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new org.assemblyengine.studio.cli.MutationRuns();
      var view =
          WorkspaceView.of(DemoSite.openLocal(root))
              .mutationRuns(runs)
              .operations(operations)
              .build();
      view.setSize(1100, 700);
      layout(view);
      viewRef.set(view);
    });
    WorkspaceTestSupport.awaitLoaded(viewRef.get());
    return viewRef.get();
  }

  @Test
  void theEditMenuUndoesAndRedoesTheDesignEditFromAnyFocusOutsideText() throws Exception {
    var file = root.resolve("closed.ae");
    var view = open(file);
    try {
      var bar = edt(() -> MenuBars.build(view));
      var edit = edt(() -> bar.getMenu(1));
      assertEquals("Edit", edit.getText());
      var undo = edt(() -> item(edit, "edit.undo"));
      var redo = edt(() -> item(edit, "edit.redo"));

      try (var focus = new DesignEditUndoTest.Focus()) {
        var button = edt(() -> find(view, JButton.class));
        SwingUtilities.invokeAndWait(() -> {
          focus.focus(button);
          select(edit);
          assertFalse(undo.isEnabled(), "Nothing has been edited yet.");
          assertEquals("Undo", undo.getText());
          assertEquals("No design edit to undo.", undo.getToolTipText());
          assertEquals("Redo", redo.getText());
        });
        for (var target : targets(view)) {
          apply(view, file);
          SwingUtilities.invokeAndWait(() -> {
            focus.focus(target);
            select(edit);
            assertTrue(
                undo.isEnabled(),
                () -> "Undo is available from " + target.getClass().getSimpleName());
            assertEquals("Undo Edit design", undo.getText());
            assertNull(undo.getToolTipText());
            undo.doClick(0);
          });
          DesignEditUndoTest.awaitText(file, "before\n");
          DesignEditUndoTest.awaitAction(view, "edit.redo-workspace-edit");
          SwingUtilities.invokeAndWait(() -> {
            focus.focus(target);
            select(edit);
            assertTrue(redo.isEnabled());
            assertEquals("Redo Edit design", redo.getText());
            redo.doClick(0);
          });
          DesignEditUndoTest.awaitText(file, "after\n");
          DesignEditUndoTest.awaitAction(view, "edit.undo-workspace-edit");
          undo(view);
          DesignEditUndoTest.awaitText(file, "before\n");
        }

        // Inside a text editor the same item belongs to the editor's own history.
        apply(view, file);
        SwingUtilities.invokeAndWait(() -> {
          var source = find(view, RSyntaxTextArea.class);
          assertNotNull(source);
          focus.focus(source);
          select(edit);
          assertNotEquals("Undo Edit design", undo.getText());
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void undoIsOfferedAndRunsWhileOpenFilesAreReadBack() throws Exception {
    var file = root.resolve("closed.ae");
    var view = open(file);
    try (var focus = new DesignEditUndoTest.Focus()) {
      apply(view, file);
      var edit = edt(() -> MenuBars.build(view).getMenu(1));
      var undo = edt(() -> item(edit, "edit.undo"));
      var button = edt(() -> find(view, JButton.class));
      // As the site watcher does after every edit: a read of the open files back from disk.
      var read = edt(operations::beginRead);
      try {
        SwingUtilities.invokeAndWait(() -> {
          focus.focus(button);
          select(edit);
          assertTrue(
              undo.isEnabled(),
              () -> "Undo is offered while files are read: " + undo.getToolTipText());
        });
        assertEquals(java.util.Optional.empty(), DesignEditUndoTest.replay(view, false));
        DesignEditUndoTest.awaitText(file, "before\n");
      } finally {
        SwingUtilities.invokeAndWait(() -> {
          read.workerExited();
          read.published();
        });
      }
      DesignEditUndoTest.awaitIdle(operations);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void menuClosureRestoresPreMenuFocusAfterUndoAndRedo() throws Exception {
    var file = root.resolve("closed.ae");
    var view = open(file);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var edit = edt(() -> MenuBars.build(view).getMenu(1));
      var toolbar = edt(() -> find(view, JButton.class));
      var origin =
          edt(() ->
              new JButton() {
                @Override
                public boolean isShowing() {
                  return true;
                }

                @Override
                public boolean requestFocusInWindow() {
                  focus.focus(this);
                  return true;
                }
              });
      apply(view, file);
      for (var action : List.of("edit.undo", "edit.redo")) {
        SwingUtilities.invokeAndWait(() -> {
          focus.focus(origin);
          select(edit);
          for (var listener : edit.getMenuListeners()) listener.menuDeselected(new MenuEvent(edit));
          focus.focus(toolbar);
          item(edit, action).doClick(0);
          assertSame(origin, focus.getFocusOwner());
        });
        DesignEditUndoTest.awaitText(
            file, (action.equals("edit.undo") ? "before" : "after") + "\n");
        DesignEditUndoTest.awaitAction(
            view,
            action.equals("edit.undo") ? "edit.redo-workspace-edit" : "edit.undo-workspace-edit");
        assertSame(origin, edt(focus::getFocusOwner));
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void theKeyUndoesFromAToolbarButtonAndASitePane() throws Exception {
    var file = root.resolve("closed.ae");
    var view = open(file);
    try (var focus = new DesignEditUndoTest.Focus()) {
      for (var target :
          List.of(edt(() -> find(view, JButton.class)), edt(() -> find(view, JTree.class)))) {
        apply(view, file);
        SwingUtilities.invokeAndWait(() -> focus.press(target, "edit.undo"));
        DesignEditUndoTest.awaitText(file, "before\n");
        DesignEditUndoTest.awaitAction(view, "edit.redo-workspace-edit");
        SwingUtilities.invokeAndWait(() -> focus.press(target, "edit.redo"));
        DesignEditUndoTest.awaitText(file, "after\n");
        DesignEditUndoTest.awaitAction(view, "edit.undo-workspace-edit");
        undo(view);
        DesignEditUndoTest.awaitText(file, "before\n");
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aMessageThatTeachesTheUndoKeyOffersAnUndoLink() throws Exception {
    var file = root.resolve("closed.ae");
    var view = open(file);
    try {
      var link = (AbstractButton) edt(() -> ExtensionUiFixture.named(view, "statusRecovery"));
      SwingUtilities.invokeAndWait(() -> {
        view.status("Area 2 added. " + Actions.designUndoHint());
        assertTrue(link.isVisible(), "The message offers Undo beside it.");
        assertEquals("Undo", link.getText());
        assertEquals("Undo", link.getAccessibleContext().getAccessibleName());
        view.status("Bench interval updated.");
        assertFalse(link.isVisible(), "A message that does not teach Undo has no link.");
        view.status("Area 2 added. " + Actions.designUndoHint());
        view.status(null);
        assertFalse(link.isVisible());
        view.status("Area 2 added. " + Actions.designUndoHint());
      });
      apply(view, file);
      SwingUtilities.invokeAndWait(() -> {
        view.status("Area 2 added. " + Actions.designUndoHint());
        link.doClick(0);
      });
      DesignEditUndoTest.awaitText(file, "before\n");
      // The file is written before the event that replaces the message, so wait for the message.
      SwingTestSignals.awaitState(
          () -> !link.isVisible(), "the link to go with the message it undid");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Places that are not text: a toolbar button, the site tree, the preview and the Inspector. An
  /// edit reports back from inside its file operation, and Undo is offered once that operation is
  /// released, as it is to a builder once the edit is finished. So each step here finishes before
  /// the next looks at Undo.
  private void apply(WorkspaceView view, Path file) throws Exception {
    DesignEditUndoTest.apply(view, file, "before", "after");
    DesignEditUndoTest.awaitIdle(operations);
  }

  private void undo(WorkspaceView view) throws Exception {
    assertEquals(java.util.Optional.empty(), DesignEditUndoTest.replay(view, false));
    DesignEditUndoTest.awaitIdle(operations);
  }

  private static List<Component> targets(WorkspaceView view) throws Exception {
    return edt(() -> {
      var found = new ArrayList<Component>();
      found.add(find(view, JButton.class));
      found.add(find(view, JTree.class));
      found.add(view.view3dPane());
      found.add(view.elementInspector());
      return found;
    });
  }

  private static JMenuItem item(JMenu menu, String id) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) return item;
    }
    throw new AssertionError("The Edit menu has no " + id);
  }

  private static void select(JMenu menu) {
    for (var listener : menu.getMenuListeners()) listener.menuSelected(new MenuEvent(menu));
  }

  private static <T> T edt(java.util.concurrent.Callable<T> task) throws Exception {
    var result = new AtomicReference<T>();
    var failure = new AtomicReference<Exception>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(task.call());
      } catch (Exception e) {
        failure.set(e);
      }
    });
    if (failure.get() != null) throw failure.get();
    return result.get();
  }

  private static <T extends Component> T find(Component root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Component root) {
    root.doLayout();
    if (root instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
