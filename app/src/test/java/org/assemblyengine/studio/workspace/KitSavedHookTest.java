package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Which saves of a window are a kit's: the ones that reached its file, from the grid or the text.
class KitSavedHookTest {
  @TempDir Path temporary;

  @Test
  void aKitSaveIsToldOfOnlyOnceItsTextReachedTheFile() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var told = new ArrayList<Path>();
      var grid = site.openGrid();
      var panel = site.view.editorPanel();
      site.standIns.saveFailure.set(outcome -> {});
      edt(() -> {
        panel.onKitSaved(told::add);
        EditorTestHooks.saveWrite(
            panel,
            (file, snapshot, approved) -> {
              throw new IOException("Disk full");
            });
        return null;
      });
      KitSite.paint(grid);
      site.painted();

      assertTrue(edt(() -> site.view.kitPanes().save(grid)).get(10, TimeUnit.SECONDS).isPresent());
      assertEquals(List.of(), edt(() -> told), "nothing reached the file");
      assertTrue(edt(panel::unsavedKit));

      edt(() -> {
        EditorTestHooks.saveWrite(panel, null);
        return null;
      });
      assertTrue(edt(() -> site.view.kitPanes().save(grid)).get(10, TimeUnit.SECONDS).isEmpty());
      assertEquals(List.of(site.root.resolve(KitSite.KIT)), edt(() -> told));
      assertFalse(edt(panel::unsavedKit));
    }
  }

  @Test
  void aSaveFromTheKitsTextIsToldOfAndADesignFilesIsNot() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var told = new ArrayList<Path>();
      // What the engine had heard of as each save was told of.
      var heard = new ArrayList<List<String>>();
      site.openGrid();
      var panel = site.view.editorPanel();
      edt(() -> {
        panel.onKitSaved(file -> {
          told.add(file);
          heard.add(List.copyOf(site.engine.saves()));
        });
        panel.selectPath(KitSite.KIT);
        ExtensionUiFixture.currentEditor(panel).append("# painted by hand\n");
        return null;
      });
      assertTrue(edt(panel::unsavedKit));

      edt(() -> {
        site.view.run("file.save");
        return null;
      });
      SwingTestSignals.awaitState(() -> !panel.unsavedKit(), "the kit's text to save");
      assertEquals(List.of(site.root.resolve(KitSite.KIT)), edt(() -> told));
      assertEquals(List.of(List.of()), edt(() -> heard), "told before the engine hears of it");

      edt(() -> {
        panel.selectPath(Path.of("site.ae"));
        ExtensionUiFixture.currentEditor(panel).append("\n");
        assertFalse(panel.unsavedKit(), "an unsaved design file is no unsaved kit");
        site.view.run("file.save");
        return null;
      });
      SwingTestSignals.awaitState(() -> !panel.dirty(), "the design file to save");
      assertEquals(1, told.size(), told.toString());
    }
  }
}
