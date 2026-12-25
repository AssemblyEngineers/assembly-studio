package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.diff.TextDiff;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.editor.TabRevisions;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceReloadTest {
  @TempDir Path directory;
  private final StandIns standIns = new StandIns();

  @Test
  void reloadPromptsOnlyWhenTheCurrentTabIsDirty() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var reload = org.assemblyengine.studio.actions.Actions.get("file.reload");
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Reload file", view.actionName(reload));
        area(view.editorPanel()).setText("unsaved edit");
        assertEquals("Reload file…", view.actionName(reload));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveAllCompletesWhenBuffersRemainUnchanged() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
    var finished = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("saved edit");
        panel.saveAll(result -> {
          outcome.set(result);
          finished.countDown();
        });
      });
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      assertEquals(EditorPanel.SaveCompletion.COMPLETE, outcome.get().completion());
      assertEquals(
          org.assemblyengine.studio.documents.StudioDocument.SaveResult.SAVED,
          outcome.get().result());
      SwingUtilities.invokeAndWait(() -> assertFalse(panel.dirty()));
      assertEquals("saved edit", Files.readString(directory.resolve("site.ae")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveAllCancelsCloseWhenNewerEditsRemain() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var deliveries = new LinkedBlockingQueue<Runnable>();
    var closed = new AtomicBoolean();
    var cancelled = new AtomicBoolean();
    try {
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(panel, deliveries::add);
        standIns.closeSite.set(() -> 0);
        area(panel).setText("first edit");
        view.requestClose(() -> closed.set(true), () -> cancelled.set(true));
      });
      var delivery = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(delivery);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("newer edit");
        delivery.run();
        assertFalse(closed.get());
        assertTrue(cancelled.get());
        assertTrue(panel.dirty());
        assertEquals("newer edit", area(panel).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveAllReportsEditsMadeDuringCurrentSave() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var deliveries = new LinkedBlockingQueue<Runnable>();
    var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(panel, deliveries::add);
        area(panel).setText("first edit");
        panel.saveAll(outcome::set);
      });
      var delivery = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(delivery);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("newer edit");
        delivery.run();
        assertEquals(EditorPanel.SaveCompletion.NEWER_EDITS, outcome.get().completion());
        assertTrue(panel.dirty());
        assertEquals("newer edit", area(panel).getText());
      });
      assertEquals("first edit", Files.readString(directory.resolve("site.ae")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveAllReportsEditsToEarlierTabWhileLaterTabSaves() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    Files.writeString(directory.resolve("other.ae"), "other");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var opened = new CountDownLatch(1);
    var deliveries = new LinkedBlockingQueue<Runnable>();
    var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("first edit");
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            opened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("other edit");
        EditorTestHooks.saveDelivery(panel, deliveries::add);
        panel.saveAll(outcome::set);
      });
      var first = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(first);
      SwingUtilities.invokeAndWait(first);
      var second = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(second);
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("site.ae"));
        area(panel).setText("newer edit");
        second.run();
        assertEquals(EditorPanel.SaveCompletion.NEWER_EDITS, outcome.get().completion());
        assertTrue(panel.dirty());
        assertEquals("newer edit", area(panel).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void reloadStartedBySaveNotificationStopsTheBatchOnce() throws Exception {
    var first = Path.of("site.ae");
    var second = Path.of("other.ae");
    Files.writeString(directory.resolve(first), "original");
    Files.writeString(directory.resolve(second), "other original");
    var operations = new SessionOperations();
    var view = workspace(DemoSite.openLocal(directory), operations);
    var panel = view.editorPanel();
    var opened = new CountDownLatch(1);
    var delivery = new CompletableFuture<Runnable>();
    var reloaded = new CompletableFuture<EditorPanel.SaveOutcome>();
    var outcomes = new ArrayList<EditorPanel.SaveOutcome>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("first edit");
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && second.equals(panel.currentFile())) opened.countDown();
        });
        panel.open(second);
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("other edit");
        assertTrue(panel.selectPath(first));
        EditorTestHooks.saveDelivery(panel, delivery::complete);
        panel.onStateChanged(() -> {
          if (panel.isBusy() || panel.currentDirty()) return;
          panel.onStateChanged(() -> {});
          panel.reloadCurrent(reloaded::complete);
        });
        panel.saveAll(outcomes::add);
      });
      var publish = delivery.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(panel, SwingUtilities::invokeLater);
        publish.run();
        assertTrue(panel.isBusy(), "The reload started inside the save notification");
      });
      assertNull(reloaded.get(5, TimeUnit.SECONDS).error());
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(1, outcomes.size(), "The interrupted save batch must finish once");
        assertEquals(second, outcomes.getFirst().path());
        assertEquals(EditorPanel.SaveCompletion.NOT_STARTED, outcomes.getFirst().completion());
        assertNotNull(outcomes.getFirst().error());
        assertTrue(panel.selectPath(second));
        assertEquals("other edit", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
      assertEquals("first edit", Files.readString(directory.resolve(first)));
      assertEquals("other original", Files.readString(directory.resolve(second)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private enum SaveBatch {
    ALL,
    CLOSE,
    DESIGN_FILES
  }

  @ParameterizedTest
  @EnumSource(SaveBatch.class)
  void editsInAnInitiallyCleanTabStayUnsavedAndPreventBatchSuccess(SaveBatch batch)
      throws Exception {
    var first = directory.resolve("site.ae");
    var unrelated = Path.of("other.ae");
    var second = directory.resolve(unrelated);
    Files.writeString(first, "original");
    Files.writeString(second, "other original");
    var view = workspace();
    var panel = view.editorPanel();
    var opened = new CompletableFuture<Void>();
    var delivery = new CompletableFuture<Runnable>();
    var outcome = new CompletableFuture<EditorPanel.SaveOutcome>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("first edit");
        panel.openForDrawing(unrelated, () -> opened.complete(null));
      });
      opened.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(unrelated, panel.currentFile());
        assertFalse(panel.currentDirty());
        EditorTestHooks.saveDelivery(panel, delivery::complete);
        switch (batch) {
          case ALL -> panel.saveAll(outcome::complete);
          case CLOSE -> panel.saveAll(TabRevisions.capture(panel.openTabs()), outcome::complete);
          case DESIGN_FILES -> panel.saveDesignFiles(outcome::complete);
        }
      });
      var publish = delivery.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("unrelated edit");
        EditorTestHooks.saveDelivery(panel, SwingUtilities::invokeLater);
        publish.run();
      });
      var saved = outcome.get(5, TimeUnit.SECONDS);
      assertEquals(EditorPanel.SaveCompletion.NEWER_EDITS, saved.completion());
      assertNull(saved.result());
      assertNull(saved.path(), "Only the final dirty check should find the unrelated edits");
      assertEquals("first edit", Files.readString(first));
      assertEquals("other original", Files.readString(second));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("unrelated edit", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveAllConflictRetryKeepsTheStartingRevisions() throws Exception {
    var first = directory.resolve("site.ae");
    var unrelated = Path.of("other.ae");
    var second = directory.resolve(unrelated);
    var remaining = Path.of("remaining.ae");
    var third = directory.resolve(remaining);
    Files.writeString(first, "original");
    Files.writeString(second, "other original");
    Files.writeString(third, "remaining original");
    var operations = new SessionOperations();
    var view = workspace(DemoSite.openLocal(directory), operations);
    var panel = view.editorPanel();
    var opened = new CompletableFuture<Void>();
    var remainingOpened = new CompletableFuture<Void>();
    var deliveries = new LinkedBlockingQueue<Runnable>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("first edit");
        panel.openForDrawing(unrelated, () -> opened.complete(null));
      });
      opened.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(
          () -> panel.openForDrawing(remaining, () -> remainingOpened.complete(null)));
      remainingOpened.get(5, TimeUnit.SECONDS);
      Files.writeString(first, "external edit");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(remaining, panel.currentFile());
        area(panel).setText("remaining edit");
        assertTrue(panel.selectPath(unrelated));
        EditorTestHooks.saveDelivery(panel, deliveries::add);
        standIns.saveConflict.set(file -> 0);
        view.run("file.save-all");
      });
      var conflict = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(conflict);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("unrelated edit");
        conflict.run();
      });
      var overwrite = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(overwrite);
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(panel, SwingUtilities::invokeLater);
        overwrite.run();
      });
      awaitIdle(operations);
      assertEquals("first edit", Files.readString(first));
      assertEquals("other original", Files.readString(second));
      assertEquals("remaining edit", Files.readString(third));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.selectPath(unrelated));
        assertEquals("unrelated edit", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void reloadPreservesDirtyBufferOnFailureAndRequiresDiscard() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && panel.currentFile() != null) opened.countDown();
        });
        panel.open(Path.of("site.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> area(panel).setText("my edits"));
      var refused = new AtomicReference<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> panel.reloadCurrent(refused::set));
      assertEquals(
          org.assemblyengine.studio.documents.StudioDocument.SaveResult.CONFLICT,
          refused.get().result());
      Files.delete(file);
      var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
      var finished = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() ->
          panel.discardAndReloadCurrent(result -> {
            outcome.set(result);
            finished.countDown();
          }));
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      assertNotNull(outcome.get().error());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("my edits", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void conflictReloadFailureUsesReloadGuidanceRetainsEditsAndCancelsClose() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var saveDeliveries = new LinkedBlockingQueue<Runnable>();
    var reloadDeliveries = new LinkedBlockingQueue<Runnable>();
    var reloadFailure = new AtomicReference<EditorPanel.SaveOutcome>();
    var saveFailure = new AtomicReference<EditorPanel.SaveOutcome>();
    var failed = new CountDownLatch(1);
    var closed = new AtomicBoolean();
    var cancelled = new AtomicBoolean();
    Path renamed = directory.resolve("renamed.ae");
    try {
      Files.move(file, renamed);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("my edits");
        EditorTestHooks.saveDelivery(panel, saveDeliveries::add);
        EditorTestHooks.reloadDelivery(panel, reloadDeliveries::add);
        standIns.closeSite.set(() -> 0);
        standIns.saveConflict.set(path -> 1);
        standIns.saveFailure.set(outcome -> {
          saveFailure.set(outcome);
          failed.countDown();
        });
        standIns.reloadFailure.set(outcome -> {
          reloadFailure.set(outcome);
          failed.countDown();
        });
        view.requestClose(() -> closed.set(true), () -> cancelled.set(true));
      });

      var saveDelivery = saveDeliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(saveDelivery);
      SwingUtilities.invokeAndWait(saveDelivery);
      var reloadDelivery = reloadDeliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(reloadDelivery);
      SwingUtilities.invokeAndWait(reloadDelivery);

      assertTrue(failed.await(5, TimeUnit.SECONDS));
      assertTrue(cancelled.get());
      assertFalse(closed.get());
      assertNull(saveFailure.get());
      assertEquals(Path.of("site.ae"), reloadFailure.get().path());
      assertInstanceOf(java.nio.file.NoSuchFileException.class, reloadFailure.get().error());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("my edits", area(panel).getText());
        assertTrue(panel.currentDirty());
        assertFalse(panel.isBusy());
      });
      assertEquals("original", Files.readString(renamed));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void conflictReloadReportsReloadedAndContinuesCloseWithoutFalseSavedStatus() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var saveDeliveries = new LinkedBlockingQueue<Runnable>();
    var reloadDeliveries = new LinkedBlockingQueue<Runnable>();
    var closed = new AtomicBoolean();
    var cancelled = new AtomicBoolean();
    try {
      Files.writeString(file, "external");
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("my edits");
        EditorTestHooks.saveDelivery(panel, saveDeliveries::add);
        EditorTestHooks.reloadDelivery(panel, reloadDeliveries::add);
        standIns.closeSite.set(() -> 0);
        standIns.saveConflict.set(path -> 1);
        view.requestClose(() -> closed.set(true), () -> cancelled.set(true));
      });

      var saveDelivery = saveDeliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(saveDelivery);
      SwingUtilities.invokeAndWait(saveDelivery);
      var reloadDelivery = reloadDeliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(reloadDelivery);
      SwingUtilities.invokeAndWait(reloadDelivery);

      SwingUtilities.invokeAndWait(() -> {
        assertTrue(closed.get());
        assertFalse(cancelled.get());
        assertEquals("external", area(panel).getText());
        assertFalse(panel.currentDirty());
        assertTrue(view.statusBar().message().startsWith("Reloaded "));
        assertNull(findLabel(view, "Saved"));
      });
      assertEquals("external", Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void lateReloadAfterEditAndRevertPreservesConflictBaseline() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      Files.writeString(file, "external");
      var delivery = new AtomicReference<Runnable>();
      var staged = new CountDownLatch(1);
      var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.reloadDelivery(
            panel,
            task -> {
              delivery.set(task);
              staged.countDown();
            });
        panel.reloadCurrent(outcome::set);
      });
      assertTrue(staged.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("temporary edit");
        area(panel).setText("original");
        delivery.get().run();
        assertEquals("original", area(panel).getText());
        assertEquals(
            org.assemblyengine.studio.documents.StudioDocument.SaveResult.CONFLICT,
            outcome.get().result());
        area(panel).setText("new edit");
      });
      var saved = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() ->
          panel.saveCurrent(result -> {
            outcome.set(result);
            saved.countDown();
          }));
      assertTrue(saved.await(5, TimeUnit.SECONDS));
      assertEquals(
          org.assemblyengine.studio.documents.StudioDocument.SaveResult.CONFLICT,
          outcome.get().result());
      assertEquals("external", Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void lateReloadAfterSelectionChangeDoesNotPublish() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    Files.writeString(directory.resolve("other.ae"), "other");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      // The file must be loaded before the test changes it on disk.
      SwingTestSignals.awaitState(
          () ->
              Path.of("site.ae").equals(panel.currentFile())
                  && !panel.isBusy()
                  && "original".equals(area(panel).getText()),
          "site.ae to load");
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            opened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      // The window would otherwise notice the change and reload the unedited file by itself.
      SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
      Files.writeString(file, "external");
      var delivery = new AtomicReference<Runnable>();
      var staged = new CountDownLatch(1);
      var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("site.ae"));
        EditorTestHooks.reloadDelivery(
            panel,
            task -> {
              delivery.set(task);
              staged.countDown();
            });
        panel.reloadCurrent(outcome::set);
      });
      assertTrue(staged.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("other.ae"));
        delivery.get().run();
        assertEquals("other", area(panel).getText());
        assertEquals(
            org.assemblyengine.studio.documents.StudioDocument.SaveResult.CONFLICT,
            outcome.get().result());
        panel.selectPath(Path.of("site.ae"));
        assertEquals("original", area(panel).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void lateWorkspaceReloadReportsCancellationAndKeepsBuffer() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    Files.writeString(directory.resolve("other.ae"), "other");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    var deliveries = new LinkedBlockingQueue<Runnable>();
    try {
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            opened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("site.ae"));
        EditorTestHooks.reloadDelivery(panel, deliveries::add);
        view.run("file.reload");
      });
      var delivery = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(delivery);
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("other.ae"));
        panel.selectPath(Path.of("site.ae"));
        area(panel).setText("my edits");
        panel.selectPath(Path.of("other.ae"));
        delivery.run();
        assertEquals("other", area(panel).getText());
        assertNull(view.unavailableReason("status.retry"));
        var prompted = new AtomicReference<Path>();
        standIns.reloadUnsaved.set(path -> {
          prompted.set(path);
          return 2;
        });
        standIns.reloadAfterSave.set(Runnable::run);
        view.run("status.retry");
        assertEquals(Path.of("site.ae"), prompted.get());
        assertEquals("my edits", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void cleanReloadReadsExternalChanges() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && panel.currentFile() != null) opened.countDown();
        });
        panel.open(Path.of("site.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      Files.writeString(file, "external");
      var finished = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() ->
          panel.reloadCurrent(result -> {
            assertNull(result.error());
            finished.countDown();
          }));
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("external", area(panel).getText());
        assertFalse(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void dirtyReloadChoicesPreserveOrDiscardOrSave() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("kept");
        standIns.reloadUnsaved.set(path -> 2);
        standIns.reloadAfterSave.set(Runnable::run);
        view.run("file.reload");
        assertEquals("kept", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
      var done = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy()) done.countDown();
        });
        standIns.reloadUnsaved.set(path -> 1);
        standIns.reloadAfterSave.set(Runnable::run);
        view.run("file.reload");
      });
      assertTrue(done.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("original", area(panel).getText());
        area(panel).setText("saved");
      });
      var saved = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        standIns.reloadUnsaved.set(path -> 0);
        standIns.reloadAfterSave.set(continuation -> {
          saved.countDown();
          continuation.run();
        });
        view.run("file.reload");
      });
      assertTrue(saved.await(5, TimeUnit.SECONDS));
      var reloaded = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        if (!panel.isBusy()) reloaded.countDown();
        else
          panel.onStateChanged(() -> {
            if (!panel.isBusy()) reloaded.countDown();
          });
      });
      assertTrue(reloaded.await(5, TimeUnit.SECONDS));
      assertEquals("saved", Files.readString(directory.resolve("site.ae")));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("saved", area(panel).getText());
        assertFalse(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveContinuationDoesNotReloadNewerEditsOrAnotherSelection() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    Files.writeString(directory.resolve("other.ae"), "other");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      var captured = new AtomicReference<Runnable>();
      var saved = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("first edit");
        standIns.reloadUnsaved.set(path -> 0);
        standIns.reloadAfterSave.set(continuation -> {
          captured.set(continuation);
          saved.countDown();
        });
        view.run("file.reload");
      });
      assertTrue(saved.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("newer edit");
        captured.get().run();
        assertEquals("newer edit", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            opened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> panel.selectPath(Path.of("site.ae")));
      var second = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        standIns.reloadUnsaved.set(path -> 0);
        standIns.reloadAfterSave.set(continuation -> {
          captured.set(continuation);
          second.countDown();
        });
        view.run("file.reload");
      });
      assertTrue(second.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("other.ae"));
        captured.get().run();
        assertEquals(Path.of("other.ae"), panel.currentFile());
        assertEquals("other", area(panel).getText());
        assertFalse(panel.isBusy());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void conflictChoiceCannotDiscardNewerEdits() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      SwingUtilities.invokeAndWait(() -> area(panel).setText("first edit"));
      Files.writeString(file, "external");
      var decided = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        standIns.saveConflict.set(path -> {
          area(panel).setText("newer edit");
          decided.countDown();
          return 1;
        });
        view.run("file.save");
      });
      assertTrue(decided.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("newer edit", area(panel).getText());
        assertTrue(panel.currentDirty());
        assertFalse(panel.isBusy());
      });
      assertEquals("external", Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void conflictChoiceCannotOverwriteAnotherSelectedTab() throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    Files.writeString(directory.resolve("other.ae"), "other");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            opened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("site.ae"));
        area(panel).setText("my edit");
      });
      Files.writeString(file, "external");
      var decided = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        standIns.saveConflict.set(path -> {
          panel.selectPath(Path.of("other.ae"));
          decided.countDown();
          return 0;
        });
        view.run("file.save");
      });
      assertTrue(decided.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Path.of("other.ae"), panel.currentFile());
        assertEquals("other", area(panel).getText());
        assertFalse(panel.isBusy());
        panel.selectPath(Path.of("site.ae"));
        assertEquals("my edit", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
      assertEquals("external", Files.readString(file));
      assertEquals("other", Files.readString(directory.resolve("other.ae")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest(name = "Second external save is preserved (closing = {0})")
  @ValueSource(booleans = {false, true})
  void conflictOverwritePreservesASecondExternalSave(boolean closing) throws Exception {
    Path file = directory.resolve("site.ae");
    Files.writeString(file, "original");
    var view = workspace();
    var panel = view.editorPanel();
    var deliveries = new LinkedBlockingQueue<Runnable>();
    var prompts = new ArrayList<Path>();
    var closeResult = new AtomicReference<Boolean>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("my edit");
      });
      Files.writeString(file, "version A");
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(panel, deliveries::add);
        standIns.saveConflict.set(path -> {
          prompts.add(path);
          assertDoesNotThrow(() -> Files.writeString(file, "version B"));
          return 0;
        });
        if (closing) {
          standIns.closeSite.set(() -> 0);
          view.requestClose(() -> closeResult.set(true), () -> closeResult.set(false));
        } else {
          view.run("file.save");
        }
      });

      var conflict = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(conflict);
      SwingUtilities.invokeAndWait(conflict);
      var overwrite = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(overwrite);
      SwingUtilities.invokeAndWait(overwrite);

      assertEquals("version B", Files.readString(file));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of(Path.of("site.ae")), prompts);
        assertEquals("my edit", area(panel).getText());
        assertTrue(panel.currentDirty());
        assertFalse(panel.isBusy());
        if (closing) assertEquals(Boolean.FALSE, closeResult.get());
        assertEquals(
            "site.ae changed again on disk. Your edits are still open.",
            view.statusBar().message());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void comparingTheBannerReturnsToTheDraftAndASecondDiskChangeRetiresTheOldAnswers()
      throws Exception {
    var file = Files.writeString(directory.resolve("site.ae"), "original\n");
    var other = Path.of("other.ae");
    Files.writeString(directory.resolve(other), "other file\n");
    var view = workspace();
    var editor = view.editorPanel();
    String draft = "my unsaved draft\n";
    String first = "first external edit\r\n";
    String second = "second external edit\n";
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        editor.open(other);
      });
      awaitState(() -> other.equals(editor.currentFile()), "another source tab");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(editor.selectPath(Path.of("site.ae")));
        setSelectedDraft(editor, draft);
      });
      Files.writeString(file, first);
      SwingUtilities.invokeAndWait(editor::followDisk);
      awaitState(editor::currentChangedOnDisk, "the first disk conflict");

      var banner = onEdt(() -> (Container) named(editor, "editorDiskChanged"));
      var compare = onEdt(() -> actionButton(banner, EditorPanel.COMPARE_WITH_DISK));
      var reload = onEdt(() -> actionButton(banner, EditorPanel.RELOAD_FROM_DISK));
      var keep = onEdt(() -> actionButton(banner, EditorPanel.KEEP_MY_VERSION));
      SwingUtilities.invokeAndWait(() -> {
        compare.doClick(0);
        assertComparison(editor, first, draft);
        assertSelectedDraft(editor, draft);
      });
      assertArrayEquals(first.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
      SwingUtilities.invokeAndWait(() -> {
        pressComparisonEscape(editor);
        assertSelectedDraft(editor, draft);
        compare.doClick(0);
      });
      assertArrayEquals(first.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));

      Files.writeString(file, second);
      SwingUtilities.invokeAndWait(editor::followDisk);
      awaitState(
          () -> !editor.comparing() && second.equals(editor.current().buffer.diskChange()),
          "the second disk conflict replacing the comparison");
      SwingUtilities.invokeAndWait(() -> {
        compare.doClick(0);
        reload.doClick(0);
        keep.doClick(0);
        assertFalse(editor.comparing());
        assertFalse(editor.isBusy());
        assertEquals(second, editor.current().buffer.diskChange());
        assertSelectedDraft(editor, draft);
        view.run(EditorPanel.COMPARE_WITH_DISK);
        assertComparison(editor, second, draft);
        view.run("file.next-tab");
        assertEquals(other, editor.currentFile());
        assertFalse(editor.comparing());
        assertEquals("other file\n", area(editor).getText());
        assertTrue(editor.selectPath(Path.of("site.ae")));
        assertSelectedDraft(editor, draft);
      });
      assertArrayEquals(second.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = DocumentDialogs.Conflict.class,
      names = {"COMPARE", "RELOAD", "OVERWRITE"})
  void saveConflictComparisonFollowsTheCapturedRevision(DocumentDialogs.Conflict nextChoice)
      throws Exception {
    var file = Files.writeString(directory.resolve("site.ae"), "original\n");
    var view = workspace();
    var editor = view.editorPanel();
    String draft = "my unsaved draft\n";
    String first = "first external edit\n";
    String second = "second external edit\n";
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        setSelectedDraft(editor, draft);
      });
      Files.writeString(file, first);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(editor.currentChangedOnDisk());
        standIns.saveConflict.set(WorkspaceReloadTest::chooseCompare);
        view.run("file.save");
      });
      awaitState(editor::comparing, "the comparison opened from Save");
      SwingUtilities.invokeAndWait(() -> {
        assertComparison(editor, first, draft);
        assertSelectedDraft(editor, draft);
      });
      assertArrayEquals(first.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));

      if (nextChoice == DocumentDialogs.Conflict.OVERWRITE) {
        SwingUtilities.invokeAndWait(() -> {
          standIns.saveConflict.set(path -> 0);
          view.run("file.save");
        });
        awaitState(() -> !editor.currentDirty(), "the approved overwrite");
        SwingUtilities.invokeAndWait(() -> assertFalse(editor.comparing()));
        assertArrayEquals(draft.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
        return;
      }

      SwingUtilities.invokeAndWait(() -> {
        pressComparisonEscape(editor);
        assertSelectedDraft(editor, draft);
        standIns.saveConflict.set(path -> {
          assertDoesNotThrow(() -> Files.writeString(file, second));
          return nextChoice == DocumentDialogs.Conflict.COMPARE ? chooseCompare(path) : 1;
        });
        view.run("file.save");
      });
      awaitState(
          () -> second.equals(editor.current().buffer.diskChange()),
          "the new conflict after the prompt's revision expired");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(editor.comparing());
        assertFalse(editor.isBusy());
        assertSelectedDraft(editor, draft);
      });
      assertArrayEquals(second.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void saveConflictExplainsWhenTheDiskCopyCannotBeComparedAsText() throws Exception {
    var file = Files.writeString(directory.resolve("site.ae"), "original\n");
    var view = workspace();
    var editor = view.editorPanel();
    byte[] invalidUtf8 = {(byte) 0xff};
    String draft = "my unsaved draft\n";
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        setSelectedDraft(editor, draft);
        standIns.saveConflict.set(WorkspaceReloadTest::chooseCompare);
      });
      Files.write(file, invalidUtf8);
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      awaitState(
          () -> "Studio couldn’t read the file on disk as text.".equals(view.statusBar().message()),
          "an explanation in the status bar");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(editor.comparing());
        assertSelectedDraft(editor, draft);
      });
      assertArrayEquals(invalidUtf8, Files.readAllBytes(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static int chooseCompare(Path path) {
    var decision = new AtomicInteger(-1);
    var dialog = WorkspaceView.saveConflictChoice(path, decision::set);
    var compare = actionButton(dialog, EditorPanel.COMPARE_WITH_DISK);
    assertNotNull(compare);
    compare.doClick(0);
    assertTrue(dialog.dismissed());
    return decision.get();
  }

  private static JButton actionButton(Container root, String id) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && id.equals(button.getClientProperty("studio.actionId")))
        return button;
      if (child instanceof Container container) {
        var button = actionButton(container, id);
        if (button != null) return button;
      }
    }
    return null;
  }

  private static void setSelectedDraft(EditorPanel editor, String text) {
    var source = area(editor);
    source.setText(text);
    source.setCaretPosition(7);
    source.moveCaretPosition(3);
  }

  private static void assertSelectedDraft(EditorPanel editor, String text) {
    var source = area(editor);
    assertEquals(text, source.getText());
    assertEquals(3, source.getCaret().getDot());
    assertEquals(7, source.getCaret().getMark());
    assertTrue(editor.currentDirty());
  }

  private static void assertComparison(EditorPanel editor, String disk, String draft) {
    assertTrue(editor.comparing());
    var diff = find(editor, DiffView.class);
    assertNotNull(diff);
    assertEquals(TextDiff.of(disk, draft).rows(), diff.diff().rows());
    assertFalse(find(diff, RSyntaxTextArea.class).isEditable());
  }

  private static void pressComparisonEscape(EditorPanel editor) {
    var diff = find(editor, DiffView.class);
    var text = find(diff, RSyntaxTextArea.class);
    var card = (JComponent) diff.getParent();
    var key = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
    var action = card.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
    var pressed =
        new KeyEvent(text, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
    assertTrue(SwingUtilities.notifyAction(card.getActionMap().get(action), key, pressed, card, 0));
    assertFalse(editor.comparing());
  }

  private enum WatcherBatch {
    BEFORE_SAVE,
    DURING_SAVE
  }

  @ParameterizedTest
  @EnumSource(WatcherBatch.class)
  void watcherBatchAroundSaveReconcilesTheOtherTabAndEngineBuffer(WatcherBatch batch)
      throws Exception {
    var savedPath = Path.of("site.ae");
    var changedPath = Path.of("other.ae");
    var savedFile = Files.writeString(directory.resolve(savedPath), "original");
    var changedFile = Files.writeString(directory.resolve(changedPath), "other original");
    var site = DemoSite.openLocal(directory);
    var operations = new SessionOperations();
    var view = workspace(site, operations);
    var panel = view.editorPanel();
    var opened = new CountDownLatch(1);
    var reloaded = new CountDownLatch(1);
    var deliveries = new LinkedBlockingQueue<Runnable>();
    var external = "replaced outside Studio";
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("saved edit");
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && changedPath.equals(panel.currentFile())) opened.countDown();
          if (changedPath.equals(panel.currentFile()) && external.equals(area(panel).getText()))
            reloaded.countDown();
        });
        panel.open(changedPath);
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      if (batch == WatcherBatch.BEFORE_SAVE) Files.writeString(changedFile, "staged disk text");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("other original", area(panel).getText());
        assertTrue(panel.selectPath(savedPath));
        EditorTestHooks.saveDelivery(panel, deliveries::add);
        // The watcher uses followDisk. In this case the read is queued before the save, and
        // its EDT delivery sees the save in progress.
        if (batch == WatcherBatch.BEFORE_SAVE) panel.followDisk();
        view.run("file.save");
        assertTrue(panel.selectPath(changedPath));
      });
      var delivery = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(delivery);
      Files.writeString(changedFile, external);

      // Another window's write can keep the session reserved after this editor finishes saving.
      var otherWrite = ExtensionUiFixture.edt(operations::begin);
      try {
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(panel.isBusy());
          if (batch == WatcherBatch.DURING_SAVE) panel.followDisk();
          assertEquals("other original", area(panel).getText());
          delivery.run();
        });

        assertTrue(reloaded.await(5, TimeUnit.SECONDS), "The single watcher batch reaches the tab");
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(changedPath, panel.currentFile());
          assertEquals(external, area(panel).getText());
          assertFalse(panel.dirty());
          assertEquals(external, site.lsp().buffer(changedPath).orElseThrow());
        });
      } finally {
        SwingUtilities.invokeAndWait(() -> {
          otherWrite.workerExited();
          otherWrite.published();
        });
      }
      assertEquals("saved edit", Files.readString(savedFile));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void manualRefreshCoalescesThroughReleaseAndChecksTheReconciledBuffer() throws Exception {
    var path = Path.of("site.ae");
    var file = Files.writeString(directory.resolve(path), "original");
    var site = DemoSite.openLocal(directory);
    var operations = new SessionOperations();
    var rechecked = new ArrayList<String>();
    var server = recordEngineRechecks(site.lsp(), path, rechecked);
    var panel =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor = new EditorPanel(site, ignored -> {}, ignored -> null, operations, server);
          editor.open(path);
          return editor;
        });
    try {
      awaitIdle(operations);
      Files.writeString(file, "external text");
      SwingUtilities.invokeAndWait(() -> {
        operations.setFormatLocked(true);
        try {
          panel.refreshOpenFilesFromDisk();
          panel.followDisk();
          panel.refreshOpenFilesFromDisk();
          assertEquals("original", area(panel).getText());
          assertTrue(rechecked.isEmpty());
        } finally {
          operations.setFormatLocked(false);
        }
      });
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("external text"), rechecked);
        assertEquals("external text", area(panel).getText());
        assertFalse(panel.dirty());
        panel.refreshOpenFilesFromDisk();
      });
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("external text", "external text"), rechecked);
        assertFalse(operations.pending(), "An unchanged read leaves the session idle");
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
      site.lsp().close();
    }
  }

  private static LanguageServer recordEngineRechecks(
      LanguageServer delegate, Path path, List<String> rechecked) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (method.getName().equals("watchedFilesChanged"))
                rechecked.add(delegate.buffer(path).orElseThrow());
              return method.invoke(delegate, args);
            });
  }

  private static void awaitIdle(SessionOperations operations) throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }

  private enum DiskRefresh {
    WATCHER,
    COMMAND
  }

  @ParameterizedTest
  @EnumSource(DiskRefresh.class)
  void unmodifiedTabFollowsAFileReplacedOnDiskAndTheEngineGetsTheNewText(DiskRefresh source)
      throws Exception {
    var path = Path.of("site.ae");
    var file = Files.writeString(directory.resolve(path), "original");
    var site = DemoSite.openLocal(directory);
    var view = workspace(site);
    var editor = view.editorPanel();
    var external = "replaced outside Studio";
    var reloaded = new CountDownLatch(1);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        if (source == DiskRefresh.COMMAND) view.stopWatchingSiteForTest();
        editor.onStateChanged(() -> {
          if (external.equals(editor.currentText())) reloaded.countDown();
        });
      });

      Files.writeString(file, external);
      if (source == DiskRefresh.COMMAND) {
        SwingUtilities.invokeAndWait(() -> {
          assertNull(view.unavailableReason("file.refresh-site"));
          view.run("file.refresh-site");
        });
      }

      assertTrue(reloaded.await(10, TimeUnit.SECONDS), () -> "Refresh from " + source);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(external, editor.currentText());
        assertFalse(editor.dirty());
        assertEquals(external, site.lsp().buffer(path).orElseThrow());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void tabWithEditsKeepsThemWhenItsFileChangesOnDisk() throws Exception {
    var path = Path.of("site.ae");
    var file = Files.writeString(directory.resolve(path), "original");
    var operations = new SessionOperations();
    var site = DemoSite.openLocal(directory);
    var view = workspace(site, operations);
    var panel = view.editorPanel();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        area(panel).setText("local edit");
      });
      Files.writeString(file, "replaced outside Studio");
      SwingUtilities.invokeAndWait(panel::followDisk);
      awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("local edit", panel.currentText());
        assertTrue(panel.dirty());
        assertEquals("local edit", site.lsp().buffer(path).orElseThrow());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView workspace() throws Exception {
    return workspace(DemoSite.openLocal(directory));
  }

  private WorkspaceView workspace(DemoSite site) throws Exception {
    return workspace(site, new SessionOperations());
  }

  private WorkspaceView workspace(DemoSite site, SessionOperations operations) throws Exception {
    var ref = new AtomicReference<WorkspaceView>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      var view =
          WorkspaceView.of(site)
              .mutationRuns(mutations)
              .operations(operations)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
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

  private static javax.swing.JLabel findLabel(Component component, String text) {
    if (component instanceof javax.swing.JLabel label && text.equals(label.getText())) return label;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = findLabel(child, text);
        if (found != null) return found;
      }
    }
    return null;
  }
}
