package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.assemblyengine.studio.workspace.run.TasksPopover;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class TasksPopoverTest {
  private Path site;

  @BeforeEach
  void openSite(@TempDir Path directory) throws IOException {
    site = directory.toRealPath();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void detachedRenderAndCheckKeepTheirOwnProgressActionsAndResult(Theme theme) throws Exception {
    var runs = new LocalCommandRuns();
    var render = new PausedRender(renderCommands("south", "section"));
    var entry =
        CommandTestHooks.submitBatch(
            runs, "renderAll", render.invocations(), render, 20_000, () -> null);
    try {
      await(render.ready);
      var surface = onEdt(() -> TasksSurface.open(theme, site, runs));
      try {
        SwingUtilities.invokeAndWait(() -> surface.showBackgroundTasks(entry));
        render.advance.countDown();
        await(render.advanced);
        var size = onEdt(surface::verifySecondView);
        ReviewScreenshotTest.shoot("background-tasks", theme, surface.screen(), size);
        SwingUtilities.invokeAndWait(() -> surface.inspectAndStopTasks(entry, render));
        ReviewScreenshotTest.shoot("background-tasks-cancelling", theme, surface.screen(), size);
        render.finish.countDown();
        awaitCompletion(entry);
        SwingUtilities.invokeAndWait(() -> surface.verifyFinishedTasks(runs, site, entry));
      } finally {
        surface.close();
      }
    } finally {
      render.advance.countDown();
      render.finish.countDown();
    }
  }

  @ParameterizedTest(name = "{0}, redraw before release: {1}")
  @CsvSource({
    "tasksCancelLocal,true",
    "tasksCancelLocal,false",
    "tasksLocalRun,true",
    "tasksLocalRun,false"
  })
  void aHeldTaskButtonCannotActOnAReplacement(String target, boolean redrawBeforeRelease)
      throws Exception {
    var runs = new LocalCommandRuns();
    var initial = new PausedRender(renderCommands("south", "section"));
    var replacement = new PausedRender(initial.invocations());
    initial.advance.countDown();
    replacement.advance.countDown();
    var surface = onEdt(() -> TasksSurface.open(Theme.DARK, site, runs));
    try {
      var first =
          CommandTestHooks.submitBatch(
              runs, "renderAll", initial.invocations(), initial, 20_000, () -> null);
      await(initial.ready);
      var held =
          onEdt(() -> {
            assertTrue(CommandTestHooks.background(first));
            surface.tasks.refresh(false, null, false);
            var button = button(RunTestHooks.popup(surface.tasks), target);
            space(button, KeyEvent.KEY_PRESSED);
            assertTrue(button.getModel().isPressed());
            return button;
          });

      initial.finish.countDown();
      awaitCompletion(first);
      var next =
          CommandTestHooks.submitBatch(
              runs, "renderAll", replacement.invocations(), replacement, 20_000, () -> null);
      await(replacement.ready);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(CommandTestHooks.background(next));
        if (redrawBeforeRelease) {
          surface.tasks.refresh(false, null, false);
          space(held, KeyEvent.KEY_PRESSED);
        }
        space(held, KeyEvent.KEY_RELEASED);
        assertTrue(next.running());
        assertFalse(next.cancellationRequested());
        assertNull(surface.log.selected());

        surface.tasks.refresh(false, null, false);
        space(held, KeyEvent.KEY_PRESSED);
        space(held, KeyEvent.KEY_RELEASED);
        if (target.equals("tasksCancelLocal")) assertTrue(next.cancellationRequested());
        else assertSame(next, RunTestHooks.localEntry(surface.log.selected()));
      });
    } finally {
      initial.finish.countDown();
      replacement.finish.countDown();
      surface.close();
    }
  }

  private static void space(JButton button, int event) {
    assertTrue(
        SwingUtilities.processKeyBindings(
            new KeyEvent(button, event, 0, 0, KeyEvent.VK_SPACE, ' ')));
  }

  /// Both checkpoints hold the worker until the popover has observed the corresponding state.
  private static final class PausedRender implements LocalCommandRuns.BatchRun {
    private final List<Invocation> commands;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final CountDownLatch advance = new CountDownLatch(1);
    private final CountDownLatch advanced = new CountDownLatch(1);
    private final CountDownLatch finish = new CountDownLatch(1);
    private final AtomicInteger cancelled = new AtomicInteger();

    PausedRender(List<Invocation> commands) {
      this.commands = commands;
    }

    @Override
    public List<Invocation> invocations() {
      return commands;
    }

    @Override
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

    @Override
    public void cancel() {
      cancelled.incrementAndGet();
    }
  }

  private record TasksSurface(
      RunLog log,
      RunPane pane,
      TasksPopover tasks,
      JComponent screen,
      LanguageServerSession engine,
      AtomicInteger engineStops) {

    static TasksSurface open(Theme theme, Path site, LocalCommandRuns runs) {
      StudioTheme.install(theme);
      var log = new RunLog();
      var pane = new RunPane(log);
      var engineStops = new AtomicInteger();
      var tasks =
          new TasksPopover(
              site,
              runs,
              pane::showDesignCheck,
              pane::showLocalRun,
              engineStops::incrementAndGet,
              new JButton("Engine details"));
      var status = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
      status.setOpaque(false);
      status.add(tasks.control());
      var content = Ui.column(StudioTheme.px("space-4"), RunTestHooks.popup(tasks), status);
      StudioTheme.bg(content, "surface-base");
      return new TasksSurface(log, pane, tasks, content, new LanguageServerSession(), engineStops);
    }

    void showBackgroundTasks(LocalCommandRuns.Entry entry) {
      tasks.refresh(false, null, false);
      assertFalse(tasks.available(), "Foreground work does not appear in background tasks");
      assertTrue(CommandTestHooks.background(entry));
      pane.refreshDesignCheck(true, "station.ae", engine);
      tasks.refresh(true, "station.ae", true);
      assertTrue(tasks.available());
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), "2 tasks running"));
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), "0 of 2 views"));
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), "station.ae"));
      assertTrue(hasVisibleLabel(tasks.control(), "0 of 2 views"));
    }

    Dimension verifySecondView() {
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), "1 of 2 views"));
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), "south ready · section rendering"));
      assertTrue(hasVisibleLabel(tasks.control(), "1 of 2 views"));
      assertEquals("Stop", button(RunTestHooks.popup(tasks), "tasksCancelLocal").getText());
      return screen.getPreferredSize();
    }

    void inspectAndStopTasks(LocalCommandRuns.Entry entry, PausedRender worker) {
      button(RunTestHooks.popup(tasks), "tasksLocalRun").doClick(0);
      var render = log.selected();
      RunTestHooks.flush(pane);
      assertTrue(hasVisibleLabel(pane, "1 of 2 views"));
      assertSame(entry, RunTestHooks.localEntry(render));
      assertEquals(RunLog.State.RUNNING, render.state());
      button(RunTestHooks.popup(tasks), "tasksDesignRun").doClick(0);
      assertEquals("Checking design", log.selected().title());
      assertTrue(log.selected().lines().getFirst().text().contains("station.ae"));
      button(RunTestHooks.popup(tasks), "tasksLocalRun").doClick(0);
      assertSame(render, log.selected());

      stopTask("tasksStopEngine", "Waiting for the engine to stop");
      assertEquals(1, engineStops.get());
      assertEquals(0, worker.cancelled.get());
      // Cancelling asks the worker to stop. Run retains the output it publishes afterwards.
      stopTask("tasksCancelLocal", "Waiting for the command to stop");
      assertEquals(1, worker.cancelled.get());
      assertTrue(tasks.available());
      assertEquals(RunLog.State.RUNNING, log.selected().state());
    }

    private void stopTask(String name, String expected) {
      var stop = button(RunTestHooks.popup(tasks), name);
      stop.doClick(0);
      assertFalse(stop.isEnabled());
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), expected));
      assertEquals(expected, stop.getToolTipText());
    }

    void verifyFinishedTasks(LocalCommandRuns runs, Path site, LocalCommandRuns.Entry entry) {
      tasks.refresh(true, "station.ae", false);
      assertTrue(hasVisibleLabel(RunTestHooks.popup(tasks), "1 task running"));
      assertFalse(hasVisibleLabel(RunTestHooks.popup(tasks), "1 of 2 views"));
      pane.refreshDesignCheck(false, null, engine);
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
      pane.refreshLocalRuns(runs.runHistoryForCanonical(site));
      RunTestHooks.flush(pane);
      assertSame(entry, RunTestHooks.localEntry(log.selected()));
      assertEquals(RunLog.State.CANCELLED, log.selected().state());
      assertTrue(
          ((JTextArea) named(pane, "runLocalOutput"))
              .getText()
              .contains("exact first view output"));
      log.clearFinished();
      pane.refreshLocalRuns(runs.runHistoryForCanonical(site));
      assertTrue(log.runs().stream().noneMatch(run -> RunTestHooks.localEntry(run) == entry));
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        tasks.close();
        pane.close();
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
        CommandTestHooks.submitBatch(
            runs,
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
      assertTrue(CommandTestHooks.background(entry));
      assertEquals("Cancel", entry.cancelLabel());
      entry.cancel(false);
    } finally {
      release.countDown();
    }
    awaitCompletion(entry);
    assertFalse(entry.launched());
  }

  @ParameterizedTest
  @ValueSource(strings = {"apply", "rollback", "planGeneration"})
  void serverWritesNeverDetachEvenUnderThePlanOperation(String operation) throws Exception {
    var runs = new LocalCommandRuns();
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
      assertFalse(CommandTestHooks.background(entry));
      assertTrue(runs.runHistoryForCanonical(site).isEmpty());
    } finally {
      finish.countDown();
    }
    awaitCompletion(entry);
    assertFalse(CommandTestHooks.backgrounded(entry));
    assertEquals(List.of(entry), runs.runHistoryForCanonical(site));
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
