package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceReloadTest {
  @TempDir Path directory;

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
        panel.saveDeliveryForTest(deliveries::add);
        view.closeDecisionForTest(() -> 0);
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
        panel.saveDeliveryForTest(deliveries::add);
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
        panel.saveDeliveryForTest(deliveries::add);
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
        panel.saveDeliveryForTest(saveDeliveries::add);
        panel.reloadDeliveryForTest(reloadDeliveries::add);
        view.closeDecisionForTest(() -> 0);
        view.conflictTestHook(path -> 1);
        view.saveFailureReporterForTest(outcome -> {
          saveFailure.set(outcome);
          failed.countDown();
        });
        view.reloadFailureReporterForTest(outcome -> {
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
        panel.saveDeliveryForTest(saveDeliveries::add);
        panel.reloadDeliveryForTest(reloadDeliveries::add);
        view.closeDecisionForTest(() -> 0);
        view.conflictTestHook(path -> 1);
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
        panel.reloadDeliveryForTest(task -> {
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
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy() && Path.of("other.ae").equals(panel.currentFile()))
            opened.countDown();
        });
        panel.open(Path.of("other.ae"));
      });
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      Files.writeString(file, "external");
      var delivery = new AtomicReference<Runnable>();
      var staged = new CountDownLatch(1);
      var outcome = new AtomicReference<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> {
        panel.selectPath(Path.of("site.ae"));
        panel.reloadDeliveryForTest(task -> {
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
        panel.reloadDeliveryForTest(deliveries::add);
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
        view.reloadTestHooks(
            path -> {
              prompted.set(path);
              return 2;
            },
            Runnable::run);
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
        view.reloadTestHooks(path -> 2, Runnable::run);
        view.run("file.reload");
        assertEquals("kept", area(panel).getText());
        assertTrue(panel.currentDirty());
      });
      var done = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy()) done.countDown();
        });
        view.reloadTestHooks(path -> 1, Runnable::run);
        view.run("file.reload");
      });
      assertTrue(done.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("original", area(panel).getText());
        area(panel).setText("saved");
      });
      var saved = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        view.reloadTestHooks(
            path -> 0,
            continuation -> {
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
        view.reloadTestHooks(
            path -> 0,
            continuation -> {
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
        view.reloadTestHooks(
            path -> 0,
            continuation -> {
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
        view.conflictTestHook(path -> {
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
        view.conflictTestHook(path -> {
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

  @Test
  void unmodifiedTabFollowsAFileReplacedOnDiskAndTheEngineGetsTheNewText() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var site = DemoSite.openLocal(directory);
    var view = workspace(site);
    var panel = find(view, EditorPanel.class);
    try {
      Files.writeString(directory.resolve("site.ae"), "replaced outside Studio");
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      var text = new AtomicReference<String>();
      do {
        Thread.sleep(50);
        SwingUtilities.invokeAndWait(() -> text.set(area(panel).getText()));
      } while (!text.get().equals("replaced outside Studio") && System.nanoTime() < deadline);
      assertEquals("replaced outside Studio", text.get());
      SwingUtilities.invokeAndWait(() -> assertFalse(panel.dirty()));
      assertEquals("replaced outside Studio", site.lsp().buffer(Path.of("site.ae")).orElseThrow());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void tabWithEditsKeepsThemWhenItsFileChangesOnDisk() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var view = workspace();
    var panel = find(view, EditorPanel.class);
    try {
      SwingUtilities.invokeAndWait(() -> area(panel).setText("local edit"));
      Files.writeString(directory.resolve("site.ae"), "replaced outside Studio");
      SwingUtilities.invokeAndWait(panel::followDisk);
      // Let any reload the watcher started deliver before looking.
      Thread.sleep(500);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("local edit", area(panel).getText());
        assertTrue(panel.dirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView workspace() throws Exception {
    return workspace(DemoSite.openLocal(directory));
  }

  private WorkspaceView workspace(DemoSite site) throws Exception {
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
