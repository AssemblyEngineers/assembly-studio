package org.assemblyengine.studio.workspace.editor;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.editor.EditorPanel.CaretSelection;
import org.assemblyengine.studio.workspace.editor.EditorPanel.DiagnosticNavigation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorNavigationProtocolTest {
  private static final Path SITE = Path.of("site.ae");
  private static final Path TARGET = Path.of("target.ae");
  private static final Path OTHER = Path.of("other.ae");
  private static final String DESIGN = "cells original {\n}\n";
  private static final LanguageServer.Element RENAME_SUBJECT =
      new LanguageServer.Element("original", "cells", "kernel", "target.ae", 0, 1, null);

  @TempDir Path root;
  private EditorPanel editor;
  private List<LanguageServer.Element> elements = List.of(RENAME_SUBJECT);
  private final SessionOperations operations = new SessionOperations();
  private final HeldOpenDelivery delivery = new HeldOpenDelivery();
  private final HashMap<String, Integer> versions = new HashMap<>();

  @BeforeEach
  void openSite() throws Exception {
    for (Path file : List.of(SITE, TARGET, OTHER)) Files.writeString(root.resolve(file), DESIGN);
    var site = DemoSite.openLocal(root);
    openEditor(site);
    openTab(SITE);
  }

  private void openEditor(DemoSite site) throws Exception {
    editor =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(
              site, ignored -> {}, ignored -> null, operations, language(), delivery);
        });
  }

  @Test
  void aDelayedWorldReadCannotBringBackARenamedDesign() throws Exception {
    closeSite();
    versions.clear();
    root = root.toRealPath();
    Files.delete(root.resolve(SITE));
    Files.createDirectory(root.resolve("bay"));
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    Files.writeString(root.resolve("world.ae"), "world hall {}");
    Files.writeString(root.resolve("bay/assembly.ae"), "assembly bay {}");
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("bay", "minecraft:overworld", point, point);
    var world = new WorldInspection.World(WorldFormat.read(root, "hall", "bay"), assembly, null);
    var site = DemoSite.openWorld(world);
    openEditor(site);
    openTab(Path.of("world.ae"));
    var original = Path.of("bay/target.ae");
    var renamed = Path.of("bay/other.ae");
    Files.writeString(root.resolve(original), DESIGN);
    var earlierScan = site.discoverDesignFiles();
    SwingUtilities.invokeAndWait(() -> editor.open(original));
    var held = delivery();
    Files.move(root.resolve(original), root.resolve(renamed));
    site.publishDesignFiles(site.discoverDesignFiles());
    site.publishDesignFiles(earlierScan);
    SwingUtilities.invokeAndWait(held);
    SwingUtilities.invokeAndWait(delivery());
    assertEquals(List.of(renamed), site.designFiles());
    assertFalse(versions.containsKey("bay/target.ae"));
    assertFalse(editor.solveBuffers().containsKey("bay/target.ae"));
    assertTrue(onEdt(() -> editor.openTab(original) == null));
    openTab(renamed);
    assertTrue(versions.containsKey("bay/other.ae"));
    Files.delete(root.resolve(renamed));
    site.publishDesignFiles(site.discoverDesignFiles());
    SwingUtilities.invokeAndWait(editor::followDocuments);
    assertFalse(versions.containsKey("bay/other.ae"));
    assertFalse(editor.solveBuffers().containsKey("bay/other.ae"));
    assertEquals(DESIGN, onEdt(editor::currentText));
  }

  @AfterEach
  void closeSite() throws Exception {
    if (editor != null) SwingUtilities.invokeAndWait(editor::dispose);
  }

  @Test
  void pausingAComparisonCannotLetAnOlderDiagnosticOverrideAReentrantOpen() throws Exception {
    openTab(TARGET);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(editor.selectPath(SITE));
      var results = new ArrayList<DiagnosticNavigation>();
      editor.comparisonActions(
          null,
          () -> {},
          () -> {
            editor.reviewDiff(null);
            editor.open(SITE, 1, 3);
          });
      editor.reviewDiff(new JPanel());
      editor.openDiagnostic(place(TARGET, 4), results::add);
      assertEquals(SITE, editor.currentFile());
      assertEquals(3, editor.caretColumn());
      assertEquals(List.of(DiagnosticNavigation.SUPERSEDED), results);
    });
  }

  @Test
  void settingTheDestinationCaretCannotOverrideASelectionMadeByItsListener() throws Exception {
    var destination = openTab(TARGET);
    openTab(OTHER);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(editor.selectPath(SITE));
      var results = new ArrayList<DiagnosticNavigation>();
      destination.editor.area().addCaretListener(event -> editor.selectPath(OTHER));
      editor.openFindingLocation(Optional.of(place(TARGET, 4)), () -> true, results::add);
      assertEquals(OTHER, editor.currentFile());
      assertTrue(results.isEmpty(), "a superseded finding cannot drive workspace focus");
    });
  }

  @Test
  void anElementReadCannotReclaimTheSourceAfterANewerCaretMove() throws Exception {
    SwingUtilities.invokeAndWait(() -> assertTrue(editor.reveal(RENAME_SUBJECT)));
    var read = delivery();
    SwingUtilities.invokeAndWait(() -> {
      editor.selectedEditor().area().setCaretPosition(3);
      read.run();
      assertEquals(SITE, editor.currentFile());
      assertEquals(4, editor.caretColumn());
    });
  }

  @Test
  void anElementReadCannotReclaimTheSourceAfterANewerPreviewSelection() throws Exception {
    var selection = new AtomicLong();
    SwingUtilities.invokeAndWait(() -> {
      editor.onElementAtCaret(selection::get, (name, source) -> {});
      assertTrue(editor.reveal(RENAME_SUBJECT));
    });
    var read = delivery();
    SwingUtilities.invokeAndWait(() -> {
      selection.incrementAndGet();
      read.run();
      assertEquals(SITE, editor.currentFile());
      assertEquals(1, editor.caretColumn());
    });
  }

  @Test
  void aSelectionMadeWhileGrantingFocusWinsOverTheReveal() throws Exception {
    var selection = new AtomicLong();
    var reports = new ArrayList<CaretSelection>();
    SwingUtilities.invokeAndWait(() -> {
      editor.onElementAtCaret(selection::get, (name, source) -> reports.add(source));
      assertTrue(editor.reveal(RENAME_SUBJECT));
    });
    var read = delivery();
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(
          new GrantedFocus(component -> selection.incrementAndGet()));
      try {
        read.run();
        assertEquals(TARGET, editor.currentFile());
        assertFalse(reports.contains(CaretSelection.REVEAL));
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void aNewerRevealToTheSamePendingFileOwnsItsCaret() throws Exception {
    var source = "cells east {} cells west {}\n";
    var start = source.indexOf("cells west");
    Files.writeString(root.resolve(TARGET), source);
    var east =
        new LanguageServer.Element(
            "east", "cells", "kernel", "target.ae", 0, 0, null, 0, start - 1);
    var west =
        new LanguageServer.Element(
            "west", "cells", "kernel", "target.ae", 0, 0, null, start, source.length() - 1);
    SwingUtilities.invokeAndWait(() -> {
      elements = List.of(east, west);
      assertTrue(editor.reveal(east));
    });
    var older = delivery();
    SwingUtilities.invokeAndWait(() -> assertTrue(editor.reveal(west)));
    var newer = delivery();
    SwingUtilities.invokeAndWait(() -> {
      newer.run();
      older.run();
      assertEquals(TARGET, editor.currentFile());
      assertEquals(start + 1, editor.caretColumn());
      assertEquals(west, editor.editorElementAtAction().orElseThrow());
      assertEquals(2, editor.openTabs().size());
    });
  }

  @Test
  void anElementRevealKeepsAPendingDocumentOpenAndItsCompletion() throws Exception {
    var opened = new CompletableFuture<Path>();
    SwingUtilities.invokeAndWait(() -> {
      editor.openForDrawing(TARGET, () -> opened.complete(editor.currentFile()));
      assertTrue(editor.reveal(RENAME_SUBJECT));
    });
    SwingUtilities.invokeAndWait(delivery());
    assertEquals(TARGET, opened.getNow(null));
  }

  @Test
  void lineOnlyRangesLocateAUniqueDeclarationButCannotChooseBetweenSiblings() throws Exception {
    openTab(TARGET);
    var sibling = new LanguageServer.Element("sibling", "cells", "kernel", "target.ae", 0, 0, null);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(editor.reveal(RENAME_SUBJECT));
      assertEquals(1, editor.caretColumn());
      assertEquals(RENAME_SUBJECT, editor.editorElementAtAction().orElseThrow());
      elements = List.of(RENAME_SUBJECT, sibling);
      assertTrue(editor.reveal(sibling));
      assertEquals(1, editor.caretColumn());
      assertTrue(editor.editorElementAtAction().isEmpty());
    });
  }

  @Test
  void findingReplacesTheDiagnosticReadWithoutStrandingItsConsumer() throws Exception {
    var results = new ArrayList<DiagnosticNavigation>();
    var diagnostic = new CompletableFuture<DiagnosticNavigation>();
    SwingUtilities.invokeAndWait(
        () -> editor.openDiagnostic(place(TARGET, 3), diagnostic::complete));
    var older = delivery();
    SwingUtilities.invokeAndWait(() -> {
      editor.openFindingLocation(Optional.of(place(TARGET, 5)), () -> true, results::add);
      editor.openDiagnostic(place(TARGET, 2), results::add);
      assertEquals(List.of(DiagnosticNavigation.UNAVAILABLE), results);
    });
    var latest = delivery();
    SwingUtilities.invokeAndWait(() -> {
      older.run();
      assertEquals(DiagnosticNavigation.SUPERSEDED, diagnostic.getNow(null));
      assertTrue(editor.opening());
      assertEquals(SITE, editor.currentFile());
      latest.run();
      assertEquals(List.of(DiagnosticNavigation.UNAVAILABLE, DiagnosticNavigation.OPENED), results);
      assertEquals(TARGET, editor.currentFile());
      assertEquals(5, editor.caretColumn());
      assertEquals(2, editor.openTabs().size());
    });
  }

  @Test
  void changedFindingEvidenceRetiresBothOpenAndLoadingDestinations() throws Exception {
    var results = new ArrayList<DiagnosticNavigation>();
    var live = new AtomicBoolean(true);
    SwingUtilities.invokeAndWait(
        () -> editor.openFindingLocation(Optional.of(place(TARGET, 4)), live::get, results::add));
    var delayed = delivery();
    SwingUtilities.invokeAndWait(() -> {
      live.set(false);
      delayed.run();
      assertFalse(editor.hasTab(TARGET));
    });
    openTab(TARGET);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(editor.selectPath(SITE));
      editor.openFindingLocation(Optional.of(place(TARGET, 4)), live::get, results::add);
      assertEquals(SITE, editor.currentFile());
      assertTrue(results.isEmpty());
    });
  }

  @Test
  void supersedingTheOpenForARenameCompletesTheWaitingOperation() throws Exception {
    var result = new CompletableFuture<Refused>();
    SwingUtilities.invokeAndWait(() ->
        editor.renameElement(RENAME_SUBJECT, "replacement", (name, file) -> {}, result::complete));
    var delayed = delivery();
    SwingUtilities.invokeAndWait(() -> {
      editor.open(SITE, 1, 4);
      delayed.run();
      assertEquals(SITE, editor.currentFile());
      assertFalse(editor.hasTab(TARGET));
      assertTrue(result.isDone(), "the rename is waiting for the open result");
    });
    assertTrue(result.get(5, TimeUnit.SECONDS).message().contains("couldn’t open target.ae"));
    assertEquals(DESIGN, Files.readString(root.resolve(TARGET)));
  }

  private LanguageServer language() {
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "fileVersions" -> versions;
                  case "openDocument" -> versions.put(args[0].toString(), 1);
                  case "closeDocument" -> versions.remove(args[0].toString());
                  case "elements", "shownElements" -> elements;
                  case "retainedTarget" ->
                      Optional.of(new LanguageServer.ElementKey("target.ae", 0, 0, "binding"));
                  default -> method.invoke(unavailable, args);
                });
  }

  @Test
  void aFileOperationStartedByTheOpeningNotificationRefusesTheDiagnosticBeforeReading()
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var results = new ArrayList<DiagnosticNavigation>();
      editor.onStateChanged(() -> {
        if (editor.opening()) editor.setFileOperationBusy(true);
      });
      editor.openDiagnostic(place(TARGET, 4), results::add);
      assertEquals(List.of(DiagnosticNavigation.UNAVAILABLE), results);
      assertFalse(editor.opening());
      assertFalse(operations.pending());
      editor.setFileOperationBusy(false);
    });
  }

  @Test
  void focusThatSelectsAnotherTabCannotPublishTheLoadedDiagnostic() throws Exception {
    openTab(OTHER);
    var results = new ArrayList<DiagnosticNavigation>();
    SwingUtilities.invokeAndWait(() -> editor.openDiagnostic(place(TARGET, 4), results::add));
    var loaded = delivery();
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(
          new GrantedFocus(component -> {
            assertEquals(TARGET, editor.currentFile());
            assertTrue(editor.selectPath(SITE));
          }));
      try {
        loaded.run();
        assertEquals(SITE, editor.currentFile());
        assertEquals(List.of(DiagnosticNavigation.SUPERSEDED), results);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void aTabClosedFromItsSelectionListenerCannotPublishTheFinding() throws Exception {
    var results = new ArrayList<DiagnosticNavigation>();
    SwingUtilities.invokeAndWait(() -> {
      editor.onSelectedFileChanged(file -> {
        if (TARGET.equals(file)) assertTrue(editor.closeCurrent());
      });
      editor.openFindingLocation(Optional.of(place(TARGET, 4)), () -> true, results::add);
    });
    SwingUtilities.invokeAndWait(delivery());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(SITE, editor.currentFile());
      assertFalse(editor.hasTab(TARGET));
      assertTrue(results.isEmpty());
    });
  }

  @Test
  void ordinaryOpenCompletesInTheBackgroundWithoutTakingFocusOrAddingHistory() throws Exception {
    var completed = new CompletableFuture<Path>();
    SwingUtilities.invokeAndWait(() -> {
      editor.withoutFocus(
          () -> editor.openForDrawing(TARGET, () -> completed.complete(editor.currentFile())));
      editor.open(TARGET, 2, 1);
      editor.open(OTHER, 2, 1);
    });
    var target = delivery();
    var other = delivery();
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      List<Path> focused = new ArrayList<>();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(
          new GrantedFocus(component -> focused.add(editor.currentFile())));
      try {
        other.run();
        target.run();
        assertEquals(OTHER, completed.getNow(null));
        assertEquals(List.of(OTHER), focused);
        assertEquals(
            List.of(SITE, OTHER, TARGET),
            editor.openTabs().stream().map(tab -> tab.editor.file()).toList());
        assertTrue(editor.goBack());
        assertEquals(SITE, editor.currentFile());
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void aDrawingOpenTheEditorCannotTakeStillTellsItsCaller() throws Exception {
    var completed = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      operations.setFormatLocked(true);
      editor.openForDrawing(TARGET, completed::incrementAndGet);
      operations.setFormatLocked(false);
    });
    assertEquals(1, completed.get());
  }

  @Test
  void aRestoreRetryResumesTheSavedOrderAndSelectsTheSavedTab() throws Exception {
    Files.delete(root.resolve(TARGET));
    var done = new CompletableFuture<SiteState.Tabs>();
    var saved =
        new SiteState.Tabs(
            List.of(
                new SiteState.OpenTab("target.ae", 2, 1), new SiteState.OpenTab("other.ae", 1, 4)),
            "target.ae");
    SwingUtilities.invokeAndWait(() -> editor.restore(saved, () -> done.complete(editor.places())));
    SwingUtilities.invokeAndWait(delivery());
    var failure = delivery.failure.get(5, TimeUnit.SECONDS);
    assertEquals("Studio couldn’t open target.ae.", failure.headline());
    onEdt(() -> {
      assertFalse(done.isDone());
      assertFalse(editor.restoring());
      assertEquals(saved, editor.rememberedPlaces(saved));
      return null;
    });
    Files.writeString(root.resolve(TARGET), DESIGN);
    SwingUtilities.invokeAndWait(failure.retry());
    SwingUtilities.invokeAndWait(delivery());
    SwingUtilities.invokeAndWait(delivery());
    var restored = done.get(5, TimeUnit.SECONDS);
    assertEquals(
        List.of(
            new SiteState.OpenTab("site.ae", 1, 1),
            saved.open().getFirst(),
            saved.open().getLast()),
        restored.open());
    assertEquals(saved.active(), restored.active());
  }

  @Test
  void historyRetryCommitsTheOriginalMoveOnlyWhileItOwnsTheDestination() throws Exception {
    openTab(TARGET);
    SwingUtilities.invokeAndWait(() -> assertTrue(editor.closeCurrent()));
    Files.delete(root.resolve(TARGET));
    SwingUtilities.invokeAndWait(() -> assertTrue(editor.goForward()));
    SwingUtilities.invokeAndWait(delivery());
    var failure = delivery.failure.get(5, TimeUnit.SECONDS);
    Files.writeString(root.resolve(TARGET), DESIGN);
    SwingUtilities.invokeAndWait(failure.retry());
    SwingUtilities.invokeAndWait(delivery());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(TARGET, editor.currentFile());
      assertFalse(editor.canGoForward());
      assertTrue(editor.goBack());
      failure.retry().run();
      assertEquals(SITE, editor.currentFile());
      assertFalse(editor.opening());
      assertTrue(editor.canGoForward());
    });
  }

  private static final class GrantedFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private final Consumer<Component> onGrant;

    GrantedFocus(Consumer<Component> onGrant) {
      this.onGrant = onGrant;
    }

    @Override
    public void grant(Component target) {
      onGrant.accept(target);
    }
  }

  private EditorPanel.Tab openTab(Path file) throws Exception {
    var opened = new CompletableFuture<EditorPanel.Tab>();
    SwingUtilities.invokeAndWait(
        () -> editor.openForDrawing(file, () -> opened.complete(editor.current())));
    SwingUtilities.invokeAndWait(delivery());
    return opened.get(5, TimeUnit.SECONDS);
  }

  private Runnable delivery() throws Exception {
    var next = delivery.results.poll(5, TimeUnit.SECONDS);
    assertNotNull(next, "the file worker did not reach delivery");
    return next;
  }

  private static DiagnosticLocation place(Path file, int column) {
    return new DiagnosticLocation(file, 1, column, column);
  }

  private static final class HeldOpenDelivery extends EditorOpenDelivery {
    private final LinkedBlockingQueue<Runnable> results = new LinkedBlockingQueue<>();
    private final CompletableFuture<Failure> failure = new CompletableFuture<>();

    @Override
    void post(Runnable delivery) {
      results.add(delivery);
    }

    @Override
    void failed(Component parent, Consumer<String> status, Failure problem) {
      failure.complete(problem);
    }
  }
}
