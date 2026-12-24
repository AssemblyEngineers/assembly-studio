package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JTree;
import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorSearch;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.RestoreApproval;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What keeps a kit's grid, its text and the operations over the site's files from writing over one
/// another, and where the keyboard goes.
class KitGuardsTest {
  private static final String DIGEST = "a".repeat(64);
  private static final Path DATA = Path.of(".ae/libraries/" + DIGEST + "/data");
  private static final Path LOCKED = DATA.resolve("kits/deck.aekit");
  private static final String LOCKED_REASON =
      "This kit is in the locked library fixture.halls, so Studio opens it read-only.";
  private static final String FILES_BUSY =
      "Wait for site and file operations or formatting to finish.";
  private static final String FORMATTING = "Wait for formatting to finish.";

  @TempDir Path temporary;

  @Test
  void aFindingInALockedKitOpensItsTextReadOnlyAndItIsNeverWritten() throws Exception {
    var text = KitSite.TEXT + "! the legend names no paint\n";
    try (var site = locked(text)) {
      var finding = finding(LOCKED, 4);
      site.engine.diagnostics(List.of(finding));
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(() -> LOCKED.equals(current(site)), "the library kit's text");
      edt(() -> {
        assertReadOnly(site, LOCKED_REASON);
        assertEquals(5, site.view.editorPanel().caretLine());
        assertNull(site.view.unavailableReason("edit.find"));
        assertEquals(LOCKED_REASON, site.view.unavailableReason("edit.replace"));
        return null;
      });
      assertEquals(Optional.of(LOCKED_REASON), saveTab(site));
      edt(() -> {
        site.view.run("file.reload");
        return null;
      });
      awaitState(() -> !site.view.editorPanel().isBusy(), "the reload");
      edt(() -> {
        assertReadOnly(site, LOCKED_REASON);
        return null;
      });
      assertEquals(text, Files.readString(site.root.resolve(LOCKED)));
    }
  }

  @Test
  void aLinkToALockedKitOpensReadOnlyAndItsTextOpensReadOnlyBesideIt() throws Exception {
    try (var site = locked(KitSite.TEXT)) {
      Files.createSymbolicLink(site.root.resolve("linked.aekit"), site.root.resolve(LOCKED));
      var linked =
          KitFiles.list(site.root).stream()
              .filter(kit -> kit.file().equals(Path.of("linked.aekit")))
              .findFirst()
              .orElseThrow();
      assertEquals(LOCKED_REASON, linked.readOnly());
      edt(() -> site.view.kitPanes().openKit(Path.of("linked.aekit"), true))
          .get(10, TimeUnit.SECONDS);
      var grid = site.grid();
      edt(() -> {
        assertEquals(LOCKED_REASON, grid.readOnlyReason());
        site.view.editorPanel().open(LOCKED, 1, 1);
        return null;
      });
      awaitState(() -> LOCKED.equals(current(site)), "the text beside the grid");
      edt(() -> {
        assertReadOnly(site, LOCKED_REASON);
        assertSame(grid, site.inPane("kitEditor"), "the grid stays");
        return null;
      });
    }
  }

  @Test
  void aDesignOfALockedLibraryOpensReadOnlyAndItsWriteIsRefused() throws Exception {
    var design = DATA.resolve("designs/hall.ae");
    var reason = "This file is in the locked library fixture.halls, so Studio opens it read-only.";
    try (var site = locked(KitSite.TEXT)) {
      Files.createDirectories(site.root.resolve(design).getParent());
      Files.writeString(site.root.resolve(design), "# a hall\n");
      edt(() -> {
        site.view.editorPanel().open(design);
        return null;
      });
      awaitState(() -> design.equals(current(site)), "the library's design");
      edt(() -> {
        assertReadOnly(site, reason);
        return null;
      });
      var document = StudioDocument.openInSite(site.root, design);
      document.setText("# changed\n");
      var refused = assertThrows(StudioDocument.SiteFileFailure.class, document::save);
      assertEquals(reason, refused.getMessage());
      assertEquals("# a hall\n", Files.readString(site.root.resolve(design)));
    }
  }

