package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JOptionPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A second request for a kit, and one made while a painted cell is still on its way.
class KitRequestsTest {
  private static final String PAINTED = KitSite.TEXT.replace("|s.|", "|sw|");
  private static final String ELSEWHERE = KitSite.TEXT.replace("|s.|", "|ww|");
  private static final Path DESIGN = Path.of("site.ae");

  @TempDir Path temporary;

  @Test
  void openingAKitWhileItOpensJoinsTheFirstOpenAndGivesTheGridTheKeys() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var opened =
          edt(() ->
              List.of(
                  site.view.kitPanes().openKit(KitSite.KIT, true),
                  site.view.kitPanes().openKit(KitSite.KIT, true)));
      for (var each : opened) each.get(10, TimeUnit.SECONDS);
      var editor = site.grid();

      assertFalse(site.status().contains("didn’t open"), site.status());
      edt(() -> {
        assertTrue(focus.granted.contains(editor.grid()), "" + focus.granted);
        assertEquals(1, site.view.kitPanes().editors().size());
        return null;
      });
    }
  }

  @Test
  void theSwitchShowsAnOpenGridWhoseFileIsGone() throws Exception {
    try (var focus = new KitGuardsTest.Focus();
        var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      openText(site, KitSite.KIT);
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        return null;
      });
      Files.delete(site.root.resolve(KitSite.KIT));

      edt(() -> {
        focus.granted.clear();
        site.view.kitPanes().focusOwnerForTest(() -> null);
        site.tab().editor.area().setCaretPosition(KitSite.TEXT.indexOf("|s.") + 2);
        site.view.run("kit.switch-view");
        assertTrue(focus.granted.contains(editor.grid()), "" + focus.granted);
        return null;
      });
      awaitState(
          () -> "Column 2, row 1: Empty".equals(cursor(site)), "the grid at the caret's cell");
      assertFalse(site.status().contains("couldn’t read"), site.status());
    }
  }

  @Test
  void aReloadThatWaitedIsOfTheTabItWasAskedFor() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      openText(site, KitSite.KIT);
      var asked = new ArrayList<Path>();
      site.standIns.reloadUnsaved.set(path -> {
        asked.add(path);
        return 1;
      });
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        site.view.run("file.reload");
        return null;
      });
      openText(site, DESIGN);
      edt(() -> {
        site.engine.release();
        return null;
      });

      awaitState(() -> asked.contains(KitSite.KIT), "the question about the kit");
      awaitState(
          () -> KitSite.TEXT.equals(site.tab().editor.area().getText()), "the file's text again");
      assertEquals(List.of(KitSite.KIT), asked);
    }
  }

  @Test
  void closingTheWindowTwiceAsksOnceAndSaysItWaits() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      var asked = new AtomicInteger();
      site.standIns.closeSite.set(() -> {
        asked.incrementAndGet();
        return JOptionPane.CLOSED_OPTION;
      });
      var first = new CompletableFuture<Boolean>();
      var second = new CompletableFuture<Boolean>();
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        site.view.requestClose(() -> first.complete(true), () -> first.complete(false));
        site.view.requestClose(() -> second.complete(true), () -> second.complete(false));
        return null;
      });

      assertEquals("Closing waits for the engine to take the painted cells.", site.status());
      assertEquals(false, second.get(10, TimeUnit.SECONDS), "the second is called off");
      edt(() -> {
        site.engine.release();
        return null;
      });
      assertEquals(false, first.get(10, TimeUnit.SECONDS));
      assertEquals(1, asked.get());

      // Once it has been answered, closing asks again.
      edt(() -> {
        site.view.requestClose(() -> {}, () -> {});
        return null;
      });
      assertEquals(2, asked.get());
    }
  }

  @Test
  void aSaveTakesTheCellsPaintedWhileItWaited() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.hold();
      KitSite.paint(editor);
      var saved =
          edt(() -> {
            var save = site.view.kitPanes().save(editor);
            editor.moveTo(0, 0);
            editor.paintCell();
            return save;
          });
      edt(() -> {
        site.engine.release();
        return null;
      });
      saved.get(10, TimeUnit.SECONDS);

      assertEquals(ELSEWHERE, site.text());
    }
  }

  @Test
  void aFileChangedOnDiskIsNotFollowedOverACellOnItsWay() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.hold();
      KitSite.paint(editor);
      Files.writeString(site.root.resolve(KitSite.KIT), ELSEWHERE);
      edt(() -> {
        site.view.editorPanel().followDisk();
        return null;
      });
      awaitState(
          () ->
              site.tab().buffer.conflict() != null
                  || !KitSite.TEXT.equals(site.tab().editor.area().getText()),
          "the change on disk to be read");
      edt(() -> {
        site.engine.release();
        return null;
      });
      site.painted();

      edt(() -> {
        assertEquals(PAINTED, site.tab().editor.area().getText());
        assertNotNull(site.tab().buffer.conflict());
        return null;
      });
    }
  }

  private static void openText(KitSite site, Path file) throws Exception {
    edt(() -> {
      site.view.editorPanel().open(file);
      return null;
    });
    awaitState(() -> file.equals(site.view.editorPanel().currentFile()), "the text of " + file);
  }

  private static String cursor(KitSite site) {
    var label = (javax.swing.JLabel) site.inPane("kitCursor");
    return label == null ? "" : label.getText();
  }
}
