package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.ContainerOrderFocusTraversalPolicy;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultEditorKit;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceQuitTest {
  @TempDir Path directory;

  @Test
  void discardAppliesOnlyToTheRevisionNamedByThePrompt() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var standIns = new StandIns();
    var view = workspace(standIns);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var document = area(view.editorPanel());
        document.setText("prompted edits");
        standIns.closeSite.set(() -> {
          // A modal prompt runs a nested event loop, so other callbacks can still edit.
          document.setText("newer edits");
          return 1;
        });
        var cancelled = new AtomicInteger();
        view.requestClose(() -> fail("discarded a later revision"), cancelled::incrementAndGet);
        assertEquals(1, cancelled.get());
        assertEquals("newer edits", document.getText());
        assertTrue(view.editorPanel().dirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void cancellationPreservesBothDirtyWorkspacesAndLateEditsCancelCommit() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var firstStandIns = new StandIns();
    var first = workspace(firstStandIns);
    var secondStandIns = new StandIns();
    var second = workspace(secondStandIns);
    try {
      var firstEditor = SwingTestSignals.onEdt(() -> find(first, EditorPanel.class));
      var secondEditor = SwingTestSignals.onEdt(() -> find(second, EditorPanel.class));
      var coordinator = new QuitCoordinator();
      var closed = new AtomicBoolean();
      var cancelled = new AtomicBoolean();
      // A window answers a quit it agrees to only once its file operations are idle, in a later
      // event when one is still running. Wait for the answer rather than expect it at once.
      SwingUtilities.invokeAndWait(() -> {
        area(firstEditor).setText("first edits");
        area(secondEditor).setText("second edits");
        firstStandIns.closeSite.set(() -> 1);
        secondStandIns.closeSite.set(() -> 2);
        coordinator.register(done -> first.prepareQuit(done, () -> closed.set(true)));
        coordinator.register(done -> second.prepareQuit(done, () -> closed.set(true)));
        coordinator.requestQuit(() -> fail("quit completed"), () -> cancelled.set(true));
      });
      SwingTestSignals.awaitState(cancelled::get, "the quit to be cancelled", 30);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(closed.get());
        assertEquals("first edits", area(firstEditor).getText());
        assertEquals("second edits", area(secondEditor).getText());
        assertTrue(firstEditor.dirty());
        assertTrue(secondEditor.dirty());

        cancelled.set(false);
        secondStandIns.closeSite.set(() -> {
          area(firstEditor).setText("newer edits");
          return 1;
        });
        coordinator.requestQuit(() -> fail("quit completed"), () -> cancelled.set(true));
      });
      SwingTestSignals.awaitState(cancelled::get, "the late edit to cancel the quit", 30);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(closed.get());
        assertEquals("newer edits", area(firstEditor).getText());
        assertEquals("second edits", area(secondEditor).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        first.dispose();
        second.dispose();
      });
    }
  }

  /// A stroke made after a window approved closing is not in the kit's text when the quit commits,
  /// whether or not the kit already had unsaved painting that the builder chose to discard.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void lateKitPaintCancelsQuitAndUnchangedDiscardCanRetry(boolean unsaved) throws Exception {
    try (var first = KitSite.open(directory.resolve("first"), KitSite.TEXT);
        var second = KitSite.open(directory.resolve("second"), KitSite.TEXT)) {
      var kit = first.openGrid();
      if (unsaved) {
        KitSite.paint(kit);
        first.painted();
      }
      var coordinator = coordinator();
      var closed = new AtomicInteger();
      var cancelled = new AtomicBoolean();
      var completed = new AtomicBoolean();
      var askedAboutKit = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        area(second.view.editorPanel()).setText("second edits");
        first.standIns.closeSite.set(() -> {
          askedAboutKit.incrementAndGet();
          return 1;
        });
        second.standIns.closeSite.set(() -> {
          paintFirstCell(kit);
          return 1;
        });
        coordinator.register(done -> first.view.prepareQuit(done, closed::incrementAndGet));
        coordinator.register(done -> second.view.prepareQuit(done, closed::incrementAndGet));

        coordinator.requestQuit(() -> completed.set(true), () -> cancelled.set(true));

        assertTrue(cancelled.get());
        assertFalse(completed.get());
        assertEquals(0, closed.get());
        assertEquals(unsaved ? 1 : 0, askedAboutKit.get());
        assertTrue(kit.changed());
        assertEquals("wood", kit.kit().sections().getFirst().cell(0, 0));
      });
      first.painted();

      SwingUtilities.invokeAndWait(() -> {
        cancelled.set(false);
        second.standIns.closeSite.set(() -> 1);
        coordinator.requestQuit(() -> completed.set(true), () -> cancelled.set(true));
      });

      awaitState(completed::get, "the second try to quit", 10);
      assertFalse(cancelled.get());
      assertEquals(2, closed.get());
      assertEquals(KitSite.TEXT, first.text());
    }
  }

  @Test
  void aStrokeMadeWhileTheCloseQuestionIsUpKeepsTheSiteOpen() throws Exception {
    try (var site = KitSite.open(directory, KitSite.TEXT)) {
      var kit = site.openGrid();
      KitSite.paint(kit);
      site.painted();
      var closed = new CompletableFuture<Boolean>();
      SwingUtilities.invokeAndWait(() -> {
        site.standIns.closeSite.set(() -> {
          paintFirstCell(kit);
          return 1;
        });
        requestClose(site.view, false, closed);
        assertEquals(Boolean.FALSE, closed.getNow(null));
      });
      site.painted();

      var retried = new CompletableFuture<Boolean>();
      SwingUtilities.invokeAndWait(() -> {
        site.standIns.closeSite.set(() -> 1);
        requestClose(site.view, false, retried);
      });
      assertTrue(retried.get(5, TimeUnit.SECONDS));
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  /// A stroke the engine refuses, or one painted back, leaves the kit as it was approved. It still
  /// cancels the close that was under way, and only that one.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aStrokeThatComesToNothingCancelsOneCloseAndNotTheNext(boolean refused) throws Exception {
    try (var site = KitSite.open(directory, KitSite.TEXT)) {
      var kit = site.openGrid();
      KitSite.paint(kit);
      site.painted();
      var approved = site.tabText();
      var closed = new CompletableFuture<Boolean>();
      SwingUtilities.invokeAndWait(() -> {
        if (refused) site.engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
        site.standIns.closeSite.set(() -> {
          paintFirstCell(kit);
          if (!refused) {
            kit.chooseFill("stone");
            kit.paintCell();
          }
          return 1;
        });
        requestClose(site.view, false, closed);
        assertEquals(Boolean.FALSE, closed.getNow(null));
      });
      site.painted();
      assertEquals(approved, site.tabText());

      var retried = new CompletableFuture<Boolean>();
      SwingUtilities.invokeAndWait(() -> {
        site.standIns.closeSite.set(() -> 1);
        requestClose(site.view, false, retried);
      });
      assertTrue(retried.get(5, TimeUnit.SECONDS));
    }
  }

  private static void paintFirstCell(KitEditor kit) {
    kit.chooseFill("wood");
    kit.moveTo(0, 0);
    kit.paintCell();
  }

  private static QuitCoordinator coordinator() {
    return new QuitCoordinator(
        new ChildProcesses(ChildProcesses.Waits.DEFAULT),
        Runnable::run,
        Runnable::run,
        expired -> () -> {});
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void editingADesignDuringKitSaveCancelsTheClose(boolean quit) throws Exception {
    var design = Files.writeString(directory.resolve("site.ae"), "original");
    var standIns = new StandIns();
    var view = workspace(standIns);
    var closed = new CompletableFuture<Boolean>();
    try {
      var kit = openKit(view, directory, new TestKitFormat());
      var before = Files.readString(kit.editor().file());
      SwingUtilities.invokeAndWait(() -> {
        paint(kit.editor());
        standIns.closeSite.set(() -> 0);
        synchronized (kit.document()) {
          requestClose(view, quit, closed);
          assertTrue(kit.editor().saving(), "Save all has reached the kit write");
          area(find(view, EditorPanel.class)).setText("newer design edits");
        }
      });

      assertFalse(closed.get(5, TimeUnit.SECONDS));
      assertEquals("original", Files.readString(design));
      assertNotEquals(before, Files.readString(kit.editor().file()));
      SwingUtilities.invokeAndWait(() -> {
        var editor = find(view, EditorPanel.class);
        assertTrue(editor.dirty());
        assertEquals("newer design edits", area(editor).getText());
        assertFalse(kit.editor().changed());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"kitSave", "kit.save", "file.save", "unload", "kitSaveThenUnloadSave"})
  void kitSaveBlocksCloseAndInvalidatesPreparedQuitThroughUnload(String savePath) throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    try {
      var prepared = prepare(view);
      var format = new TestKitFormat();
      var kit = openKit(view, directory, format);
      var before = Files.readString(kit.editor().file());
      var close = new CompletableFuture<Boolean>();
      var quit = new CompletableFuture<Boolean>();
      boolean saveAgain = savePath.equals("kitSaveThenUnloadSave");
      SwingUtilities.invokeAndWait(() -> {
        paint(kit.editor());
        view.kitPanes()
            .unsavedDecisionForTest(message -> savePath.equals("unload") || saveAgain ? 0 : 1);
        synchronized (kit.document()) {
          if (!savePath.equals("unload")) {
            saveKit(view, kit.editor(), saveAgain ? "kitSave" : savePath);
            assertTrue(view.kitPanes().saving(), "the workspace tracks " + savePath);
          }
          if (saveAgain) {
            kit.editor().moveTo(1, 0);
            kit.editor().paintCell();
          }
          kit.offer().close();
          assertTrue(view.kitPanes().editors().isEmpty());
          assertTrue(kit.editor().saving());
          assertFalse(prepared.valid().getAsBoolean());
          requestClose(view, false, close);
          requestClose(view, true, quit);
          assertEquals(Boolean.FALSE, close.getNow(null));
          assertEquals(Boolean.FALSE, quit.getNow(null));
        }
      });

      awaitKitSave(view);
      var saved = Files.readString(kit.editor().file());
      assertNotEquals(before, saved);
      if (saveAgain) assertEquals("leg", format.read(saved).sections().getFirst().cells().get(1));
      var retry = prepare(view);
      assertNotNull(retry);
      assertTrue(ExtensionUiFixture.edt(() -> retry.valid().getAsBoolean()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void saveKit(WorkspaceView view, KitEditor editor, String savePath) {
    if (savePath.equals("kitSave")) {
      ((JButton) ExtensionUiFixture.named(editor, savePath)).doClick(0);
    } else {
      view.kitPanes().focusOwnerForTest(editor::grid);
      view.run(savePath);
    }
  }

  private static void requestClose(
      WorkspaceView view, boolean quit, CompletableFuture<Boolean> closed) {
    if (quit) {
      var coordinator =
          new QuitCoordinator(
              new ChildProcesses(ChildProcesses.Waits.DEFAULT),
              Runnable::run,
              Runnable::run,
              expired -> () -> {});
      coordinator.register(done -> view.prepareQuit(done, () -> {}));
      coordinator.requestQuit(() -> closed.complete(true), () -> closed.complete(false));
    } else {
      view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
    }
  }

  private static QuitCoordinator.PreparedClose prepare(WorkspaceView view) throws Exception {
    var result = new CompletableFuture<QuitCoordinator.PreparedClose>();
    SwingUtilities.invokeAndWait(() -> view.prepareQuit(result::complete, () -> {}));
    return result.get(5, TimeUnit.SECONDS);
  }

  private static void awaitKitSave(WorkspaceView view) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (ExtensionUiFixture.edt(() -> view.kitPanes().saving())) {
      assertTrue(System.nanoTime() < deadline, "the detached kit save finishes");
      Thread.sleep(10);
    }
  }

  private static void paint(KitEditor kit) {
    kit.chooseFill("leg");
    kit.paintCell();
    assertTrue(kit.changed());
  }

  private enum FirstSave {
    UNCONTESTED,
    OVERWRITE,
    RELOAD
  }

  @ParameterizedTest
  @CsvSource({
    "UNCONTESTED, later second edit",
    "UNCONTESTED, approved second edit",
    "OVERWRITE, later second edit",
    "RELOAD, later second edit"
  })
  void closeCannotSaveLaterEditsInAnUnvisitedTab(FirstSave firstSave, String laterText)
      throws Exception {
    var firstPath = Path.of("site.ae");
    var secondPath = Path.of("other.ae");
    var firstFile = Files.writeString(directory.resolve(firstPath), "first original");
    var secondFile = Files.writeString(directory.resolve(secondPath), "second original");
    var standIns = new StandIns();
    var view = workspace(standIns);
    var panel = view.editorPanel();
    var opened = new CountDownLatch(1);
    var writes = new LinkedBlockingQueue<Runnable>();
    var reloads = new LinkedBlockingQueue<Runnable>();
    var closed = new CompletableFuture<Boolean>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("approved first edit");
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && secondPath.equals(panel.currentFile())) opened.countDown();
        });
        panel.open(secondPath);
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      var secondArea = ExtensionUiFixture.edt(() -> area(panel));
      if (firstSave != FirstSave.UNCONTESTED) Files.writeString(firstFile, "external edit");
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("approved second edit");
        EditorTestHooks.saveDelivery(panel, writes::add);
        EditorTestHooks.reloadDelivery(panel, reloads::add);
        standIns.closeSite.set(() -> 0);
        standIns.saveConflict.set(path -> {
          assertEquals(firstPath, path);
          return firstSave == FirstSave.RELOAD ? 1 : 0;
        });
        requestClose(view, false, closed);
      });

      var first = takeDelivery(writes);
      if (firstSave != FirstSave.UNCONTESTED) {
        SwingUtilities.invokeAndWait(first);
        first = takeDelivery(firstSave == FirstSave.RELOAD ? reloads : writes);
      }
      var delivery = first;
      SwingUtilities.invokeAndWait(() -> {
        // Keep the reload target selected so its selection guard can still accept the read.
        if (firstSave != FirstSave.RELOAD) assertTrue(panel.selectPath(secondPath));
        secondArea.setText("edit while the first file is saving");
        secondArea.setText(laterText);
        // Let any write the batch starts after this delivery complete normally.
        EditorTestHooks.saveDelivery(panel, SwingUtilities::invokeLater);
        delivery.run();
      });

      assertFalse(closed.get(5, TimeUnit.SECONDS), "Close must cancel for the unapproved revision");
      assertEquals("second original", Files.readString(secondFile));
      assertEquals(
          firstSave == FirstSave.RELOAD ? "external edit" : "approved first edit",
          Files.readString(firstFile));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.selectPath(secondPath));
        assertTrue(panel.currentDirty());
        assertEquals(laterText, area(panel).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static Runnable takeDelivery(LinkedBlockingQueue<Runnable> deliveries) throws Exception {
    var delivery = deliveries.poll(5, TimeUnit.SECONDS);
    assertNotNull(delivery);
    return delivery;
  }

  @Test
  void quitAndFailedSaveShowEveryDirtyFileAndIdentifySitesWithTheSameName() throws Exception {
    var east = createRailYard("east");
    var west = createRailYard("west");
    var siteFile = Path.of("site.ae");
    var paths = new ArrayList<>(List.of(siteFile));
    for (int plot = 1; plot <= 7; plot++) paths.add(Path.of("plot-" + plot + ".ae"));
    paths.add(Path.of("design/" + "retaining-wall-".repeat(11) + "north-approach.ae"));
    for (var path : paths.subList(1, paths.size())) {
      Files.createDirectories(west.resolve(path).getParent());
      Files.writeString(west.resolve(path), "original");
    }

    var firstStandIns = new StandIns();
    var first =
        workspace(east, answeredInFileDialogs(firstStandIns.prompts()), firstStandIns.deliveries());
    var secondStandIns = new StandIns();
    var second =
        workspace(
            west, answeredInFileDialogs(secondStandIns.prompts()), secondStandIns.deliveries());
    try {
      editFilesForQuit(first, List.of(siteFile));
      editFilesForQuit(second, paths);
      var commits = new AtomicInteger();
      var firstPrompts = new ArrayList<DialogScaffold>();
      var secondPrompts = new ArrayList<DialogScaffold>();
      var reports = new ArrayList<DialogScaffold>();
      var coordinator =
          new QuitCoordinator(
              new ChildProcesses(ChildProcesses.Waits.DEFAULT),
              Runnable::run,
              Runnable::run,
              expired -> () -> {});
      SwingUtilities.invokeAndWait(() -> {
        coordinator.register(done -> first.prepareQuit(done, commits::incrementAndGet));
        coordinator.register(done -> second.prepareQuit(done, commits::incrementAndGet));
        firstStandIns.fileDialog.set((title, prompt) -> {
          assertEquals("Quit Assembly Studio", title);
          firstPrompts.add(prompt);
          assertInstanceOf(JButton.class, ExtensionUiFixture.named(prompt, "messageOption0"))
              .doClick(0);
        });
        secondStandIns.fileDialog.set((title, dialog) -> {
          if (title.equals("Save all")) {
            reports.add(dialog);
            dialog.closeButton().doClick(0);
            return;
          }
          assertEquals("Quit Assembly Studio", title);
          secondPrompts.add(dialog);
          (secondPrompts.size() == 1 ? dialog.closeButton() : dialog.primaryButton()).doClick(0);
        });
      });

      assertFalse(quitAndWait(coordinator));
      assertEquals(0, commits.get());
      assertDirty(first, List.of(siteFile));
      assertDirty(second, paths);
      var target = west.resolve(siteFile);
      Files.delete(target);
      Files.createDirectory(target);

      assertFalse(quitAndWait(coordinator));
      assertEquals(0, commits.get());
      assertDirty(first, List.of(siteFile));
      assertDirty(second, paths);
      assertEquals(1, reports.size());
      checkQuitFileDialogs(
          east, west, paths, firstPrompts.getFirst(), secondPrompts.get(1), reports.getFirst());

      Files.delete(target);
      Files.writeString(target, "original");
      assertTrue(quitAndWait(coordinator));
      assertEquals(2, commits.get());
      assertEquals("original", Files.readString(east.resolve(siteFile)));
      for (var path : paths) assertEquals("edited " + path, Files.readString(west.resolve(path)));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        first.dispose();
        second.dispose();
      });
    }
  }

  private Path createRailYard(String side) throws Exception {
    var site = Files.createDirectories(directory.resolve(side).resolve("rail-yard")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "original");
    return site;
  }

  private static void editFilesForQuit(WorkspaceView view, List<Path> paths) throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var editor = view.editorPanel();
    for (var path : paths) {
      SwingUtilities.invokeAndWait(() -> editor.open(path));
      SwingTestSignals.awaitState(
          () -> !editor.isBusy() && path.equals(editor.currentFile()), "open " + path);
      SwingUtilities.invokeAndWait(() -> area(editor).setText("edited " + path));
    }
  }

  private static boolean quitAndWait(QuitCoordinator coordinator) throws Exception {
    var quit = new CompletableFuture<Boolean>();
    SwingUtilities.invokeAndWait(
        () -> coordinator.requestQuit(() -> quit.complete(true), () -> quit.complete(false)));
    return quit.get(5, TimeUnit.SECONDS);
  }

  private static void assertDirty(WorkspaceView view, List<Path> paths) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertEquals(paths, editor.dirtyFiles());
      for (var path : paths) {
        assertTrue(editor.selectPath(path));
        assertEquals("edited " + path, area(editor).getText());
      }
    });
  }

  private static void checkQuitFileDialogs(
      Path east,
      Path west,
      List<Path> paths,
      DialogScaffold first,
      DialogScaffold second,
      DialogScaffold report)
      throws Exception {
    SwingTestSignals.onEdt(() -> {
      assertEquals(east.toString(), dialogText(first, "documentSitePath").getText());
      assertEquals(west.toString(), dialogText(second, "documentSitePath").getText());
      assertEquals(west.toString(), dialogText(report, "documentSitePath").getText());
      assertEquals("site.ae", dialogText(report, "failedSavePath").getText());
      assertEquals("file.save-all", report.primaryButton().getActionCommand());
      assertEquals(second.primaryButton(), second.defaultButton());
      return null;
    });
    assertScrollablePaths(second, paths);
    assertScrollablePaths(report, paths);
    ReviewScreenshotTest.shootEveryTheme(
        "quit-many-unsaved-files", second, SwingTestSignals.onEdt(() -> shortSize(second)));
    ReviewScreenshotTest.shootEveryTheme(
        "save-all-many-unsaved-files", report, SwingTestSignals.onEdt(() -> shortSize(report)));
  }

  private record FileListTail(JViewport viewport, Rectangle lastPath) {}

  private static void assertScrollablePaths(DialogScaffold dialog, List<Path> paths)
      throws Exception {
    var tail = SwingTestSignals.onEdt(() -> moveToLastPath(dialog, paths));
    // Swing publishes the caret's position to the viewport on the next event turn.
    SwingUtilities.invokeAndWait(() -> {
      var visible = tail.viewport().getViewRect();
      assertTrue(
          visible.contains(tail.lastPath()),
          () -> "Last path " + tail.lastPath() + " outside " + visible);
      tail.viewport().setViewPosition(new Point());
    });
  }

  private static FileListTail moveToLastPath(DialogScaffold dialog, List<Path> paths)
      throws BadLocationException {
    var root = new JPanel(new BorderLayout());
    root.setFocusCycleRoot(true);
    root.add(dialog);
    root.addNotify();
    try {
      ReviewScreenshotTest.capture(root, shortSize(dialog), () -> {});
      assertTrue(inTabOrder(root, dialog.closeButton(), dialogText(dialog, "unsavedPaths")));
    } finally {
      root.removeNotify();
      root.remove(dialog);
    }
    var files = dialogText(dialog, "unsavedPaths");
    assertEquals(paths.stream().map(SitePath::slashed).toList(), files.getText().lines().toList());
    assertFalse(files.isEditable());
    var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, files);
    assertNotNull(scroll);
    assertTrue(scroll.getVerticalScrollBar().isVisible());
    var start = files.modelToView2D(files.getLineStartOffset(paths.size() - 1));
    var end = files.modelToView2D(files.getDocument().getLength() - 1);
    assertTrue(end.getY() > start.getY(), "the long path wraps");
    assertTrue(end.getMaxX() <= files.getWidth(), "the end of the path fits horizontally");
    var viewport = scroll.getViewport();
    var last = SwingUtilities.convertRectangle(files, end.getBounds(), viewport.getView());
    assertFalse(viewport.getViewRect().contains(last));
    files
        .getActionMap()
        .get(DefaultEditorKit.endAction)
        .actionPerformed(new ActionEvent(files, ActionEvent.ACTION_PERFORMED, "end"));
    for (var button : dialog.closeButton().getParent().getComponents()) {
      var bounds = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), dialog);
      assertTrue(new Rectangle(dialog.getSize()).contains(bounds), button.getName());
    }
    return new FileListTail(viewport, last);
  }

  private static boolean inTabOrder(Container root, Component start, Component target) {
    var traversal = new ContainerOrderFocusTraversalPolicy();
    for (var next = traversal.getComponentAfter(root, start);
        next != null && next != start;
        next = traversal.getComponentAfter(root, next)) {
      if (next == target) return true;
    }
    return false;
  }

  private static Dimension shortSize(DialogScaffold dialog) {
    return new Dimension(dialog.getPreferredSize().width, 200);
  }

  private static Prose dialogText(DialogScaffold dialog, String name) {
    return assertInstanceOf(Prose.class, ExtensionUiFixture.named(dialog, name));
  }

  @Test
  void saveAllFailurePreservesRemainingEditsAndQuitCanRetry() throws Exception {
    Path firstFile = directory.resolve("site.ae");
    Path secondFile = directory.resolve("other.ae");
    Files.writeString(firstFile, "first original");
    Files.writeString(secondFile, "second original");
    var standIns = new StandIns();
    var view = workspace(standIns);
    var panel = find(view, EditorPanel.class);
    var secondOpened = new CountDownLatch(1);
    var firstPrepared = new AtomicReference<QuitCoordinator.PreparedClose>();
    var firstPreparationDone = new CountDownLatch(1);
    var retryPrepared = new AtomicReference<QuitCoordinator.PreparedClose>();
    var retryPreparationDone = new CountDownLatch(1);
    var failures = new LinkedBlockingQueue<EditorPanel.SaveOutcome>();
    var committed = new AtomicBoolean();
    try {
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("first edits");
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            secondOpened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(secondOpened.await(5, TimeUnit.SECONDS));
      Files.delete(secondFile);
      Files.createDirectory(secondFile);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("second edits");
        standIns.closeSite.set(() -> 0);
        standIns.saveFailure.set(failures::add);
        view.prepareQuit(
            prepared -> {
              firstPrepared.set(prepared);
              firstPreparationDone.countDown();
            },
            () -> committed.set(true));
      });

      var failure = failures.poll(5, TimeUnit.SECONDS);
      assertNotNull(failure);
      assertTrue(firstPreparationDone.await(5, TimeUnit.SECONDS));
      assertEquals(Path.of("other.ae"), failure.path());
      assertNotNull(failure.error());
      assertNull(firstPrepared.get());
      assertFalse(committed.get());
      assertEquals("first edits", Files.readString(firstFile));
      assertTrue(Files.isDirectory(secondFile));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.selectPath(Path.of("site.ae")));
        assertFalse(panel.currentDirty());
        assertTrue(panel.selectPath(Path.of("other.ae")));
        assertTrue(panel.currentDirty());
        assertEquals("second edits", area(panel).getText());
      });

      Files.delete(secondFile);
      Files.writeString(secondFile, "second original");
      SwingUtilities.invokeAndWait(() ->
          view.prepareQuit(
              prepared -> {
                retryPrepared.set(prepared);
                retryPreparationDone.countDown();
              },
              () -> committed.set(true)));
      assertTrue(retryPreparationDone.await(5, TimeUnit.SECONDS));
      var prepared = retryPrepared.get();
      assertNotNull(prepared);
      assertEquals("second edits", Files.readString(secondFile));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(prepared.valid().getAsBoolean());
        prepared.commit().run();
        assertTrue(committed.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveAllFailsForADesignFileThatBecameALinkWithoutAskingAboutAConflict() throws Exception {
    Path secondFile = directory.resolve("other.ae");
    Path target = directory.resolve("elsewhere.txt");
    Files.writeString(directory.resolve("site.ae"), "first original");
    Files.writeString(secondFile, "second original");
    Files.writeString(target, "elsewhere");
    var standIns = new StandIns();
    var view = workspace(standIns);
    var panel = find(view, EditorPanel.class);
    var secondOpened = new CountDownLatch(1);
    var failures = new LinkedBlockingQueue<EditorPanel.SaveOutcome>();
    var committed = new AtomicBoolean();
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            secondOpened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(secondOpened.await(5, TimeUnit.SECONDS));
      Files.delete(secondFile);
      Files.createSymbolicLink(secondFile, target);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("second edits");
        standIns.closeSite.set(() -> 0);
        standIns.saveFailure.set(failures::add);
        view.prepareQuit(prepared -> {}, () -> committed.set(true));
      });

      var failure = failures.poll(5, TimeUnit.SECONDS);
      assertNotNull(failure);
      assertEquals(Path.of("other.ae"), failure.path());
      assertNotNull(failure.error());
      assertFalse(committed.get());
      assertTrue(Files.isSymbolicLink(secondFile));
      assertEquals("elsewhere", Files.readString(target));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private record OpenKit(KitEditor editor, StudioDocument document, KitPanes.Offer offer) {}

  private static OpenKit openKit(WorkspaceView view, Path site, TestKitFormat format)
      throws Exception {
    var relative = Path.of("stone.testkit");
    try (var source =
        WorkspaceQuitTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/extensions/span-site/kits/stone.testkit")) {
      assertNotNull(source);
      Files.copy(source, site.resolve(relative));
    }
    var document = StudioDocument.openInSite(site, relative);
    return ExtensionUiFixture.edt(() -> {
      var dock = view.dockHost();
      var sizes = dock.sizes();
      dock.hideTaskSlot();
      dock.sizes(sizes);
      var offer = view.kitPanes().offer("fixture", "Fixture", () -> Optional.of(format));
      return new OpenKit(offer.show(relative, document), document, offer);
    });
  }

  private WorkspaceView workspace() throws Exception {
    return workspace(directory);
  }

  private WorkspaceView workspace(StandIns standIns) throws Exception {
    return workspace(directory, standIns);
  }

  private WorkspaceView workspace(Path siteDirectory) throws Exception {
    return workspace(siteDirectory, WorkspaceView::new);
  }

  private WorkspaceView workspace(Path siteDirectory, StandIns standIns) throws Exception {
    return workspace(siteDirectory, standIns.prompts(), standIns.deliveries());
  }

  private WorkspaceView workspace(
      Path siteDirectory, WorkspacePrompts prompts, WorkspaceDeliveries deliveries)
      throws Exception {
    return workspace(
        siteDirectory,
        site -> {
          var mutations = new MutationRuns();
          return WorkspaceView.of(site)
              .mutationRuns(mutations)
              .prompts(prompts)
              .deliveries(deliveries)
              .build();
        });
  }

  /// Builds the window on the event thread and waits until its editor shows the site's file.
  private WorkspaceView workspace(Path siteDirectory, Function<DemoSite, WorkspaceView> build)
      throws Exception {
    var site = DemoSite.openLocal(siteDirectory);
    var ref = new AtomicReference<WorkspaceView>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = build.apply(site);
      ref.set(view);
      var editor = find(view, EditorPanel.class);
      view.onStateChanged(() -> {
        if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
      });
      if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    return ref.get();
  }

  private static RSyntaxTextArea area(EditorPanel panel) {
    var tabs = find(panel, JTabbedPane.class);
    return find(tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// The test's answers with none about closing the site or a failed save, so the window asks about
  /// both in the file dialog the test answers.
  private static WorkspacePrompts answeredInFileDialogs(WorkspacePrompts given) {
    return new WorkspacePrompts(
        null,
        given.reloadUnsaved(),
        given.saveConflict(),
        given.verificationClose(),
        given.followUpRead(),
        given.moveBlock(),
        given.newDesignFile(),
        given.newDesignFileDialog(),
        given.renameDialog(),
        given.fileDialog(),
        null,
        given.reloadFailure());
  }
}
