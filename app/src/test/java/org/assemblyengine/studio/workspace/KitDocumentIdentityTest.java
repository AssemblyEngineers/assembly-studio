package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javax.swing.JLabel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KitDocumentIdentityTest {
  @TempDir Path temporary;

  @Test
  void collidingNamesOpenDistinctPanesAndSaveOnlyTheSelectedDocument() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var root = opened.site().root();
    var first = Path.of("Aa.kit");
    var second = Path.of("BB.kit");
    assertEquals(first.toString().hashCode(), second.toString().hashCode());
    copyKit(root.resolve(first));
    copyKit(root.resolve(second));
    var before = Files.readString(root.resolve(first));
    var codec = new Codec(new AtomicInteger());
    var offer = offer(view, "fixture.kits", "Kits", codec);
    try {
      open(offer, first);
      open(offer, second);
      var keys = ExtensionUiFixture.edt(() -> paneIds(view));
      assertEquals(2, keys.size());
      assertNotEquals(keys.get("Kit Aa.kit"), keys.get("Kit BB.kit"));
      var secondPath = root.resolve(second).toRealPath();
      var saved =
          ExtensionUiFixture.edt(() -> {
            var editor = view.kitPanes().editors().getLast();
            assertEquals(secondPath, editor.file());
            editor.chooseFill("leg");
            editor.moveTo(0, 0);
            editor.paintCell();
            return view.kitPanes().save(editor);
          });
      assertTrue(saved.get(10, TimeUnit.SECONDS).isEmpty());
      assertEquals(before, Files.readString(root.resolve(first)));
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(root.resolve(second)));

      ExtensionUiFixture.edt(() -> {
        offer.close();
        return null;
      });
      var reopened = offer(view, "fixture.kits", "Kits", codec);
      open(reopened, second);
      open(reopened, first);
      assertEquals(keys, ExtensionUiFixture.edt(() -> paneIds(view)));
      ExtensionUiFixture.edt(() -> {
        reopened.close();
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        offer.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void anotherOfferCannotTakeOverAnOpenDocumentEvenViaAnAlias() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var root = opened.site().root();
    var file = Path.of("stone.kit");
    var alias = Path.of("alias.kit");
    copyKit(root.resolve(file));
    Files.createSymbolicLink(root.resolve(alias), file);
    var firstReads = new AtomicInteger();
    var secondReads = new AtomicInteger();
    var first = offer(view, "fixture.one", "One", new Codec(firstReads));
    var second = offer(view, "fixture.two", "Two", new Codec(secondReads));
    try {
      open(first, file);
      var editor = ExtensionUiFixture.edt(() -> view.kitPanes().editors().getFirst());
      var key = ExtensionUiFixture.edt(() -> paneIds(view).get("Kit stone.kit"));
      open(first, alias);
      open(second, file);
      open(second, alias);
      ExtensionUiFixture.edt(() -> {
        assertEquals(List.of(editor), view.kitPanes().editors());
        var status = (JLabel) ExtensionUiFixture.named(view, "statusMessage");
        assertEquals("alias.kit is already open with One.", status.getText());
        assertEquals(1, firstReads.get());
        assertEquals(0, secondReads.get());
        first.close();
        return null;
      });
      open(second, alias);
      assertEquals(1, secondReads.get());
      assertEquals(key, ExtensionUiFixture.edt(() -> paneIds(view).get("Kit alias.kit")));
    } finally {
      ExtensionUiFixture.edt(() -> {
        first.close();
        second.close();
        view.dispose();
        return null;
      });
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

  private static KitPanes.Offer offer(WorkspaceView view, String id, String label, Codec codec)
      throws Exception {
    return ExtensionUiFixture.edt(() -> view.kitPanes().offer(id, label, () -> Optional.of(codec)));
  }

  private static void open(KitPanes.Offer offer, Path relative) throws Exception {
    ExtensionUiFixture.edt(() -> offer.open(relative)).get(10, TimeUnit.SECONDS);
  }

  private static Map<String, String> paneIds(WorkspaceView view) {
    return view.extensionPanes().panes().stream()
        .filter(pane -> pane.title().startsWith("Kit "))
        .collect(Collectors.toMap(PaneSpec::title, PaneSpec::id));
  }

  private static void copyKit(Path target) throws IOException {
    try (var sample =
        KitDocumentIdentityTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/extensions/span-site/kits/stone.testkit")) {
      Files.copy(sample, target);
    }
  }

  private record Codec(AtomicInteger reads) implements Contributions.KitFormat {
    private static final TestKitFormat FORMAT = new TestKitFormat();

    @Override
    public String extension() {
      return "kit";
    }

    @Override
    public Contributions.Kit read(String text) {
      reads.incrementAndGet();
      return FORMAT.read(text);
    }

    @Override
    public String write(String original, Contributions.Kit kit) {
      return FORMAT.write(original, kit);
    }
  }
}
