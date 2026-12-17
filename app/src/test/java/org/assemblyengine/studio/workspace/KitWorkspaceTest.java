package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The host side of the grid editor: a module's kit format offers an open action, the kit opens in
/// its own pane, and Save kit writes it as a local document from the palette.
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
