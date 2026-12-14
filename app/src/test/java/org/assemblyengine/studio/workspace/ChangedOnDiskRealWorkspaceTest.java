package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.ViewMode;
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
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String EXTERNAL = "\n# changed outside Studio\n";
  private static final String DRAG_CANCELLED =
      "Drag cancelled: grade.ae changed while you were dragging.";
  private static final Dimension SIZE = new Dimension(1440, 900);
  @TempDir Path temporary;

  private Path site;
  private LanguageServerSession engine;

  /// R9-4: the outside change lands while the grip is held and the release comes before the watcher
  /// reports it. The write checks the file first, so the drag is refused, the tab shows the file,
  /// and the file keeps the outside line.
  @Test
  void aDragReleasedBeforeTheWatcherReportsAnOutsideChangeWritesNothing() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      var drag = holdPadGrip(view, focus);
      SwingUtilities.invokeAndWait(() -> {
        try {
          Files.writeString(grade, original + EXTERNAL);
        } catch (java.io.IOException failure) {
          throw new java.io.UncheckedIOException(failure);
        }
        drag.release();
      });
      waitUntil(
          () -> (original + EXTERNAL).equals(edt(() -> source(view).getText())),
          "the tab shows the file's new text");
      var preview = edt(view::view3dPane);
      awaitShown(preview, DRAG_CANCELLED);
      // Give a late write every chance to land before checking that none did.
      Thread.sleep(1500);
      assertEquals(original + EXTERNAL, Files.readString(grade));
      assertEquals(original + EXTERNAL, edt(() -> source(view).getText()));
      assertFalse(edt(() -> view.editorPanel().dirty()), "Nothing was written into the tab");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// R9-5: the watcher reports an outside change to the area while the grip is still held. The drag
  /// ends at once and says why in the preview's notice row, ahead of the grip's own line.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDragCancelledByAnOutsideChangeSaysSoAheadOfTheGripReadout(Theme theme) throws Exception {
    var view = openEarthworks(theme);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve("grade.ae");
      String outside =
          Files.readString(grade).replace("max = [10, -56, 10]", "max = [11, -56, 10]");
      var drag = holdPadGrip(view, focus);
      Files.writeString(grade, outside);
      waitUntil(
          () -> outside.equals(edt(() -> source(view).getText())),
          "the watcher reloads the tab mid drag");
      var preview = edt(view::view3dPane);
      awaitShown(preview, DRAG_CANCELLED);
      ReviewScreenshotTest.shoot("r10-drag-cancelled-by-file", theme, view, SIZE);
      SwingUtilities.invokeAndWait(drag::release);
      Thread.sleep(1500);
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
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      var drag = holdPadGrip(view, focus);
      Files.writeString(grade, original + EXTERNAL);
      waitUntil(
          () -> (original + EXTERNAL).equals(edt(() -> source(view).getText())),
          "the watcher reloads the tab mid drag");
      SwingUtilities.invokeAndWait(drag::release);
      awaitShown(edt(view::view3dPane), DRAG_CANCELLED);
      Thread.sleep(1500);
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
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      var outcome = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(() -> {
        try {
          Files.writeString(grade, original + EXTERNAL);
        } catch (java.io.IOException failure) {
          throw new java.io.UncheckedIOException(failure);
        }
        view.editorPanel().applyWorkspaceEdit(commentEdit(view), outcome::complete);
      });
      var refused =
          assertInstanceOf(WorkspaceEditApplier.Refused.class, outcome.get(30, TimeUnit.SECONDS));
      assertEquals(
          "grade.ae changed on disk, so Studio reloaded it. Try again.", refused.message());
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
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      String typed = original + "\n# typed in Studio\n";
      SwingUtilities.invokeAndWait(() -> source(view).setText(typed));
      String outside = original.replace("height = 1", "height = 2");
      assertNotEquals(original, outside, "The fixture has a berm of height 1.");
      Files.writeString(grade, outside);
      var banner = waitFor(() -> diskBanner(view), "the changed on disk banner");
      assertEquals(
          List.of("Reload from disk", "Keep my version"),
          edt(() -> buttonLabels(banner)),
          "the banner's two answers");
      assertTrue(edt(() -> labelText(banner)).contains("grade.ae changed on disk."));
      ReviewScreenshotTest.shoot("r10-changed-on-disk-banner", theme, view, SIZE);

      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      String refusal = moveArea(view);
      assertEquals("grade.ae changed on disk. Reload it, then try again.", refusal);
      assertEquals(typed, edt(() -> source(view).getText()), "The refused move wrote nothing");

      var asked = new AtomicInteger();
      SwingUtilities.invokeAndWait(() ->
          view.conflictTestHook(path -> {
            asked.incrementAndGet();
            return 2;
          }));
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> asked.get() == 1, "Save asks before replacing the newer file");
      Thread.sleep(300);
      assertEquals(outside, Files.readString(grade), "Cancel left the newer file alone");

      SwingUtilities.invokeAndWait(() -> view.run(EditorPanel.KEEP_MY_VERSION));
      assertNull(edt(() -> diskBanner(view)), "Keep my version takes the banner away");
      assertEquals(
          "The open file has not changed on disk.",
          edt(() -> view.unavailableReason(EditorPanel.KEEP_MY_VERSION)));
      SwingUtilities.invokeAndWait(() ->
          view.conflictTestHook(path -> {
            asked.incrementAndGet();
            return 0;
          }));
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> asked.get() == 2, "Save still asks after Keep my version");
      waitUntil(() -> typed.equals(Files.readString(grade)), "Overwrite writes the builder's text");
      assertFalse(edt(() -> view.editorPanel().dirty()));
      assertNull(edt(() -> diskBanner(view)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Reload from disk drops the edits for the file's new text and the banner goes with them.
  @Test
  void reloadFromDiskTakesTheNewTextAndClearsTheBanner() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try {
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      SwingUtilities.invokeAndWait(() -> source(view).setText(original + "\n# typed\n"));
      Files.writeString(grade, original + EXTERNAL);
      waitFor(() -> diskBanner(view), "the changed on disk banner");
      // Coming back to the window checks the files too; the banner stays one banner.
      SwingUtilities.invokeAndWait(() -> view.editorPanel().followDisk());
      assertNull(edt(() -> view.unavailableReason(EditorPanel.RELOAD_FROM_DISK)));
      SwingUtilities.invokeAndWait(() -> view.run(EditorPanel.RELOAD_FROM_DISK));
      waitUntil(
          () -> (original + EXTERNAL).equals(edt(() -> source(view).getText())),
          "the tab shows the file");
      assertNull(edt(() -> diskBanner(view)));
      assertFalse(edt(() -> view.editorPanel().dirty()));
      assertEquals(original + EXTERNAL, Files.readString(grade));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Round ten: the Save conflict dialog follows the standard for a choice that destroys work. No
  /// answer is drawn as the main action, Cancel is the default, and Return, even with focus on
  /// Reload from disk, only cancels. Then Undo of Reload from disk says what it did in the status
  /// line, from the source editor and from the menu, and Redo says so too.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void saveConflictCancelsOnReturnAndUndoingAReloadSaysWhatItDid(Theme theme) throws Exception {
    var view = openEarthworks(theme);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      String typed = original + "\n# typed in Studio\n";
      SwingUtilities.invokeAndWait(() -> source(view).setText(typed));
      String outside = original + EXTERNAL;
      Files.writeString(grade, outside);
      waitFor(() -> diskBanner(view), "the changed on disk banner");

      var asked = new java.util.concurrent.atomic.AtomicReference<DialogScaffold>();
      var answered = new AtomicInteger(-1);
      SwingUtilities.invokeAndWait(() ->
          view.conflictTestHook(path -> {
            var dialog = WorkspaceView.saveConflictChoice(path, answered::set);
            asked.set(dialog);
            // Return as the sheet's window delivers it, with focus on the last answer.
            dialog.answerReturn(
                new KeyEvent(
                    dialog.primaryButton(), KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n'));
            return answered.get() < 0 ? 2 : answered.get();
          }));
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> asked.get() != null, "Save asks before replacing the newer file");
      var dialog = asked.get();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("grade.ae changed on disk. Your edits are still open.", dialog.headingText());
        assertEquals(
            List.of("Overwrite disk file", "Cancel", "Reload from disk"), buttonLabels(dialog));
        assertSame(dialog.closeButton(), dialog.defaultButton(), "Cancel is the default");
        for (var label : List.of("Overwrite disk file", "Reload from disk"))
          assertEquals(
              Buttons.Role.SECONDARY,
              Buttons.role(button(dialog, label)),
              label + " is not drawn as the main action");
        assertTrue(dialog.dismissed(), "Return cancelled");
      });
      assertEquals(-1, answered.get(), "Return chose neither answer");
      Thread.sleep(300);
      assertEquals(outside, Files.readString(grade), "Cancel left the newer file alone");
      assertEquals(typed, edt(() -> source(view).getText()), "Cancel kept the edits");
      SwingUtilities.invokeAndWait(() -> {
        var root = new javax.swing.JRootPane();
        root.setContentPane(dialog);
        root.setDefaultButton(dialog.defaultButton());
      });
      ReviewScreenshotTest.shoot(
          "r11-save-conflict", theme, dialog.getRootPane(), dialog.getPreferredSize());
      // Beside it, the choice with a safe answer: Save stays filled and the default.
      var unsaved =
          edt(() -> {
            var choice = WorkspaceView.unsavedChoice("Save changes to grade.ae?", "Save", _ -> {});
            var root = new javax.swing.JRootPane();
            root.setContentPane(choice);
            root.setDefaultButton(choice.defaultButton());
            assertSame(choice.primaryButton(), choice.defaultButton());
            return choice;
          });
      ReviewScreenshotTest.shoot(
          "r11-unsaved-choice", theme, unsaved.getRootPane(), unsaved.getPreferredSize());

      SwingUtilities.invokeAndWait(() -> view.run(EditorPanel.RELOAD_FROM_DISK));
      waitUntil(() -> outside.equals(edt(() -> source(view).getText())), "the reload");
      waitUntil(() -> statusIn(view).contains("Reloaded grade.ae."), "the reload's status");
      SwingUtilities.invokeAndWait(() -> focus.press(source(view), "edit.undo"));
      waitUntil(() -> typed.equals(edt(() -> source(view).getText())), "the builder's version");
      waitUntil(
          () -> statusIn(view).contains("Restored your version of grade.ae."),
          "Undo in the source editor says what it did");
      ReviewScreenshotTest.shoot("r11-undo-reload", theme, view, SIZE);
      SwingUtilities.invokeAndWait(() -> focus.press(source(view), "edit.redo"));
      waitUntil(() -> outside.equals(edt(() -> source(view).getText())), "the reload again");
      waitUntil(() -> statusIn(view).contains("Reloaded grade.ae."), "Redo says what it did");
      assertEquals("Undo Reload from disk", history(view, focus, "edit.undo", true));
      waitUntil(() -> typed.equals(edt(() -> source(view).getText())), "the builder's version");
      waitUntil(
          () -> statusIn(view).contains("Restored your version of grade.ae."),
          "Undo from the menu says the same");
      assertFalse(statusIn(view).contains("Undid"), statusIn(view));
      assertEquals(outside, Files.readString(grade), "Neither undo nor redo of a reload writes");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String statusIn(WorkspaceView view) throws Exception {
    return edt(() -> textIn(view.statusBar()));
  }

  private static javax.swing.AbstractButton button(Container root, String label) {
    var found = new java.util.ArrayList<javax.swing.AbstractButton>();
    collect(root, javax.swing.AbstractButton.class, found::add);
    return found.stream().filter(b -> label.equals(b.getText())).findFirst().orElseThrow();
  }

  /// Undo writes the design file as the edit did, so it checks the disk first too: after an outside
  /// change under a moved area, Edit > Undo is refused with the same sentence as an edit, writes
  /// nothing, and the banner offers the way out. Reload from disk is then a step of its own.
  @Test
  void undoAfterAnOutsideChangeIsRefusedLikeAnEdit() throws Exception {
    var view = openEarthworks(Theme.DARK);
    try (var focus = new DesignEditUndoTest.Focus()) {
      var grade = site.resolve("grade.ae");
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      moveAreaUntilWritten(view);
      String moved = edt(() -> source(view).getText());
      assertTrue(moved.contains("min = [5, -64, 4]"), moved);
      assertTrue(edt(() -> view.editorPanel().dirty()), "The move waits in the tab unsaved");
      String outside = Files.readString(grade) + EXTERNAL;
      Files.writeString(grade, outside);
      waitFor(() -> diskBanner(view), "the changed on disk banner");

      String title = undoFromMenu(view, focus);
      assertEquals("Undo Move Area 1", title);
      String refusal = "grade.ae changed on disk. Reload it, then try again.";
      waitUntil(() -> edt(() -> textIn(view).contains(refusal)), "the undo says why it stopped");
      Thread.sleep(500);
      assertEquals(moved, edt(() -> source(view).getText()), "The refused undo wrote nothing");
      assertEquals(outside, Files.readString(grade));
      assertNotNull(edt(() -> diskBanner(view)), "The banner still offers the way out");

      // Reload from disk drops the unsaved move, and is itself a step, as in JetBrains: Undo
      // brings the builder's version back (the move, without the outside line), and Redo reloads
      // again. The move stays behind it in the history.
      SwingUtilities.invokeAndWait(() -> view.run(EditorPanel.RELOAD_FROM_DISK));
      waitUntil(() -> outside.equals(edt(() -> source(view).getText())), "the reload");
      assertNull(edt(() -> diskBanner(view)));
      assertEquals("Undo Reload from disk", history(view, focus, "edit.undo", true));
      waitUntil(() -> moved.equals(edt(() -> source(view).getText())), "the builder's version");
      assertTrue(edt(() -> view.editorPanel().dirty()), "The move is unsaved again");
      assertEquals(outside, Files.readString(grade), "Undo of a reload writes no file");
      assertEquals("Undo Move Area 1", history(view, focus, "edit.undo", false));
      assertEquals("Redo Reload from disk", history(view, focus, "edit.redo", true));
      waitUntil(() -> outside.equals(edt(() -> source(view).getText())), "the reload again");
      assertFalse(edt(() -> view.editorPanel().dirty()));
      assertNull(edt(() -> diskBanner(view)));
      assertEquals(outside, Files.readString(grade));

      // Undoing the reload is the builder's own choice of their version, so it counts as Keep my
      // version: no banner, Inspector edits go through, and Save still asks before replacing the
      // newer file.
      assertEquals("Undo Reload from disk", history(view, focus, "edit.undo", true));
      waitUntil(() -> moved.equals(edt(() -> source(view).getText())), "the builder's version");
      SwingUtilities.invokeAndWait(() -> view.editorPanel().followDisk());
      Thread.sleep(500);
      assertNull(edt(() -> diskBanner(view)), "No banner for a version the builder chose");
      moveAreaUntilWritten(view);
      assertTrue(edt(() -> source(view).getText()).contains("min = [6, -64, 4]"));
      var asked = new AtomicInteger();
      SwingUtilities.invokeAndWait(() ->
          view.conflictTestHook(path -> {
            asked.incrementAndGet();
            return 2;
          }));
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> asked.get() == 1, "Save asks before replacing the newer file");
      Thread.sleep(300);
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
      var grade = site.resolve("grade.ae");
      String original = Files.readString(grade);
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      moveAreaUntilWritten(view);
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> !edt(() -> view.editorPanel().dirty()), "the move saved");
      String moved = Files.readString(grade);
      assertTrue(moved.contains("min = [5, -64, 4]"), moved);
      String outside = moved + EXTERNAL;
      var first = new String[1];
      SwingUtilities.invokeAndWait(() -> {
        try {
          Files.writeString(grade, outside);
        } catch (java.io.IOException failure) {
          throw new java.io.UncheckedIOException(failure);
        }
        first[0] = undoFromMenuNow(view, focus);
      });
      assertEquals("Undo Move Area 1", first[0]);
      String expected = original + EXTERNAL;
      String reloaded = "grade.ae changed on disk, so Studio reloaded it. Try again.";
      waitUntil(
          () ->
              edt(() -> textIn(view).contains(reloaded) || expected.equals(source(view).getText())),
          "the undo reloads first, or the watcher reloaded and the undo went through");
      if (edt(() -> textIn(view).contains(reloaded))) {
        // The sentence promised the retry works: it reverses the move in the reloaded text.
        waitUntil(() -> outside.equals(edt(() -> source(view).getText())), "the reload");
        assertEquals("Undo Move Area 1", undoFromMenu(view, focus), "The reload keeps the history");
        waitUntil(
            () -> expected.equals(edt(() -> source(view).getText())),
            "the retried undo reverses the move and keeps the outside line");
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
    var button = (javax.swing.JButton) named(view, "workspaceSolve");
    var edit = org.assemblyengine.studio.actions.MenuBars.build(view).getMenu(1);
    focus.focus(button);
    for (var listener : edit.getMenuListeners())
      listener.menuSelected(new javax.swing.event.MenuEvent(edit));
    var item = menuItem(edit, id);
    if (!item.isEnabled()) return item.getText() + " (disabled: " + item.getToolTipText() + ")";
    // A step that replays at once retitles the item, so read the title it was chosen by.
    var title = item.getText();
    if (choose) item.doClick(0);
    return title;
  }

  private static javax.swing.JMenuItem menuItem(javax.swing.JMenu menu, String id) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) return item;
    }
    throw new AssertionError("The Edit menu has no " + id);
  }

  /// Every label's and text field's text in the tree, where a status message may appear.
  private static String textIn(Component root) {
    var text = new StringBuilder();
    collect(root, javax.swing.JLabel.class, label -> text.append(label.getText()).append('\n'));
    collect(
        root,
        javax.swing.text.JTextComponent.class,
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
      var grade = site.resolve("grade.ae");
      String text = Files.readString(grade);
      waitUntil(
          () -> edt(() -> view.proposals().agentTurnUnavailableReason()) == null,
          "the workspace allows an agent turn");
      var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
      String ownEdits = text.replace("min = [4, -64, 4]", "min = [7, -64, 4]");
      SwingUtilities.invokeAndWait(() -> source(view).setText(ownEdits));
      String savedByAgent = text.replace("min = [4, -64, 4]", "min = [5, -64, 4]");
      Files.writeString(grade, savedByAgent);
      // Let the watcher report the agent's write while the turn holds the files.
      Thread.sleep(1500);
      assertNull(edt(() -> diskBanner(view)), "No banner while the agent works");
      edt(() -> view.proposals().finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
      var note = (javax.swing.text.JTextComponent) waitFor(() -> conflictNote(view), "conflict");
      assertTrue(
          edt(note::getText).startsWith("You changed grade.ae while the agent was working."));
      SwingUtilities.invokeAndWait(() -> view.editorPanel().followDisk());
      Thread.sleep(1500);
      assertNull(edt(() -> diskBanner(view)), "Review alone reports the agent's write");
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
    SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
    var shapes = edt(view::shapesForTest);
    var pad = new ShapeId("pads", 0, "box");
    var preview = edt(view::view3dPane);
    var canvas = edt(preview::sliceView);
    waitUntil(
        () -> edt(() -> view.elementInspector().currentMembers() != null && shapes.contains(pad)),
        "grade members with the pad");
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

  /// Moves the area one block east through the Inspector, as a grip does, and returns the refusal.
  private static String moveArea(WorkspaceView view) throws Exception {
    String refusal = "No element selected";
    for (int attempt = 0; attempt < 100; attempt++) {
      refusal = tryMoveArea(view);
      assertNotNull(refusal, "The move must not land on text the file no longer holds");
      if (refusal.contains("changed on disk")) return refusal;
      // The Inspector answers for the typed text once the engine has checked it.
      Thread.sleep(100);
    }
    return refusal;
  }

  /// Moves the area one block east, trying again while the Inspector is still settling.
  private static void moveAreaUntilWritten(WorkspaceView view) throws Exception {
    String refusal = "No element selected";
    for (int attempt = 0; attempt < 100 && refusal != null; attempt++) {
      if (attempt > 0) Thread.sleep(100);
      refusal = tryMoveArea(view);
    }
    assertNull(refusal, "the move is written");
  }

  private static String tryMoveArea(WorkspaceView view) throws Exception {
    var inspector = edt(view::elementInspector);
    var shapes = edt(view::shapesForTest);
    var area = new ShapeId("areas", 0, "box");
    waitUntil(
        () -> edt(() -> inspector.currentMembers() != null && shapes.contains(area)),
        "grade members with the area");
    var failure = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      shapes.select(area, view);
      var shape = shapes.currentShape().orElseThrow();
      var span = ((org.assemblyengine.studio.serve.MemberValue.BoxValue) shape.value()).span();
      var moved =
          new org.assemblyengine.studio.serve.MemberValue.BoxValue(
              new org.assemblyengine.studio.serve.Span(
                  new org.assemblyengine.studio.serve.Point(
                      span.min().x() + 1, span.min().y(), span.min().z()),
                  new org.assemblyengine.studio.serve.Point(
                      span.max().x() + 1, span.max().y(), span.max().z())));
      inspector.commit(
          shape.id().member(),
          (org.assemblyengine.studio.serve.MemberValue) shapes.withValue(shape.id(), moved),
          failure::complete);
    });
    return failure.get(30, TimeUnit.SECONDS);
  }

  /// A comment at the top of grade.ae, for the tab's current version.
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
    var labels = new java.util.ArrayList<String>();
    collect(root, javax.swing.AbstractButton.class, button -> labels.add(button.getText()));
    return labels;
  }

  private static String labelText(Container root) {
    var text = new StringBuilder();
    collect(root, javax.swing.JLabel.class, label -> text.append(label.getText()).append(' '));
    return text.toString();
  }

  private static <T> void collect(
      Component root, Class<T> type, java.util.function.Consumer<T> found) {
    if (type.isInstance(root)) found.accept(type.cast(root));
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, type, found);
  }

  private WorkspaceView openEarthworks(Theme theme) throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive a real workspace");
    site = temporary.toRealPath().resolve("earthworks");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var state = Files.createDirectories(temporary.resolve("earthworks-state"));
    Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        state
            .resolve("extension-consent")
            .resolve(((String) pins.get("earthworks")).substring(7) + ".decision"),
        "allowed\n");
    var model = DemoSite.openLocal(site);
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    engine = (LanguageServerSession) model.lsp();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.setSize(SIZE);
        view.doLayout();
      });
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
      while (engine.state() != LanguageServer.State.READY
          && engine.state() != LanguageServer.State.PAUSED) {
        assertTrue(System.nanoTime() < deadline, "The engine did not start: " + engine.state());
        Thread.sleep(50);
      }
      engine
          .setContext(
              LanguageContext.Change.select(selector(site.resolve(".ae/snapshots"))),
              LanguageContext.Change.select(selector(site.resolve(".ae/registry"))))
          .get(60, TimeUnit.SECONDS);
      while (engine.elements().stream().noneMatch(e -> e.name().equals("grade"))
          || engine.checkingDesign()) {
        assertTrue(System.nanoTime() < deadline, "The engine did not publish grade.");
        Thread.sleep(50);
      }
      waitUntil(
          () -> edt(() -> view.editorPanel().currentFile() != null), "grade.ae open in the editor");
      return view;
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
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

  private static <T> T waitFor(java.util.concurrent.Callable<T> find, String what)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      var found = edt(find);
      if (found != null) return found;
      Thread.sleep(50);
    }
    throw new AssertionError("Never found " + what);
  }

  private static void waitUntil(java.util.concurrent.Callable<Boolean> condition, String what)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      if (condition.call()) return;
      Thread.sleep(50);
    }
    throw new AssertionError("Timed out waiting for " + what);
  }

  /// Waits until the preview's readout row shows `text` first, laid out as a window would.
  private static void awaitShown(org.assemblyengine.studio.view3d.View3dPane preview, String text)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    var seen = new java.util.LinkedHashSet<String>();
    while (System.nanoTime() < deadline) {
      String[] now =
          edt(() -> {
            layout(preview);
            return new String[] {preview.shownReadoutForTest(), preview.readoutText()};
          });
      if (now[0].startsWith(text)) return;
      seen.add("shown \"" + now[0] + "\" of \"" + now[1] + "\"");
      Thread.sleep(50);
    }
    throw new AssertionError("The readout never led with the notice: " + seen);
  }

  private static String selector(Path directory) throws Exception {
    try (var entries = Files.list(directory)) {
      return entries
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }
}
