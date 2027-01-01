package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.junit.jupiter.api.Test;

class ReviewPreparationTest {
  private static final Path SITE = Path.of("/site");
  private static final String DISCARDED = "p-0000000000000001";
  private static final String CURRENT = "p-0000000000000002";

  /// A form can discard a preparation and start another while the first is still reading. When the
  /// discarded one finishes, closing the form must still stop the one that is reading.
  @Test
  void aDiscardedPreparationFinishingDoesNotKeepCloseFromStoppingTheCurrentOne() throws Exception {
    var releaseDiscarded = new CountDownLatch(1);
    var currentStarted = new CountDownLatch(1);
    var currentInterrupted = new CountDownLatch(1);
    var releaseCurrent = new CountDownLatch(1);
    var discardedAnswered = new CountDownLatch(1);
    var discardedOutcome = new AtomicReference<ReviewPreparation.Outcome>();
    var preparation =
        new ReviewPreparation(
            SITE,
            (mode, engine, site, config, server, id) -> {
              if (id.equals(DISCARDED)) {
                releaseDiscarded.await();
                throw new IllegalStateException("discarded");
              }
              currentStarted.countDown();
              try {
                releaseCurrent.await();
              } catch (InterruptedException stopped) {
                currentInterrupted.countDown();
                throw stopped;
              }
              throw new IllegalStateException("not stopped");
            });
    try {
      SwingUtilities.invokeAndWait(() -> {
        preparation.start(
            request(DISCARDED),
            outcome -> {
              discardedOutcome.set(outcome);
              discardedAnswered.countDown();
            });
        preparation.start(request(CURRENT), outcome -> {});
      });
      assertTrue(currentStarted.await(5, TimeUnit.SECONDS));
      releaseDiscarded.countDown();
      // The discarded worker's answer runs on the event thread, as the form's would.
      assertTrue(discardedAnswered.await(5, TimeUnit.SECONDS));
      assertInstanceOf(ReviewPreparation.Failed.class, discardedOutcome.get());
      SwingUtilities.invokeAndWait(preparation::close);
      assertTrue(
          currentInterrupted.await(5, TimeUnit.SECONDS),
          "close cancels the preparation that is still reading");
    } finally {
      releaseDiscarded.countDown();
      releaseCurrent.countDown();
    }
  }

  /// The failure can quote a design or a server, so the log holds only its class and trace.
  @Test
  void aReviewThatCouldNotBePreparedIsLoggedWithoutItsMessage() throws Exception {
    var log = new CapturedLog();
    var answered = new CountDownLatch(1);
    var preparation =
        new ReviewPreparation(
            SITE,
            (mode, engine, site, config, server, id) -> {
              throw new IllegalStateException("quoted reply");
            });
    SwingUtilities.invokeAndWait(
        () -> preparation.start(request(CURRENT), outcome -> answered.countDown()));
    assertTrue(answered.await(5, TimeUnit.SECONDS));
    var text = log.text();
    assertTrue(text.contains("ae apply was refused by Studio\n"), text);
    assertTrue(text.contains("java.lang.IllegalStateException"), text);
    assertFalse(text.contains("quoted reply"), text);
  }

  private static ReviewPreparation.Request request(String plan) {
    return new ReviewPreparation.Request(
        MutationReview.Mode.APPLY,
        new Engine(Path.of("/stand-in-engine/ae")),
        Path.of("/config/servers.json"),
        "sandbox",
        new CommandTarget(SITE, plan, null),
        null);
  }
}
