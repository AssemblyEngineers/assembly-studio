package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KitDocumentIdentityTest {
  @TempDir Path temporary;

  @Test
  void collidingNamesOpenDistinctPanesAndSaveOnlyTheSelectedDocument() throws Exception {
    var first = Path.of("data/kits/Aa.aekit");
    var second = Path.of("data/kits/BB.aekit");
    assertEquals(first.toString().hashCode(), second.toString().hashCode());
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.writeString(site.root.resolve(first), KitSite.TEXT);
      Files.writeString(site.root.resolve(second), KitSite.TEXT);
      open(site, first);
      open(site, second);
      awaitState(() -> site.view.kitPanes().editors().size() == 2, "both grids");
      var keys = edt(() -> paneIds(site.view));
      assertEquals(2, keys.size());
      assertNotEquals(keys.get("Kit Aa.aekit"), keys.get("Kit BB.aekit"));
      var editor = edt(() -> site.view.kitPanes().editors().getLast());
      assertEquals(site.root.resolve(second), editor.file());

      KitSite.paint(editor);
      var saved = edt(() -> site.view.kitPanes().save(editor));
      assertEquals(Optional.empty(), saved.get(10, TimeUnit.SECONDS));
      assertEquals(KitSite.TEXT, Files.readString(site.root.resolve(first)));
      assertEquals(
          KitSite.TEXT.replace("|s.|", "|sw|"), Files.readString(site.root.resolve(second)));

      edt(() -> {
        var panel = site.view.editorPanel();
        panel.openTabs().stream()
            .filter(tab -> tab.editor.file().equals(first) || tab.editor.file().equals(second))
            .toList()
            .forEach(panel::removeTab);
        assertEquals(Map.of(), paneIds(site.view));
        return null;
      });
      open(site, second);
      open(site, first);
      assertEquals(keys, edt(() -> paneIds(site.view)));
    }
  }

  @Test
  void aKitOpenedByAnotherNameKeepsItsOnePaneAndItsKey() throws Exception {
    var alias = Path.of("data/kits/alias.aekit");
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.createSymbolicLink(site.root.resolve(alias), site.root.resolve(KitSite.KIT));
      var editor = site.openGrid();
      var key = edt(() -> paneIds(site.view).get("Kit wall.aekit"));

      open(site, alias);
      edt(() -> {
        assertEquals(List.of(editor), site.view.kitPanes().editors());
        assertEquals(Map.of("Kit wall.aekit", key), paneIds(site.view));
        site.view.editorPanel().removeTab(site.tab());
        return null;
      });

      open(site, alias);
      site.grid();
      assertEquals(List.of(key), edt(() -> List.copyOf(paneIds(site.view).values())));
    }
  }

  @Test
  void aKitOnItsGridOpensAsTextOnTheSameDocument() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.painted();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      assertTrue(site.tabText().contains("|sw|"), "the unsaved painting is there as text");
      edt(() -> {
        assertEquals(
            1,
            site.view.editorPanel().openTabs().stream().filter(tab -> tab == site.tab()).count());
        assertEquals(List.of(editor), site.view.kitPanes().editors(), "the grid stays");
        return null;
      });
    }
  }

  @Test
  void aKitOpenAsTextOpensOnTheGridOfTheSameDocument() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      edt(() -> {
        var area = site.tab().editor.area();
        area.replaceRange(
            "w", area.getText().indexOf("|s.|") + 2, area.getText().indexOf("|s.|") + 3);
        return null;
      });
      var editor = site.openGrid();
      edt(() -> {
        assertEquals("wood", editor.kit().sections().getFirst().cell(1, 0), "the typed text");
        assertTrue(editor.changed());
        assertEquals(
            1,
            site.view.editorPanel().openTabs().stream().filter(tab -> tab == site.tab()).count());
        return null;
      });
    }
  }

  @Test
  void aKitPaneWithNoGridStaysBesideItsText() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT + "! broken\n")) {
      site.openKit();
      awaitState(() -> site.inPane("kitFinding") != null, "the finding");
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      assertEquals(List.of("Kit wall.aekit"), site.panes());
    }
  }

  @Test
  void closingAKitsTabClosesItsGrid() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      site.openGrid();
      edt(() -> {
        site.view.editorPanel().removeTab(site.tab());
        return null;
      });
      assertEquals(List.of(), site.panes());
    }
  }

  @Test
  void closingTheSiteLetsGoOfAStrokeStillOnItsWay() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      var document = edt(() -> site.view.editorPanel().kitDocument(site.tab()));
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        assertTrue(document.pending());
        site.view.dispose();
        assertFalse(document.pending());
        return null;
      });
    }
  }

  private static void open(KitSite site, Path relative) throws Exception {
    edt(() -> site.view.kitPanes().openKit(relative, true)).get(10, TimeUnit.SECONDS);
  }

  private static Map<String, String> paneIds(WorkspaceView view) {
    return view.extensionPanes().panes().stream()
        .filter(pane -> pane.title().startsWith("Kit "))
        .collect(Collectors.toMap(PaneSpec::title, PaneSpec::id));
  }
}
