package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class StartFromServerLifecycleTest {
  @TempDir Path temp;
  private StartHarness harness;

  private enum FetchCommand {
    SNAPSHOT("Fetch world snapshot"),
    REGISTRY("Fetch block list");

    final String title;

    FetchCommand(String title) {
      this.title = title;
    }
  }

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  @ParameterizedTest
  @EnumSource(FetchCommand.class)
  void closingAfterAProcessFinishesDiscardsItsPendingWizardResult(FetchCommand command)
      throws Exception {
    var h = atFetch();
    var servers = Files.readString(h.servers);
    var manifest =
        Files.createDirectories(h.site().resolve(".ae/manifests"))
            .resolve(FakeAe.MANIFEST + ".json");
    Files.writeString(manifest, "{}");
    whenFinished(h, command, h.wizard::dismiss);

    h.click("startNext");
    h.await("fetch completion after dismissal", () -> h.closed && !h.journey.running());

    assertEquals(
        command == FetchCommand.SNAPSHOT ? null : FakeAe.MANIFEST,
        h.journey.fetchedSnapshot == null ? null : h.journey.fetchedSnapshot.digest());
    assertNull(h.journey.registry);
    assertEquals(
        command == FetchCommand.SNAPSHOT
            ? List.of("info", "fetch snapshot")
            : List.of("info", "fetch snapshot", "fetch registry"),
        commands(h));
    assertTrue(h.opened.isEmpty());
    assertEquals(servers, Files.readString(h.servers));
    assertEquals(SiteFile.starter("harbor"), Files.readString(h.site().resolve(SiteFile.NAME)));
    assertEquals("{}", Files.readString(manifest));
    assertEquals(SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));
  }

  @Test
  void dismissingAsTheRunIsListedPreventsTheProcessLaunch() throws Exception {
    var h = atFetch();
    StartHarness.onEdt(() ->
        h.journey.log.onChange(() -> {
          var run = h.journey.log.runs().getFirst();
          if (run.title().equals(FetchCommand.SNAPSHOT.title)) h.wizard.dismiss();
        }));

    h.click("startNext");
    h.await("dismissal before launch", () -> h.closed && !h.journey.running());
    assertEquals(List.of("info"), commands(h));
    assertEquals(
        RunLog.State.CANCELLED, StartHarness.onEdt(() -> h.journey.log.runs().getFirst().state()));
  }

  @Test
  void dismissalDuringAProgressEventKeepsThatEventOutOfTheFetchControls() throws Exception {
    var h = atFetch();
    h.ae.snapshot(3);
    StartHarness.onEdt(() ->
        h.journey.log.onChange(() -> {
          var run = h.journey.log.runs().getFirst();
          if (run.lines().stream().anyMatch(line -> "progress".equals(line.name())))
            h.wizard.dismiss();
        }));

    h.click("startNext");
    h.await("dismissal on progress", () -> h.closed && !h.journey.running());
    StartHarness.onEdt(() -> {
      var progress = h.find(JProgressBar.class, "startFetchProgress");
      assertTrue(progress.isIndeterminate(), "the progress event arrived after dismissal");
    });
    assertEquals(List.of("info", "fetch snapshot"), commands(h));
  }

  @Test
  void cancellingAfterTheSnapshotProcessFinishesLeavesTheBlockListForAnExplicitRetry()
      throws Exception {
    var h = atFetch();
    whenFinished(
        h,
        FetchCommand.SNAPSHOT,
        () -> h.find(AbstractButton.class, "startFetchCancel").doClick(0));

    h.click("startNext");
    h.await("the cancelled fetch", () -> !h.journey.running());
    assertEquals(FakeAe.MANIFEST, h.journey.fetchedSnapshot.digest());
    assertEquals(List.of("info", "fetch snapshot"), commands(h));
    assertEquals("Retry fetch", h.wizardNextLabel());

    h.click("startNext");
    h.await(
        "the block list from the retry", () -> !h.journey.running() && h.journey.registry != null);
    assertEquals(List.of("info", "fetch snapshot", "fetch registry"), commands(h));
    assertEquals("Open the site", h.wizardNextLabel());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aDelayedOpenActionCannotOpenTheClosedWizardAgain(boolean openedBeforeClose)
      throws Exception {
    var h = atFetch();
    h.click("startNext");
    h.await("the completed fetch", () -> h.journey.registry != null && !h.journey.running());
    assertEquals("Open the site", h.wizardNextLabel());

    StartHarness.onEdt(() -> {
      var next = h.find(AbstractButton.class, "startNext");
      var open = next.getActionListeners()[0];
      if (openedBeforeClose) next.doClick(0);
      else h.wizard.dismiss();
      open.actionPerformed(
          new ActionEvent(next, ActionEvent.ACTION_PERFORMED, next.getActionCommand()));
    });
    h.await("the wizard to close", () -> h.closed);
    assertEquals(openedBeforeClose ? List.of(h.site()) : List.of(), h.opened);
    assertEquals(List.of("info", "fetch snapshot", "fetch registry"), commands(h));
  }

  @Test
  void queuedAndStillWorkingResultsBothLoseTheirOwnerOnDismissal() throws Exception {
    harness = new StartHarness(temp, true);
    var h = harness;
    var working = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var posted = new CountDownLatch(1);
    var accepted = new ArrayList<String>();
    StartHarness.onEdt(() ->
        h.journey.work(
            "wizard-test-worker",
            () -> {
              working.countDown();
              await(release);
              h.journey.postIfOpen(() -> accepted.add("still working"));
              posted.countDown();
            }));
    try {
      await(working);
      StartHarness.onEdt(() -> {
        h.journey.postIfOpen(() -> accepted.add("queued"));
        h.wizard.dismiss();
      });
    } finally {
      release.countDown();
    }
    await(posted);
    StartHarness.onEdt(() -> assertTrue(accepted.isEmpty()));
  }

  private record CommandDelivery(Thread worker, StreamingRunner.Listener listener) {}

  @Test
  void removingThePanelBeforeTheLastStreamBatchKeepsTheRunAndDropsTheContinuation()
      throws Exception {
    var h = atFetch();
    var delivery = new CompletableFuture<CommandDelivery>();
    var presented = new ArrayList<String>();
    var invocation = new Invocation(h.ae.executable(), h.site(), List.of("--json", "info"));
    StartHarness.onEdt(() ->
        h.journey.run(
            "Server info",
            invocation,
            () -> {},
            listener -> {
              SwingUtilities.invokeLater(
                  () -> listener.event(StreamingRunner.parse("{\"event\":\"started\"}")));
              delivery.complete(new CommandDelivery(Thread.currentThread(), listener));
              return new EngineOutcome.Done<>("completed");
            },
            result -> presented.add("outcome"),
            event -> presented.add(event.name())));

    var stream = delivery.get(10, TimeUnit.SECONDS);
    assertTrue(stream.worker().join(Duration.ofSeconds(10)), "the worker posted its result");
    StartHarness.onEdt(() -> {
      assertTrue(h.journey.running(), "the last batch has not reached the Run pane");
      h.wizard.removeNotify();
      stream.listener().event(StreamingRunner.parse("{\"event\":\"progress\"}"));
      var exited =
          new ProcessRunner.Lifecycle(
              ProcessRunner.Launch.LAUNCHED,
              ProcessRunner.DirectTermination.EXIT_OBSERVED,
              ProcessRunner.Descendants.NONE_OBSERVED,
              true);
      stream.listener().finished(new ProcessRunner.Completed("", "", exited));

      assertTrue(h.closed);
      assertFalse(h.journey.running());
      assertEquals(List.of("started"), presented);
      var run = h.journey.log.runs().getFirst();
      assertEquals(RunLog.State.FINISHED, run.state());
      assertEquals(
          List.of("started", "progress"), run.lines().stream().map(RunLog.Line::name).toList());
    });
  }

  private static void whenFinished(StartHarness h, FetchCommand command, Runnable callback)
      throws Exception {
    StartHarness.onEdt(() ->
        h.journey.log.onChange(() -> {
          var run = h.journey.log.runs().getFirst();
          // The process has reported success, but its wizard continuation has yet to run.
          if (run.title().equals(command.title) && run.state() == RunLog.State.FINISHED)
            callback.run();
        }));
  }

  private static List<String> commands(StartHarness h) throws Exception {
    return h.calls().stream().map(call -> call.split(" --json ", 2)[1].split(" --", 2)[0]).toList();
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(10, TimeUnit.SECONDS), "the test worker reached its checkpoint");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  private StartHarness atFetch() throws Exception {
    harness = new StartHarness(temp, true);
    harness.goTo(4);
    harness.click("startNext");
    return harness;
  }
}
