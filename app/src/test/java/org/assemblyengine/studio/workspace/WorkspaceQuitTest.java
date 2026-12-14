package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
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
    var view = workspace();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var document = area(view.editorPanel());
        document.setText("prompted edits");
        view.closeDecisionForTest(() -> {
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
    var first = workspace();
    var second = workspace();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var firstEditor = find(first, EditorPanel.class);
        var secondEditor = find(second, EditorPanel.class);
        area(firstEditor).setText("first edits");
        area(secondEditor).setText("second edits");
        first.closeDecisionForTest(() -> 1);
        second.closeDecisionForTest(() -> 2);
        var coordinator = new QuitCoordinator();
        var closed = new AtomicBoolean();
        var cancelled = new AtomicBoolean();
        coordinator.register(done -> first.prepareQuit(done, () -> closed.set(true)));
        coordinator.register(done -> second.prepareQuit(done, () -> closed.set(true)));
        coordinator.requestQuit(() -> fail("quit completed"), () -> cancelled.set(true));
        assertTrue(cancelled.get());
        assertFalse(closed.get());
        assertEquals("first edits", area(firstEditor).getText());
        assertEquals("second edits", area(secondEditor).getText());
        assertTrue(firstEditor.dirty());
        assertTrue(secondEditor.dirty());

        cancelled.set(false);
        second.closeDecisionForTest(() -> {
          area(firstEditor).setText("newer edits");
          return 1;
        });
        coordinator.requestQuit(() -> fail("quit completed"), () -> cancelled.set(true));
        assertTrue(cancelled.get());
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

  @Test
  void lateKitPaintCancelsQuitAndUnchangedDiscardCanRetry() throws Exception {
    var firstSite = Files.createDirectory(directory.resolve("first"));
    var secondSite = Files.createDirectory(directory.resolve("second"));
    Files.writeString(firstSite.resolve("site.ae"), "first original");
    Files.writeString(secondSite.resolve("site.ae"), "second original");
    var first = workspace(firstSite);
    var second = workspace(secondSite);
    try {
      var kit = openKit(first, firstSite, new TestKitFormat()).editor();
      var before = Files.readString(kit.file());
      SwingUtilities.invokeAndWait(() -> {
        kit.chooseFill("leg");
        kit.paintCell();
        assertTrue(kit.changed());
        first.closeDecisionForTest(() -> 1);
        area(find(second, EditorPanel.class)).setText("second edits");
        second.closeDecisionForTest(() -> {
          kit.moveTo(1, 0);
          kit.paintCell();
          return 1;
        });
        var coordinator =
            new QuitCoordinator(
                new ChildProcesses(ChildProcesses.Waits.DEFAULT),
                Runnable::run,
                Runnable::run,
                expired -> () -> {});
        var closed = new AtomicInteger();
        var cancelled = new AtomicBoolean();
        var completed = new AtomicBoolean();
        coordinator.register(done -> first.prepareQuit(done, closed::incrementAndGet));
        coordinator.register(done -> second.prepareQuit(done, closed::incrementAndGet));

        coordinator.requestQuit(() -> completed.set(true), () -> cancelled.set(true));

        assertTrue(cancelled.get());
        assertFalse(completed.get());
        assertEquals(0, closed.get());
        assertTrue(kit.changed());
        assertEquals("leg", kit.kit().sections().getFirst().cells().get(1));

        cancelled.set(false);
        second.closeDecisionForTest(() -> 1);
        coordinator.requestQuit(() -> completed.set(true), () -> cancelled.set(true));

        assertFalse(cancelled.get());
        assertTrue(completed.get());
        assertEquals(2, closed.get());
      });
      assertEquals(before, Files.readString(kit.file()));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        first.dispose();
        second.dispose();
      });
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void editingADesignDuringKitSaveCancelsTheClose(boolean quit) throws Exception {
    var design = Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var closed = new CompletableFuture<Boolean>();
    try {
      var kit = openKit(view, directory, new TestKitFormat());
      var before = Files.readString(kit.editor().file());
      SwingUtilities.invokeAndWait(() -> {
        paint(kit.editor());
        view.closeDecisionForTest(() -> 0);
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
      var registration =
          ExtensionUiFixture.edt(() -> view.kitPanes().offer("fixture", "Fixture", format));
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
          registration.close();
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
    var view = workspace();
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
        panel.saveDeliveryForTest(writes::add);
        panel.reloadDeliveryForTest(reloads::add);
        view.closeDecisionForTest(() -> 0);
        view.conflictTestHook(path -> {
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
        panel.saveDeliveryForTest(SwingUtilities::invokeLater);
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
  void saveAllFailurePreservesRemainingEditsAndQuitCanRetry() throws Exception {
    Path firstFile = directory.resolve("site.ae");
    Path secondFile = directory.resolve("other.ae");
    Files.writeString(firstFile, "first original");
    Files.writeString(secondFile, "second original");
    var view = workspace();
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
        view.closeDecisionForTest(() -> 0);
        view.saveFailureReporterForTest(failures::add);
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
    var view = workspace();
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
        view.closeDecisionForTest(() -> 0);
        view.saveFailureReporterForTest(failures::add);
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

  private record OpenKit(KitEditor editor, StudioDocument document) {}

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
    var editor =
        ExtensionUiFixture.edt(() -> {
          var dock = view.dockHost();
          var sizes = dock.sizes();
          dock.hideTaskSlot();
          dock.sizes(sizes);
          return view.kitPanes().show(format, relative, document);
        });
    return new OpenKit(editor, document);
  }

  private WorkspaceView workspace() throws Exception {
    return workspace(directory);
  }

  private WorkspaceView workspace(Path siteDirectory) throws Exception {
    var site = DemoSite.openLocal(siteDirectory);
    var ref = new AtomicReference<WorkspaceView>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(site);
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
}
