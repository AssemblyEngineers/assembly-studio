package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The host side of the grid editor: a module's kit format offers an open action, the kit opens in
/// its own pane, and Save kit writes it as a local document from the palette.
class KitWorkspaceTest {
  private static final String OPEN = "extension.fixture.kits.kit-open";

  @TempDir Path temporary;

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
  void unsavedPaintIsAskedAboutWhenTheExtensionTurnsOff() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    try {
      openAndPaint(view, extra);
      var asked = new java.util.ArrayList<String>();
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
          java.util.List.of(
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {1, -1})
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
      org.assemblyengine.studio.theme.StudioTheme.install(Theme.DARK);
      var answers = new java.util.ArrayList<Integer>();
      var dialog = WorkspaceView.unsavedKitChoice("Save changes to k?", answers::add);
      assertFalse(dialog.closeButton().isVisible(), "no Cancel");
      var buttons = new java.util.ArrayList<String>();
      collect(dialog, buttons);
      assertEquals(java.util.List.of("Don't save", "Save"), buttons);
      var escape =
          dialog
              .getInputMap(javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW)
              .get(javax.swing.KeyStroke.getKeyStroke("ESCAPE"));
      dialog.getActionMap().get(escape).actionPerformed(null);
      assertFalse(dialog.dismissed(), "Escape keeps the question open");
      assertTrue(answers.isEmpty(), "Escape answers neither");
      assertEquals("Save", dialog.defaultButton().getText(), "Return saves, losing nothing");
      return null;
    });
  }

  private static void collect(java.awt.Container container, java.util.List<String> labels) {
    for (var child : container.getComponents()) {
      if (child instanceof javax.swing.JButton button && button.isVisible())
        labels.add(button.getText());
      else if (child instanceof java.awt.Container inner) collect(inner, labels);
    }
  }

  @Test
  void closingTheSiteAsksAboutUnsavedPaintAndSavesItFirst() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var kit = copyKit(opened);
    var before = Files.readString(kit);
    var extra = ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.kits"));
    var closed = new java.util.concurrent.CompletableFuture<Boolean>();
    var asked = new int[1];
    try {
      openAndPaint(view, extra);
      ExtensionUiFixture.edt(() -> {
        view.closeDecisionForTest(() -> {
          asked[0]++;
          return 0;
        });
        view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
        return null;
      });
      assertTrue(closed.get(10, java.util.concurrent.TimeUnit.SECONDS), "the site closes");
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
        assertEquals("meta S", org.assemblyengine.studio.actions.Actions.get("file.save").mac());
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

  private static void openAndPaint(
      WorkspaceView view, org.assemblyengine.studio.extensions.ModuleContext extra)
      throws Exception {
    ExtensionUiFixture.edt(() -> {
      extra.kitFormat(new TestKitFormat());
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
      editor.chooseFill("leg");
      editor.moveTo(0, 0);
      editor.paintCell();
      assertTrue(editor.changed());
      return null;
    });
  }
}
