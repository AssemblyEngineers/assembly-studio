package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.event.ActionEvent;
import java.nio.file.Path;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// One command goes between a kit's grid and its text, keeping the place.
class KitSwitchTest {
  private static final String ID = "kit.switch-view";
  private static final int FIRST_CELL = KitSite.TEXT.indexOf("|s.") + 1;

  @TempDir Path temporary;

  @Test
  void theKeyGoesFromTheTextToTheGridAndBackKeepingThePlace() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        assertEquals("Open a kit first.", site.view.unavailableReason(ID));
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      var tab = edt(site::tab);
      edt(() -> {
        tab.editor.area().setCaretPosition(FIRST_CELL + 1);
        press(site);
        return null;
      });

      var editor = site.grid();
      awaitState(() -> "Column 2, row 1: Empty".equals(cursor(site)), "the grid at the caret");
      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(() -> editor);
        editor.moveTo(0, 0);
        press(site);
        return null;
      });

      awaitState(
          () -> tab.editor.area().getCaretPosition() == FIRST_CELL, "the text at the grid's cell");

      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(() -> null);
        tab.editor.area().setCaretPosition(FIRST_CELL + 1);
        ((AbstractButton) ExtensionUiFixture.named(site.view, "kitShowGrid")).doClick();
        return null;
      });

      awaitState(
          () -> "Column 2, row 1: Empty".equals(cursor(site)), "the grid at the caret again");
      edt(() -> {
        assertSame(editor, site.view.kitPanes().editors().getFirst(), "the same grid");
        return null;
      });
    }
  }

  @Test
  void paintingLeavesASelectionInTheTextOnItsCells() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      var tab = edt(site::tab);
      // Both cells of the row, the second of which is painted.
      edt(() -> {
        tab.editor.area().setCaretPosition(FIRST_CELL);
        tab.editor.area().moveCaretPosition(FIRST_CELL + 2);
        return null;
      });

      KitSite.paint(editor);
      site.painted();

      edt(() -> {
        assertEquals("sw", tab.editor.area().getSelectedText());
        assertEquals(FIRST_CELL + 2, tab.editor.area().getCaretPosition());
        return null;
      });
    }
  }

  @Test
  void theCommandPaletteListsIt() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        assertEquals(
            ID, CommandPaletteTest.firstOffered(site.view, "Switch between grid and text"));
        return null;
      });
    }
  }

  private static void press(KitSite site) {
    var key = Actions.get(ID).keyStroke();
    var bound = site.view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
    assertEquals(ID, bound, "the key is the command's");
    site.view
        .getActionMap()
        .get(bound)
        .actionPerformed(new ActionEvent(site.view, ActionEvent.ACTION_PERFORMED, ID));
  }

  private static String cursor(KitSite site) {
    var label = (JLabel) site.inPane("kitCursor");
    return label == null ? "" : label.getText();
  }
}
