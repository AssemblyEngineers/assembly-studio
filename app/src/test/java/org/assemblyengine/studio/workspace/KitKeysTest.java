package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the keys mean on a kit: Undo and Redo step its text and never the design, the switch goes
/// both ways from wherever the kit's grid side has them, and a grid finds its tab by the file.
class KitKeysTest {
  private static final String SWITCH = "kit.switch-view";
  private static final String PAINTED = KitSite.TEXT.replace("|s.|", "|sw|");
  private static final int SECOND_CELL = KitSite.TEXT.indexOf("|s.") + 2;
  private static final String RENAMED = "site yard_two {";

  @TempDir Path temporary;

  @Test
  void undoAndRedoOnTheGridStepTheKitsTextAndNeverTheDesign() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var design = renameTheSite(site);
      var editor = site.openGrid();
      KitSite.paint(editor);
      awaitState(() -> PAINTED.equals(textOf(site)), "the painted cell");

      edt(() -> {
        focus.grant(editor.grid());
        assertEquals("Undo Painting", site.view.historyActionName(false, editor.grid()));
        press(site, "edit.undo");
        assertEquals(KitSite.TEXT, textOf(site));
        assertEquals("Redo Painting", site.view.historyActionName(true, editor.grid()));
        press(site, "edit.redo");
        assertEquals(PAINTED, textOf(site));
        press(site, "edit.undo");

        var own = site.view.ownHistoryAt(editor.grid());
        assertEquals("This kit has no edit to undo.", own.unavailableReason(false));
        press(site, "edit.undo");
        return null;
      });