  @Test
  void formattingWaitsForPaintingHoldsTheGridAndReadsItAgain() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      assertEquals(
          "Save or discard unsaved changes in all open sites before formatting.",
          reserve(site).refusal());
      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));
      var admitted = reserve(site);
      assertNull(admitted.refusal());
      edt(() -> {
        assertEquals(FORMATTING, site.view.unavailableReason(KitPanes.SAVE));
        editor.moveTo(0, 0);
        editor.chooseFill("");
        editor.paintCell();
        assertFalse(editor.changed(), "a held grid takes no painting");
        return null;
      });
      assertEquals(
          Optional.of(FORMATTING),
          edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));
      var formatted = site.text().replace("left ", "left  ");
      Files.writeString(site.root.resolve(KitSite.KIT), formatted);
      edt(() -> {
        admitted.reservation().reconcileAfterTermination(result -> {});
        return null;
      });
      awaitState(() -> replaced(site, editor), "the grid read again");
      edt(() -> {
        var fresh = site.view.kitPanes().editors().getFirst();
        assertEquals(formatted, fresh.text());
        assertNull(fresh.holdReason());
        assertEquals("The kit has no unsaved changes.", site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void aKitOpenedWhileTheSiteIsFormattedIsHeldUntilItEnds() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var admitted = reserve(site);
      assertNull(admitted.refusal());
      var editor = site.openGrid();
      assertEquals(FORMATTING, edt(editor::holdReason));
      edt(() -> {
        admitted.reservation().reconcileAfterTermination(result -> {});
        return null;
      });
      awaitState(() -> editor.holdReason() == null, "the hold released");
    }
  }

  @Test
  void aRestoreWaitsForPaintingHoldsTheGridAndReadsItAgain() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var plan = new CheckpointStore.Restoration(List.of("data/kits/wall.aekit"), List.of());
      var panel = site.view.editorPanel();
      edt(() -> {
        var approval = new RestoreApproval(panel.openTabs(), plan, Optional.empty());
        assertEquals(
            "Save the painting in data/kits/wall.aekit before restoring.",
            panel.restoreRefusal(approval));
        assertFalse(panel.beginRestore(approval));
        return null;
      });
      edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
      awaitState(() -> !panel.writes().pending(), "the writes to end");
      edt(() -> {
        var approval = new RestoreApproval(panel.openTabs(), plan, Optional.empty());
        assertTrue(panel.beginRestore(approval));
        assertEquals("Wait for the files to be restored.", editor.holdReason());
        return null;
      });
      Files.writeString(site.root.resolve(KitSite.KIT), KitSite.TEXT);
      edt(() -> {
        panel.finishFileReconciliation();
        return null;
      });
      awaitState(() -> replaced(site, editor), "the grid read again");
      edt(() -> {
        var fresh = site.view.kitPanes().editors().getFirst();
        assertEquals(KitSite.TEXT, fresh.text());
        assertNull(fresh.holdReason());
        return null;
      });
    }
  }

  @Test
  void undoingKeptChangesHoldsAKitAndRedoingThemWaitsForPainting() throws Exception {
    var changed = KitSite.TEXT.replace("|s.|", "|sw|");
    var directory = Files.createDirectories(temporary.resolve("kept-site"));
    FakeKitEngine.writeSite(directory, KitSite.TEXT);
    Files.writeString(
        directory.resolve("decks.ae"), "span deck {\n  kit = \"kits/wall.aekit\"\n}\n");
    try (var site = KitSite.on(temporary, directory)) {
      var review = proposals(site.view.proposals());
      awaitState(() -> review.agentTurnUnavailableReason() == null, "agent checkpoint controls");
      var turn = edt(review.controller()::prepareAgentTurn).get(10, TimeUnit.SECONDS);
      Files.writeString(site.root.resolve(KitSite.KIT), changed);
      // Review opens for a turn that changed a design.
      Files.writeString(
          site.root.resolve("decks.ae"),
          "# wider\n" + Files.readString(site.root.resolve("decks.ae")));
      edt(() -> review.controller().finishAgentTurn(turn, () -> true)).get(10, TimeUnit.SECONDS);
      awaitState(() -> site.view.unavailableReason("proposal.accept") == null, "Keep changes");
      edt(() -> {
        site.view.run("proposal.accept");
        return null;
      });
      awaitState(() -> !review.isOpen() && !review.busy(), "the kept changes");
      var clean = site.openGrid();
      var held = new CompletableFuture<String>();
      var undone =
          edt(() -> {
            var undo = site.view.undoDesignEdit();
            held.complete(clean.holdReason());
            return undo;
          });
      assertEquals("Wait for the files to be restored.", held.get(10, TimeUnit.SECONDS));
      assertEquals(Optional.empty(), undone.get(10, TimeUnit.SECONDS));
      awaitState(() -> replaced(site, clean), "the grid read again");
      var editor = edt(() -> site.view.kitPanes().editors().getFirst());
      assertEquals(KitSite.TEXT, edt(editor::text));
      edt(() -> {
        assertNull(editor.holdReason());
        editor.chooseFill("wood");
        editor.moveTo(0, 0);
        editor.paintCell();
        return null;
      });
      awaitState(() -> !site.view.editorPanel().isBusy(), "the undo to end");

      var refusal = edt(site.view::redoDesignEdit).get(10, TimeUnit.SECONDS);

      assertEquals(
          Optional.of(
              "Studio can’t redo Keep agent changes because data/kits/wall.aekit has changed."
                  + " Your changes are kept."),
          refusal);
      assertEquals(KitSite.TEXT, site.text());
      assertTrue(edt(editor::changed));
      edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void theSearchBarReplacesNothingInALibraryText() throws Exception {
    try (var site = locked(KitSite.TEXT)) {
      edt(() -> {
        site.view.editorPanel().open(LOCKED, 1, 1);
        return null;
      });
      awaitState(() -> LOCKED.equals(current(site)), "the library kit's text");
      edt(() -> {
        site.view.run("edit.find");
        var search = (EditorSearch) ExtensionUiFixture.named(site.view, "editorSearch");
        search.setQuery("stone");
        search.setReplacement("glass");
        assertFalse(search.replaceCurrent());
        assertEquals(0, search.replaceAll());
        assertEquals(KitSite.TEXT, site.view.editorPanel().currentText());
        return null;
      });
    }
  }

  @Test
  void aGridIsKeptWhenItsTextCannotOpen() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        site.view.editorPanel().setFileOperationBusy(true);
        ((JButton) site.inPane("kitOpenAsText")).doClick();
        return null;
      });
      assertEquals(
          "Studio didn’t open data/kits/wall.aekit as text. Wait for the current file operation.",
          site.status());
      edt(() -> {
        site.view.editorPanel().setFileOperationBusy(false);
        assertSame(editor, site.inPane("kitEditor"));
        assertNull(editor.holdReason());
        assertNotEquals(KitSite.KIT, current(site));
        return null;
      });
      KitSite.paint(editor);
      assertTrue(edt(editor::changed));
    }
  }

  @Test
  void aPaneOfFindingsIsKeptWhenItsTextCannotOpen() throws Exception {
    var text = KitSite.TEXT + "! the legend names no paint\n";
    try (var site = KitSite.open(temporary, text)) {
      site.openKit();
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");
      edt(() -> {
        site.view.editorPanel().setFileOperationBusy(true);
        ((JButton) site.inPane("kitOpenAsText")).doClick();
        site.view.editorPanel().setFileOperationBusy(false);
        return null;
      });
      edt(() -> null);
      assertEquals(List.of("Kit wall.aekit"), site.panes());
    }
  }

  @Test
  void aGridIsKeptWhenAFindingCannotOpenItsText() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.findsFault("the legend names no paint");
      var finding = finding(KitSite.KIT, 4);
      site.engine.diagnostics(List.of(finding));
      site.engine.hold();
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(() -> site.engine.waiting() == 1, "the finding's read");
      edt(() -> {
        site.view.editorPanel().setFileOperationBusy(true);
        return null;
      });
      site.engine.release();
      edt(() -> null);
      edt(() -> {
        site.view.editorPanel().setFileOperationBusy(false);
        assertSame(editor, site.inPane("kitEditor"));
        assertFalse(editor.closed());
        assertNull(editor.holdReason());
        return null;
      });
      KitSite.paint(editor);
      assertTrue(edt(editor::changed));
    }
  }

  @Test
  void aGridTakesNoPaintingWhileItsTextOpens() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      edt(() -> {
        ((JButton) site.inPane("kitOpenAsText")).doClick();
        editor.chooseFill("wood");
        editor.moveTo(1, 0);
        editor.paintCell();
        assertFalse(editor.changed());
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(current(site)), "the text tab");
      awaitState(() -> site.view.kitPanes().editors().isEmpty(), "the grid given up");
      assertEquals(List.of(), site.panes());
    }
  }

  @Test
  void openAsTextWaitsForASaveThatIsRunning() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.hold();
      var saving =
          edt(() -> {
            var save = site.view.kitPanes().save(editor);
            assertFalse(editor.changed());
            assertTrue(editor.saving());
            ((JButton) site.inPane("kitOpenAsText")).doClick();
            return save;
          });
      assertEquals(
          "Save data/kits/wall.aekit before opening it as text, so the painted cells aren’t lost.",
          site.status());
      site.engine.release();
      edt(() -> null);
      site.engine.release();
      saving.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void aRestoreOfTabsSkipsAKitThatIsOnItsGridAndGoesOn() throws Exception {
    try (var focus = new Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.writeString(site.root.resolve("notes.txt"), "x\n");
      Files.writeString(site.root.resolve("other.ae"), "");
      var editor = site.openGrid();
      focus.granted.clear();
      var done = new CompletableFuture<Void>();
      var saved =
          List.of("site.ae", "data/kits/wall.aekit", "notes.txt", "other.ae").stream()
              .map(file -> new SiteState.OpenTab(file, 1, 1))
              .toList();
      edt(() -> {
        site.view
            .editorPanel()
            .restore(new SiteState.Tabs(saved, "other.ae"), () -> done.complete(null));
        return null;
      });
      done.get(10, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals(
            List.of("site.ae", "notes.txt", "other.ae"),
            site.view.editorPanel().openTabs().stream()
                .map(tab -> tab.editor.file().toString())
                .toList());
        assertEquals(Path.of("other.ae"), current(site));
        assertFalse(focus.granted.contains(editor.grid()), "a restore takes no keyboard");
        return null;
      });
      assertFalse(site.status().contains("open on the grid"));
    }
  }

  @Test
  void aKitOpenedForTheFirstTimeGivesItsGridTheKeyboard() throws Exception {
    try (var focus = new Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      assertTrue(focus.granted.contains(edt(editor::grid)));
    }
  }

  @Test
  void aPressElsewhereWhileTheKitIsReadKeepsTheKeyboardThere() throws Exception {
    try (var focus = new Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = openAndPress(site, () -> site.view);
      assertFalse(focus.granted.contains(edt(editor::grid)));
    }
  }

  @Test
  void aPressInTheKitsPaneWhileItIsReadStillGivesTheGridTheKeyboard() throws Exception {
    try (var focus = new Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = openAndPress(site, () -> site.inPane("kitView"));
      assertTrue(focus.granted.contains(edt(editor::grid)));
    }
  }

  @Test
  void aKitReloadedFromDiskGivesItsNewGridTheKeyboard() throws Exception {
    try (var focus = new Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var old = site.openGrid();
      KitSite.paint(old);
      Files.writeString(site.root.resolve(KitSite.KIT), KitSite.TEXT.replace("|s.|", "|.w|"));
      edt(
              () -> {
                site.standIns.saveConflict.set(path -> KitEditor.RELOAD);
                return site.view.kitPanes().save(old);
              })
          .get(10, TimeUnit.SECONDS);
      awaitState(() -> replaced(site, old), "the grid read again");
      var fresh = site.grid();
      assertTrue(focus.granted.contains(edt(fresh::grid)));
    }
  }

  @Test
  void aKitShownFromTheTreeLeavesTheKeyboardInTheTree() throws Exception {
    try (var focus = new Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      awaitState(() -> selectKit(tree(site.view)), "the kit's row in the Site tree");
      var editor = site.grid();
      assertFalse(focus.granted.contains(edt(editor::grid)));
    }
  }

  @Test
  void aFindingReplacesAGridThatHoldsOlderText() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var old = site.openGrid();
      Files.writeString(site.root.resolve(KitSite.KIT), KitSite.TEXT.replace("|s.|", "|.w|"));
      var finding = finding(KitSite.KIT, 4);
      site.engine.diagnostics(List.of(finding));
      edt(() -> {
        site.view.goTo(finding);
        return null;
      });
      awaitState(() -> replaced(site, old), "the grid of the newer text");
      edt(() -> {
        var fresh = site.view.kitPanes().editors().getFirst();
        assertNotSame(old, fresh);
        assertEquals("wood", fresh.kit().sections().getFirst().cell(1, 0));
        return null;
      });
    }
  }

  @Test
  void aKitFindingGivesWayToALaterOne() throws Exception {
    var other = Path.of("data/kits/other.aekit");
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.writeString(site.root.resolve(other), KitSite.TEXT + "! the legend names no paint\n");
      var first = finding(KitSite.KIT, 1);
      var later = finding(other, 4);
      site.engine.diagnostics(List.of(first, later));
      site.engine.hold();
      edt(() -> {
        site.view.goTo(first);
        return null;
      });
      awaitState(() -> site.engine.waiting() == 1, "the first finding's read");
      edt(() -> {
        site.view.goTo(later);
        return null;
      });
      awaitState(() -> site.engine.waiting() == 2, "the later finding's read");
      site.engine.release();
      awaitState(() -> other.equals(current(site)), "the later finding's text");
      assertEquals(List.of(), site.panes());
    }
  }

  @Test
  void aReadAnsweredAfterTheEngineStopsIsNotShown() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      site.engine.hold();
      site.openKit();
      awaitState(() -> site.engine.waiting() == 1, "the read");
      site.engine.state(LanguageServer.State.STOPPED);
      edt(() -> null);
      site.engine.release();
      edt(() -> null);
      edt(() -> {
        assertNull(site.inPane("kitEditor"));
        assertNotNull(site.inPane("kitState"));
        return null;
      });
    }
  }

  @Test
  void aReplacedPaneStopsListeningToTheEngine() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      site.engine.state(LanguageServer.State.UNAVAILABLE);
      int before = edt(site.engine::listening);
      site.openKit();
      assertEquals(before + 1, edt(site.engine::listening));
      site.openKit();
      assertEquals(before + 1, edt(site.engine::listening));
    }
  }

  @Test
  void closingTheSiteClosesItsKits() throws Exception {
    var site = KitSite.open(temporary, KitSite.TEXT);
    KitEditor editor;
    try (site) {
      editor = site.openGrid();
    }
    assertTrue(edt(editor::closed));
  }

  private KitSite locked(String kit) throws Exception {
    var directory = Files.createDirectories(temporary.resolve("locked-site"));
    Files.createDirectories(directory.resolve(LOCKED).getParent());
    Files.writeString(directory.resolve(LOCKED), kit);
    Files.writeString(
        directory.resolve("ae.lock"),
        "{\"libraries\":{\"fixture.halls\":\"sha256:" + DIGEST + "\"}}");
    return KitSite.on(temporary, directory);
  }

  private static LanguageServer.Diagnostic finding(Path file, int line) {
    return new LanguageServer.Diagnostic(
        file.toString(), line, 0, 1, 2, "AE9999", "", "", "A finding.");
  }

  private static Path current(KitSite site) {
    return site.view.editorPanel().currentFile();
  }

  private static boolean replaced(KitSite site, KitEditor old) {
    var editors = site.view.kitPanes().editors();
    return editors.size() == 1 && editors.getFirst() != old;
  }

  private static void assertReadOnly(KitSite site, String reason) {
    var tab = site.view.editorPanel().current();
    assertFalse(tab.editor.area().isEditable());
    assertEquals(reason, tab.readOnlyReason());
    assertEquals(
        reason, ((JTextComponent) ExtensionUiFixture.named(tab, "editorReadOnly")).getText());
    assertEquals(reason, site.view.unavailableReason("file.save"));
  }

  /// Saves the selected tab by the editor's own route, and answers with why it did not.
  private static Optional<String> saveTab(KitSite site) throws Exception {
    var outcome = new CompletableFuture<EditorPanel.SaveOutcome>();
    edt(() -> {
      site.view.editorPanel().saveCurrent(outcome::complete);
      return null;
    });
    var saved = outcome.get(10, TimeUnit.SECONDS);
    return Optional.ofNullable(saved.error()).map(Exception::getMessage);
  }

  /// Asks to format the site, and asks again while Studio still works on the files, as it does for
  /// a moment after a site opens.
  private static FormatSession.Admission reserve(KitSite site) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (true) {
      var admission = new CompletableFuture<FormatSession.Admission>();
      edt(() -> {
        site.view.formatSession().reserve(site.root, admission::complete);
        return null;
      });
      var answer = admission.get(10, TimeUnit.SECONDS);
      if (!FILES_BUSY.equals(answer.refusal()) || System.nanoTime() > deadline) return answer;
      Thread.sleep(10);
    }
  }

  /// Opens the kit, presses the mouse on `target` while its read is out, then lets it answer.
  private static KitEditor openAndPress(KitSite site, java.util.function.Supplier<Component> target)
      throws Exception {
    site.engine.hold();
    site.openKit();
    awaitState(() -> site.engine.waiting() == 1, "the read");
    edt(() -> {
      var component = target.get();
      component.dispatchEvent(
          new MouseEvent(
              component,
              MouseEvent.MOUSE_PRESSED,
              System.currentTimeMillis(),
              0,
              1,
              1,
              1,
              false,
              MouseEvent.BUTTON1));
      return null;
    });
    site.engine.release();
    return site.grid();
  }

  private static boolean selectKit(JTree tree) {
    for (int row = 0; row < tree.getRowCount(); row++) {
      var node = (DefaultMutableTreeNode) tree.getPathForRow(row).getLastPathComponent();
      if (node.getUserObject() instanceof SiteTree.Item item && KitSite.KIT.equals(item.file())) {
        tree.setSelectionRow(row);
        return true;
      }
      tree.expandRow(row);
    }
    return false;
  }

  private static JTree tree(Component component) {
    if (component instanceof JTree tree
        && "Site tree".equals(tree.getAccessibleContext().getAccessibleName())) return tree;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = tree(child);
        if (found != null) return found;
      }
    return null;
  }

  /// Grants focus itself, as a window would, and keeps what was asked for.
  static final class Focus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    final List<Component> granted = new CopyOnWriteArrayList<>();
    private final KeyboardFocusManager prior =
        KeyboardFocusManager.getCurrentKeyboardFocusManager();

    Focus() {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(this);
    }

    @Override
    public void grant(Component target) {
      granted.add(target);
      setGlobalFocusOwner(target);
    }

    @Override
    public void close() {
      setGlobalFocusOwner(null);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(prior);
    }
  }
}
