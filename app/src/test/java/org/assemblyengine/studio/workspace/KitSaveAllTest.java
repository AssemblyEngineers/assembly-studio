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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Save all writes the kits with unsaved painting along with the design files, each as its own Save
/// would, and closing a site saves them the same way.
class KitSaveAllTest {
  private static final List<Path> KITS =
      List.of(Path.of("data/kits/a.aekit"), Path.of("data/kits/b.aekit"), KitSite.KIT);
  private static final String PAINTED = KitSite.TEXT.replace("|s.|", "|sw|");
  private static final String ELSEWHERE = KitSite.TEXT.replace("|s.|", "|ww|");

  @TempDir Path temporary;

  @Test
  void saveAllIsOfferedForAPaintedKitWithNoOtherFileOpen() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        site.view.run("file.close-tab");
        return null;
      });
      var editor = site.openGrid();
      edt(() -> {
        assertNull(site.view.editorPanel().currentFile());
        assertEquals("Open a file first.", site.view.unavailableReason("file.save-all"));
        return null;
      });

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
  void aRefusedKitDoesNotStopTheOthersAndIsNamed() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintEveryKit(site);
      refuse(site, KITS.getFirst(), KITS.getLast());

      edt(() -> {
        site.view.run("file.save-all");
        return null;
      });

      awaitState(() -> !editors.get(1).changed(), "the kit between them to save");
      awaitState(() -> !site.view.kitPanes().saving(), "every save to end");
      assertEquals(PAINTED, Files.readString(site.root.resolve(KITS.get(1))));
      assertEquals(ELSEWHERE, Files.readString(site.root.resolve(KITS.getFirst())));
      assertEquals(ELSEWHERE, Files.readString(site.root.resolve(KITS.getLast())));
      assertEquals(
          "Studio didn’t save data/kits/a.aekit, data/kits/wall.aekit. "
              + "data/kits/a.aekit changed on disk. Nothing saved; your painting is still open. "
              + "data/kits/wall.aekit changed on disk. Nothing saved; your painting is still open.",
          site.status());
      edt(() -> {
        assertTrue(editors.getFirst().changed());
        assertTrue(editors.getLast().changed());
        return null;
      });
    }
  }

  @Test
  void aReasonThatEveryRefusedKitSharesIsSaidOnceAfterTheirNames() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editors = paintEveryKit(site);
      site.engine.state(LanguageServer.State.STOPPED);

      edt(() -> {
        site.view.run("file.save-all");
        return null;
      });

      awaitState(() -> !site.view.kitPanes().saving(), "every save to end");
      assertEquals(
          "Studio didn’t save data/kits/a.aekit, data/kits/b.aekit, data/kits/wall.aekit. "
              + "The engine stopped. Your painting is still open. Save when the engine is ready.",
          site.status());
      edt(() -> {
        assertTrue(editors.stream().allMatch(KitEditor::changed));
        return null;
      });
    }
  }

  @Test
  void closingTheSiteSavesTheOtherKitsAndStaysOpenWhenOneIsRefused() throws Exception {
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
      assertEquals(PAINTED, Files.readString(site.root.resolve(KITS.get(1))));
      assertEquals(PAINTED, site.text());
      edt(() -> {
        assertTrue(editors.getFirst().changed());
        assertFalse(editors.getLast().changed());
        return null;
      });
    }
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
}