      assertEquals("This kit has no edit to undo.", site.status());
      assertEquals(KitSite.TEXT, edt(() -> textOf(site)));
      assertEquals(design, Files.readString(site.root.resolve("site.ae")));
      edt(() -> {
        assertNull(site.view.unavailableReason("edit.undo-workspace-edit"), "still to undo");
        return null;
      });
    }
  }

  @Test
  void theGridSaysWhyItTakesNoUndoWhileAComparisonIsOpen() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      awaitState(() -> PAINTED.equals(textOf(site)), "the painted cell");
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      Files.writeString(site.root.resolve(KitSite.KIT), KitSite.TEXT.replace("|s.|", "|ww|"));
      edt(() -> {
        site.view.editorPanel().followDisk();
        return null;
      });
      awaitState(
          () -> site.view.unavailableReason(EditorPanel.COMPARE_WITH_DISK) == null, "the banner");

      edt(() -> {
        site.view.run(EditorPanel.COMPARE_WITH_DISK);
        assertTrue(site.view.editorPanel().comparing());
        focus.grant(editor.grid());
        var own = site.view.ownHistoryAt(editor.grid());
        assertEquals("Leave the comparison first.", own.unavailableReason(false));
        assertEquals("Leave the comparison first.", own.unavailableReason(true));
        press(site, "edit.undo");
        assertEquals(PAINTED, textOf(site));
        return null;
      });

      assertEquals("Leave the comparison first.", site.status());
    }
  }

  @Test
  void undoOnTheGridTakesBackACellStillOnItsWay() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var design = renameTheSite(site);
      var editor = site.openGrid();
      site.engine.hold();
      KitSite.paint(editor);

      edt(() -> {
        focus.grant(editor.grid());
        press(site, "edit.undo");
        assertEquals("", editor.kit().sections().getFirst().cell(1, 0));
        site.engine.release();
        return null;
      });
      site.painted();

      awaitState(() -> KitSite.TEXT.equals(textOf(site)), "the undone cell");
      assertEquals(design, Files.readString(site.root.resolve("site.ae")));
    }
  }

  /// Outside a kit and its text, the keys on a pane step the design, and the palette says which.
  @Test
  void thePaletteOpenedOnTheGridDoesNotPromiseTheDesignsHistory() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      renameTheSite(site);
      var editor = site.openGrid();
      openText(site, KitSite.KIT);
      var unpainted =
          edt(() -> {
            focus.grant(editor.grid());
            return undoInThePalette(site);
          });
      KitSite.paint(editor);
      awaitState(() -> PAINTED.equals(textOf(site)), "the painted cell");

      var painted = edt(() -> undoInThePalette(site));

      assertEquals("Edit · This kit has no edit to undo.", unpainted);
      assertEquals("Edit · Uses the history of the editor or text field that had focus.", painted);
    }
  }

  @Test
  void theKeysOnAKitsPaneAreTheKitsToo() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var design = renameTheSite(site);
      var editor = site.openGrid();
      openText(site, KitSite.KIT);
      KitSite.paint(editor);
      awaitState(() -> PAINTED.equals(textOf(site)), "the painted cell");
      openText(site, Path.of("site.ae"));

      // Where the dock leaves them when it maximizes the pane.
      var pane =
          edt(() -> SwingUtilities.getAncestorOfClass(ToolWindow.class, site.inPane("kitView")));
      edt(() -> {
        site.view.ownHistoryAt(pane).step(false);
        assertEquals(KitSite.TEXT, textOf(site));
        site.view.kitPanes().focusOwnerForTest(() -> pane);
        site.view.run(SWITCH);
        return null;
      });

      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      assertEquals(design, Files.readString(site.root.resolve("site.ae")));
    }
  }

  @Test
  void theSwitchFromThePaletteLeavesTheGridThatHadTheKeys() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      openText(site, KitSite.KIT);

      edt(() -> {
        editor.moveTo(1, 0);
        focus.grant(editor.grid());
        var palette = ActionSurfaceParityTest.palette(site.view);
        site.view.kitPanes().focusOwnerForTest(palette::results);
        site.view.run(SWITCH);
        return null;
      });

      awaitState(() -> caret(site) == SECOND_CELL, "the text at the grid's cell");
    }
  }

  @Test
  void theFindingsOfAKitThatDoesNotReadAreItsGridSide() throws Exception {
    var broken = KitSite.TEXT + "!broken\n";
    var finding = KitSite.TEXT.length();
    try (var site = KitSite.open(temporary, broken)) {
      site.openKit();
      awaitState(() -> site.inPane("kitFindings") != null, "the findings");
      openText(site, KitSite.KIT);

      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(() -> site.inPane("kitPage"));
        site.view.run(SWITCH);
        return null;
      });
      awaitState(() -> caret(site) == finding, "the text at the finding");

      // With the keys elsewhere and a design file in front, the findings are still the kit's side.
      openText(site, Path.of("site.ae"));
      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(() -> null);
        assertNull(site.view.unavailableReason(SWITCH));
        site.view.run(SWITCH);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
    }
  }

  @Test
  void theSwitchIsNotOfferedOnAKitWithNoText() throws Exception {
    var own = Path.of("own.tkit");
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.writeString(
          site.root.resolve(own), "fill s text-muted Stone\nsection wall 2 1 4\ns .\n");
      var offer =
          edt(() ->
              site.view
                  .kitPanes()
                  .offer("fixture.kits", "Kits", () -> Optional.of(new TestKitFormat())));
      edt(() -> offer.open(own)).get(10, TimeUnit.SECONDS);
      var editor = site.grid();

      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(editor::grid);
        assertEquals("This kit has no text to show.", site.view.unavailableReason(SWITCH));
        return null;
      });
    }
  }

  @Test
  void aGridFindsTheTabThatOpenedItsFileByAnotherName() throws Exception {
    var alias = Path.of("data/kits/alias.aekit");
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.createSymbolicLink(site.root.resolve(alias), site.root.resolve(KitSite.KIT));
      openText(site, alias);
      var editor = site.openGrid();
      KitSite.paint(editor);
      awaitState(() -> PAINTED.equals(textOf(site)), "the painted cell");

      var saved = edt(() -> site.view.kitPanes().save(editor));
      assertEquals(Optional.empty(), saved.get(10, TimeUnit.SECONDS));
      assertEquals(PAINTED, site.text());
      edt(() -> {
        ((AbstractButton) site.inPane("kitOpenAsText")).doClick();
        return null;
      });
      awaitState(() -> caret(site) == SECOND_CELL, "the text at the grid's cell");
      edt(() -> {
        assertEquals(
            List.of(alias),
            site.view.editorPanel().openTabs().stream()
                .map(tab -> tab.editor.file())
                .filter(file -> file.toString().endsWith(".aekit"))
                .toList());
        return null;
      });
    }
  }

  /// Gives the site's history a design edit to undo, and answers with the design it left. What the
  /// palette says under Undo, whose row follows the site's when it is unavailable.
  private static String undoInThePalette(KitSite site) {
    var palette = ActionSurfaceParityTest.palette(site.view);
    palette.search().setText("edit.undo");
    var rows = palette.results().getModel();
    for (int row = 0; row < rows.getSize(); row++)
      if (rows.getElementAt(row) instanceof StudioAction action && action.id().equals("edit.undo"))
        palette.results().setSelectedIndex(row);
    return palette.search().getToolTipText();
  }

  private static String renameTheSite(KitSite site) throws Exception {
    var file = site.root.resolve("site.ae");
    var before = "site kit_yard {";
    var edit =
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.FileEdit(
                    file.toUri().toString(),
                    null,
                    List.of(
                        new WorkspaceEdit.TextEdit(
                            new WorkspaceEdit.Range(
                                new WorkspaceEdit.Position(0, 0),
                                new WorkspaceEdit.Position(0, before.length())),
                            RENAMED)))));
    var done = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    edt(() -> {
      // An edit made for the text on disk takes a file no tab holds.
      var panel = site.view.editorPanel();
      panel.removeTab(panel.current());
      site.view.editorPanel().applyWorkspaceEdit(edit, "Rename the site", done::complete);
      return null;
    });
    var outcome = done.get(10, TimeUnit.SECONDS);
    assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome, outcome.toString());
    awaitState(() -> !site.view.editorPanel().isBusy(), "the design edit");
    var design = Files.readString(file);
    edt(() -> {
      assertNull(site.view.unavailableReason("edit.undo-workspace-edit"));
      return null;
    });
    return design;
  }

  private static void openText(KitSite site, Path file) throws Exception {
    edt(() -> {
      site.view.editorPanel().open(file);
      return null;
    });
    awaitState(() -> file.equals(site.view.editorPanel().currentFile()), "the text of " + file);
  }

  /// The text of the one tab of a kit, whatever opened it. Call it on the event thread.
  private static String textOf(KitSite site) {
    return site.view.editorPanel().openTabs().stream()
        .filter(tab -> tab.editor.file().toString().endsWith(".aekit"))
        .map(tab -> tab.editor.area().getText())
        .findFirst()
        .orElse("");
  }

  private static int caret(KitSite site) {
    var tab = site.view.editorPanel().current();
    return tab == null || !tab.editor.file().toString().endsWith(".aekit")
        ? -1
        : tab.editor.area().getCaretPosition();
  }

  /// Presses a command's own key, as the window binds it. Call it on the event thread.
  private static void press(KitSite site, String id) {
    var key = Actions.get(id).keyStroke();
    var bound = site.view.getInputMap(javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
    assertEquals(id, bound, "the key is the command's");
    site.view
        .getActionMap()
        .get(bound)
        .actionPerformed(new ActionEvent(site.view, ActionEvent.ACTION_PERFORMED, id));
  }
}
