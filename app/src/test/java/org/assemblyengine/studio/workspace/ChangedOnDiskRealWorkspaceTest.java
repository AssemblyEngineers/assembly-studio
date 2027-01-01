package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The real workspace against the real engine and the Earthworks fixture: a change made to an open
/// design file outside Studio is never lost under the editor. A tab without edits follows the file
/// before any edit is written; a tab with edits says the file changed, refuses edits from the view
/// and the Inspector until the builder chooses, and Save asks before replacing the newer file. An
/// agent's write is Review's to report, not the editor's.
class ChangedOnDiskRealWorkspaceTest {
  private static final Path GRADE = EarthworksWorkspaceFixture.WORLD_DESIGN;
  private static final String EXTERNAL = "\n# changed outside Studio\n";
  private static final String DRAG_CANCELLED =
      "Drag cancelled: bay/grade.ae changed while you were dragging.";
  private static final Dimension SIZE = new Dimension(1440, 900);
  @TempDir Path temporary;

  private Path site;
  private LanguageServerSession engine;
  private SessionOperations operations;
  private final StandIns standIns = new StandIns();

  /// Releasing the grip before the watcher reports the change still checks the file before writing.
  /// A refused drag leaves the outside change in the tab and on disk.
  @Test
  void aDragReleasedBeforeTheWatcherReportsAnOutsideChangeWritesNothing() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      var drag = holdPadGrip(view, focus);
      SwingUtilities.invokeAndWait(() -> {
        try {
          Files.writeString(grade, original + EXTERNAL);
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        }
        drag.release();
      });
      awaitSource(view, original + EXTERNAL, "the tab showing the file's new text");
      var preview = edt(view::view3dPane);
      awaitShown(preview, DRAG_CANCELLED);
      awaitIdle();
      assertEquals(original + EXTERNAL, Files.readString(grade));
      assertEquals(original + EXTERNAL, edt(() -> source(view).getText()));
      assertFalse(edt(() -> view.editorPanel().dirty()), "Nothing was written into the tab");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A watcher report while the grip is held ends the drag and puts the reason first in the
  /// preview's readout.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDragCancelledByAnOutsideChangeSaysSoAheadOfTheGripReadout(Theme theme) throws Exception {
    var view = openEarthworks(theme);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve(GRADE);
      String outside =
          Files.readString(grade).replace("max = [10, -56, 10]", "max = [11, -56, 10]");
      var drag = holdPadGrip(view, focus);
      Files.writeString(grade, outside);
      awaitSource(view, outside, "the watcher to reload the tab mid drag");
      var preview = edt(view::view3dPane);
      awaitShown(preview, DRAG_CANCELLED);
      ReviewScreenshotTest.shoot("drag-cancelled-by-file", theme, view, SIZE);
      SwingUtilities.invokeAndWait(drag::release);
      awaitIdle();
      assertEquals(outside, Files.readString(grade));
      assertEquals(outside, edt(() -> source(view).getText()));
      assertFalse(edt(() -> view.editorPanel().dirty()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// An outside change that leaves the element as it was, such as a comment, keeps the drag going
  /// until the release, which then writes nothing and says why.
  @Test
  void aDragOverAnOutsideCommentSaysWhyOnRelease() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      var drag = holdPadGrip(view, focus);
      Files.writeString(grade, original + EXTERNAL);
      awaitSource(view, original + EXTERNAL, "the watcher to reload the tab mid drag");
      SwingUtilities.invokeAndWait(drag::release);
      awaitShown(edt(view::view3dPane), DRAG_CANCELLED);
      awaitIdle();
      assertEquals(original + EXTERNAL, Files.readString(grade));
      assertEquals(original + EXTERNAL, edt(() -> source(view).getText()));
      assertFalse(edt(() -> view.editorPanel().dirty()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// An edit asked for the moment the file changed, before any watcher could report it: the tab
  /// without edits follows the file first and the edit, made for the old text, is refused.
  @Test
  void anEditCheckedAgainstAnUnmodifiedTabReloadsItFirst() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      var outcome = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(() -> {
        try {
          Files.writeString(grade, original + EXTERNAL);
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        }
        view.editorPanel().applyWorkspaceEdit(commentEdit(view), outcome::complete);
      });
      var refused =
          assertInstanceOf(WorkspaceEditApplier.Refused.class, outcome.get(30, TimeUnit.SECONDS));
      assertEquals(
          "bay/grade.ae changed on disk, so Studio reloaded it. Try again.", refused.message());
      assertEquals(original + EXTERNAL, edt(() -> source(view).getText()));
      assertEquals(original + EXTERNAL, Files.readString(grade));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A tab with edits whose file changed outside Studio: the banner says so over the editor, an
  /// Inspector edit is refused until the builder chooses, and Save asks before replacing the newer
  /// file, with Cancel leaving it alone. Keep my version takes the banner away and lets edits
  /// through, and Save still asks; Overwrite then writes the builder's text.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void editsOverAnOutsideChangeAreRefusedUntilTheBuilderChooses(Theme theme) throws Exception {
    var view = openEarthworks(theme);
    try {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      String typed = original + "\n# typed in Studio\n";
      SwingUtilities.invokeAndWait(() -> source(view).setText(typed));
      String outside = original.replace("height = 1", "height = 2");
      assertNotEquals(original, outside, "The fixture has a berm of height 1.");
      Files.writeString(grade, outside);
      var banner = awaitBanner(view);
      assertEquals(
          List.of("Compare with disk", "Reload from disk", "Keep my version"),
          edt(() -> buttonLabels(banner)),
          "the banner's actions");
      assertTrue(edt(() -> labelText(banner)).contains("bay/grade.ae changed on disk."));
      ReviewScreenshotTest.shoot("changed-on-disk-banner", theme, view, SIZE);
      SwingUtilities.invokeAndWait(() -> button(banner, "Compare with disk").doClick(0));
      assertTrue(edt(() -> view.editorPanel().comparing()));
      ReviewScreenshotTest.shoot("changed-on-disk-comparison", theme, view, SIZE);
      SwingUtilities.invokeAndWait(() -> button(view.editorPanel(), "Back to editor").doClick(0));

      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      String refusal = moveArea(view);
      assertEquals("bay/grade.ae changed on disk. Reload it, then try again.", refusal);
      assertEquals(typed, edt(() -> source(view).getText()), "The refused move wrote nothing");

      saveWithConflictAnswer(view, 2, "Save asks before replacing the newer file");
      assertEquals(outside, Files.readString(grade), "Cancel left the newer file alone");

      SwingUtilities.invokeAndWait(() -> view.run(EditorPanel.KEEP_MY_VERSION));
      assertNull(edt(() -> diskBanner(view)), "Keep my version takes the banner away");
      assertEquals(
          "The open file has not changed on disk.",
          edt(() -> view.unavailableReason(EditorPanel.KEEP_MY_VERSION)));
      saveWithConflictAnswer(view, 0, "Save still asks after Keep my version");
      assertEquals(typed, Files.readString(grade), "Overwrite writes the builder's text");
      assertFalse(edt(() -> view.editorPanel().dirty()));
      assertNull(edt(() -> diskBanner(view)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void refreshingDiagnosticsKeepsTheConflictButtonsMounted() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var editor = view.editorPanel();
        var tab = editor.current();
        tab.buffer.showDiskChange(EXTERNAL);
        editor.refreshTab(tab);
        var keep = button(diskBanner(view), "Keep my version");
        editor.refreshTab(tab);
        assertSame(keep, button(diskBanner(view), "Keep my version"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anOldButtonCannotDecideANewerConflict() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var editor = view.editorPanel();
        var tab = editor.current();
        tab.buffer.showDiskChange(EXTERNAL);
        editor.refreshTab(tab);
        var keep = button(diskBanner(view), "Keep my version");
        var changedAgain = EXTERNAL + "# another edit\n";
        tab.buffer.showDiskChange(changedAgain);
        editor.refreshTab(tab);
        keep.doClick(0);
        assertEquals(changedAgain, tab.buffer.diskChange());
        button(diskBanner(view), "Keep my version").doClick(0);
        assertNull(tab.buffer.diskChange());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Reload from disk drops the edits for the file's new text and the banner goes with them.
  @Test
  void reloadFromDiskTakesTheNewTextAndClearsTheBanner() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      SwingUtilities.invokeAndWait(() -> source(view).setText(original + "\n# typed\n"));
      Files.writeString(grade, original + EXTERNAL);
      awaitBanner(view);
      // Coming back to the window checks the files too; the banner stays one banner.
      followDisk(view);
      assertNull(edt(() -> view.unavailableReason(EditorPanel.RELOAD_FROM_DISK)));
      awaitText(
          edt(() -> source(view)),
          (original + EXTERNAL)::equals,
          () -> view.run(EditorPanel.RELOAD_FROM_DISK),
          "the tab showing the file");
      assertNull(edt(() -> diskBanner(view)));
      assertFalse(edt(() -> view.editorPanel().dirty()));
      assertEquals(original + EXTERNAL, Files.readString(grade));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// In a Save conflict, Return cancels even with focus on Reload from disk. Reloading separately
  /// can be undone from the source editor or the Edit menu, with status that names the result.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void saveConflictCancelsOnReturnAndUndoingAReloadSaysWhatItDid(Theme theme) throws Exception {
    var view = openEarthworks(theme);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      String typed = original + "\n# typed in Studio\n";
      SwingUtilities.invokeAndWait(() -> source(view).setText(typed));
      String outside = original + EXTERNAL;
      Files.writeString(grade, outside);
      awaitBanner(view);

      var dialog = cancelConflictWithReturn(view);
      assertEquals(outside, Files.readString(grade), "Cancel left the newer file alone");
      assertEquals(typed, edt(() -> source(view).getText()), "Cancel kept the edits");
      captureSaveChoices(dialog, theme);

      verifyReloadHistory(view, focus, typed, outside, theme);
      assertEquals(outside, Files.readString(grade), "Neither undo nor redo of a reload writes");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private DialogScaffold cancelConflictWithReturn(WorkspaceView view) throws Exception {
    var asked = new CompletableFuture<DialogScaffold>();
    var answered = new AtomicInteger(-1);
    SwingUtilities.invokeAndWait(() -> {
      standIns.saveConflict.set(path -> {
        var dialog = WorkspaceView.saveConflictChoice(path, answered::set);
        // Return as the sheet's window delivers it, with focus on the last answer.
        dialog.answerReturn(
            new KeyEvent(
                dialog.primaryButton(), KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n'));
        asked.complete(dialog);
        return answered.get() < 0 ? 2 : answered.get();
      });
      view.run("file.save");
    });
    var dialog = asked.get(30, TimeUnit.SECONDS);
    awaitIdle();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "bay/grade.ae changed on disk. Your edits are still open.", dialog.headingText());
      assertEquals(
          List.of("Overwrite disk file", "Compare", "Cancel", "Reload from disk"),
          buttonLabels(dialog));
      assertSame(dialog.closeButton(), dialog.defaultButton(), "Cancel is the default");
      for (var label : List.of("Overwrite disk file", "Reload from disk"))
        assertEquals(
            Buttons.Role.SECONDARY,
            Buttons.role(button(dialog, label)),
            label + " is not drawn as the main action");
      assertTrue(dialog.dismissed(), "Return cancelled");
    });
    assertEquals(-1, answered.get(), "Return chose neither answer");
    return dialog;
  }

  private static void captureSaveChoices(DialogScaffold dialog, Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> mountChoice(dialog));
    ReviewScreenshotTest.shoot(
        "save-conflict", theme, dialog.getRootPane(), dialog.getPreferredSize());
    var unsaved =
        edt(() -> {
          var choice =
              WorkspaceView.unsavedChoice("Save changes to bay/grade.ae?", "Save", _ -> {});
          mountChoice(choice);
          assertSame(choice.primaryButton(), choice.defaultButton());
          return choice;
        });
    ReviewScreenshotTest.shoot(
        "unsaved-choice", theme, unsaved.getRootPane(), unsaved.getPreferredSize());
  }

  private static void mountChoice(DialogScaffold dialog) {
    var root = new JRootPane();
    root.setContentPane(dialog);
    root.setDefaultButton(dialog.defaultButton());
  }

  private static void verifyReloadHistory(
      WorkspaceView view, DesignEditUndoTest.Focus focus, String typed, String outside, Theme theme)
      throws Exception {
    var source = edt(() -> source(view));
    awaitText(source, outside::equals, () -> view.run(EditorPanel.RELOAD_FROM_DISK), "the reload");
    awaitStatus(view, "Reloaded bay/grade.ae.", "the reload's status");
    awaitText(
        source, typed::equals, () -> focus.press(source, "edit.undo"), "the builder's version");
    awaitStatus(view, "Restored your version of bay/grade.ae.", "Undo in the source editor");
    ReviewScreenshotTest.shoot("undo-reload", theme, view, SIZE);
    awaitText(source, outside::equals, () -> focus.press(source, "edit.redo"), "the reload again");
    awaitStatus(view, "Reloaded bay/grade.ae.", "Redo says what it did");
    awaitText(
        source,
        typed::equals,
        () -> assertEquals("Undo Reload from disk", historyNow(view, focus, "edit.undo", true)),
        "the builder's version after menu undo");
    awaitStatus(view, "Restored your version of bay/grade.ae.", "Undo from the menu says the same");
    assertFalse(statusIn(view).contains("Undid"), statusIn(view));
  }

  private static void awaitStatus(WorkspaceView view, String message, String expected)
      throws Exception {
    awaitState(() -> textIn(view.statusBar()).contains(message), expected + ": " + message, 30);
  }

  private static String statusIn(WorkspaceView view) throws Exception {
    return edt(() -> textIn(view.statusBar()));
  }

  private static AbstractButton button(Container root, String label) {
    var found = new ArrayList<AbstractButton>();
    collect(root, AbstractButton.class, found::add);
    return found.stream().filter(b -> label.equals(b.getText())).findFirst().orElseThrow();
  }

  /// Undo writes the design file as the edit did, so it checks the disk first too: after an outside
  /// change under a moved area, Edit > Undo is refused with the same sentence as an edit, writes
  /// nothing, and the banner offers the way out. Reload from disk is then a step of its own.
  @Test
  void undoAfterAnOutsideChangeIsRefusedLikeAnEdit() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve(GRADE);
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      assertNull(moveArea(view), "the move is written");
      String moved = edt(() -> source(view).getText());
      assertTrue(moved.contains("min = [5, -64, 4]"), moved);
      assertTrue(edt(() -> view.editorPanel().dirty()), "The move waits in the tab unsaved");
      String outside = Files.readString(grade) + EXTERNAL;
      Files.writeString(grade, outside);
      awaitBanner(view);

      String title = undoFromMenu(view, focus);
      assertEquals("Undo Move Area 1", title);
      String refusal = "bay/grade.ae changed on disk. Reload it, then try again.";
      awaitState(() -> textIn(view).contains(refusal), "the undo refusal: " + refusal, 30);
      awaitIdle();
      assertEquals(moved, edt(() -> source(view).getText()), "The refused undo wrote nothing");
      assertEquals(outside, Files.readString(grade));
      assertNotNull(edt(() -> diskBanner(view)), "The banner still offers the way out");

      // Reload adds its own history step. Undo restores the builder's unsaved move, and Redo
      // reloads the file again. The move stays behind the reload in the history.
      awaitText(
          edt(() -> source(view)),
          outside::equals,
          () -> view.run(EditorPanel.RELOAD_FROM_DISK),
          "the reload");
      assertNull(edt(() -> diskBanner(view)));
      assertEquals("Undo Reload from disk", history(view, focus, "edit.undo", true));
      awaitSource(view, moved, "the builder's version");
      assertTrue(edt(() -> view.editorPanel().dirty()), "The move is unsaved again");
      assertEquals(outside, Files.readString(grade), "Undo of a reload writes no file");
      assertEquals("Undo Move Area 1", history(view, focus, "edit.undo", false));
      assertEquals("Redo Reload from disk", history(view, focus, "edit.redo", true));
      awaitSource(view, outside, "the reload again");
      assertFalse(edt(() -> view.editorPanel().dirty()));
      assertNull(edt(() -> diskBanner(view)));
      assertEquals(outside, Files.readString(grade));

      // Undoing the reload is the builder's own choice of their version, so it counts as Keep my
      // version: no banner, Inspector edits go through, and Save still asks before replacing the
      // newer file.
      assertEquals("Undo Reload from disk", history(view, focus, "edit.undo", true));
      awaitSource(view, moved, "the builder's version");
      followDisk(view);
      assertNull(edt(() -> diskBanner(view)), "No banner for a version the builder chose");
      assertNull(moveArea(view), "the move is written");
      assertTrue(edt(() -> source(view).getText()).contains("min = [6, -64, 4]"));
      saveWithConflictAnswer(view, 2, "Save asks before replacing the newer file");
      assertEquals(outside, Files.readString(grade), "Cancel left the newer file alone");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The same with a saved move: the tab has no edits, so the undo reloads it first and says so,
  /// and the retry reverses the move in the reloaded file and keeps the outside line.
  @Test
  void undoRetriedAfterTheReloadReversesTheMoveAndKeepsTheOutsideLine() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve(GRADE);
      String original = Files.readString(grade);
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      assertNull(moveArea(view), "the move is written");
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      awaitIdle();
      assertFalse(edt(() -> view.editorPanel().dirty()), "the move saved");
      String moved = Files.readString(grade);
      assertTrue(moved.contains("min = [5, -64, 4]"), moved);
      String outside = moved + EXTERNAL;
      var first = new String[1];
      SwingUtilities.invokeAndWait(() -> {
        try {
          Files.writeString(grade, outside);
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        }
        first[0] = undoFromMenuNow(view, focus);
      });
      assertEquals("Undo Move Area 1", first[0]);
      String expected = original + EXTERNAL;
      String reloaded = "bay/grade.ae changed on disk, so Studio reloaded it. Try again.";
      awaitState(
          () -> textIn(view).contains(reloaded) || expected.equals(source(view).getText()),
          "the undo to reload the file or complete after the watcher reloads it",
          30);
      if (edt(() -> textIn(view).contains(reloaded))) {
        // The sentence promised the retry works: it reverses the move in the reloaded text.
        awaitSource(view, outside, "the reload");
        assertEquals("Undo Move Area 1", undoFromMenu(view, focus), "The reload keeps the history");
        awaitSource(
            view, expected, "the retried undo to reverse the move and keep the outside line");
      }
      assertEquals(expected, edt(() -> source(view).getText()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String undoFromMenu(WorkspaceView view, DesignEditUndoTest.Focus focus)
      throws Exception {
    return history(view, focus, "edit.undo", true);
  }

  private static String history(
      WorkspaceView view, DesignEditUndoTest.Focus focus, String id, boolean choose)
      throws Exception {
    var title = new String[1];
    SwingUtilities.invokeAndWait(() -> title[0] = historyNow(view, focus, id, choose));
    return title[0];
  }

  private static String undoFromMenuNow(WorkspaceView view, DesignEditUndoTest.Focus focus) {
    return historyNow(view, focus, "edit.undo", true);
  }

  /// Opens the Edit menu with focus on a toolbar button, where Undo and Redo mean the design's, and
  /// returns the item's title, choosing it when asked and enabled. Call on the event thread.
  private static String historyNow(
      WorkspaceView view, DesignEditUndoTest.Focus focus, String id, boolean choose) {
    var button = (JButton) named(view, "workspaceSolve");
    var edit = MenuBars.build(view).getMenu(1);
    focus.focus(button);
    for (var listener : edit.getMenuListeners()) listener.menuSelected(new MenuEvent(edit));
    var item = menuItem(edit, id);
    if (!item.isEnabled()) return item.getText() + " (disabled: " + item.getToolTipText() + ")";
    // A step that replays at once retitles the item, so read the title it was chosen by.
    var title = item.getText();
    if (choose) item.doClick(0);
    return title;
  }

  private static JMenuItem menuItem(JMenu menu, String id) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) return item;
    }
    throw new AssertionError("The Edit menu has no " + id);
  }

  /// Every label's and text field's text in the tree, where a status message may appear.
  private static String textIn(Component root) {
    var text = new StringBuilder();
    collect(root, JLabel.class, label -> text.append(label.getText()).append('\n'));
    collect(
        root,
        JTextComponent.class,
        area -> {
          if (!(area instanceof RSyntaxTextArea)) text.append(area.getText()).append('\n');
        });
    return text.toString();
  }

  /// One owner per event: an agent's write over a tab with edits is reported by Review's conflict,
  /// and the editor shows no banner of its own for it, then or on a later check.
  @Test
  void anAgentsWriteOverEditsShowsOnlyReviewsConflict() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try {
      var grade = site.resolve(GRADE);
      String text = Files.readString(grade);
      awaitState(
          () -> proposals(view.proposals()).agentTurnUnavailableReason() == null,
          "the workspace to allow an agent turn",
          30);
      var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
      String ownEdits = text.replace("min = [4, -64, 4]", "min = [7, -64, 4]");
      SwingUtilities.invokeAndWait(() -> source(view).setText(ownEdits));
      String savedByAgent = text.replace("min = [4, -64, 4]", "min = [5, -64, 4]");
      writeDuringAgentTurn(grade, savedByAgent);
      assertNull(edt(() -> diskBanner(view)), "No banner while the agent works");
      edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
      var note =
          (JTextComponent) awaitComponent(() -> conflictNote(view), "Review's agent edit conflict");
      assertTrue(
          edt(note::getText).startsWith("You changed bay/grade.ae while the agent was working."));
      followDisk(view);
      assertNull(edt(() -> diskBanner(view)), "Review alone reports the agent’s write");
      assertEquals(ownEdits, edt(() -> source(view).getText()));
      assertEquals(savedByAgent, Files.readString(grade));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private interface Drag {
    void release();
  }

  /// Presses the pad's corner grip in Top and drags it one block east, leaving the button down.
  private static Drag holdPadGrip(WorkspaceView view, DesignEditUndoTest.Focus focus)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
    var shapes = edt(view::shapesForTest);
    var pad = new ShapeId("pads", 0, "box");
    var preview = edt(view::view3dPane);
    var canvas = edt(preview::sliceView);
    awaitState(
        () -> view.elementInspector().currentMembers() != null && shapes.contains(pad),
        "grade members with the pad",
        30);
    var to = new double[2][];
    SwingUtilities.invokeAndWait(() -> {
      shapes.select(pad, view);
      preview.setMode(ViewMode.PLAN);
      layout(view);
      focus.focus(canvas);
      var from = canvas.shapePixel(8, -60, 8);
      to[0] = canvas.shapePixel(9, -60, 8);
      mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK, 1);
      mouse(canvas, MouseEvent.MOUSE_DRAGGED, to[0], MouseEvent.BUTTON1_DOWN_MASK, 0);
    });
    return () -> mouse(canvas, MouseEvent.MOUSE_RELEASED, to[0], 0, 1);
  }

  /// Commit only after the Inspector has rebuilt its controls for the checked buffer.
  private String moveArea(WorkspaceView view) throws Exception {
    var inspector = edt(view::elementInspector);
    var shapes = edt(view::shapesForTest);
    var area = new ShapeId("areas", 0, "box");
    try {
      awaitState(
          () -> currentGradeMembers(inspector) && shapes.contains(area),
          "current grade members with the area",
          30);
    } catch (AssertionError timeout) {
      var detail =
          edt(() -> {
            var selected = inspector.currentMembers();
            var retained = selected == null ? null : selected.members().retained();
            return "element="
                + InspectorTestHooks.shownElement(inspector)
                + ", address="
                + inspector.currentAddress()
                + ", area="
                + shapes.contains(area)
                + ", readOnly="
                + (selected == null ? "no members" : selected.readOnly())
                + ", retained="
                + retained
                + ", checking="
                + engine.checkingDesign()
                + ", snapshot="
                + engine.elementsSnapshot()
                + ", versions="
                + engine.fileVersions()
                + ", findings="
                + engine.diagnostics();
          });
      throw new AssertionError("Inspector did not settle for the area move: " + detail, timeout);
    }
    var failure = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      shapes.select(area, view);
      var shape = shapes.currentShape().orElseThrow();
      var span = ((MemberValue.BoxValue) shape.value()).span();
      var moved = new MemberValue.BoxValue(new Span(eastOf(span.min()), eastOf(span.max())));
      inspector.commit(
          shape.id(), shapes.withValue(shape.id(), moved), () -> true, failure::complete);
    });
    return failure.get(30, TimeUnit.SECONDS);
  }

  private boolean currentGradeMembers(ElementInspector inspector) {
    var selection = inspector.currentMembers();
    return selection != null
        && !selection.readOnly()
        && !engine.checkingDesign()
        && selection.members().retained().versions().equals(engine.fileVersions())
        && engine
            .elementsSnapshot()
            .filter(selection.members().retained().snapshot()::equals)
            .isPresent();
  }

  private static Point eastOf(Point point) {
    return new Point(point.x() + 1, point.y(), point.z());
  }

  /// A comment at the top of bay/grade.ae, for the tab's current version.
  private WorkspaceEdit commentEdit(WorkspaceView view) {
    var file = view.editorPanel().currentFile();
    var uri = site.resolve(file).toUri().toString();
    Integer open = engine.fileVersions().get(file.toString());
    Long version = open == null ? null : open.longValue();
    var start = new WorkspaceEdit.Position(0, 0);
    return new WorkspaceEdit(
        List.of(
            new WorkspaceEdit.FileEdit(
                uri,
                version,
                List.of(
                    new WorkspaceEdit.TextEdit(
                        new WorkspaceEdit.Range(start, start), "# from the view\n")))));
  }

  private static Banner diskBanner(WorkspaceView view) {
    var banner = named(view, "editorDiskChanged");
    return banner != null && visibleInTree(banner) ? (Banner) banner : null;
  }

  private static boolean visibleInTree(Component component) {
    for (var at = component; at != null; at = at.getParent()) if (!at.isVisible()) return false;
    return true;
  }

  private static Component conflictNote(WorkspaceView view) {
    var note = named(view, "agentEditConflict");
    return note != null && visibleInTree(note) ? note : null;
  }

  private static List<String> buttonLabels(Container root) {
    var labels = new ArrayList<String>();
    collect(root, AbstractButton.class, button -> labels.add(button.getText()));
    return labels;
  }

  private static String labelText(Container root) {
    var text = new StringBuilder();
    collect(root, JLabel.class, label -> text.append(label.getText()).append(' '));
    return text.toString();
  }

  private static <T> void collect(Component root, Class<T> type, Consumer<T> found) {
    if (type.isInstance(root)) found.accept(type.cast(root));
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, type, found);
  }

  private WorkspaceView openEarthworks(Theme theme) throws Exception {
    var fixture =
        EarthworksWorkspaceFixture.copyTo(
            temporary.resolve("earthworks"), temporary.resolve("earthworks-state"));
    site = fixture.site();
    var model = fixture.world();
    engine = (LanguageServerSession) model.lsp();
    operations = new SessionOperations();
    var view = fixture.open(theme, model, fixture.executable(), operations, standIns);
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.setSize(SIZE);
        view.doLayout();
      });
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(GRADE, 1, 1));
      fixture.selectWorldInputs(engine);
      EngineWaits.await(
          engine,
          () ->
              !engine.checkingDesign()
                  && engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
          "the engine to publish a settled check of grade");
      awaitState(
          () -> GRADE.equals(view.editorPanel().currentFile()), "bay/grade.ae in the editor", 30);
      return view;
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  private void awaitIdle() throws Exception {
    DesignEditUndoTest.awaitIdle(operations);
  }

