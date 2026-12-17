package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionOperationsTest {
  @TempDir Path root;
  private final StandIns standIns = new StandIns();

  @Test
  void checkpointAdmissionWaitsForTheFormatOwnerAndThenHoldsTheSiteUntilPublished()
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var operations = new SessionOperations();
      var site = new SessionOperations.Activity();
      var admitted = new AtomicReference<SessionOperations.Token>();
      operations.setFormatLocked(true);
      operations.reserveWrite(site, admitted::set);
      assertNull(admitted.get());
      operations.setFormatLocked(false);
      assertTrue(site.pending());
      assertTrue(operations.writing());
      admitted.get().workerExited();
      assertTrue(site.pending());
      admitted.get().published();
      assertFalse(site.pending());
      assertFalse(operations.pending());
    });
  }

  @Test
  void aReadIsPendingButNotWritingAndAWriteBesideItIsAnnounced() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var operations = new SessionOperations();
      var announced = new int[1];
      operations.onAvailabilityChanged(() -> announced[0]++);
      var read = operations.beginRead();
      assertTrue(operations.pending());
      assertFalse(operations.writing(), "Reading open files back must not hold Undo");
      assertEquals(1, announced[0]);
      var write = operations.begin();
      assertTrue(operations.writing());
      assertEquals(2, announced[0], "A write beside a read is announced as it starts");
      write.workerExited();
      write.published();
      assertFalse(operations.writing());
      assertTrue(operations.pending());
      assertEquals(3, announced[0], "and again when it is released");
      read.workerExited();
      read.published();
      assertFalse(operations.pending());
      assertEquals(4, announced[0]);
    });
  }

  @Test
  void onlyTheSiteWithAQueuedWriteMustStayOpen(@TempDir Path otherSite) throws Exception {
    var registry = new SessionOperations();
    var runs = new MutationRuns();
    var first = workspace(root, registry, runs);
    var second = workspace(otherSite, registry, runs);
    var target = Files.writeString(root.toRealPath().resolve("other.ae"), "other");
    var release = new CompletableFuture<Void>();
    var published = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    try {
      var range =
          new WorkspaceEdit.Range(
              new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, 5));
      var replacement = new WorkspaceEdit.TextEdit(range, "changed");
      var file = new WorkspaceEdit.FileEdit(target.toUri().toString(), null, List.of(replacement));
      var edit = new WorkspaceEdit(List.of(file));
      SwingUtilities.invokeAndWait(() -> {
        first.editorPanel().siteIo(release::join, ignored -> {});
        first.editorPanel().applyWorkspaceEdit(edit, published::complete);
        assertFalse(first.editorPanel().isBusy(), "Typing stays available while the edit waits");
        assertTrue(canClose(second));
        assertFalse(canClose(first), "Close would leave an admitted edit running after disposal");
      });
      assertEquals("other", Files.readString(target));
      release.complete(null);

      var result = published.get(10, TimeUnit.SECONDS);
      assertInstanceOf(WorkspaceEditApplier.Applied.class, result, result::toString);
      awaitIdle(registry);
      assertEquals("changed", Files.readString(target));
      SwingUtilities.invokeAndWait(() -> assertTrue(canClose(first)));
    } finally {
      release.complete(null);
      SwingUtilities.invokeAndWait(() -> {
        first.dispose();
        second.dispose();
      });
    }
  }

  @Test
  void saveForCloseWaitsForTheWorkerEvenWhenTheDeliveryHasArrived() throws Exception {
    var registry = new SessionOperations();
    var view =
        workspace(root, registry, new MutationRuns(), standIns.prompts(), standIns.deliveries());
    var delivery = new CompletableFuture<Runnable>();
    var release = new CompletableFuture<Void>();
    var closed = new CompletableFuture<Boolean>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var panel = view.editorPanel();
        find(panel, RSyntaxTextArea.class).setText("approved edit");
        standIns.closeSite.set(() -> 0);
        EditorTestHooks.saveDelivery(
            panel,
            callback -> {
              delivery.complete(callback);
              release.join();
            });
        view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
      });
      SwingUtilities.invokeAndWait(delivery.get(5, TimeUnit.SECONDS));
      assertFalse(closed.isDone(), "The worker still holds the write");
      release.complete(null);

      assertTrue(closed.get(5, TimeUnit.SECONDS));
      assertEquals("approved edit", Files.readString(root.resolve("site.ae")));
    } finally {
      release.complete(null);
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static boolean canClose(WorkspaceView view) {
    var closed = new CompletableFuture<Boolean>();
    view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
    assertTrue(closed.isDone(), "A clean site's close decision is synchronous");
    return closed.join();
  }

  private static WorkspaceView workspace(Path root, SessionOperations registry, MutationRuns runs)
      throws Exception {
    return workspace(root, registry, runs, WorkspacePrompts.DIALOGS, WorkspaceDeliveries.IMMEDIATE);
  }

  private static WorkspaceView workspace(
      Path root,
      SessionOperations registry,
      MutationRuns runs,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    Files.writeString(root.resolve("site.ae"), "original");
    var site = DemoSite.openLocal(root);
    var view =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(Theme.DARK);
          var opened =
              WorkspaceView.of(site)
                  .changeTheme(ignored -> {})
                  .onQuit(() -> {})
                  .mutationRuns(runs)
                  .operations(registry)
                  .prompts(prompts)
                  .deliveries(deliveries)
                  .build();
          opened.stopWatchingSiteForTest();
          return opened;
        });
    WorkspaceTestSupport.awaitLoaded(view);
    awaitIdle(registry);
    return view;
  }

  @Test
  void disposedSaveRemainsPendingUntilWorkerAndDeliveryBothFinish() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site original");
    var site = DemoSite.openLocal(root);
    var registry = new SessionOperations();
    var panel = new EditorPanel[1];
    var opened = new CountDownLatch(1);
    var dispatchEntered = new CountDownLatch(1);
    var releaseWorker = new CountDownLatch(1);
    var delivery = new AtomicReference<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] = new EditorPanel(site, ignored -> {}, ignored -> null, registry);
      panel[0].onStateChanged(() -> {
        if (!panel[0].isBusy() && panel[0].currentFile() != null) opened.countDown();
      });
      panel[0].open(Path.of("site.ae"));
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    awaitIdle(registry);
    SwingUtilities.invokeAndWait(() -> {
      find(panel[0], RSyntaxTextArea.class).setText("edited");
      EditorTestHooks.saveDelivery(
          panel[0],
          callback -> {
            delivery.set(callback);
            dispatchEntered.countDown();
            try {
              releaseWorker.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
      panel[0].saveCurrent(ignored -> fail("Disposed save must not publish"));
    });
    assertTrue(dispatchEntered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      panel[0].dispose();
      assertTrue(registry.pending());
    });
    // Deliver while the worker remains blocked to prove both phases are required.
    SwingUtilities.invokeAndWait(() -> {
      delivery.get().run();
      assertTrue(registry.pending());
    });
    releaseWorker.countDown();
    awaitIdle(registry);
    assertEquals("edited", Files.readString(root.resolve("site.ae")));
  }

  @Test
  void disposalKeepsQueuedEditorReadsTrackedUntilTheyRunAndDeliver() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site");
    Files.writeString(root.resolve("second.ae"), "second");
    var site = DemoSite.openLocal(root);
    var registry = new SessionOperations();
    var panel = new EditorPanel[1];
    var first = new CountDownLatch(1);
    var second = new CountDownLatch(1);
    var releaseFirst = new CountDownLatch(1);
    var releaseSecond = new CountDownLatch(1);
    var callbacks = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
    var count = new java.util.concurrent.atomic.AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] = new EditorPanel(site, ignored -> {}, ignored -> null, registry);
      EditorTestHooks.diagnosticDelivery(
          panel[0],
          callback -> {
            int number = count.incrementAndGet();
            callbacks.add(callback);
            (number == 1 ? first : second).countDown();
            try {
              (number == 1 ? releaseFirst : releaseSecond).await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
      panel[0].openDiagnostic(
          new DiagnosticLocation(Path.of("site.ae"), 1, 1, 0), ignored -> fail("disposed"));
      panel[0].openDiagnostic(
          new DiagnosticLocation(Path.of("second.ae"), 1, 1, 0), ignored -> fail("disposed"));
    });
    assertTrue(first.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      panel[0].dispose();
      assertTrue(registry.pending());
    });
    SwingUtilities.invokeAndWait(callbacks.take());
    releaseFirst.countDown();
    assertTrue(second.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(registry.pending());
    });
    SwingUtilities.invokeAndWait(callbacks.take());
    SwingUtilities.invokeAndWait(() -> assertTrue(registry.pending()));
    releaseSecond.countDown();
    awaitIdle(registry);
    assertEquals(2, count.get());
  }

  @Test
  void disposalAbandonsDeferredWorkspacePublicationDuringSave() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site original");
    var site = DemoSite.openLocal(root);
    var registry = new SessionOperations();
    var mutationRuns = new MutationRuns();
    var view = new WorkspaceView[1];
    var editor = new EditorPanel[1];
    var opened = new CountDownLatch(1);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var callback = new AtomicReference<Runnable>();
    var cancellations = new java.util.concurrent.atomic.AtomicInteger();
    var publications = new java.util.concurrent.atomic.AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] =
          WorkspaceView.of(site)
              .changeTheme(ignored -> {})
              .onQuit(() -> {})
              .mutationRuns(mutationRuns)
              .operations(registry)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      editor[0] = find(view[0], EditorPanel.class);
      view[0].onStateChanged(() -> {
        if (!editor[0].isBusy() && editor[0].currentFile() != null) opened.countDown();
      });
      if (!editor[0].isBusy() && editor[0].currentFile() != null) opened.countDown();
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    awaitIdle(registry);
    SwingUtilities.invokeAndWait(() -> {
      find(editor[0], RSyntaxTextArea.class).setText("new contents");
      standIns.closeSite.set(() -> 0);
      EditorTestHooks.saveDelivery(
          editor[0],
          delivery -> {
            callback.set(delivery);
            entered.countDown();
            try {
              release.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
      var opening = registry.begin();
      opening.workerExited();
      view[0].requestClose(
          () -> {
            publications.incrementAndGet();
            opening.published();
          },
          () -> {
            cancellations.incrementAndGet();
            opening.published();
          });
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      view[0].dispose();
      assertEquals(1, cancellations.get());
      assertEquals(0, publications.get());
      assertTrue(registry.pending());
      callback.get().run();
      assertEquals(1, cancellations.get());
      assertTrue(registry.pending());
    });
    release.countDown();
    awaitIdle(registry);
    assertEquals(0, publications.get());
  }

  @Test
  void quitAfterSaveWaitsForItsOwnTokenBeforeFinalValidation() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site original");
    var site = DemoSite.openLocal(root);
    var registry = new SessionOperations();
    var mutationRuns = new MutationRuns();
    var view = new WorkspaceView[1];
    var editor = new EditorPanel[1];
    var opened = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    var committed = new java.util.concurrent.atomic.AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] =
          WorkspaceView.of(site)
              .changeTheme(ignored -> {})
              .onQuit(() -> {})
              .mutationRuns(mutationRuns)
              .operations(registry)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      editor[0] = find(view[0], EditorPanel.class);
      view[0].onStateChanged(() -> {
        if (!editor[0].isBusy() && editor[0].currentFile() != null) opened.countDown();
      });
      if (!editor[0].isBusy() && editor[0].currentFile() != null) opened.countDown();
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    awaitIdle(registry);
    SwingUtilities.invokeAndWait(() -> {
      find(editor[0], RSyntaxTextArea.class).setText("new contents");
      standIns.closeSite.set(() -> 0);
      var quit = new org.assemblyengine.studio.lifecycle.QuitCoordinator();
      quit.register(done ->
          done.accept(
              new org.assemblyengine.studio.lifecycle.QuitCoordinator.PreparedClose(
                  () -> !registry.pending(), () -> {})));
      quit.register(done -> view[0].prepareQuit(done, () -> committed.set(true)));
      quit.requestQuit(
          finished::countDown,
          () -> {
            cancelled.set(true);
            finished.countDown();
          });
    });
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    assertFalse(cancelled.get());
    assertTrue(committed.get());
    assertEquals("new contents", Files.readString(root.resolve("site.ae")));
    SwingUtilities.invokeAndWait(view[0]::dispose);
  }

  @Test
  void abandonedOpenAndDelayedPublicationRequireBothEnds() throws Exception {
    var registry = new SessionOperations();
    var token = new SessionOperations.Token[1];
    SwingUtilities.invokeAndWait(() -> {
      token[0] = registry.begin();
      token[0].published();
      assertTrue(registry.pending());
      token[0].workerExited();
      assertFalse(registry.pending());
      token[0].workerExited();
      token[0].published();
      assertFalse(registry.pending());
      token[0] = registry.begin();
      token[0].workerExited();
      assertTrue(registry.pending());
      token[0].published();
      assertFalse(registry.pending());
    });
  }

  @Test
  void aListenerHearsWhenFileOperationsFirstReserveAndFinallyReleaseAdmission() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = new SessionOperations();
      var heard = new ArrayList<Boolean>();
      var stop = registry.onAvailabilityChanged(() -> heard.add(registry.pending()));
      var first = registry.begin();
      var second = registry.begin();
      first.published();
      first.workerExited();
      assertEquals(List.of(true), heard, "one operation is still pending");
      second.workerExited();
      assertEquals(List.of(true), heard, "its result is not published yet");
      second.published();
      assertEquals(List.of(true, false), heard);
      stop.run();
      registry.beginRead().abandonRead();
      assertEquals(List.of(true, false), heard, "a stopped listener hears nothing");
    });
  }

  private static void awaitIdle(SessionOperations registry) throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> registry.whenIdle(() -> idle.complete(null)));
    idle.get(10, TimeUnit.SECONDS);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
