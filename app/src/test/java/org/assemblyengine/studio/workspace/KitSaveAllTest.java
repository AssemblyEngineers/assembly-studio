package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.swing.JLabel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.KitEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Save all writes the kits with unsaved painting along with the design files, and closing a site
/// saves them the same way. A `.aekit` file is one of the editor's files. A kit of an extension's
/// format is saved by its pane.
class KitSaveAllTest {
  private static final List<Path> KITS =
      List.of(Path.of("data/kits/a.aekit"), Path.of("data/kits/b.aekit"), KitSite.KIT);
  private static final String PAINTED = KitSite.TEXT.replace("|s.|", "|sw|");
  private static final String ELSEWHERE = KitSite.TEXT.replace("|s.|", "|ww|");
  private static final List<Path> OWN =
      List.of(
          Path.of("data/kits/a.testkit"),
          Path.of("data/kits/b.testkit"),
          Path.of("data/kits/c.testkit"));

  @TempDir Path temporary;

  @Test
  void saveAllIsOfferedForAPaintedKitWithNoOtherFileOpen() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        site.view.run("file.close-tab");
        return null;
      });
      // With no other file open the kit's own tab is the one in front.
      var editor = site.openGrid();

      KitSite.paint(editor);
      edt(() -> {
        assertNull(site.view.unavailableReason("file.save-all"));
        site.view.run("file.save-all");
        return null;
      });

      awaitState(() -> !editor.changed() && !editor.saving(), "the kit to save");
      assertEquals(PAINTED, site.text());
    }
  }

  @Test
  void saveAllWritesACellStillOnItsWay() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        site.view.run("file.save-all");
        site.engine.release();
        return null;
      });

      awaitState(() -> !editor.changed() && !editor.saving(), "the kit to save");
      assertEquals(PAINTED, site.text());
    }
  }

  @Test
  void saveAllWritesTheDesignFileAndThenEveryPaintedKit() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintEveryKit(site);
      var design = site.root.resolve("site.ae");
      var text = "# edited\n" + Files.readString(design);
      edt(() -> {
        site.view.editorPanel().current().editor.area().setText(text);
        site.view.run("file.save-all");
        return null;
      });

      awaitSaved(editors);
      assertEquals(text, Files.readString(design));
      for (var kit : KITS)
        assertEquals(PAINTED, Files.readString(site.root.resolve(kit)), "" + kit);
    }
  }

  @Test
  void saveAllAsksAboutAKitThatChangedOnDiskAndNamesWhatStaysUnsaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintEveryKit(site);
      refuse(site, KITS.getFirst(), KITS.getLast());

      edt(() -> {
        site.view.run("file.save-all");
        return null;
      });

      awaitState(
          () -> shown(site).startsWith("Studio didn’t save data/kits/a.aekit"), "the run to stop");
      for (var kit : KITS)
        assertTrue(site.status().contains(kit.toString()), kit + " in " + site.status());
      assertEquals(ELSEWHERE, Files.readString(site.root.resolve(KITS.getFirst())));
      assertEquals(ELSEWHERE, Files.readString(site.root.resolve(KITS.getLast())));
      edt(() -> {
        assertTrue(editors.stream().allMatch(KitEditor::changed));
        return null;
      });
    }
  }

  @Test
  void anExtensionsRefusedKitDoesNotStopTheOthersAndIsNamed() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintExtensionKits(site, new TestKitFormat());
      refuse(site, OWN.getFirst(), OWN.getLast());

      edt(() -> {
        site.view.run("file.save-all");
        return null;
      });

      awaitState(() -> !editors.get(1).changed(), "the kit between them to save");
      awaitState(() -> !site.view.kitPanes().saving(), "every save to end");
      assertEquals(ELSEWHERE, Files.readString(site.root.resolve(OWN.getFirst())));
      assertEquals(
          "Studio didn’t save data/kits/a.testkit, data/kits/c.testkit. "
              + "data/kits/a.testkit changed on disk. Nothing saved; your painting is still open. "
              + "data/kits/c.testkit changed on disk. Nothing saved; your painting is still open.",
          site.status());
      edt(() -> {
        assertTrue(editors.getFirst().changed());
        assertTrue(editors.getLast().changed());
        return null;
      });
    }
  }

  @Test
  void aReasonThatEveryRefusedExtensionKitSharesIsSaidOnceAfterTheirNames() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintExtensionKits(site, new Unwritable());

      edt(() -> {
        site.view.run("file.save-all");
        return null;
      });

      awaitState(() -> !site.view.kitPanes().saving(), "every save to end");
      var status = site.status();
      assertTrue(
          status.startsWith(
              "Studio didn’t save data/kits/a.testkit, data/kits/b.testkit, data/kits/c.testkit. "),
          status);
      var reason = status.substring(status.indexOf("c.testkit. ") + "c.testkit. ".length());
      assertEquals(1, status.split(Pattern.quote(reason), -1).length - 1, status);
      edt(() -> {
        assertTrue(editors.stream().allMatch(KitEditor::changed));
        return null;
      });
    }
  }

  @Test
  void closingTheSiteStaysOpenWhenAKitIsNotSaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintEveryKit(site);
      refuse(site, KITS.getFirst());
      var closed = new CompletableFuture<Boolean>();

      edt(() -> {
        site.standIns.closeSite.set(() -> 0);
        site.view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
        return null;
      });

      assertFalse(closed.get(10, TimeUnit.SECONDS), "the site stays open");
      assertEquals(ELSEWHERE, Files.readString(site.root.resolve(KITS.getFirst())));
      edt(() -> {
        assertTrue(editors.getFirst().changed());
        return null;
      });
    }
  }

  @Test
  void saveAllIsNotOfferedAgainUntilTheRunBeforeItEnds() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintEveryKit(site);

      edt(() -> {
        site.view.run("file.save-all");
        assertEquals(
            "Wait for the current file operation.", site.view.unavailableReason("file.save-all"));
        return null;
      });

      awaitSaved(editors);
      awaitState(() -> !site.view.editorPanel().writes().pending(), "the writes to end");
      edt(() -> {
        assertEquals("The kit has no unsaved changes.", site.view.unavailableReason(KitPanes.SAVE));
        return null;
      });
    }
  }

  @Test
  void aKitPaintedSinceItsOwnSaveBeganIsSavedAgain() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();

      var first =
          edt(() -> {
            var save = site.view.kitPanes().save(editor);
            editor.moveTo(0, 0);
            editor.paintCell();
            return save;
          });
      first.get(10, TimeUnit.SECONDS);
      site.painted();
      awaitState(() -> !editor.saving(), "the first save to end");
      edt(() -> {
        assertTrue(editor.changed(), "what was painted since is unsaved");
        site.view.run("file.save-all");
        return null;
      });

      awaitSaved(List.of(editor));
      assertEquals(ELSEWHERE, site.text());
    }
  }

  @Test
  void saveAllWaitsForAFileOperationThoughAKitIsUnsaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      // A save waits for the painted cell to reach the text before it writes any file.
      awaitState(
          () -> !site.tab().editor.area().getText().equals(KitSite.TEXT),
          "the cell to reach the text");

      edt(() -> {
        site.view.editorPanel().current().editor.area().setText("# edited\n");
        site.view.run("file.save-all");
        // The design file is being written, and the kit is still unsaved.
        assertTrue(editor.changed());
        assertEquals(
            "Wait for the current file operation.", site.view.unavailableReason("file.save-all"));
        return null;
      });

      awaitSaved(List.of(editor));
    }
  }

  @Test
  void whatStaysUnsavedIsStillNamedWhenTheFilesAreReadAfterTheQuestion() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      paintEveryKit(site);
      refuse(site, KITS.getFirst(), KITS.getLast());
      Files.delete(site.root.resolve(KITS.get(1)));
      edt(() -> {
        site.view.run("file.save-all");
        return null;
      });
      awaitState(() -> shown(site).startsWith("Studio didn’t save "), "the run to stop");
      var summary = site.status();

      // The window has its focus back, and follows the disk.
      KitDiskTest.follow(site);
      awaitState(() -> !site.view.editorPanel().writes().pending(), "the reads to end");

      assertEquals(summary, site.status());
    }
  }

  private static String shown(KitSite site) {
    return ((JLabel) ExtensionUiFixture.named(site.view, "statusMessage")).getText();
  }

  /// Opens a grid on each of the kits, in their order, and paints a cell of it.
  private static List<KitEditor> paintEveryKit(KitSite site) throws Exception {
    var editors = new ArrayList<KitEditor>();
    for (var kit : KITS) {
      if (!kit.equals(KitSite.KIT)) Files.writeString(site.root.resolve(kit), KitSite.TEXT);
      edt(() -> site.view.kitPanes().openKit(kit, true)).get(10, TimeUnit.SECONDS);
      int open = editors.size() + 1;
      awaitState(() -> site.view.kitPanes().editors().size() == open, "the grid of " + kit);
      var editor = edt(() -> site.view.kitPanes().editors().getLast());
      KitSite.paint(editor);
      editors.add(editor);
    }
    awaitState(
        () ->
            site.view.editorPanel().openTabs().stream()
                .noneMatch(tab -> site.view.editorPanel().kitDocument(tab).pending()),
        "the painted cells");
    return editors;
  }

  /// Opens three kits of an extension's format and paints a cell of each.
  private static List<KitEditor> paintExtensionKits(KitSite site, Contributions.KitFormat format)
      throws Exception {
    var offer =
        edt(() -> site.view.kitPanes().offer("fixture.kits", "Kits", () -> Optional.of(format)));
    var editors = new ArrayList<KitEditor>();
    for (var kit : OWN) {
      Files.writeString(
          site.root.resolve(kit), "fill s text-muted Stone\nsection wall 2 1 4\ns .\n");
      edt(() -> offer.open(kit)).get(10, TimeUnit.SECONDS);
      int open = editors.size() + 1;
      awaitState(() -> site.view.kitPanes().editors().size() == open, "the grid of " + kit);
      var editor = edt(() -> site.view.kitPanes().editors().getLast());
      edt(() -> {
        editor.moveTo(1, 0);
        editor.chooseFill("s");
        editor.paintCell();
        assertTrue(editor.changed());
        return null;
      });
      editors.add(editor);
    }
    return editors;
  }

  /// Has another program write `kits`, and the builder keep their painting when a save asks.
  private static void refuse(KitSite site, Path... kits) throws Exception {
    edt(() -> {
      site.view.stopWatchingSiteForTest();
      site.standIns.saveConflict.set(path -> KitEditor.KEEP);
      return null;
    });
    for (var kit : kits) Files.writeString(site.root.resolve(kit), ELSEWHERE);
  }

  private static void awaitSaved(List<KitEditor> editors) throws Exception {
    awaitState(
        () -> editors.stream().noneMatch(editor -> editor.changed() || editor.saving()),
        "every kit to save");
  }

  /// Reads kits as the test format does and writes none.
  private static final class Unwritable implements Contributions.KitFormat {
    private final TestKitFormat format = new TestKitFormat();

    @Override
    public String extension() {
      return format.extension();
    }

    @Override
    public Contributions.Kit read(String text) {
      return format.read(text);
    }

    @Override
    public String write(String original, Contributions.Kit kit) {
      throw new IllegalStateException("This format writes nothing.");
    }
  }
}
