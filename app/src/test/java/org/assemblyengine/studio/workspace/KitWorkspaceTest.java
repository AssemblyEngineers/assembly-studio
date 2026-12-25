package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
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
import java.awt.event.FocusEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The host side of the grid editor: Studio opens a `.aekit` file through the engine, in its own
/// pane, and Save kit writes it as a local document from the palette.
class KitWorkspaceTest {
  @TempDir Path temporary;

  @Test
  void theOrbitActionsTurnThePreviewOfAnOpenKitAndCloseWithIt() throws Exception {
    KitEditor editor;
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      assertEquals(KitPanes.NO_PREVIEW, edt(() -> site.view.unavailableReason("kit.orbit-left")));
      editor = site.openGrid();
      var opened = editor;
      edt(() -> {
        assertInstanceOf(KitPreviewCanvas.class, opened.preview());
        for (var id : KitPreviewCanvas.ORBIT_ACTIONS) {
          assertNull(site.view.unavailableReason(id), id);
          var before = KitPreviewFixtures.view(opened.preview());
          site.view.run(id);
          assertNotEquals(before, KitPreviewFixtures.view(opened.preview()), id);
        }
        // A preview under something hidden is not turned.
        var above = opened.preview().getParent();
        above.setVisible(false);
        var before = KitPreviewFixtures.view(opened.preview());
        for (var id : KitPreviewCanvas.ORBIT_ACTIONS) {
          assertEquals(KitPanes.HIDDEN_PREVIEW, site.view.unavailableReason(id), id);
          site.view.run(id);
        }
        assertEquals(before, KitPreviewFixtures.view(opened.preview()));
        above.setVisible(true);
        return null;
      });
    }
    var closed = editor;
    assertTrue(edt(closed::closed));
    assertTrue(edt(() -> ((KitPreviewCanvas) closed.preview()).designMeshes().isEmpty()));
  }

  @Test
  void theKitWhosePreviewHasFocusIsTheOneSaveKitMeansAndTheOneShownOrbits() throws Exception {
    var directory = Files.createDirectories(temporary.resolve("kit-site"));
    FakeKitEngine.writeSite(directory, KitSite.TEXT);
    Files.writeString(directory.resolve("data/kits/other.aekit"), KitSite.TEXT);
    try (var site = KitSite.on(temporary, directory)) {
      var first = site.openGrid();
      edt(() -> site.view.kitPanes().openKit(Path.of("data/kits/other.aekit"), true))
          .get(10, TimeUnit.SECONDS);
      awaitState(() -> site.view.kitPanes().editors().size() == 2, "the other kit's grid");
      var second = edt(() -> site.view.kitPanes().editors().getLast());
      KitSite.paint(second);
      edt(() -> {
        assertNull(site.view.unavailableReason(KitPanes.SAVE));
        // The other kit's tab is in front, so it is its preview that turns.
        var hidden = KitPreviewFixtures.view(first.preview());
        var shown = KitPreviewFixtures.view(second.preview());
        site.view.run("kit.orbit-left");
        assertEquals(hidden, KitPreviewFixtures.view(first.preview()));
        assertNotEquals(shown, KitPreviewFixtures.view(second.preview()));
        for (var listener : first.preview().getFocusListeners())
          listener.focusGained(new FocusEvent(first.preview(), FocusEvent.FOCUS_GAINED));
        assertEquals("The kit has no unsaved changes.", site.view.unavailableReason(KitPanes.SAVE));
        // It is now the one last used, and still behind the other's tab, which turns instead.
        var behind = KitPreviewFixtures.view(first.preview());
        var front = KitPreviewFixtures.view(second.preview());
        assertNull(site.view.unavailableReason("kit.orbit-left"));
        site.view.run("kit.orbit-left");
        assertEquals(behind, KitPreviewFixtures.view(first.preview()));
        assertNotEquals(front, KitPreviewFixtures.view(second.preview()));
        return null;
      });
    }
  }

  @Test
  void thePreviewCompletesItsBlocksFromTheSitesBlockList() throws Exception {
    var digest = "1".repeat(64);
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        site.engine.chooses(digest);
        return null;
      });
      var editor = site.openGrid();
      var list = site.root.resolve(".ae/registry").resolve(digest + ".json");
      assertEquals(list, edt(() -> KitPreviewFixtures.bay(editor.preview()).blockList()));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPendingOpenMountsNothingOnceTheSiteHasClosed(boolean searching) throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var pending =
          edt(() -> {
            var panes = site.view.kitPanes();
            var dispatched = searching ? panes.chooseKit() : panes.openKit(KitSite.KIT, true);
            site.view.dispose();
            return dispatched;
          });
      pending.get(10, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(site.view.kitPanes().editors().isEmpty());
        return null;
      });
      assertEquals(List.of(), site.panes());
    }
  }

  @Test
  void theHeaderNamesTheCellAndSaysSavedOnlyAfterASave() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        var status = (JLabel) site.inPane("kitStatus");
        var cursor = (JLabel) site.inPane("kitCursor");
        assertEquals("", status.getText(), "a file just opened has nothing to report");
        assertEquals("Column 1, row 1: stone", cursor.getText());
        editor.moveTo(1, 0);
        assertEquals("Column 2, row 1: Empty", cursor.getText());
        var help = (JComponent) site.inPane("kitHelp");
        assertTrue(
            help.getAccessibleContext().getAccessibleName().contains("0 chooses Empty"),
            "the help says how to choose the empty cell");
        assertEquals(
            site.inPane("kitPalette").getAlignmentX(),
            help.getAlignmentX(),
            "the help lines up with the palette");
        return null;
      });
      KitSite.paint(editor);
      site.painted();
      edt(() -> {
        assertEquals("Not saved", ((JLabel) site.inPane("kitStatus")).getText());
        return null;
      });
      var saved = edt(() -> site.view.kitPanes().save(editor));
      assertEquals(Optional.empty(), saved.get(10, TimeUnit.SECONDS));
      awaitState(
          () -> "Saved".equals(((JLabel) site.inPane("kitStatus")).getText()),
          "the header's Saved");
    }
  }

  @Test
  void theSectionListChangesWhichSectionIsPaintedAndNothingSavesUntilAsked() throws Exception {
    var kit = KitSite.TEXT + "[post]\nleft |ss| right\n";
    try (var site = KitSite.open(temporary, kit)) {
      var editor = site.openGrid();
      edt(() -> {
        editor.sections().setSelectedIndex(1);
        editor.chooseFill("");
        editor.moveTo(1, 0);
        editor.paintCell();
        assertEquals("", editor.kit().sections().get(1).cell(1, 0));
        return null;
      });
      site.painted();
      assertEquals(kit.replace("|ss|", "|s.|"), site.tabText());
      assertEquals(kit, site.text(), "painting alone never writes the file");
    }
  }

  @Test
  void saveWithTheKeysOnAKitsGridSavesTheKit() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(editor::grid);
        assertEquals("meta S", Actions.get("file.save").mac());
        assertNull(site.view.unavailableReason("file.save"), "Save is offered for the kit");
        // What Command+S runs.
        site.view.run("file.save");
        return null;
      });
      awaitState(() -> !editor.changed() && !editor.saving(), "the kit to save");
      assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), site.text());
    }
  }

  @Test
  void closingTheSiteAsksAboutUnsavedPaintAndSavesItFirst() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      var asked = new AtomicInteger();
      var closed = new CompletableFuture<Boolean>();
      edt(() -> {
        site.standIns.closeSite.set(() -> {
          asked.incrementAndGet();
          return 0;
        });
        site.view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
        return null;
      });

      assertTrue(closed.get(10, TimeUnit.SECONDS), "the site closes");
      assertEquals(1, asked.get(), "the builder is asked about the kit");
      assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), site.text());
    }
  }

  @Test
  void openKitOpensTheSitesKitWithNoExtensionAndSaveKitWritesIt() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        assertFalse(site.view.siteActions().has(KitPanes.SAVE), "nothing to save before a kit");
        site.view.run("file.open-kit");
        return null;
      });
      var editor = site.grid();
      KitSite.paint(editor);
      edt(() -> {
        assertEquals("data/kits/wall.aekit", editor.shownPath());
        assertNull(site.view.unavailableReason(KitPanes.SAVE));
        site.view.run(KitPanes.SAVE);
        return null;
      });
      awaitState(() -> !editor.changed() && !editor.saving(), "the kit to save");
      assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), site.text());
      assertEquals(List.of(site.text()), site.engine.saves());
      assertEquals("Saved data/kits/wall.aekit.", site.status());
      edt(() -> {
        site.view.editorPanel().removeTab(site.tab());
        assertFalse(site.view.siteActions().has(KitPanes.SAVE), "and none after it closes");
        return null;
      });
    }
  }

  @Test
  void aKitWithAFindingShowsItInPlaceOfAGridAndOpensAsTextThere() throws Exception {
    var kit = KitSite.TEXT + "! the legend names no paint\n";
    try (var site = KitSite.open(temporary, kit)) {
      site.openKit();
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");
      edt(() -> {
        assertTrue(site.view.kitPanes().editors().isEmpty(), "no grid is offered");
        assertNull(site.inPane("kitGrid"));
        assertEquals(
            "the legend names no paint", ((JTextComponent) site.inPane("kitFinding")).getText());
        assertEquals(
            "This kit has 1 finding, so it has no grid to paint.",
            ((JLabel) site.inPane("kitFindingsSummary")).getText());
        ((JButton) site.inPane("kitOpenAsText")).doClick();
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      assertEquals(List.of("Kit wall.aekit"), site.panes(), "the pane stays as a view");
    }
  }

  @Test
  void aKitWaitsForTheEngineAndIsReadWhenItIsReady() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      site.engine.state(LanguageServer.State.UNAVAILABLE);
      site.openKit();
      edt(() -> {
        assertNotNull(site.inPane("kitState"));
        assertTrue(says(site.inPane("kitState"), "The engine isn’t running"));
        assertNotNull(site.inPane("kitOpenAsText"));
        assertTrue(site.view.kitPanes().editors().isEmpty());
        return null;
      });
      site.engine.state(LanguageServer.State.READY);
      assertEquals("data/kits/wall.aekit", site.grid().shownPath());
    }
  }

  @Test
  void unsavedPaintingStaysThroughAnEngineRestartAndSavesWithoutOne() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      site.engine.state(LanguageServer.State.STOPPED);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"), "the grid still shows while stopped");
        return null;
      });
      site.engine.state(LanguageServer.State.READY);
      edt(() -> {
        assertSame(editor, site.inPane("kitEditor"), "and it is the same grid afterwards");
        assertEquals(List.of(editor), site.view.kitPanes().editors());
        assertEquals("wood", editor.kit().sections().getFirst().cell(1, 0));
        assertTrue(editor.changed());
        return null;
      });
      site.engine.state(LanguageServer.State.STOPPED);
      var saved = edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      assertEquals(Optional.empty(), saved);
      assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), site.text());
    }
  }

  @Test
  void aStrokeWithoutAnEngineIsRefusedAndTheNextAfterItIsGivenItsLetter() throws Exception {
    var kit = "stone=s lamp\n[wall]\nleft |s.| right\n";
    try (var site = KitSite.open(temporary, kit)) {
      var editor = site.openGrid();
      awaitState(
          () -> paintRow(editor).equals("lamp, role, new letter a if painted, key 2"),
          "the letter the lamp would get");
      site.engine.state(LanguageServer.State.STOPPED);
      edt(() -> {
        editor.chooseFill("lamp");
        editor.moveTo(1, 0);
        editor.paintCell();
        assertEquals("", editor.kit().sections().getFirst().cell(1, 0), "nothing painted");
        assertFalse(editor.changed());
        return null;
      });
      site.engine.state(LanguageServer.State.READY);
      edt(() -> {
        editor.paintCell();
        return null;
      });
      site.painted();
      awaitState(() -> paintRow(editor).equals("lamp, role, letter a, key 2"), "its letter");
      var saved = edt(() -> site.view.kitPanes().save(editor));
      assertEquals(Optional.empty(), saved.get(10, TimeUnit.SECONDS));
      assertNotEquals(KitSite.KIT, edt(() -> site.view.editorPanel().currentFile()));
    }
  }

  @Test
  void aStrokeThatAlsoWritesALetterIsOneStepAndLeavesTheCaretOnItsCell() throws Exception {
    var kit = "stone=s lamp\n[wall]\nleft |s.| right\n";
    try (var site = KitSite.open(temporary, kit)) {
      var editor = site.openGrid();
      var painted = "stone=s lamp lamp=a\n[wall]\nleft |sa| right\n";
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      edt(() -> {
        site.tab().editor.area().setCaretPosition(kit.indexOf("|s.") + 2);
        editor.chooseFill("lamp");
        editor.moveTo(1, 0);
        editor.paintCell();
        return null;
      });
      site.painted();
      edt(() -> {
        var area = site.tab().editor.area();
        assertEquals(painted, area.getText());
        // The letter written above the row moves the cell the caret was on.
        assertEquals(painted.indexOf("|sa") + 2, area.getCaretPosition());
        area.undoLastAction();
        assertEquals(kit, area.getText());
        return null;
      });
    }
  }

  @Test
  void theFirstStrokeIsUndoneBeforeItsAnswerThroughTheTextsUndo() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        assertTrue(site.view.editorPanel().textCommands().undo(), "no step is in the text yet");
        site.engine.release();
        return null;
      });
      site.painted();
      edt(() -> {
        assertEquals(KitSite.TEXT, site.tab().editor.area().getText());
        return null;
      });
    }
  }

  @Test
  void closingAKitsTabWaitsForAStrokeAndStaysWhenItIsRefused() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      site.engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        // Asking now would open a dialog, which fails here.
        site.view.run("file.close-tab");
        assertNotNull(site.tab());
        site.engine.release();
        return null;
      });
      site.painted();
      edt(() -> {
        assertNotNull(site.tab(), "the tab stays");
        return null;
      });
    }
  }

  @Test
  void closingAPaintedKitsTabAsksFirstAndSaveWritesIt() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      KitSite.paint(editor);
      site.painted();
      var asked = new ArrayList<String>();
      var save = new AtomicBoolean();
      site.standIns.fileDialog.set((title, dialog) -> {
        asked.add(title);
        if (save.get()) ((JButton) ExtensionUiFixture.named(dialog, "messageOption1")).doClick();
      });
      edt(() -> {
        site.view.run("file.close-tab");
        assertNotNull(site.tab(), "an unanswered question keeps the tab");
        save.set(true);
        site.view.run("file.close-tab");
        return null;
      });

      awaitState(() -> site.tab() == null, "the saved tab to close");
      assertEquals(List.of("Close tab", "Close tab"), asked);
      assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), site.text());
      assertEquals(List.of(), site.panes());
    }
  }

  @Test
  void closingTheSiteAsksOnceTheStrokeOnItsWayIsInTheText() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      var asked = new AtomicInteger();
      site.standIns.closeSite.set(() -> {
        asked.incrementAndGet();
        return JOptionPane.CLOSED_OPTION;
      });
      var closed = new CompletableFuture<Boolean>();
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        site.view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
        assertEquals(0, asked.get(), "the question waits for the painted cell");
        site.engine.release();
        return null;
      });

      assertFalse(closed.get(10, TimeUnit.SECONDS), "the site stays open");
      assertEquals(1, asked.get());
    }
  }

  /// What the second row of the palette says of its paint.
  private static String paintRow(KitEditor editor) {
    var list = editor.palette();
    return list.getCellRenderer()
        .getListCellRendererComponent(list, list.getModel().getElementAt(1), 1, false, false)
        .getAccessibleContext()
        .getAccessibleName();
  }

  @Test
  void aLockedLibrarysKitIsListedAfterTheSitesOwnAndOpensReadOnly() throws Exception {
    var digest = "a".repeat(64);
    var directory = Files.createDirectories(temporary.resolve("locked-site"));
    var data = directory.resolve(".ae/libraries/" + digest + "/data/kits");
    Files.createDirectories(data);
    Files.writeString(data.resolve("deck.aekit"), KitSite.TEXT);
    Files.writeString(
        directory.resolve("ae.lock"),
        "{\"libraries\":{\"fixture.halls\":\"sha256:" + digest + "\"}}");
    Files.writeString(directory.resolve("zeta.aekit"), KitSite.TEXT);
    var locked = Path.of(".ae/libraries/" + digest + "/data/kits/deck.aekit");
    var listed = KitFiles.list(directory.toRealPath());
    assertEquals(
        List.of("zeta.aekit", "fixture.halls:kits/deck.aekit"),
        listed.stream().map(KitFiles.Entry::shownPath).toList());
    assertNull(listed.getFirst().readOnly());
    var reason = "This kit is in the locked library fixture.halls, so Studio opens it read-only.";
    assertEquals(reason, listed.getLast().readOnly());

    Files.delete(directory.resolve("zeta.aekit"));
    try (var site = KitSite.on(temporary, directory)) {
      edt(() -> {
        site.view.run("file.open-kit");
        return null;
      });
      var editor = site.grid();
      edt(() -> {
        assertEquals("fixture.halls:kits/deck.aekit", editor.shownPath());
        assertEquals(reason, editor.readOnlyReason());
        assertEquals(reason, site.view.unavailableReason(KitPanes.SAVE));
        editor.chooseFill("wood");
        editor.moveTo(1, 0);
        editor.paintCell();
        assertFalse(editor.changed());
        ((JButton) site.inPane("kitOpenAsText")).doClick();
        return null;
      });
      awaitState(
          () -> locked.equals(site.view.editorPanel().currentFile()), "the library kit's text");
      edt(() -> {
        assertFalse(site.view.editorPanel().current().editor.area().isEditable());
        return null;
      });
      assertEquals(KitSite.TEXT, Files.readString(site.root.resolve(locked)));
    }
  }

  @Test
  void aFindingInAKitThatReadsGoesToItsGrid() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var finding = finding(1);
      site.engine.diagnostics(List.of(finding));
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      site.grid();
      assertNotEquals(KitSite.KIT, edt(() -> site.view.editorPanel().currentFile()));
    }
  }

  @Test
  void aFindingInAKitThatDoesNotReadGoesToItsPlaceInTheText() throws Exception {
    var kit = KitSite.TEXT + "! the legend names no paint\n";
    try (var site = KitSite.open(temporary, kit)) {
      var finding = finding(4);
      site.engine.diagnostics(List.of(finding));
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      assertEquals(List.of(), site.panes());
    }
  }

  @Test
  void aFindingGoesToTheTextWhenTheKitsFindingsAlreadyShowInItsPane() throws Exception {
    var kit = KitSite.TEXT + "! the legend names no paint\n";
    try (var site = KitSite.open(temporary, kit)) {
      site.openKit();
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");
      var finding = finding(4);
      site.engine.diagnostics(List.of(finding));
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      assertEquals(List.of("Kit wall.aekit"), site.panes(), "the pane stays as a view");
    }
  }

  @Test
  void aFindingGoesToTheTextWhenAnOpenGridHoldsAnOlderKit() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      site.openGrid();
      Files.writeString(
          site.root.resolve(KitSite.KIT), KitSite.TEXT + "! the legend names no paint\n");
      // The engine reports on a file it has read, by which time the kit's tab has followed it.
      awaitState(
          () -> site.tab().editor.area().getText().contains("!"), "the tab to follow the file");
      var finding = finding(4);
      site.engine.diagnostics(List.of(finding));
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      assertEquals(List.of("Kit wall.aekit"), site.panes(), "the pane stays as a view");
    }
  }

  @Test
  void aKitChangedOnDiskIsReadAgainWhenTheBuilderChoosesToReload() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var theirs = KitSite.TEXT.replace("|s.|", "|.w|");
      Files.writeString(site.root.resolve(KitSite.KIT), theirs);
      edt(
              () -> {
                site.standIns.saveConflict.set(path -> StandIns.RELOAD);
                return site.view.kitPanes().save(editor);
              })
          .get(10, TimeUnit.SECONDS);
      awaitState(
          () -> "wood".equals(editor.kit().sections().getFirst().cell(1, 0)) && !editor.changed(),
          "the grid of the file's text");
      assertEquals("Reloaded data/kits/wall.aekit.", site.status());
      assertEquals(theirs, site.text());

      edt(() -> {
        site.standIns.saveConflict.set(path -> {
          throw new AssertionError("Reload must use the disk version");
        });
        editor.chooseFill("stone");
        editor.moveTo(1, 0);
        editor.paintCell();
        return null;
      });
      site.painted();
      var resaved = edt(() -> site.view.kitPanes().save(editor));
      assertEquals(Optional.empty(), resaved.get(10, TimeUnit.SECONDS));
      assertEquals(theirs.replace("|.w|", "|.s|"), site.text());
    }
  }

  private static LanguageServer.Diagnostic finding(int line) {
    return new LanguageServer.Diagnostic(
        "data/kits/wall.aekit", line, 0, 1, 2, "AE9999", "", "", "A finding.");
  }

  private static boolean says(Component component, String text) {
    if (component instanceof JLabel label && text.equals(label.getText())) return true;
    if (component instanceof Container container)
      for (var child : container.getComponents()) if (says(child, text)) return true;
    return false;
  }
}
