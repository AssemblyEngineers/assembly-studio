package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.extensions.ExtensionRecovery;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An open kit's grid shows what its tab does with the file on disk, and loses no painting by it.
///
/// Every test but the first stops the site watcher and has the files read itself, so that the order
/// of what happens is the test's to choose.
class KitDiskTest {
  private static final String TEXT =
      """
      # a wall
      stone=s wood=w
      [wall]
      left |s.| right
      [roof]
      left |...| right
      left |...| right
      """;
  private static final String STONE = "|...| right\nleft |...|";
  // The same kit with stone in the roof's first cell, which another program might write.
  private static final String OTHER = TEXT.replace(STONE, "|s..| right\nleft |...|");
  // And with wood there.
  private static final String THIRD = TEXT.replace(STONE, "|w..| right\nleft |...|");

  private static final String CHANGED =
      "wall.aekit changed on disk. Open it as text to compare or reload.";
  private static final String GONE = "wall.aekit was deleted. The grid is still open.";
  private static final String GONE_PAINTED = "wall.aekit was deleted. Your edits are still open.";
  private static final String UNREAD = "wall.aekit can’t be read. The grid is still open.";
  private static final String UNREAD_PAINTED =
      "wall.aekit can’t be read. Your edits are still open.";
  // Bytes that are no UTF-8 text, which no reading can take.
  private static final byte[] NOT_TEXT = {(byte) 0xff, (byte) 0xfe};
  private static final Path OTHER_KIT = Path.of("data/kits/a.aekit");

  @TempDir Path temporary;

  @Test
  void aGridWithNothingUnsavedFollowsTheFileAndKeepsItsPlace() throws Exception {
    try (var site = KitSite.open(temporary, TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        editor.sections().setSelectedIndex(1);
        editor.moveTo(2, 1);
        editor.chooseFill("wood");
        return null;
      });

      awaitWatching(site);
      write(site, OTHER);

      // Nothing asks for the reading. The site watcher does, at its next look.
      awaitState(() -> OTHER.equals(editor.text()), "the grid of the new text", 60);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        assertEquals("roof", editor.sections().getSelectedValue());
        assertEquals("Column 3, row 2: Empty", cursor(site));
        assertEquals("wood", editor.palette().getSelectedValue());
        assertEquals("", header(site));
        assertFalse(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aPlaceThatIsGoneIsNotReturnedTo() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        editor.sections().setSelectedIndex(1);
        editor.moveTo(2, 1);
        editor.chooseFill("wood");
        return null;
      });

      var next = "stone=s\n[wall]\nleft |s.| right\n";
      write(site, next);
      follow(site);

