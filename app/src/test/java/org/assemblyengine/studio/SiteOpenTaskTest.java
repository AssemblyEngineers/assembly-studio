package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;

class SiteOpenTaskTest {
  @Test
  void abandoningAnOpenReleasesQuitAdmissionBeforeTheReaderReturns() throws Exception {
    var operations = new SessionOperations();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var exited = new CountDownLatch(1);
    var read = new AtomicReference<SiteOpenTask<String>>();
    var published = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      var task =
          new SiteOpenTask<>(
              operations.beginRead(),
              () -> {
                entered.countDown();
                // Models a native read that remains blocked after interruption.
                for (; ; ) {
                  try {
                    release.await();
                    break;
                  } catch (InterruptedException ignored) {
                  }
                }
                exited.countDown();
                return "site";
              },
              () -> true,
              (value, finish) -> {
                published.set(true);
                finish.run();
              },
              error -> fail(error));
      read.set(task);
      task.execute();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(operations.pending());
        read.get().cancel();
        assertFalse(operations.pending());
        assertEquals(1, exited.getCount());
      });
    } finally {
      release.countDown();
    }
    assertTrue(exited.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> assertFalse(published.get()));
  }

  @Test
  void completedOpenStaysPendingUntilDeferredPublication() throws Exception {
    var operations = new SessionOperations();
    var entered = new CountDownLatch(1);
    var finish = new AtomicReference<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      var task =
          new SiteOpenTask<>(
              operations.beginRead(),
              () -> "site",
              () -> true,
              (value, complete) -> {
                finish.set(complete);
                entered.countDown();
              },
              error -> fail(error));
      task.execute();
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(operations.pending());
      finish.get().run();
      assertFalse(operations.pending());
    });
  }

  @Test
  void failedOpenSettlesAdmissionAndReportsFailure() throws Exception {
    var operations = new SessionOperations();
    var reported = new CountDownLatch(1);
    var failure = new AtomicReference<Throwable>();
    SwingUtilities.invokeAndWait(() -> {
      var task =
          new SiteOpenTask<>(
              operations.beginRead(),
              () -> {
                throw new java.io.IOException("failed scan");
              },
              () -> true,
              (value, finish) -> fail("A failed open must not publish"),
              error -> {
                failure.set(error);
                reported.countDown();
              });
      task.execute();
    });
    assertTrue(reported.await(5, TimeUnit.SECONDS));
    assertEquals("failed scan", failure.get().getMessage());
    SwingUtilities.invokeAndWait(() -> assertFalse(operations.pending()));
  }

  @Test
  void quitRechecksOperationsStartedDuringPreparation() throws Exception {
    var operations = new SessionOperations();
    var quit = new org.assemblyengine.studio.lifecycle.QuitCoordinator();
    var rejected = new AtomicBoolean();
    var completed = new AtomicBoolean();
    var token = new SessionOperations.Token[1];
    SwingUtilities.invokeAndWait(() -> {
      Screens.registerOperationQuitGuard(quit, operations);
      quit.register(done -> {
        token[0] = operations.begin();
        done.accept(
            new org.assemblyengine.studio.lifecycle.QuitCoordinator.PreparedClose(
                () -> true, () -> {}));
      });
      quit.requestQuit(() -> completed.set(true), () -> rejected.set(true));
      assertTrue(rejected.get());
      assertFalse(completed.get());
      token[0].workerExited();
      token[0].published();
    });
  }
}
