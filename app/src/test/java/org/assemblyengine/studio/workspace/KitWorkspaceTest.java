package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.FocusEvent;
import java.io.InputStream;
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
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The host side of the grid editor: Studio opens a `.aekit` file through the engine, and a
/// module's kit format offers an open action for a file of another kind. Either kit opens in its
/// own pane, and Save kit writes it as a local document from the palette.
class KitWorkspaceTest {
  private static final String OPEN = "extension.fixture.kits.kit-open";

  @TempDir Path temporary;
  private final StandIns standIns = new StandIns();

  @Test
  void closingAnOlderRegistrationLeavesTheSameFormatOffered() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    copyKit(opened);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    var format = new TestKitFormat();
    try {
      var older =
          ExtensionUiFixture.edt(() -> {
            var handle = extra.kitFormat(format);
            view.siteActions().run(OPEN);
            return handle;
          });
      awaitKit(view);
      var current =
          ExtensionUiFixture.edt(() -> {
            var handle = extra.kitFormat(format);
            assertTrue(
                view.kitPanes().editors().isEmpty(), "replacement retires the previous editor");
            older.close();
            older.close();
            assertTrue(view.siteActions().has(OPEN));
            view.siteActions().run(OPEN);
            return handle;
          });
      awaitKit(view);
      ExtensionUiFixture.edt(() -> {
        current.close();
        current.close();
        assertFalse(view.siteActions().has(OPEN));
        assertTrue(view.kitPanes().editors().isEmpty());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @ParameterizedTest
  @CsvSource({"true, false", "false, false", "true, true", "false, true"})
  void aPendingOpenCannotReachARetiredOffer(boolean searching, boolean disposing) throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var relative = opened.site().root().relativize(copyKit(opened));
    var view = opened.view();
    var reads = new AtomicInteger();
    var format = new ObservedFormat(reads::incrementAndGet);
    var offer =
        ExtensionUiFixture.edt(
            () -> view.kitPanes().offer("fixture.kits", "Kits", () -> Optional.of(format)));
    try {
      var pending =
          ExtensionUiFixture.edt(() -> {
            var dispatched = searching ? offer.choose() : offer.open(relative);
            if (disposing) view.dispose();
            else offer.close();
            return dispatched;
          });
      pending.get(10, TimeUnit.SECONDS);
      assertEquals(0, reads.get());
      assertTrue(ExtensionUiFixture.edt(() -> view.kitPanes().editors().isEmpty()));
      if (!disposing) {
        var reopened =
            ExtensionUiFixture.edt(() -> {
              var replacement =
                  view.kitPanes().offer("fixture.kits", "Kits", () -> Optional.of(format));
              offer.close();
              return replacement.choose();
            });
        reopened.get(10, TimeUnit.SECONDS);
        assertEquals(1, reads.get());
      }
    } finally {
      ExtensionUiFixture.edt(() -> {
        offer.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void aFormatThatReplacesItselfDuringReadCannotMountAnEditor() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    copyKit(opened);
    var view = opened.view();
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    var replaced = new CompletableFuture<Registration>();
    try {
      ExtensionUiFixture.edt(() -> {
        extra.kitFormat(
            new ObservedFormat(() -> replaced.complete(extra.kitFormat(new TestKitFormat()))));
        view.siteActions().run(OPEN);
        return null;
      });
      var current = replaced.get(10, TimeUnit.SECONDS);
      ExtensionUiFixture.edt(() -> {
        assertTrue(view.kitPanes().editors().isEmpty());
        assertTrue(view.siteActions().has(OPEN));
        view.siteActions().run(OPEN);
        return null;
      });
      awaitKit(view);
      ExtensionUiFixture.edt(() -> {
        current.close();
        assertFalse(view.siteActions().has(OPEN));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void removingOneOfferLeavesAnEditorFromAnotherOfferOfTheSameFormat() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var root = opened.site().root();
    var first = copyKit(opened);
    var second = Files.copy(first, first.resolveSibling("brick.testkit"));
    var view = opened.view();
    var format = new TestKitFormat();
    var offers =
        ExtensionUiFixture.edt(() ->
            List.of(
                view.kitPanes().offer("fixture.one", "One", () -> Optional.of(format)),
                view.kitPanes().offer("fixture.two", "Two", () -> Optional.of(format))));
    try {
      ExtensionUiFixture.edt(() -> offers.getFirst().open(root.relativize(first)))
          .get(10, TimeUnit.SECONDS);
      ExtensionUiFixture.edt(() -> offers.getLast().open(root.relativize(second)))
          .get(10, TimeUnit.SECONDS);
      ExtensionUiFixture.edt(() -> {
        assertEquals(2, view.kitPanes().editors().size());
        offers.getFirst().close();
        assertEquals(second, view.kitPanes().editors().getFirst().file());
        assertEquals(1, view.kitPanes().editors().size());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        offers.forEach(KitPanes.Offer::close);
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void aRegistrationMadeDuringTheUnloadPromptWins() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    copyKit(opened);
    var view = opened.view();
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    var latest = new AtomicReference<Registration>();
    var reads = new AtomicInteger();
    try {
      openAndPaint(view, extra);
      ExtensionUiFixture.edt(() -> {
        view.kitPanes()
            .unsavedDecisionForTest(message -> {
              latest.set(extra.kitFormat(new ObservedFormat(reads::incrementAndGet)));
              return 1;
            });
        var superseded =
            extra.kitFormat(
                new ObservedFormat(() -> {
                  throw new AssertionError(
                      "The intermediate registration was superseded during unload");
                }));
        superseded.close();
        assertTrue(view.kitPanes().editors().isEmpty());
        view.siteActions().run(OPEN);
        return null;
      });
      awaitKit(view);
      assertEquals(1, reads.get());
      ExtensionUiFixture.edt(() -> {
        latest.get().close();
        assertFalse(view.siteActions().has(OPEN));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void moduleDisposalDuringTheUnloadPromptRetiresTheEditor(boolean replacing) throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    copyKit(opened);
    var view = opened.view();
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    var writes = new AtomicInteger();
    try {
      openAndPaint(view, extra, new ObservedFormat(() -> {}, writes::incrementAndGet));
      ExtensionUiFixture.edt(() -> {
        view.kitPanes()
            .unsavedDecisionForTest(message -> {
              if (replacing) extra.close();
              else view.extensionPresentation().unmount("fixture.kits");
              return 0;
            });
        if (replacing) extra.kitFormat(new TestKitFormat());
        else extra.close();
        assertTrue(view.kitPanes().editors().isEmpty());
        assertFalse(view.siteActions().has(OPEN));
        assertEquals(0, writes.get());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void aCanceledQuestionAboutADesignFileNamesAPaintedKitOfAnExtension() throws Exception {
    var standIns = new StandIns();
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK, standIns);
    copyKit(opened);
    var view = opened.view();
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      openAndPaint(view, extra);
      var design =
          ExtensionUiFixture.edt(() -> {
            view.stopWatchingSiteForTest();
            standIns.saveConflict.set(path -> KitEditor.KEEP);
            var current = view.editorPanel().current();
            current.editor.area().append("# edited\n");
            return opened.site().root().resolve(current.editor.file());
          });
      Files.writeString(design, "# written by another program\n");

      ExtensionUiFixture.edt(() -> {
        view.run("file.save-all");
        return null;
      });

      var expected =
          "Studio didn’t save "
              + opened.site().root().toRealPath().relativize(design.toRealPath())
              + ", data/kits/stone.testkit.";
      SwingTestSignals.awaitState(
          () ->
              expected.equals(((JLabel) ExtensionUiFixture.named(view, "statusMessage")).getText()),
          "every unsaved file to be named");
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  private record ObservedFormat(Runnable reading, Runnable writing)
      implements Contributions.KitFormat {
    private static final TestKitFormat FORMAT = new TestKitFormat();

    ObservedFormat(Runnable reading) {
      this(reading, () -> {});
    }

    @Override
    public String extension() {
      return FORMAT.extension();
    }

    @Override
    public Contributions.Kit read(String text) {
      reading.run();
      return FORMAT.read(text);
    }

    @Override
    public String write(String original, Contributions.Kit kit) {
      writing.run();
      return FORMAT.write(original, kit);
    }
  }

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

  @Test
  void openKitOpensTheSitesKitWithNoExtensionAndSaveKitWritesIt() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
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
  void anExtensionsFormatForAekitNeitherAddsAnActionNorTakesTheKit() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var reads = new AtomicInteger();
      var format = new AekitFormat(reads);
      var offer =
          edt(() -> site.view.kitPanes().offer("fixture.kits", "Kits", () -> Optional.of(format)));
      assertFalse(edt(() -> site.view.siteActions().has(OPEN)));
      edt(() -> offer.open(KitSite.KIT)).get(10, TimeUnit.SECONDS);
      var editor = site.grid();
      assertEquals(0, reads.get(), "Studio reads its own kits");
      edt(() -> {
        offer.close();
        assertEquals(List.of(editor), site.view.kitPanes().editors(), "the kit stays open");
        return null;
      });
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
                site.standIns.saveConflict.set(path -> KitEditor.RELOAD);
                return site.view.kitPanes().save(editor);
              })
          .get(10, TimeUnit.SECONDS);
      awaitState(
          () -> "wood".equals(editor.kit().sections().getFirst().cell(1, 0)) && !editor.changed(),
          "the grid of the file's text");
      assertEquals("Reloaded data/kits/wall.aekit.", site.status());
      assertEquals(theirs, site.text());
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

  private record AekitFormat(AtomicInteger reads) implements Contributions.KitFormat {
    @Override
    public String extension() {
      return "aekit";
    }

    @Override
    public Contributions.Kit read(String text) {
      reads.incrementAndGet();
      return new TestKitFormat().read(text);
    }

    @Override
    public String write(String original, Contributions.Kit kit) {
      return original;
    }
  }

  private static void awaitKit(WorkspaceView view) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (ExtensionUiFixture.edt(() -> view.kitPanes().editors().isEmpty())) {
      assertTrue(System.nanoTime() < deadline, "the only kit file opens");
      Thread.sleep(20);
    }
  }

  @Test
  void aKitFormatOffersOpenAndSaveThroughTheActionRegistry() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = opened.site().root().resolve("data/kits/stone.testkit");
    Files.createDirectories(kit.getParent());
    try (InputStream in =
        KitWorkspaceTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/extensions/span-site/kits/stone.testkit")) {
      Files.copy(in, kit);
    }
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      ExtensionUiFixture.edt(() -> {
        assertFalse(view.siteActions().has(OPEN));
        extra.kitFormat(new TestKitFormat());
        assertTrue(view.siteActions().has(OPEN), "the format offers Open kit");
        assertFalse(view.siteActions().has(KitPanes.SAVE), "nothing to save before a kit");
        view.siteActions().run(OPEN);
        return null;
      });
      long deadline = System.nanoTime() + 10_000_000_000L;
      while (ExtensionUiFixture.edt(() -> view.kitPanes().editors().isEmpty())) {
        assertTrue(System.nanoTime() < deadline, "the only kit file opens");
        Thread.sleep(20);
      }
      ExtensionUiFixture.edt(() -> {
        var editor = view.kitPanes().editors().getFirst();
        assertEquals(kit.toRealPath(), editor.file().toRealPath());
        assertTrue(view.extensionPanes().panes().stream().anyMatch(p -> p.component() != null));
        assertNotEquals(null, view.siteActions().unavailableReason(KitPanes.SAVE));
        editor.chooseFill("leg");
        editor.moveTo(0, 0);
        editor.paintCell();
        assertNull(view.siteActions().unavailableReason(KitPanes.SAVE));
        view.siteActions().run(KitPanes.SAVE);
        return null;
      });
      while (ExtensionUiFixture.edt(() -> view.kitPanes().editors().getFirst().changed())) {
        assertTrue(System.nanoTime() < deadline, "the kit saves away from the event thread");
        Thread.sleep(20);
      }
      var after = Files.readString(kit);
      assertTrue(after.contains("\nleg . . . . . barrier\n"), after);
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"), after);
      ExtensionUiFixture.edt(() -> {
        extra.close();
        assertFalse(view.siteActions().has(OPEN));
        assertFalse(view.siteActions().has(KitPanes.SAVE));
        assertTrue(view.kitPanes().editors().isEmpty());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void aConflictReloadRetiresTheOldPaneBeforeTheSaveContinues() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK, standIns);
    var view = opened.view();
    var file = copyKit(opened);
    var relative = opened.site().root().relativize(file);
    var format = new TestKitFormat();
    var offer =
        ExtensionUiFixture.edt(
            () -> view.kitPanes().offer("fixture.kits", "Kits", () -> Optional.of(format)));
    try {
      ExtensionUiFixture.edt(() -> offer.open(relative)).get(10, TimeUnit.SECONDS);
      var old = ExtensionUiFixture.edt(() -> view.kitPanes().editors().getFirst());
      var pane =
          ExtensionUiFixture.edt(() ->
              view.extensionPanes().panes().stream()
                  .filter(spec -> SwingUtilities.isDescendingFrom(old, spec.component()))
                  .findFirst()
                  .orElseThrow());
      var theirs =
          Files.readString(file)
                  .replace("\nbarrier . . . . . barrier\n", "\nsurface . . . . . barrier\n")
              + "# disk edit\n";
      Files.writeString(file, theirs);

      var reloaded = ExtensionUiFixture.edt(() -> nextKitMount(view.extensionPanes(), pane.id()));
      var saved =
          ExtensionUiFixture.edt(() -> {
            old.chooseFill("leg");
            old.paintCell();
            standIns.saveConflict.set(path -> {
              assertEquals(relative, path);
              return KitEditor.RELOAD;
            });
            return view.kitPanes()
                .save(old)
                .thenApply(outcome -> {
                  assertTrue(SwingUtilities.isEventDispatchThread());
                  assertFalse(view.kitPanes().editors().contains(old));
                  assertNull(view.extensionPanes().find(pane.id()));
                  assertFalse(view.kitPanes().saving());
                  assertEquals(Optional.of("The kit is closed."), old.save().getNow(null));
                  return outcome;
                });
          });
      assertEquals(
          Optional.of("Reloaded " + old.shownPath() + " from disk."),
          saved.get(10, TimeUnit.SECONDS));
      var replacement = reloaded.get(10, TimeUnit.SECONDS);
      assertEquals(theirs, Files.readString(file));

      var resaved =
          ExtensionUiFixture.edt(() -> {
            var editor = view.kitPanes().editors().getFirst();
            assertNotSame(old, editor);
            assertTrue(SwingUtilities.isDescendingFrom(editor, replacement.component()));
            assertEquals("surface", editor.kit().sections().getFirst().cell(0, 0));
            assertFalse(editor.changed());
            standIns.saveConflict.set(path -> {
              throw new AssertionError("Reload must use the disk version");
            });
            editor.chooseFill("leg");
            editor.paintCell();
            return view.kitPanes().save(editor);
          });
      assertEquals(Optional.empty(), resaved.get(10, TimeUnit.SECONDS));
      assertEquals(
          theirs.replace("\nsurface . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(file));
    } finally {
      ExtensionUiFixture.edt(() -> {
        offer.close();
        view.dispose();
        return null;
      });
    }
  }

  private static CompletableFuture<PaneSpec> nextKitMount(PaneRegistry panes, String id) {
    var mounted = new CompletableFuture<PaneSpec>();
    var unsubscribe =
        panes.subscribe(
            new PaneRegistry.Listener() {
              @Override
              public void added(PaneSpec spec) {
                if (spec.id().equals(id)) mounted.complete(spec);
              }

              @Override
              public void removed(PaneSpec spec) {}
            });
    mounted.thenRun(unsubscribe);
    return mounted;
  }

  @Test
  void unsavedPaintIsAskedAboutWhenTheExtensionTurnsOff() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      openAndPaint(view, extra);
      var asked = new ArrayList<String>();
      ExtensionUiFixture.edt(() -> {
        view.kitPanes()
            .unsavedDecisionForTest(message -> {
              asked.add(message);
              return 0;
            });
        extra.close();
        assertTrue(view.kitPanes().editors().isEmpty(), "the kit closes with its extension");
        return null;
      });
      assertEquals(
          List.of(
              "Save changes to data/kits/stone.testkit? Its extension is turning off, so the kit"
                  + " closes."),
          asked);
      long deadline = System.nanoTime() + 10_000_000_000L;
      while (Files.readString(kit).equals(before)) {
        assertTrue(System.nanoTime() < deadline, "Save writes the painting");
        Thread.sleep(20);
      }
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(kit));
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  /// Only an explicit Save writes the kit: Don't save (1) drops the painting, and so does a dialog
  /// that somehow ends without an answer (-1).
  @ParameterizedTest
  @ValueSource(ints = {1, -1})
  void onlyAnExplicitSaveWritesAKitWhoseExtensionTurnsOff(int answer) throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      openAndPaint(view, extra);
      ExtensionUiFixture.edt(() -> {
        view.kitPanes().unsavedDecisionForTest(message -> answer);
        extra.close();
        assertTrue(view.kitPanes().editors().isEmpty(), "the kit closes with its extension");
        return null;
      });
      // Give a save that should not have started time to land.
      Thread.sleep(500);
      ExtensionUiFixture.edt(() -> null);
      assertEquals(before, Files.readString(kit), "the file is unchanged");
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void theUnloadQuestionOffersOnlySaveAndDontSaveAndEscapeAnswersNeither() throws Exception {
    ExtensionUiFixture.edt(() -> {
      StudioTheme.install(Theme.DARK);
      var answers = new ArrayList<Integer>();
      var dialog = WorkspaceView.unsavedKitChoice("Save changes to k?", answers::add);
      assertFalse(dialog.closeButton().isVisible(), "no Cancel");
      var buttons = new ArrayList<String>();
      collect(dialog, buttons);
      assertEquals(List.of("Don’t save", "Save"), buttons);
      var escape =
          dialog
              .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
              .get(KeyStroke.getKeyStroke("ESCAPE"));
      dialog.getActionMap().get(escape).actionPerformed(null);
      assertFalse(dialog.dismissed(), "Escape keeps the question open");
      assertTrue(answers.isEmpty(), "Escape answers neither");
      assertEquals("Save", dialog.defaultButton().getText(), "Return saves, losing nothing");
      return null;
    });
  }

  private static void collect(Container container, List<String> labels) {
    for (var child : container.getComponents()) {
      if (child instanceof JButton button && button.isVisible()) labels.add(button.getText());
      else if (child instanceof Container inner) collect(inner, labels);
    }
  }

  @Test
  void closingTheSiteAsksAboutUnsavedPaintAndSavesItFirst() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK, standIns);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    var closed = new CompletableFuture<Boolean>();
    var asked = new int[1];
    try {
      openAndPaint(view, extra);
      ExtensionUiFixture.edt(() -> {
        standIns.closeSite.set(() -> {
          asked[0]++;
          return 0;
        });
        view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
        return null;
      });
      assertTrue(closed.get(10, TimeUnit.SECONDS), "the site closes");
      assertEquals(1, asked[0], "the builder is asked about the kit");
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(kit),
          "the kit is saved before the window closes");
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void saveAllWritesAKitOfAnExtensionsFormat() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      openAndPaint(view, extra);
      var editor =
          ExtensionUiFixture.edt(() -> {
            var painted = view.kitPanes().editors().getFirst();
            view.run("file.save-all");
            return painted;
          });
      awaitState(() -> !editor.changed() && !editor.saving(), "the kit to save");
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(kit));
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void saveInAKitPaneSavesTheKit() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      openAndPaint(view, extra);
      ExtensionUiFixture.edt(() -> {
        var editor = view.kitPanes().editors().getFirst();
        view.kitPanes().focusOwnerForTest(editor::grid);
        assertEquals("meta S", Actions.get("file.save").mac());
        assertNull(view.unavailableReason("file.save"), "Save is offered for the kit");
        // What Command+S runs.
        view.run("file.save");
        return null;
      });
      long deadline = System.nanoTime() + 10_000_000_000L;
      while (Files.readString(kit).equals(before)) {
        assertTrue(System.nanoTime() < deadline, "Save writes the kit");
        Thread.sleep(20);
      }
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(kit));
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  private static Path copyKit(ExtensionUiFixture.Open opened) throws Exception {
    var kit = opened.site().root().resolve("data/kits/stone.testkit");
    Files.createDirectories(kit.getParent());
    try (InputStream in =
        KitWorkspaceTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/extensions/span-site/kits/stone.testkit")) {
      Files.copy(in, kit);
    }
    return kit;
  }

  private static void openAndPaint(WorkspaceView view, ModuleContext extra) throws Exception {
    openAndPaint(view, extra, new TestKitFormat());
  }

  private static void openAndPaint(
      WorkspaceView view, ModuleContext extra, Contributions.KitFormat format) throws Exception {
    ExtensionUiFixture.edt(() -> {
      extra.kitFormat(format);
      view.siteActions().run(OPEN);
      return null;
    });
    awaitKit(view);
    ExtensionUiFixture.edt(() -> {
      var editor = view.kitPanes().editors().getFirst();
      editor.chooseFill("leg");
      editor.moveTo(0, 0);
      editor.paintCell();
      assertTrue(editor.changed());
      return null;
    });
  }
}
