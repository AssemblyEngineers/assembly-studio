package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DesignEditUndoTest {
  @TempDir Path root;

  @Test
  void workspaceUndoRevertsClosedFileEditsAndRefusesToOverwriteLaterChanges() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    var file = root.resolve("closed.ae");
    Files.writeString(file, "before\n");
    var viewRef = new AtomicReference<WorkspaceView>();
    var operations = new SessionOperations();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new org.assemblyengine.studio.cli.MutationRuns();
      viewRef.set(
          WorkspaceView.of(DemoSite.openLocal(root))
              .mutationRuns(runs)
              .operations(operations)
              .build());
    });
    var view = viewRef.get();
    WorkspaceTestSupport.awaitLoaded(view);
    try {
      var range =
          new WorkspaceEdit.Range(
              new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, 6));
      var edit =
          new WorkspaceEdit(
              List.of(
                  new WorkspaceEdit.FileEdit(
                      file.toUri().toString(),
                      null,
                      List.of(new WorkspaceEdit.TextEdit(range, "after")))));
      for (boolean externalChange : List.of(false, true)) {
        var done = new CompletableFuture<WorkspaceEditApplier.Outcome>();
        SwingUtilities.invokeAndWait(() -> view.applyDesignEdit(edit, done::complete));
        var outcome = done.get(5, TimeUnit.SECONDS);
        assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome, outcome::toString);
        awaitIdle(operations);
        assertEquals("after\n", Files.readString(file));
        if (externalChange) Files.writeString(file, "later\n");
        var undone = new AtomicReference<CompletableFuture<java.util.Optional<String>>>();
        SwingUtilities.invokeAndWait(() -> {
          assertNull(view.unavailableReason("edit.undo-workspace-edit"));
          undone.set(view.undoDesignEdit());
        });
        var refusal = undone.get().get(5, TimeUnit.SECONDS);
        assertEquals(externalChange, refusal.isPresent());
        assertEquals(externalChange ? "later\n" : "before\n", Files.readString(file));
        awaitIdle(operations);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  public static void awaitIdle(SessionOperations operations) throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }

  @Test
  void canvasAndInspectorKeysShareUndoAndRedoAndNewEditsClearRedo() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    var file = root.resolve("closed.ae");
    Files.writeString(file, "before\n");
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      view.setSize(1100, 700);
      layout(view);
      viewRef.set(view);
    });
    var view = viewRef.get();
    WorkspaceTestSupport.awaitLoaded(view);
    try {
      apply(view, file, "before", "after");
      SwingUtilities.invokeAndWait(() -> {
        try (var focus = new Focus()) {
          var pane = view.view3dPane();
          pane.setMode(org.assemblyengine.studio.view3d.ViewMode.PLAN);
          layout(view);
          focus.press(pane.sliceView(), "edit.undo");
        }
      });
      awaitText(file, "before\n");
      awaitAction(view, "edit.redo-workspace-edit");
      SwingUtilities.invokeAndWait(() -> {
        // A keyboard-focusable Inspector row follows the same ancestor binding as its
        // neighbour buttons, instead of using the slice's own focused shortcuts.
        var inspector = find(view, ElementInspector.class);
        assertNotNull(inspector);
        var row = new JPanel();
        row.setFocusable(true);
        inspector.add(row);
        try (var focus = new Focus()) {
          focus.press(row, "edit.redo");
        } finally {
          inspector.remove(row);
        }
      });
      awaitText(file, "after\n");
      awaitAction(view, "edit.undo-workspace-edit");
      assertTrue(replay(view, false).isEmpty());
      Files.writeString(file, "external\n");
      assertTrue(replay(view, true).orElseThrow().contains("changed after undo"));
      assertEquals("external\n", Files.readString(file));
      apply(view, file, "external", "new");
      SwingUtilities.invokeAndWait(
          () -> assertNotNull(view.unavailableReason("edit.redo-workspace-edit")));
      assertEquals("new\n", Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void sourceAndPreviewKeepSharedStepsInOrderWithoutUndoingUnrelatedTyping() throws Exception {
    root = root.toRealPath();
    Path first = root.resolve("first.ae");
    Path second = root.resolve("second.ae");
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(first, "# first\n");
    Files.writeString(second, "# second\n");
    var holder = new AtomicReference<WorkspaceView>();
    var operations = new SessionOperations();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new org.assemblyengine.studio.cli.MutationRuns();
      holder.set(
          WorkspaceView.of(DemoSite.openLocal(root))
              .mutationRuns(runs)
              .operations(operations)
              .build());
    });
    var view = holder.get();
    WorkspaceTestSupport.awaitLoaded(view);
    try {
      var combined =
          new WorkspaceEdit(
              List.of(
                  replacement(first, "# first", "# moved first"),
                  replacement(second, "# second", "# moved second")));
      var done = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().applyWorkspaceEdit(combined, "Move both areas", done::complete));
      assertInstanceOf(WorkspaceEditApplier.Applied.class, done.get(5, TimeUnit.SECONDS));
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("first.ae")));
      awaitEditor(view, Path.of("first.ae"), "# moved first\n");
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        var area = view.editorPanel().selectedEditor().area();
        assertEquals("Undo Move both areas", view.historyActionName(false, area));
        try (var focus = new Focus()) {
          focus.press(area, "edit.undo");
        }
      });
      awaitEditor(view, Path.of("first.ae"), "# first\n");
      awaitText(second, "# second\n");
      awaitAction(view, "edit.redo-workspace-edit");
      SwingUtilities.invokeAndWait(() -> {
        var area = view.editorPanel().selectedEditor().area();
        try (var focus = new Focus()) {
          focus.press(area, "edit.redo");
        }
      });
      awaitEditor(view, Path.of("first.ae"), "# moved first\n");
      awaitText(second, "# moved second\n");
      awaitIdle(operations);

      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("site.ae")));
      awaitEditor(view, Path.of("site.ae"), "site sample {}\n");
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        var area = view.editorPanel().selectedEditor().area();
        area.append("# unrelated typing\n");
        assertEquals("Undo Typing", view.historyActionName(false, area));
        var preview = view.view3dPane();
        preview.setMode(org.assemblyengine.studio.view3d.ViewMode.PLAN);
        try (var focus = new Focus()) {
          focus.press(preview.sliceView(), "edit.undo");
        }
      });
      awaitText(second, "# second\n");
      // The step undoes second.ae on disk first, then first.ae in its open tab, unsaved. Closing
      // the window does not stop an undo it already admitted, and a part still to run then finds
      // no open tab and writes first.ae into the folder being deleted. Wait for the whole step.
      awaitOpenText(view, Path.of("first.ae"), "# first\n");
      awaitIdle(operations);
      assertEquals("# moved first\n", Files.readString(first));
      SwingUtilities.invokeAndWait(() ->
          assertEquals("site sample {}\n# unrelated typing\n", view.editorPanel().currentText()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static WorkspaceEdit.FileEdit replacement(Path path, String before, String after) {
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, before.length()));
    return new WorkspaceEdit.FileEdit(
        path.toUri().toString(), null, List.of(new WorkspaceEdit.TextEdit(range, after)));
  }

  private static void awaitEditor(WorkspaceView view, Path file, String text) throws Exception {
    for (int tries = 0; tries < 500; tries++) {
      var current = new java.util.concurrent.atomic.AtomicBoolean();
      SwingUtilities.invokeAndWait(() ->
          current.set(
              file.equals(view.editorPanel().currentFile())
                  && text.equals(view.editorPanel().currentText())
                  && !view.editorPanel().isBusy()));
      if (current.get()) return;
      Thread.sleep(10);
    }
    fail("Editor did not show " + file + ": " + text);
  }

  private static void awaitOpenText(WorkspaceView view, Path file, String text) throws Exception {
    var open = new AtomicReference<java.util.Optional<String>>();
    for (int tries = 0; tries < 500; tries++) {
      SwingUtilities.invokeAndWait(() -> open.set(view.editorPanel().openDesignText(file)));
      if (open.get().filter(text::equals).isPresent()) return;
      Thread.sleep(10);
    }
    assertEquals(java.util.Optional.of(text), open.get(), "the open tab of " + file);
  }

  static java.util.Optional<String> replay(WorkspaceView view, boolean redo) throws Exception {
    var result = new AtomicReference<CompletableFuture<java.util.Optional<String>>>();
    SwingUtilities.invokeAndWait(
        () -> result.set(redo ? view.redoDesignEdit() : view.undoDesignEdit()));
    return result.get().get(5, TimeUnit.SECONDS);
  }

  static void apply(WorkspaceView view, Path file, String before, String after) throws Exception {
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, before.length()));
    var edit =
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.FileEdit(
                    file.toUri().toString(),
                    null,
                    List.of(new WorkspaceEdit.TextEdit(range, after)))));
    var done = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    SwingUtilities.invokeAndWait(() -> view.applyDesignEdit(edit, done::complete));
    assertInstanceOf(WorkspaceEditApplier.Applied.class, done.get(5, TimeUnit.SECONDS));
  }

  static void awaitText(Path file, String expected) throws Exception {
    for (int attempt = 0; attempt < 200; attempt++) {
      if (expected.equals(Files.readString(file))) return;
      Thread.sleep(10);
    }
    assertEquals(expected, Files.readString(file));
  }

  static void awaitAction(WorkspaceView view, String id) throws Exception {
    var reason = new AtomicReference<String>();
    for (int attempt = 0; attempt < 200; attempt++) {
      SwingUtilities.invokeAndWait(() -> reason.set(view.unavailableReason(id)));
      if (reason.get() == null) return;
      Thread.sleep(10);
    }
    assertNull(reason.get());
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

  static final class Focus extends DefaultKeyboardFocusManager implements AutoCloseable {
    private final KeyboardFocusManager prior =
        KeyboardFocusManager.getCurrentKeyboardFocusManager();

    Focus() {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(this);
    }

    void focus(Component target) {
      setGlobalFocusOwner(target);
    }

    void press(Component target, String action) {
      setGlobalFocusOwner(target);
      var key = Actions.get(action).keyStroke();
      redispatchEvent(
          target,
          new KeyEvent(
              target,
              KeyEvent.KEY_PRESSED,
              0,
              key.getModifiers(),
              key.getKeyCode(),
              KeyEvent.CHAR_UNDEFINED));
    }

    void type(javax.swing.text.JTextComponent target, char character) {
      setGlobalFocusOwner(target);
      redispatchEvent(
          target, new KeyEvent(target, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, character));
    }

    void pressReturn(Component target) {
      setGlobalFocusOwner(target);
      for (int event : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED))
        redispatchEvent(target, new KeyEvent(target, event, 0, 0, KeyEvent.VK_ENTER, '\n'));
    }

    @Override
    public void close() {
      setGlobalFocusOwner(null);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(prior);
    }
  }
}