      awaitState(() -> next.equals(editor.text()), "the grid of the new text");
      edt(() -> {
        assertEquals("wall", editor.sections().getSelectedValue());
        assertEquals("Column 2, row 1: Empty", cursor(site), "the cursor stays inside the grid");
        assertEquals("stone", editor.palette().getSelectedValue());
        return null;
      });
    }
  }

  @Test
  void unsavedPaintingStaysAndSaysTheFileChanged() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      var asked = new AtomicInteger();
      site.standIns.saveConflict.set(path -> {
        asked.incrementAndGet();
        return StandIns.KEEP;
      });

      write(site, OTHER);
      follow(site);

      awaitHeader(site, CHANGED);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        assertTrue(editor.changed());
        assertEquals("wood", editor.kit().sections().getFirst().cell(1, 0));
        editor.moveTo(0, 0);
        editor.paintCell();
        return null;
      });
      site.painted();
      edt(() -> {
        assertEquals(CHANGED, header(site), "more painting does not take the notice away");
        return null;
      });
      assertEquals(0, asked.get(), "nothing is asked until a save");
      var saved = edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      assertEquals(1, asked.get());
      assertEquals(Optional.of("Studio didn’t save data/kits/wall.aekit."), saved);
      assertEquals(OTHER, site.text());

      write(site, TEXT);
      follow(site);

      awaitHeader(site, "Not saved");
    }
  }

  @Test
  void reloadingFromDiskDropsAStrokeStillOnItsWay() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      site.engine.hold();
      KitSite.paint(editor);
      write(site, OTHER);
      follow(site);
      awaitState(
          () -> site.view.unavailableReason(EditorPanel.RELOAD_FROM_DISK) == null, "the banner");
      edt(() -> {
        site.view.run(EditorPanel.RELOAD_FROM_DISK);
        return null;
      });
      awaitState(() -> OTHER.equals(tabText(site)), "the file's text");
      edt(() -> {
        site.engine.release();
        return null;
      });
      site.painted();

      edt(() -> {
        assertEquals(OTHER, tabText(site), "the stroke was not painted on the file's text");
        assertFalse(site.view.editorPanel().dirty());
        return null;
      });
    }
  }

  @Test
  void aStrokeOnItsWayHoldsBackTheUndoOfAReload() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      KitSite.paint(editor);
      site.painted();
      write(site, OTHER);
      follow(site);
      awaitState(
          () -> site.view.unavailableReason(EditorPanel.RELOAD_FROM_DISK) == null, "the banner");
      edt(() -> {
        site.view.run(EditorPanel.RELOAD_FROM_DISK);
        return null;
      });
      awaitState(() -> editor.kit().sections().getFirst().cell(1, 0).isEmpty(), "the file's kit");

      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        assertEquals(
            "Wait for the painted cells to reach the text.",
            site.view.unavailableReason("edit.undo-workspace-edit"));
        site.engine.release();
        return null;
      });
      site.painted();
    }
  }

  @Test
  void reloadingTheFileAsksOnceTheStrokeOnItsWayIsInTheText() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      var asked = new ArrayList<String>();
      site.standIns.reloadUnsaved.set(path -> {
        asked.add(tabText(site));
        return JOptionPane.CLOSED_OPTION;
      });
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        site.view.run("file.reload");
        assertEquals(List.of(), asked, "the question waits for the painted cell");
        site.engine.release();
        return null;
      });
      site.painted();

      awaitState(() -> !asked.isEmpty(), "the question");
      edt(() -> {
        assertEquals(List.of(tabText(site)), asked);
        assertNotEquals(TEXT, tabText(site));
        return null;
      });
    }
  }

  @Test
  void aSaveThatOverwritesTheChangeTakesTheNoticeAway() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      write(site, OTHER);
      follow(site);
      awaitHeader(site, CHANGED);
      site.standIns.saveConflict.set(path -> StandIns.OVERWRITE);

      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));

      // No later reading is asked for: the save itself ends the difference.
      awaitHeader(site, "Saved");
    }
  }

  @Test
  void aDeletedFileKeepsTheGridAndFollowsItWhenItComesBack() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);

      awaitHeader(site, GONE);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        return null;
      });
      assertEquals(1, site.panes().size());

      write(site, TEXT);
      follow(site);
      awaitHeader(site, "");

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitHeader(site, GONE);
      write(site, OTHER);
      follow(site);

      awaitState(() -> OTHER.equals(editor.text()), "the grid of the file that came back");
      awaitHeader(site, "");
    }
  }

  @Test
  void aDeletedFileKeepsUnsavedPaintingAndTakesMore() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);

      awaitHeader(site, GONE_PAINTED);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        assertTrue(editor.changed());
        editor.moveTo(0, 0);
        editor.chooseFill("wood");
        editor.paintCell();
        return null;
      });
      site.painted();
      assertTrue(site.tabText().contains("|ww|"), site.tabText());
      edt(() -> {
        assertEquals(GONE_PAINTED, header(site));
        return null;
      });
    }
  }

  @Test
  void aFileTheEngineNoLongerReadsShowsItsFindingsAndTheGridReturnsToItsPlace() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        editor.sections().setSelectedIndex(1);
        editor.moveTo(1, 1);
        editor.chooseFill("wood");
        return null;
      });

      write(site, TEXT + "! the legend names no paint\n");
      follow(site);

      awaitState(() -> site.inPane("kitFinding") != null, "the finding");
      edt(() -> {
        assertNull(site.inPane("kitEditor"), "no grid of a text that can't be read");
        return null;
      });

      write(site, OTHER);
      follow(site);

      awaitState(() -> site.inPane("kitEditor") != null, "the grid again");
      edt(() -> {
        assertEquals("roof", editor.sections().getSelectedValue());
        assertEquals("Column 2, row 2: Empty", cursor(site));
        assertEquals("wood", editor.palette().getSelectedValue(), "the tool stays");
        return null;
      });
    }
  }

  @Test
  void aFileStudioCanNoLongerReadKeepsTheGridAndSaysSo() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();

      corrupt(site);
      follow(site);

      awaitHeader(site, UNREAD);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        return null;
      });
      assertEquals(1, site.panes().size());

      write(site, OTHER);
      follow(site);

      awaitState(() -> OTHER.equals(editor.text()), "the grid of the file that reads again");
      awaitHeader(site, "");
    }
  }

  @Test
  void aFileStudioCanNoLongerReadKeepsUnsavedPainting() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();

      corrupt(site);
      follow(site);

      awaitHeader(site, UNREAD_PAINTED);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aPaneThatNeverHadAGridStaysWithItsTabWhenItsFileCantBeRead() throws Exception {
    try (var site = quiet(TEXT + "! the legend names no paint\n")) {
      site.openKit();
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");

      corrupt(site);
      follow(site);

      edt(() -> null);
      assertEquals(1, site.panes().size());
      edt(() -> {
        assertNotNull(site.inPane("kitFinding"), "the text the tab holds still has its findings");
        return null;
      });
    }
  }

  @Test
  void refreshingTheSiteFilesReadsTheKitsToo() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      write(site, OTHER);

      edt(() -> {
        site.view.run("file.refresh-site");
        return null;
      });

      awaitState(() -> OTHER.equals(editor.text()), "the grid of the new text");
    }
  }

  @Test
  void aKitThatFollowsItsFileDoesNotTakeSaveKitFromTheKitInUse() throws Exception {
    try (var site = quiet(TEXT)) {
      var other = openOtherThenWall(site);
      var wall = edt(() -> editors(site).getLast());
      KitSite.paint(wall);
      site.painted();

      Files.writeString(site.root.resolve(OTHER_KIT), OTHER);
      follow(site);
      awaitState(() -> OTHER.equals(other.text()), "the other grid of its new text");

      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE), "Save kit keeps the painted kit");
        return null;
      });
    }
  }

  @Test
  void theKitThatSaveKitFallsBackToIsAKitStillOpen() throws Exception {
    try (var site = quiet(TEXT)) {
      openOtherThenWall(site);
      var wall = edt(() -> editors(site).getLast());
      var third = Path.of("data/kits/b.aekit");
      Files.writeString(site.root.resolve(third), TEXT);
      edt(() -> site.view.kitPanes().openKit(third, true)).get(10, TimeUnit.SECONDS);
      awaitState(() -> editors(site).size() == 3, "the third grid");
      // Its tab closes, so Save kit means the wall again.
      edt(() -> {
        site.view.editorPanel().openTabs().stream()
            .filter(tab -> tab.editor.file().equals(third))
            .toList()
            .forEach(site.view.editorPanel()::removeTab);
        return null;
      });

      KitSite.paint(wall);
      site.painted();

      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void keepingThePaintingOverAFileThatCameBackSaysItChanged() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitHeader(site, GONE_PAINTED);
      write(site, OTHER);
      site.standIns.saveConflict.set(path -> StandIns.KEEP);

      edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      follow(site);

      awaitHeader(site, CHANGED);
      assertEquals(OTHER, site.text());
    }
  }

  @Test
  void aKeptKitUndoneToWhatWasSavedIsStillUnsaved() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      KitSite.paint(editor);
      site.painted();
      edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      var saved = site.text();
      edt(() -> {
        editor.moveTo(0, 0);
        editor.paintCell();
        return null;
      });
      site.painted();

      keepOver(site, OTHER);
      edt(() -> {
        site.view.ownHistoryAt(editor.grid()).step(false);
        return null;
      });
      awaitState(() -> saved.equals(tabText(site)), "the text that was saved");

      assertKeptUnsaved(site, KitSite.KIT, saved);
      awaitHeader(site, "Not saved");
      assertTrue(edt(() -> site.inPane("kitSave").isEnabled()), "Save kit is offered");

      write(site, THIRD);
      follow(site);
      awaitHeader(site, CHANGED);
      assertEquals(saved, site.tabText(), "a later write does not replace the text");

      saveAllOver(site);
      awaitState(() -> holds(site.root.resolve(KitSite.KIT), saved), "the kept text in the file");
      awaitHeader(site, "Saved");
      edt(() -> {
        assertFalse(site.view.editorPanel().dirty());
        return null;
      });
    }
  }

  @Test
  void aKeptDesignFileUndoneToWhatWasSavedIsStillUnsaved() throws Exception {
    try (var site = quiet(TEXT)) {
      var design = Path.of("site.ae");
      var file = site.root.resolve(design);
      edt(() -> {
        site.view.editorPanel().open(design);
        return null;
      });
      awaitState(() -> design.equals(site.view.editorPanel().currentFile()), "the design file");
      var tab = edt(() -> site.view.editorPanel().current());
      typeAtEnd(tab, "# one\n");
      edt(() -> {
        site.view.run("file.save");
        return null;
      });
      awaitState(() -> !site.view.editorPanel().dirty(), "the save");
      var saved = Files.readString(file);
      typeAtEnd(tab, "# two\n");

      Files.writeString(file, "# from elsewhere\n" + saved);
      follow(site);
      keep(site);
      edt(() -> {
        tab.editor.area().undoLastAction();
        assertEquals(saved, tab.editor.area().getText());
        return null;
      });

      assertKeptUnsaved(site, design, saved);

      var later = "# later\n" + saved;
      Files.writeString(file, later);
      follow(site);
      awaitState(
          () -> later.equals(tab.buffer.diskChange()), "the notice of the second outside write");
      edt(() -> {
        assertEquals(saved, tab.editor.area().getText(), "a later write does not replace the text");
        return null;
      });

      saveAllOver(site);
      awaitState(() -> holds(file, saved), "the kept text in the file");
      awaitState(() -> !site.view.editorPanel().dirty(), "nothing left to save");
    }
  }

  @Test
  void aKeptTextThatIsTheFilesIsSavedAndFollowsIt() throws Exception {
    try (var site = quiet(TEXT)) {
      site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      var tab = edt(site::tab);
      typeAtEnd(tab, "# mine\n");
      keepOver(site, OTHER);

      edt(() -> {
        var area = tab.editor.area();
        area.replaceRange(OTHER, 0, area.getDocument().getLength());
        return null;
      });
      site.painted();
      edt(() -> {
        assertFalse(site.view.editorPanel().dirty(), "the file holds this text");
        assertEquals(List.of(), site.view.editorPanel().recoverySnapshots());
        return null;
      });

      write(site, THIRD);
      follow(site);
      awaitState(() -> THIRD.equals(tabText(site)), "the file's next text");
    }
  }

  @Test
  void aKeptKitWhoseFileGoesBackIsUnsavedAgainstWhatWasSaved() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      KitSite.paint(editor);
      site.painted();
      keepOver(site, OTHER);

      write(site, TEXT);
      follow(site);
      edt(() -> {
        site.view.ownHistoryAt(editor.grid()).step(false);
        return null;
      });

      awaitState(
          () -> TEXT.equals(tabText(site)) && !site.view.editorPanel().dirty(),
          "the file's text with nothing to save");
      awaitHeader(site, "");
    }
  }

  /// Another program writes the kit, and the builder keeps the tab's version.
  private static void keepOver(KitSite site, String written) throws Exception {
    write(site, written);
    follow(site);
    keep(site);
  }

  private static void keep(KitSite site) throws Exception {
    awaitState(
        () -> site.view.unavailableReason(EditorPanel.KEEP_MY_VERSION) == null, "the banner");
    edt(() -> {
      site.view.run(EditorPanel.KEEP_MY_VERSION);
      return null;
    });
  }

  /// The tab counts as unsaved, has a recovery copy and holds the window open.
  private static void assertKeptUnsaved(KitSite site, Path file, String text) throws Exception {
    var asked = new AtomicInteger();
    site.standIns.closeSite.set(() -> {
      asked.incrementAndGet();
      return JOptionPane.CLOSED_OPTION;
    });
    edt(() -> {
      var panel = site.view.editorPanel();
      assertEquals(List.of(file), panel.dirtyFiles());
      assertEquals(
          List.of(text),
          panel.recoverySnapshots().stream().map(ExtensionRecovery.Copy::text).toList());
      assertNull(site.view.unavailableReason("file.save-all"));
      site.view.requestClose(() -> {}, () -> {});
      return null;
    });
    awaitState(() -> asked.get() == 1, "the question before closing");
  }

  /// Runs Save all, which asks before it replaces what another program wrote.
  private static void saveAllOver(KitSite site) throws Exception {
    var asked = new AtomicInteger();
    site.standIns.saveConflict.set(path -> {
      asked.incrementAndGet();
      return StandIns.OVERWRITE;
    });
    edt(() -> {
      site.view.run("file.save-all");
      return null;
    });
    awaitState(() -> asked.get() == 1, "the question before replacing the file");
  }

  private static boolean holds(Path file, String text) {
    try {
      return text.equals(Files.readString(file));
    } catch (IOException replaced) {
      // A file caught while it is replaced. The wait looks again.
      return false;
    }
  }

  private static void typeAtEnd(EditorPanel.Tab tab, String text) throws Exception {
    edt(() -> {
      tab.editor.asStep("Typing", () -> tab.editor.area().append(text));
      return null;
    });
  }

  @Test
  void aGridThatFollowsTheFileKeepsTheKeyboard() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = quiet(TEXT)) {
      var editor = site.openGrid();
      var cells = edt(editor::grid);
      edt(() -> {
        focus.granted.clear();
        return null;
      });

      write(site, OTHER);
      follow(site);
      awaitState(() -> OTHER.equals(editor.text()), "the grid of the new text");

      edt(() -> {
        assertSame(cells, editor.grid(), "the component with the keyboard is the same one");
        assertSame(editor, site.inPane("kitEditor"));
        return null;
      });
    }
  }

  @Test
  void aGridThatHadTheKeyboardTakesItBackWhenABrokenKitIsRepaired() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = quiet(TEXT)) {
      var editor = site.openGrid();
      var cells = edt(editor::grid);
      edt(() -> {
        focus.grant(cells);
        return null;
      });

      write(site, TEXT + "!broken\n");
      follow(site);
      awaitState(() -> site.inPane("kitFindings") != null, "the findings in the grid's place");
      edt(() -> {
        assertSame(site.inPane("kitPage"), focus.getPermanentFocusOwner(), "the keys stay here");
        return null;
      });

      write(site, OTHER);
      follow(site);
      awaitState(() -> OTHER.equals(editor.text()), "the grid again");
      edt(() -> {
        assertSame(cells, focus.getPermanentFocusOwner());
        return null;
      });
    }
  }

  @Test
  void aKitRepairedWhileTheKeyboardIsElsewhereLeavesItThere() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = quiet(TEXT)) {
      var editor = site.openGrid();
      var elsewhere = new JButton("Elsewhere");
      edt(() -> {
        focus.grant(elsewhere);
        focus.granted.clear();
        return null;
      });

      write(site, TEXT + "!broken\n");
      follow(site);
      awaitState(() -> site.inPane("kitFindings") != null, "the findings in the grid's place");
      write(site, OTHER);
      follow(site);
      awaitState(() -> OTHER.equals(editor.text()), "the grid again");

      edt(() -> {
        assertEquals(List.of(), focus.granted);
        return null;
      });
    }
  }

  @Test
  void aGridThatFollowsTheFileShowsItsCursorAndChosenPaint() throws Exception {
    var row = "left |" + ".".repeat(120) + "| right\n";
    var wide = "a=a b=b c=c d=d e=e f=f g=g h=h i=i j=j\n[wall]\n" + row;
    try (var site = quiet(wide)) {
      var editor = site.openGrid();
      edt(() -> {
        // Laid out at the size the dock gives it, as a shown window would.
        var pane = (Container) site.inPane("kitView");
        pane.addNotify();
        pane.setSize(1124, 189);
        layOut(pane);
        editor.moveTo(119, 0);
        editor.chooseFill("j");
        return null;
      });

      var next = "# changed\n" + wide;
      write(site, next);
      follow(site);
      awaitState(() -> next.equals(editor.text()), "the grid of the new text");

      edt(() -> {
        var palette = editor.palette();
        var ninth = palette.getCellBounds(9, 9);
        assertTrue(shows(palette, ninth), "the chosen paint " + ninth + " is scrolled to");
        var cells = editor.grid();
        var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, cells);
        assertTrue(viewport.getViewPosition().x > 0, "the grid shows the cursor's column");
        return null;
      });
    }
  }

  /// Whether the scroll pane around `component` has this part of it in view, from top to bottom.
  /// The panes outside have no window and so no size, which leaves the component's own visible
  /// rectangle empty.
  private static boolean shows(JComponent component, Rectangle part) {
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, component);
    var seen = viewport.getViewRect();
    var placed = SwingUtilities.convertRectangle(component, part, viewport.getView());
    return seen.y <= placed.y && placed.getMaxY() <= seen.getMaxY();
  }

  @Test
  void overwritingDoesNotReplaceAWriteMadeWhileTheQuestionWasOpen() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      write(site, OTHER);
      var asked = new AtomicInteger();
      site.standIns.saveConflict.set(path -> {
        asked.incrementAndGet();
        assertDoesNotThrow(() -> write(site, THIRD));
        return StandIns.OVERWRITE;
      });

      var saved = edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);

      assertTrue(saved.isPresent());
      assertEquals(THIRD, site.text());
      assertEquals(1, asked.get());
      assertEquals(
          "data/kits/wall.aekit changed again on disk. Your edits are still open.", site.status());
      edt(() -> {
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void theNoticeGivesWayToSaving() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      site.standIns.saveConflict.set(path -> StandIns.OVERWRITE);
      write(site, OTHER);
      follow(site);
      awaitHeader(site, CHANGED);

      var saving =
          edt(() -> {
            var save = site.view.kitPanes().save(editor);
            assertEquals("Saving…", header(site));
            return save;
          });

      assertEquals(Optional.empty(), saving.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  void studiosOwnSaveIsNoOutsideChange() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var saving = edt(() -> site.view.kitPanes().save(editor));
      follow(site);
      assertEquals(Optional.empty(), saving.get(10, TimeUnit.SECONDS));

      follow(site);

      awaitHeader(site, "Saved");
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"));
        return null;
      });
      assertEquals("Saved data/kits/wall.aekit.", site.status());
    }
  }

  @Test
  void aChangeWhileTheEngineReadsTheKitIsReadToo() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        editor.sections().setSelectedIndex(1);
        return null;
      });
      site.engine.hold();

      write(site, OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 1, "the engine reading the first change");
      write(site, THIRD);
      follow(site);
      awaitState(() -> THIRD.equals(tabText(site)), "the tab of the second change");
      site.engine.release();

      awaitState(() -> THIRD.equals(editor.text()), "the grid of the later text");
      edt(() -> {
        assertEquals("roof", editor.sections().getSelectedValue());
        return null;
      });
    }
  }

  @Test
  void aFileDeletedWhileTheEngineReadsItIsSaidOnTheGridThatArrives() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      site.engine.hold();
      write(site, OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 1, "the engine reading the change");

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitHeader(site, GONE);
      site.engine.release();

      awaitState(() -> OTHER.equals(editor.text()), "the grid of what was read");
      edt(() -> {
        assertEquals(GONE, header(site));
        return null;
      });
    }
  }

  @Test
  void aKitChangedWhileItsFirstReadingIsOutShowsTheNewText() throws Exception {
    try (var site = quiet(TEXT)) {
      var finding =
          new LanguageServer.Diagnostic(
              KitSite.KIT.toString(), 4, 0, 1, 2, "AE9999", "", "", "A finding.");
      site.engine.diagnostics(List.of(finding));
      site.engine.hold();
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(() -> site.engine.waiting() == 1, "the finding's reading");

      // No pane is open yet, so nothing that watches the site can tell it.
      write(site, OTHER);
      site.engine.release();

      awaitState(
          () -> !editors(site).isEmpty() && OTHER.equals(editors(site).getFirst().text()),
          "the grid of the new text");
    }
  }

  /// A site whose watcher says nothing, so that only the test asks for a reading.
  private KitSite quiet(String kit) throws Exception {
    var site = KitSite.open(temporary, kit);
    edt(() -> {
      site.view.stopWatchingSiteForTest();
      return null;
    });
    return site;
  }

  /// Waits until the watcher has told the window of a change made now. All it saw while it was
  /// starting has been told by then, so only a later change brings a later reading.
  private static void awaitWatching(KitSite site) throws Exception {
    var heard = new AtomicBoolean();
    edt(() -> {
      site.view.onSiteFilesForTest(paths -> {
        if (paths != null && paths.stream().anyMatch(path -> path.endsWith("probe.txt")))
          heard.set(true);
      });
      return null;
    });
    for (int attempt = 0; attempt < 20 && !heard.get(); attempt++) {
      Files.writeString(site.root.resolve("probe.txt"), "probe " + attempt + "\n");
      var next = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (!heard.get() && System.nanoTime() < next) Thread.sleep(20);
    }
    assertTrue(heard.get(), "the site watcher reports a change");
  }

  private static List<KitEditor> editors(KitSite site) {
    return site.view.kitPanes().editors();
  }

  /// Opens a second kit and then the wall, so that Save kit means the wall. Gives the second's
  /// grid.
  private static KitEditor openOtherThenWall(KitSite site) throws Exception {
    Files.writeString(site.root.resolve(OTHER_KIT), TEXT);
    edt(() -> site.view.kitPanes().openKit(OTHER_KIT, true)).get(10, TimeUnit.SECONDS);
    awaitState(() -> editors(site).size() == 1, "the other grid");
    var other = edt(() -> editors(site).getFirst());
    site.openKit();
    awaitState(() -> editors(site).size() == 2, "the wall's grid");
    return other;
  }

  private static void layOut(Container component) {
    component.doLayout();
    for (var child : component.getComponents()) if (child instanceof Container inner) layOut(inner);
  }

  private static void corrupt(KitSite site) throws IOException {
    Files.write(site.root.resolve(KitSite.KIT), NOT_TEXT);
  }

  static void follow(KitSite site) throws Exception {
    edt(() -> {
      site.view.editorPanel().followDisk();
      return null;
    });
  }

  private static void write(KitSite site, String text) throws IOException {
    Files.writeString(site.root.resolve(KitSite.KIT), text);
  }

  private static String tabText(KitSite site) {
    return site.tab().editor.area().getText();
  }

  private static void awaitHeader(KitSite site, String text) throws Exception {
    awaitState(
        () -> site.inPane("kitStatus") != null && text.equals(header(site)),
        "the grid to say " + text);
  }

  private static String header(KitSite site) {
    var status = (JLabel) site.inPane("kitStatus");
    assertNotNull(status);
    return status.getText();
  }

  private static String cursor(KitSite site) {
    return ((JLabel) site.inPane("kitCursor")).getText();
  }
}
