package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An open kit follows its file on disk, and loses no painting and no save by it.
///
/// Every test but the first stops the site watcher and asks for the reading itself, so that the
/// order of what happens is the test's to choose.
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
      "data/kits/wall.aekit changed on disk. Your painting is still open.";
  private static final String GONE = "data/kits/wall.aekit was deleted. The grid is still open.";
  private static final String GONE_PAINTED =
      "data/kits/wall.aekit was deleted. Your painting is still open.";
  private static final String UNREAD =
      "data/kits/wall.aekit can’t be read. The grid is still open.";
  private static final String UNREAD_PAINTED =
      "data/kits/wall.aekit can’t be read. Your painting is still open.";
  // Bytes that are no UTF-8 text, which no reading can take.
  private static final byte[] NOT_TEXT = {(byte) 0xff, (byte) 0xfe};
  private static final Path OTHER_KIT = Path.of("data/kits/a.aekit");

  @TempDir Path temporary;

  @Test
  void aGridWithNothingUnsavedFollowsTheFileAndKeepsItsPlace() throws Exception {
    try (var site = KitSite.open(temporary, TEXT)) {
      var old = site.openGrid();
      edt(() -> {
        old.sections().setSelectedIndex(1);
        old.moveTo(2, 1);
        old.chooseFill("wood");
        return null;
      });

      awaitWatching(site);
      write(site, OTHER);

      // Nothing asks for the reading. The site watcher does, at its next look.
      awaitState(() -> replaced(site, old), "the grid of the new text", 60);
      edt(() -> {
        var fresh = grid(site);
        assertEquals(OTHER, fresh.text());
        assertEquals("roof", fresh.sections().getSelectedValue());
        assertEquals("Column 3, row 2: Empty", cursor(site));
        assertEquals("wood", fresh.palette().getSelectedValue());
        assertNull(fresh.outsideChange());
        assertFalse(fresh.changed());
        return null;
      });
    }
  }

  @Test
  void aPlaceThatIsGoneIsNotReturnedTo() throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      edt(() -> {
        old.sections().setSelectedIndex(1);
        old.moveTo(2, 1);
        old.chooseFill("wood");
        return null;
      });

      write(site, "stone=s\n[wall]\nleft |s.| right\n");
      follow(site);

      awaitState(() -> replaced(site, old), "the grid of the new text");
      edt(() -> {
        var fresh = grid(site);
        assertEquals("wall", fresh.sections().getSelectedValue());
        assertEquals("Column 2, row 1: Empty", cursor(site), "the cursor stays inside the grid");
        assertEquals("stone", fresh.palette().getSelectedValue());
        return null;
      });
    }
  }

  @Test
  void unsavedPaintingStaysAndSaysTheFileChanged() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var asked = new AtomicInteger();
      site.standIns.saveConflict.set(path -> {
        asked.incrementAndGet();
        return KitEditor.KEEP;
      });

      write(site, OTHER);
      follow(site);

      awaitState(() -> CHANGED.equals(editor.outsideChange()), "the change to be said");
      edt(() -> {
        assertSame(editor, grid(site));
        assertTrue(editor.changed());
        assertEquals("wood", editor.kit().sections().getFirst().cell(1, 0));
        assertEquals(CHANGED, header(site));
        editor.moveTo(0, 0);
        editor.paintCell();
        assertEquals(CHANGED, header(site), "more painting does not take the notice away");
        return null;
      });
      assertEquals(CHANGED, site.status());
      assertEquals(0, asked.get(), "nothing is asked until a save");
      var saved = edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      assertEquals(1, asked.get());
      assertTrue(saved.orElseThrow().contains("changed on disk"));
      assertEquals(OTHER, site.text());

      write(site, TEXT);
      follow(site);

      awaitState(() -> editor.outsideChange() == null, "the file as it was to clear the notice");
      edt(() -> {
        assertEquals("Not saved", header(site));
        return null;
      });
    }
  }

  @Test
  void aSaveThatOverwritesTheChangeTakesTheNoticeAway() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      write(site, OTHER);
      follow(site);
      awaitState(() -> CHANGED.equals(editor.outsideChange()), "the change to be said");
      site.standIns.saveConflict.set(path -> KitEditor.OVERWRITE);

      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));

      // No later reading is asked for: the save itself ends the difference.
      edt(() -> {
        assertNull(editor.outsideChange());
        assertEquals("Saved", header(site));
        return null;
      });
    }
  }

  @Test
  void paintingThatArrivesBeforeTheNewReadingCountsAsUnsaved() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      var answers = hold(site);

      write(site, OTHER);
      follow(site);
      awaitState(() -> !answers.isEmpty(), "the reading");
      KitSite.paint(editor);
      release(answers);

      edt(() -> {
        assertSame(editor, grid(site));
        assertEquals("wood", editor.kit().sections().getFirst().cell(1, 0));
        assertEquals(CHANGED, editor.outsideChange());
        return null;
      });
    }
  }

  @Test
  void aDeletedFileKeepsTheGridAndIsReadAgainWhenItComesBack() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);

      awaitState(() -> GONE.equals(editor.outsideChange()), "the deletion to be said");
      edt(() -> {
        assertSame(editor, grid(site));
        assertEquals(GONE, header(site));
        return null;
      });
      assertEquals(GONE, site.status());
      assertEquals(1, site.panes().size());

      write(site, TEXT);
      follow(site);
      awaitState(() -> editor.outsideChange() == null, "the file back as it was");
      assertSame(editor, edt(() -> grid(site)), "the same text needs no new grid");

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitState(() -> GONE.equals(editor.outsideChange()), "the second deletion");
      write(site, OTHER);
      follow(site);

      awaitState(() -> replaced(site, editor), "the grid of the file that came back");
      edt(() -> {
        assertEquals(OTHER, grid(site).text());
        assertNull(grid(site).outsideChange());
        return null;
      });
    }
  }

  @Test
  void aDeletedFileKeepsUnsavedPainting() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);

      awaitState(() -> GONE_PAINTED.equals(editor.outsideChange()), "the deletion to be said");
      edt(() -> {
        assertSame(editor, grid(site));
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aFileTheEngineNoLongerReadsShowsItsFindingsAndTheGridReturnsToItsPlace() throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      edt(() -> {
        old.sections().setSelectedIndex(1);
        old.moveTo(1, 1);
        return null;
      });

      write(site, TEXT + "! the legend names no paint\n");
      follow(site);

      awaitState(() -> site.inPane("kitFinding") != null, "the finding");
      edt(() -> {
        assertTrue(site.view.kitPanes().editors().isEmpty());
        return null;
      });

      write(site, OTHER);
      follow(site);

      awaitState(() -> !site.view.kitPanes().editors().isEmpty(), "the grid again");
      edt(() -> {
        assertEquals("roof", grid(site).sections().getSelectedValue());
        assertEquals("Column 2, row 2: Empty", cursor(site));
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

      awaitState(() -> UNREAD.equals(editor.outsideChange()), "the file to be said unreadable");
      edt(() -> {
        assertSame(editor, grid(site));
        assertEquals(UNREAD, header(site));
        return null;
      });
      assertEquals(UNREAD, site.status());
      assertEquals(1, site.panes().size());

      write(site, OTHER);
      follow(site);

      awaitState(() -> replaced(site, editor), "the grid of the file that reads again");
      edt(() -> {
        assertNull(grid(site).outsideChange());
        return null;
      });
    }
  }

  @Test
  void aFileStudioCanNoLongerReadKeepsUnsavedPainting() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);

      corrupt(site);
      follow(site);

      awaitState(() -> UNREAD_PAINTED.equals(editor.outsideChange()), "the file to be said");
      edt(() -> {
        assertSame(editor, grid(site));
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aFileCaughtWhileItWasReplacedComesRightWithoutAnotherEvent() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      var answers = hold(site);

      // The reading lands between the unlink and the create.
      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitState(() -> !answers.isEmpty(), "the reading of the gap");
      write(site, OTHER);
      release(answers);

      awaitState(() -> !answers.isEmpty(), "one more reading, unasked");
      release(answers);
      awaitState(() -> replaced(site, editor), "the grid of the new file");

      // A later gap gets a reading of its own.
      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitState(() -> !answers.isEmpty(), "the reading of the second gap");
      release(answers);
      awaitState(() -> !answers.isEmpty(), "one more reading after it too");
    }
  }

  @Test
  void aFileThatStaysUnreadableIsReadOnlyOnceMore() throws Exception {
    try (var site = quiet(TEXT)) {
      site.openGrid();
      var answers = hold(site);

      corrupt(site);
      follow(site);
      awaitState(() -> !answers.isEmpty(), "the reading");
      release(answers);
      awaitState(() -> !answers.isEmpty(), "one more reading");
      release(answers);

      // Several times the wait before the second reading.
      Thread.sleep(1500);
      assertEquals(List.of(), answers);
    }
  }

  @Test
  void aReadingThatFailsWhileTheGridIsBeingReadAgainKeepsThePane() throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      site.engine.hold();
      write(site, OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 1, "the engine reading the change");

      corrupt(site);
      follow(site);
      awaitStatus(site, "data/kits/wall.aekit can’t be read.");
      assertEquals(1, site.panes().size());
      site.engine.release();

      awaitState(() -> replaced(site, old), "the grid of what was read");
      edt(() -> {
        assertEquals(UNREAD, grid(site).outsideChange());
        return null;
      });
    }
  }

  @Test
  void aPaneThatNeverHadAGridClosesWhenItsFileCantBeRead() throws Exception {
    try (var site = quiet(TEXT + "! the legend names no paint\n")) {
      site.openKit();
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");

      corrupt(site);
      follow(site);

      awaitState(() -> site.inPane("kitView") == null, "the pane to close");
      assertEquals(List.of(), site.panes());
      assertEquals("Studio couldn’t read data/kits/wall.aekit.", site.status());
    }
  }

  @Test
  void paintingAGridWhoseFileWasDeletedSaysSoAtOnce() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitState(() -> GONE.equals(editor.outsideChange()), "the deletion to be said");

      KitSite.paint(editor);

      edt(() -> {
        assertEquals(GONE_PAINTED, header(site));
        return null;
      });
      assertEquals(GONE_PAINTED, site.status());
    }
  }

  @Test
  void paintingAGridWhoseFileCantBeReadSaysSoAtOnce() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      corrupt(site);
      follow(site);
      awaitState(() -> UNREAD.equals(editor.outsideChange()), "the file to be said");

      KitSite.paint(editor);

      edt(() -> {
        assertEquals(UNREAD_PAINTED, header(site));
        return null;
      });
    }
  }

  @Test
  void refreshingTheSiteFilesReadsTheKitsToo() throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      write(site, OTHER);

      edt(() -> {
        site.view.run("file.refresh-site");
        return null;
      });

      awaitState(() -> replaced(site, old), "the grid of the new text");
    }
  }

  @Test
  void aGridReadAgainDoesNotTakeSaveKitFromTheKitInUse() throws Exception {
    try (var site = quiet(TEXT)) {
      var other = openOtherThenWall(site);
      KitSite.paint(edt(() -> site.view.kitPanes().editors().getLast()));

      Files.writeString(site.root.resolve(OTHER_KIT), OTHER);
      follow(site);
      awaitState(
          () ->
              site.view.kitPanes().editors().size() == 2
                  && !site.view.kitPanes().editors().contains(other),
          "the other grid, read again");

      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE), "Save kit keeps the painted kit");
        return null;
      });
    }
  }

  @Test
  void theKitThatSaveKitSavesKeepsItWhenItsGridIsReadAgain() throws Exception {
    try (var site = quiet(TEXT)) {
      openOtherThenWall(site);
      var old = edt(() -> site.view.kitPanes().editors().getLast());

      write(site, OTHER);
      follow(site);
      awaitState(
          () ->
              site.view.kitPanes().editors().size() == 2
                  && !site.view.kitPanes().editors().contains(old),
          "the grid, read again");
      KitSite.paint(edt(() -> site.view.kitPanes().editors().getLast()));

      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void twoKitsChangedAtOnceLeaveSaveKitWithTheOneInUse() throws Exception {
    try (var site = quiet(TEXT)) {
      var other = openOtherThenWall(site);
      var wall = edt(() -> editors(site).getLast());
      site.engine.hold();
      write(site, OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 1, "the engine reading the wall");
      Files.writeString(site.root.resolve(OTHER_KIT), OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 2, "the engine reading the other kit");

      // The grid of the kit that is not in use arrives first.
      site.engine.releaseNewestFirst();
      awaitState(
          () ->
              editors(site).size() == 2
                  && !editors(site).contains(other)
                  && !editors(site).contains(wall),
          "both grids, read again");
      KitSite.paint(
          edt(() ->
              editors(site).stream()
                  .filter(editor -> editor.file().endsWith("wall.aekit"))
                  .findFirst()
                  .orElseThrow()));

      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void saveKitStillHasAKitWhileTheOneInUseShowsFindings() throws Exception {
    try (var site = quiet(TEXT)) {
      var other = openOtherThenWall(site);
      write(site, TEXT + "! the legend names no paint\n");
      follow(site);
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");

      Files.writeString(site.root.resolve(OTHER_KIT), OTHER);
      follow(site);
      awaitState(
          () -> editors(site).size() == 1 && !editors(site).contains(other),
          "the other grid, read again");

      edt(() -> {
        assertEquals("The kit has no unsaved changes.", site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void keepingThePaintingOverAFileThatCameBackSaysItChanged() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var answers = hold(site);
      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      // The reading, and the one more that follows it.
      for (int reading = 0; reading < 2; reading++) {
        awaitState(() -> !answers.isEmpty(), "a reading of the deleted file");
        release(answers);
      }
      write(site, OTHER);
      site.standIns.saveConflict.set(path -> KitEditor.KEEP);

      edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);

      edt(() -> {
        assertEquals(CHANGED, editor.outsideChange());
        return null;
      });
    }
  }

  @Test
  void theKitThatSaveKitFallsBackToKeepsItWhenItsGridIsReadAgain() throws Exception {
    try (var site = quiet(TEXT)) {
      openOtherThenWall(site);
      var wall = edt(() -> editors(site).getLast());
      var own = Path.of("data/kits/own.testkit");
      Files.writeString(
          site.root.resolve(own), "fill s text-muted Stone\nsection wall 2 1 4\ns .\n");
      var format = new TestKitFormat();
      var offer =
          edt(() -> site.view.kitPanes().offer("fixture.kits", "Kits", () -> Optional.of(format)));
      edt(() -> offer.open(own)).get(10, TimeUnit.SECONDS);
      awaitState(() -> editors(site).size() == 3, "the extension's grid");
      // Its extension goes off, so Save kit means the wall again.
      edt(() -> {
        offer.close();
        return null;
      });

      write(site, OTHER);
      follow(site);
      awaitState(
          () -> editors(site).size() == 2 && !editors(site).contains(wall),
          "the wall's grid, read again");
      KitSite.paint(
          edt(() ->
              editors(site).stream()
                  .filter(editor -> editor.file().endsWith("wall.aekit"))
                  .findFirst()
                  .orElseThrow()));

      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void keepingThePaintingOverAFileThatCantBeReadLeavesTheReadingNothingNewToTell()
      throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      corrupt(site);
      follow(site);
      awaitState(() -> UNREAD_PAINTED.equals(editor.outsideChange()), "the file to be said");
      site.standIns.saveConflict.set(path -> KitEditor.KEEP);
      edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      var said = site.status();

      var answers = hold(site);
      follow(site);
      awaitState(() -> !answers.isEmpty(), "the reading after the question");
      release(answers);

      assertEquals(said, site.status());
      edt(() -> {
        assertEquals(UNREAD_PAINTED, editor.outsideChange());
        return null;
      });
    }
  }

  @Test
  void aReplacedGridThatHadTheKeyboardTakesItBack() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = quiet(TEXT)) {
      var old = site.openGrid();
      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(old::grid);
        focus.granted.clear();
        return null;
      });

      write(site, OTHER);
      follow(site);
      awaitState(() -> replaced(site, old), "the grid of the new text");

      edt(() -> {
        assertTrue(focus.granted.contains(grid(site).grid()), "" + focus.granted);
        return null;
      });
    }
  }

  @Test
  void aGridReadAgainShowsItsCursorAndChosenPaint() throws Exception {
    var row = "left |" + ".".repeat(120) + "| right\n";
    var wide = "a=a b=b c=c d=d e=e f=f g=g h=h i=i j=j\n[wall]\n" + row;
    try (var site = quiet(wide)) {
      var old = site.openGrid();
      edt(() -> {
        // Laid out at the size the dock gives it, as a shown window would.
        var pane = (Container) site.inPane("kitView");
        pane.addNotify();
        pane.setSize(1124, 189);
        layOut(pane);
        old.moveTo(119, 0);
        old.chooseFill("j");
        return null;
      });

      write(site, "# changed\n" + wide);
      follow(site);
      awaitState(() -> replaced(site, old), "the grid of the new text");

      edt(() -> {
        var fresh = grid(site);
        var palette = fresh.palette();
        var ninth = palette.getCellBounds(9, 9);
        assertTrue(shows(palette, ninth), "the chosen paint " + ninth + " is scrolled to");
        var cells = fresh.grid();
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
  void theNoticeGivesWayToAHoldAndToSaving() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.standIns.saveConflict.set(path -> KitEditor.KEEP);
      write(site, OTHER);
      follow(site);
      awaitState(() -> CHANGED.equals(editor.outsideChange()), "the change to be said");

      edt(() -> {
        site.view.kitPanes().hold("Restoring.");
        assertEquals("Restoring.", header(site));
        site.view.kitPanes().release();
        assertEquals(CHANGED, header(site));
        return null;
      });
      site.engine.hold();
      var saving = edt(() -> site.view.kitPanes().save(editor));
      edt(() -> {
        assertEquals("Saving…", header(site));
        return null;
      });
      site.engine.release();
      edt(() -> null);
      site.engine.release();
      saving.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void studiosOwnSaveIsNoOutsideChange() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.engine.hold();
      var saving = edt(() -> site.view.kitPanes().save(editor));
      // While the save is under way, the watcher has nothing to add.
      follow(site);
      site.engine.release();
      edt(() -> null);
      site.engine.release();
      assertEquals(Optional.empty(), saving.get(10, TimeUnit.SECONDS));

      var answers = hold(site);
      follow(site);
      awaitState(() -> !answers.isEmpty(), "the reading");
      release(answers);

      edt(() -> {
        assertSame(editor, grid(site), "the grid is not read again");
        assertNull(editor.outsideChange());
        assertEquals("Saved", header(site));
        return null;
      });
      assertEquals("Saved data/kits/wall.aekit.", site.status());
    }
  }

  @Test
  void ofTwoChangesInQuickSuccessionTheLaterStandsThoughTheEarlierReadingAnswersLast()
      throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      var answers = hold(site);

      write(site, OTHER);
      follow(site);
      awaitState(() -> answers.size() == 1, "the first reading");
      write(site, THIRD);
      follow(site);
      awaitState(() -> answers.size() == 2, "the second reading");
      edt(() -> {
        answers.removeLast().run();
        answers.removeLast().run();
        return null;
      });

      awaitState(() -> replaced(site, old), "the grid of the later text");
      edt(() -> {
        assertEquals(THIRD, grid(site).text());
        return null;
      });
    }
  }

  @Test
  void aChangeWhileTheEngineReadsTheKitIsReadToo() throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      edt(() -> {
        old.sections().setSelectedIndex(1);
        return null;
      });
      site.engine.hold();

      write(site, OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 1, "the engine reading the first change");
      write(site, THIRD);
      follow(site);
      awaitState(() -> site.engine.waiting() == 2, "the engine reading the second");
      site.engine.releaseNewestFirst();

      awaitState(() -> !site.view.kitPanes().editors().isEmpty(), "the grid");
      edt(() -> null);
      edt(() -> {
        assertEquals(THIRD, grid(site).text());
        assertEquals("roof", grid(site).sections().getSelectedValue());
        return null;
      });
    }
  }

  @Test
  void aFileDeletedWhileTheEngineReadsItIsSaidOnTheGridThatArrives() throws Exception {
    try (var site = quiet(TEXT)) {
      var old = site.openGrid();
      site.engine.hold();
      write(site, OTHER);
      follow(site);
      awaitState(() -> site.engine.waiting() == 1, "the engine reading the change");

      Files.delete(site.root.resolve(KitSite.KIT));
      follow(site);
      awaitStatus(site, "data/kits/wall.aekit was deleted.");
      site.engine.release();

      awaitState(() -> replaced(site, old), "the grid of what was read");
      edt(() -> {
        assertEquals(GONE, grid(site).outsideChange());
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
          () -> !site.view.kitPanes().editors().isEmpty() && OTHER.equals(grid(site).text()),
          "the grid of the new text");
    }
  }

  @Test
  void aReadingFromBeforeASaveIsNotShownAfterIt() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var answers = hold(site);
      follow(site);
      awaitState(() -> !answers.isEmpty(), "a reading of the file before the save");

      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));
      awaitState(() -> answers.size() == 2, "the reading after the save");
      release(answers);

      edt(() -> {
        assertSame(editor, grid(site));
        assertEquals(site.root.resolve(KitSite.KIT), editor.file());
        assertNull(editor.outsideChange());
        assertFalse(editor.changed());
        assertEquals("Saved", header(site));
        return null;
      });
    }
  }

  @Test
  void aChangeThatLandsAsASaveEndsIsReadWhenItHasEnded() throws Exception {
    try (var site = quiet(TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var written = new AtomicBoolean();
      edt(() -> {
        // Runs as the save records what it wrote, before it has ended.
        editor.onChange(() -> {
          if (!editor.saving() && !editor.changed() && !written.getAndSet(true))
            writeUnchecked(site, OTHER);
        });
        return null;
      });
      site.engine.hold();
      var saving = edt(() -> site.view.kitPanes().save(editor));
      follow(site);
      site.engine.release();
      edt(() -> null);
      site.engine.release();
      assertEquals(Optional.empty(), saving.get(10, TimeUnit.SECONDS));

      awaitState(() -> replaced(site, editor), "the grid of the later text");
      edt(() -> {
        assertEquals(OTHER, grid(site).text());
        return null;
      });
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

  static List<Runnable> hold(KitSite site) throws Exception {
    var answers = new CopyOnWriteArrayList<Runnable>();
    edt(() -> {
      site.view.kitPanes().answerReadsForTest(answers::add);
      return null;
    });
    return answers;
  }

  static void release(List<Runnable> answers) throws Exception {
    edt(() -> {
      var waiting = new ArrayList<>(answers);
      answers.clear();
      waiting.forEach(Runnable::run);
      return null;
    });
  }

  private static void write(KitSite site, String text) throws IOException {
    Files.writeString(site.root.resolve(KitSite.KIT), text);
  }

  private static void writeUnchecked(KitSite site, String text) {
    try {
      write(site, text);
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static void awaitStatus(KitSite site, String text) throws Exception {
    awaitState(
        () -> {
          var label = (JLabel) ExtensionUiFixture.named(site.view, "statusMessage");
          return text.equals(label.getText());
        },
        "the status bar to say " + text);
  }

  private static KitEditor grid(KitSite site) {
    return site.view.kitPanes().editors().getFirst();
  }

  private static boolean replaced(KitSite site, KitEditor old) {
    var editors = site.view.kitPanes().editors();
    return editors.size() == 1 && editors.getFirst() != old;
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
