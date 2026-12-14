package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Ui;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TasksPopoverTest {
  @TempDir Path site;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void detachedRenderAndCheckKeepTheirOwnProgressActionsAndResult(Theme theme) throws Exception {
    var runs = new LocalCommandRuns();
    var ready = new CountDownLatch(1);
    var advance = new CountDownLatch(1);
    var advanced = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var cancelled = new AtomicInteger();
    var commands = renderCommands("south", "section");
    var entry =
        runs.submitBatch(
            "renderAll",
            commands,
            new LocalCommandRuns.BatchRun() {
              public List<Invocation> invocations() {
                return commands;
              }

              public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                progress.renderProgress(0, commands.getFirst());
                ready.countDown();
                await(advance);
                progress.renderProgress(1, commands.getLast());
                advanced.countDown();
                await(finish);
                return new RenderBatch.Result(
                    List.of(
                        new RenderBatch.Child(
                            commands.getFirst(),
                            RenderBatch.Status.RENDERED,
                            new CommandReport("Saved output", "exact first view output", "")),
                        new RenderBatch.Child(
                            commands.getLast(),
                            RenderBatch.Status.STOPPED,
                            new CommandReport("Cancelled", "", ""))),
                    true,
                    false);
              }

              public void cancel() {
                cancelled.incrementAndGet();
              }
            },
            20_000,
            () -> null);
    var log = new RunLog();
    var pane = new AtomicReference<RunPane>();
    var popover = new AtomicReference<TasksPopover>();
    var screen = new AtomicReference<JComponent>();
    var size = new AtomicReference<Dimension>();
    var engineStops = new AtomicInteger();
    var engine = new LanguageServerSession();
    try {
      await(ready);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var runPane = new RunPane(log);
        pane.set(runPane);
        var tasks =
            new TasksPopover(
                site,
                runs,
                runPane::showDesignCheck,
                runPane::showLocalRun,
                engineStops::incrementAndGet,
                new javax.swing.JButton("Engine details"));
        popover.set(tasks);
        tasks.refresh(false, null, false);
        assertFalse(tasks.available(), "Foreground work does not appear in background tasks");
        assertTrue(entry.background());
        runPane.refreshDesignCheck(true, "station.ae", engine);
        tasks.refresh(true, "station.ae", true);
        assertTrue(tasks.available());
        assertTrue(hasVisibleLabel(tasks.popup(), "2 tasks running"));
        assertTrue(hasVisibleLabel(tasks.popup(), "0 of 2 views"));
        assertTrue(hasVisibleLabel(tasks.popup(), "station.ae"));
        assertTrue(hasVisibleLabel(tasks.control(), "0 of 2 views"));

        var status = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        status.setOpaque(false);
        status.add(tasks.control());
        var content = Ui.column(StudioTheme.px("space-4"), tasks.popup(), status);
        StudioTheme.bg(content, "surface-base");
        screen.set(content);
      });
      advance.countDown();
      await(advanced);
      SwingUtilities.invokeAndWait(() -> {
        var tasks = popover.get();
        assertTrue(hasVisibleLabel(tasks.popup(), "1 of 2 views"));
        assertTrue(hasVisibleLabel(tasks.popup(), "south ready · section rendering"));
        assertTrue(hasVisibleLabel(tasks.control(), "1 of 2 views"));
        assertEquals("Stop", button(tasks.popup(), "tasksCancelLocal").getText());
        size.set(screen.get().getPreferredSize());
      });
      ReviewScreenshotTest.shoot("background-tasks", theme, screen.get(), size.get());
      SwingUtilities.invokeAndWait(() -> {
        var tasks = popover.get();
        button(tasks.popup(), "tasksLocalRun").doClick(0);
        var render = log.selected();
        pane.get().flush();
        assertTrue(hasVisibleLabel(pane.get(), "1 of 2 views"));
        assertSame(entry, render.localEntry());
        assertEquals(RunLog.State.RUNNING, render.state());
        button(tasks.popup(), "tasksDesignRun").doClick(0);
        assertEquals("Checking design", log.selected().title());
        assertTrue(log.selected().lines().getFirst().text().contains("station.ae"));
        button(tasks.popup(), "tasksLocalRun").doClick(0);
        assertSame(render, log.selected());
        button(tasks.popup(), "tasksStopEngine").doClick(0);
        assertEquals(1, engineStops.get());
        assertFalse(button(tasks.popup(), "tasksStopEngine").isEnabled());
        assertTrue(hasVisibleLabel(tasks.popup(), "Waiting for the engine to stop"));
        assertEquals(
            "Waiting for the engine to stop",
            button(tasks.popup(), "tasksStopEngine").getToolTipText());
        assertEquals(0, cancelled.get());
        // Cancelling is a request, not a completed task. Run retains the output either way.
        button(tasks.popup(), "tasksCancelLocal").doClick(0);
        assertEquals(1, cancelled.get());
        assertFalse(button(tasks.popup(), "tasksCancelLocal").isEnabled());
        assertTrue(hasVisibleLabel(tasks.popup(), "Waiting for the command to stop"));
        assertEquals(
            "Waiting for the command to stop",
            button(tasks.popup(), "tasksCancelLocal").getToolTipText());
        assertTrue(tasks.available());
        assertEquals(RunLog.State.RUNNING, log.selected().state());
      });
      ReviewScreenshotTest.shoot("background-tasks-cancelling", theme, screen.get(), size.get());
      finish.countDown();
      awaitFinished(entry);
      SwingUtilities.invokeAndWait(() -> {
        var tasks = popover.get();
        var runPane = pane.get();
        tasks.refresh(true, "station.ae", false);
        assertTrue(hasVisibleLabel(tasks.popup(), "1 task running"));
        assertFalse(hasVisibleLabel(tasks.popup(), "1 of 2 views"));
        runPane.refreshDesignCheck(false, null, engine);
        var check =
            log.runs().stream()
                .filter(run -> run.title().equals("Checking design"))
                .findFirst()
                .orElseThrow();
        assertEquals(RunLog.State.FAILED, check.state());
        assertEquals(
            "The engine stopped before it finished checking the design.",
            check.lines().getLast().text());
        tasks.refresh(false, null, false);
        assertFalse(tasks.available());
        runPane.refreshLocalRuns(runs.backgroundRuns(site));
        runPane.flush();
        assertSame(entry, log.selected().localEntry());
        assertEquals(RunLog.State.CANCELLED, log.selected().state());
        assertTrue(
            ((JTextArea) named(runPane, "runLocalOutput"))
                .getText()
                .contains("exact first view output"));
        log.clearFinished();
        runPane.refreshLocalRuns(runs.backgroundRuns(site));
        assertTrue(log.runs().stream().noneMatch(run -> run.localEntry() == entry));
      });
    } finally {
      advance.countDown();
      finish.countDown();
      SwingUtilities.invokeAndWait(() -> {
        if (popover.get() != null) popover.get().close();
        if (pane.get() != null) pane.get().close();
        log.dispose();
        engine.close();
      });
    }
  }

  @Test
  void pendingCommandCanBeCancelledBeforeItLaunches() throws Exception {
    var runs = new LocalCommandRuns();
    var preflight = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var commands = renderCommands("south");
    var entry =
        runs.submitBatch(
            "renderAll",
            commands,
            new LocalCommandRuns.BatchRun() {
              public List<Invocation> invocations() {
                return commands;
              }

              public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                throw new AssertionError("Cancelled command must not launch");
              }

              public void cancel() {
                throw new AssertionError("There is no process to stop");
              }
            },
            20_000,
            () -> {
              preflight.countDown();
              await(release);
              return null;
            });
    try {
      await(preflight);
      assertTrue(entry.background());
      assertEquals("Cancel", entry.cancelLabel());
      entry.cancel(false);
    } finally {
      release.countDown();
    }
    awaitFinished(entry);
    assertFalse(entry.launched());
  }

  @Test
  void serverWritesNeverDetachEvenUnderThePlanOperation() throws Exception {
    var runs = new LocalCommandRuns();
    for (String operation : List.of("apply", "rollback", "planGeneration")) {
      var finish = new CountDownLatch(1);
      var invocation =
          new Invocation(
              site.resolve("ae"),
              site,
              List.of("--json", operation.equals("rollback") ? "rollback" : "apply"));
      var entry =
          runs.submit(
              operation,
              invocation,
              new LocalCommandPanel.Run() {
                public CommandReport run(Invocation ignored) {
                  await(finish);
                  return new CommandReport("Done", "", "");
                }

                public void cancel() {}
              },
              20_000);
      try {
        assertFalse(entry.background());
        assertTrue(runs.backgroundRuns(site).isEmpty());
      } finally {
        finish.countDown();
      }
      awaitFinished(entry);
    }
  }

  private List<Invocation> renderCommands(String... views) {
    return List.of(views).stream()
        .map(view ->
            RenderGeneration.invocation(
                site.resolve("ae"), site, "p-0123456789abcdef", "assets.zip", view, "change"))
        .toList();
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(10, TimeUnit.SECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  private static void awaitFinished(LocalCommandRuns.Entry entry) throws InterruptedException {
    long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (entry.running() && System.nanoTime() < timeout) Thread.sleep(5);
    assertFalse(entry.running());
  }

  private static JButton button(Container root, String name) {
    return assertInstanceOf(JButton.class, named(root, name));
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container parent) {
      for (var child : parent.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean hasVisibleLabel(Component component, String text) {
    if (!component.isVisible()) return false;
    if (component instanceof JLabel label && text.equals(label.getText())) return true;
    if (component instanceof Container parent) {
      for (var child : parent.getComponents()) if (hasVisibleLabel(child, text)) return true;
    }
    return false;
  }
}
