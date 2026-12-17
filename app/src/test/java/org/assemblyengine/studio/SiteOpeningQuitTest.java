package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;

class SiteOpeningQuitTest {
  @Test
  void quitCannotCommitWindowClosesDuringSiteReplacement() throws Exception {
    var operations = new SessionOperations();
    var quit =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            Runnable::run,
            Runnable::run,
            expired -> () -> {});
    var task = new AtomicReference<SiteOpenTask<String>>();
    var settleReplacement = new CompletableFuture<Runnable>();
    var events = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      Screens.registerOperationQuitGuard(quit, operations);
      quit.register(done ->
          done.accept(
              new QuitCoordinator.PreparedClose(() -> true, () -> events.add("first closed"))));
      quit.register(done ->
          done.accept(
              new QuitCoordinator.PreparedClose(() -> true, () -> events.add("second closed"))));
      var opening =
          new SiteOpenTask<>(
              operations.beginRead(),
              () -> "site",
              () -> true,
              (site, published) -> settleReplacement.complete(published),
              settleReplacement::completeExceptionally);
      task.set(opening);
      opening.execute();
    });

    var replacementCancelled = settleReplacement.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      // The loading dialog closes while an existing workspace decides whether it can close.
      assertFalse(task.get().cancel());
      assertTrue(operations.pending());
      quit.requestQuit(() -> events.add("quit"), () -> events.add("cancelled"));
      assertEquals(List.of("cancelled"), events);

      // Cancelling replacement retains both workspaces and releases the site-open reservation.
      replacementCancelled.run();
      assertFalse(operations.pending());
      quit.requestQuit(() -> events.add("quit"), () -> events.add("cancelled"));
      assertEquals(List.of("cancelled", "first closed", "second closed", "quit"), events);
    });
  }
}