  private void followDisk(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().followDisk());
    awaitIdle();
  }

  private void saveWithConflictAnswer(WorkspaceView view, int answer, String reason)
      throws Exception {
    var asked = new CompletableFuture<Path>();
    var count = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      standIns.saveConflict.set(path -> {
        count.incrementAndGet();
        asked.complete(path);
        return answer;
      });
      view.run("file.save");
    });
    assertEquals(GRADE, asked.get(30, TimeUnit.SECONDS), reason);
    awaitIdle();
    assertEquals(1, count.get(), reason);
  }

  private void writeDuringAgentTurn(Path file, String text) throws Exception {
    awaitIdle();
    var observed = new CompletableFuture<Void>();
    var unsubscribe =
        edt(() ->
            operations.onAvailabilityChanged(() -> {
              // The watcher's follow-disk read reserves an operation even when Review owns the
              // change.
              if (operations.pending() && !operations.writing() && !observed.isDone())
                operations.whenIdle(() -> observed.complete(null));
            }));
    try {
      Files.writeString(file, text);
      observed.get(30, TimeUnit.SECONDS);
    } finally {
      SwingUtilities.invokeAndWait(unsubscribe);
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static void mouse(
      Component canvas, int event, double[] pixel, int modifiers, int button) {
    canvas.dispatchEvent(
        new MouseEvent(
            canvas,
            event,
            0,
            modifiers,
            (int) Math.round(pixel[0]),
            (int) Math.round(pixel[1]),
            1,
            false,
            button));
  }

  private static RSyntaxTextArea source(WorkspaceView view) {
    return view.editorPanel().selectedEditor().area();
  }

  private static Banner awaitBanner(WorkspaceView view) throws Exception {
    return awaitComponent(() -> diskBanner(view), "the changed on disk banner");
  }

  private static <T extends Component> T awaitComponent(Supplier<T> component, String expected)
      throws Exception {
    var found = new AtomicReference<T>();
    awaitState(
        () -> {
          found.set(component.get());
          return found.get() != null;
        },
        expected,
        30);
    return found.get();
  }

  private static void awaitSource(WorkspaceView view, String text, String expected)
      throws Exception {
    try {
      awaitState(() -> text.equals(source(view).getText()), expected, 30);
    } catch (AssertionError timeout) {
      throw new AssertionError(
          "Waiting for " + expected + ". Editor holds:\n" + edt(() -> source(view).getText()),
          timeout);
    }
  }

  /// Waits until the preview's readout leads with the notice, laid out as a window would.
  private static void awaitShown(View3dPane preview, String text) throws Exception {
    var seen = new LinkedHashSet<String>();
    try {
      awaitState(
          () -> {
            layout(preview);
            var shown = preview.shownReadoutForTest();
            if (shown.startsWith(text)) return true;
            seen.add("shown \"" + shown + "\" of \"" + preview.readoutText() + "\"");
            return false;
          },
          "the readout to lead with " + text,
          30);
    } catch (AssertionError timeout) {
      throw new AssertionError("The readout never led with the notice: " + seen, timeout);
    }
  }
}
