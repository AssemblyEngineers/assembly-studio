package org.assemblyengine.studio.workspace;

import static java.awt.event.KeyEvent.KEY_PRESSED;
import static java.awt.event.KeyEvent.KEY_RELEASED;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RunPaneTest {
  private final AtomicLong now = new AtomicLong();
  private RunLog log;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    now.set(0);
    log = RunTestHooks.log(now::get);
  }

  private static void onEventThread(Runnable task) throws Exception {
    SwingUtilities.invokeAndWait(task);
  }

  private static StreamingRunner.Event event(String line) {
    return StreamingRunner.parse(line);
  }

  private static ProcessRunner.Result completed() {
    return new ProcessRunner.Completed("", "", ProcessRunner.Lifecycle.unknown());
  }

  @Test
  void eventsReadAsTheirNameThenTheFieldsThatMatter() {
    var started =
        RunTestHooks.describe(
            event("{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}"));
    assertEquals(new RunLog.Line("started", "command fetch snapshot  server main"), started);
    assertEquals(
        new RunLog.Line("progress", "done 2 of 4"),
        RunTestHooks.describe(event("{\"done\":2,\"event\":\"progress\",\"total\":4}")));
    assertEquals(
        new RunLog.Line("progress", "done 2"),
        RunTestHooks.describe(event("{\"done\":2,\"event\":\"progress\",\"total\":null}")));
    assertEquals(
        new RunLog.Line("refused", "findings 2 items"),
        RunTestHooks.describe(event("{\"event\":\"refused\",\"findings\":[1,2]}")));
  }

  @Test
  void aLineThatIsNotAnEventShowsAsTheRawLine() {
    for (var raw : List.of("not json", "{\"truncated\":", "[1,2]", "{\"no\":\"event\"}")) {
      assertEquals(new RunLog.Line(null, raw), RunTestHooks.describe(event(raw)), raw);
    }
    assertEquals("(empty line)", RunTestHooks.describe(event("")).text());
  }

  @Test
  void aRunStartedOffTheEventThreadIsListedBeforeItsFirstEventAndEndsByItsResult()
      throws Exception {
    var started = new CountDownLatch(1);
    var holder = new RunLog.Run[1];
    Thread.startVirtualThread(() -> {
      holder[0] = log.start("Fetch snapshot", "the command", () -> {});
      // Queued after the add, as a command's own events are.
      SwingUtilities.invokeLater(() -> holder[0].event(event("{\"event\":\"started\"}")));
      started.countDown();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    onEventThread(() -> {
      var run = holder[0];
      assertEquals(List.of(run), log.runs());
      assertEquals(RunLog.State.RUNNING, run.state());
      assertEquals("started", run.lines().getFirst().name());
      run.finished(completed());
      assertEquals(RunLog.State.FINISHED, run.state());
    });
  }

  @Test
  void resultsMapToStatesAndACancelledRunIsCancelledHoweverItEnded() throws Exception {
    onEventThread(() -> {
      var lifecycle = ProcessRunner.Lifecycle.unknown();
      var evidence = new ProcessRunner.Evidence(OptionalInt.empty(), new byte[0], new byte[0]);
      var results =
          List.of(
              completed(),
              new ProcessRunner.Nonzero(1, "", "", lifecycle),
              new ProcessRunner.Cancelled(evidence, lifecycle),
              new ProcessRunner.StartupFailure(
                  new IOException("no"), ProcessRunner.Lifecycle.notLaunched()));
      var expected =
          List.of(
              RunLog.State.FINISHED,
              RunLog.State.FAILED,
              RunLog.State.CANCELLED,
              RunLog.State.FAILED);
      for (int i = 0; i < results.size(); i++) {
        var run = log.start("run", "command", null);
        run.finished(results.get(i));
        assertEquals(expected.get(i), run.state());
      }
      assertEquals(4, log.runs().size());
    });
  }

  @Test
  void aChattyRunKeepsItsLatestEventsAndCountsTheRest() throws Exception {
    onEventThread(() -> {
      var run = log.start("run", "command", null);
      for (int i = 0; i < RunLog.MAX_EVENTS + 5; i++) {
        run.event(event("{\"done\":" + i + ",\"event\":\"progress\"}"));
      }
      assertEquals(RunLog.MAX_EVENTS, run.lines().size());
      assertEquals(5, run.dropped());
      assertEquals("done 5", run.lines().getFirst().text());
    });
  }

  @Test
  void theLogKeepsItsLatestRunsAndNeverDropsARunningOne() throws Exception {
    onEventThread(() -> {
      var oldest = log.start("oldest", "command", null);
      for (int i = 0; i < RunLog.MAX_RUNS + 3; i++) log.start("run " + i, "command", null);
      // The oldest is still running, so the log holds it and drops finished ones instead.
      assertTrue(log.runs().contains(oldest));
      for (var run : log.runs()) run.finished(completed());
      log.start("one more", "command", null);
      assertEquals(RunLog.MAX_RUNS, log.runs().size());
      assertEquals("one more", log.runs().getFirst().title());
    });
  }

  @Test
  void cancelAsksOnceAndTheStateChangesOnlyWhenTheProcessReportsItsEnd() throws Exception {
    var cancels = new AtomicInteger();
    var asked = new CountDownLatch(1);
    onEventThread(() -> {
      var run =
          log.start(
              "run",
              "command",
              () -> {
                cancels.incrementAndGet();
                asked.countDown();
              });
      assertTrue(log.cancellable());
      log.cancelSelected();
      log.cancelSelected();
      assertTrue(run.cancelRequested());
      assertFalse(log.cancellable());
      assertEquals(RunLog.State.RUNNING, run.state());
    });
    assertTrue(asked.await(5, TimeUnit.SECONDS));
    assertEquals(1, cancels.get());
  }

  @Test
  void aRunThatNeverLaunchedEndsFailedInsteadOfRunningForever() throws Exception {
    onEventThread(() -> {
      var run = log.start("run", "command", null);
      run.settle("The command did not start.");
      assertEquals(RunLog.State.FAILED, run.state());
      assertEquals("The command did not start.", run.lines().getLast().text());
      // A result that was already delivered is not overwritten.
      var done = log.start("run", "command", null);
      done.finished(completed());
      done.settle("The command did not start.");
      assertEquals(RunLog.State.FINISHED, done.state());
    });
  }

  @Test
  void disposeCancelsRunningCommandsAndAnLateStartIsCancelledToo() throws Exception {
    var cancels = new AtomicInteger();
    var both = new CountDownLatch(2);
    Runnable canceller =
        () -> {
          cancels.incrementAndGet();
          both.countDown();
        };
    onEventThread(() -> {
      log.start("running", "command", canceller);
      log.dispose();
      // The workspace is closed: a command that was still starting has nowhere to show.
      log.start("late", "command", canceller);
    });
    assertTrue(both.await(5, TimeUnit.SECONDS));
    assertEquals(2, cancels.get());
    onEventThread(() -> assertEquals(1, log.runs().size()));
  }

  @Test
  void clearFinishedKeepsRunningRuns() throws Exception {
    onEventThread(() -> {
      var finished = log.start("done", "command", null);
      var running = log.start("running", "command", null);
      finished.finished(completed());
      assertTrue(log.hasFinished());
      log.clearFinished();
      assertEquals(List.of(running), log.runs());
      assertFalse(log.hasFinished());
    });
  }

  @Test
  void durationsReadInTenthsThenMinutes() {
    assertEquals("0.0 s", RunTestHooks.format(Duration.ZERO));
    assertEquals("3.2 s", RunTestHooks.format(Duration.ofMillis(3250)));
    assertEquals("1 min 4 s", RunTestHooks.format(Duration.ofSeconds(64)));
    assertEquals("1 h 2 min", RunTestHooks.format(Duration.ofMinutes(62)));
  }

  @Test
  void thePaneRendersARunningAndAFinishedRunWithTheirEventsAndAvailableControls() throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      pane.setSize(900, 260);
      try {
        assertNotNull(find(pane, "runList"));
        var finished = log.start("Fetch snapshot", "Executable: \"ae\"", () -> {});
        finished.event(event("{\"command\":\"fetch snapshot\",\"event\":\"started\"}"));
        finished.finished(completed());
        var running = log.start("Fetch snapshot", "Executable: \"ae\"\nArguments:", () -> {});
        running.event(event("{\"event\":\"started\",\"server\":\"main\"}"));
        running.event(event("garbage"));
        now.set(TimeUnit.SECONDS.toNanos(3));
        RunTestHooks.flush(pane);
        layout(pane);

        @SuppressWarnings("unchecked")
        var runs = (JList<RunLog.Run>) find(pane, "runList");
        assertEquals(2, runs.getModel().getSize());
        assertSame(running, runs.getModel().getElementAt(0));
        assertSame(running, runs.getSelectedValue());
        assertEquals(2 * ListRows.height(), runs.getFixedCellHeight());
        assertEquals(PaneContent.inset(), SwingUtilities.convertPoint(runs, 0, 0, pane).x);
        @SuppressWarnings("unchecked")
        var events = (JList<RunLog.Line>) find(pane, "runEvents");
        assertEquals(2, events.getModel().getSize());
        assertEquals(new RunLog.Line(null, "garbage"), events.getModel().getElementAt(1));
        assertTrue(((JButton) find(pane, "runCancel")).isEnabled());
        assertTrue(((JButton) find(pane, "runClear")).isEnabled());
        for (var name : List.of("runCancel", "runClear")) {
          var control = (JButton) find(pane, name);
          assertEquals(Buttons.Height.COMPACT.pixels(), control.getHeight());
          assertEquals(control.getPreferredSize().width, control.getWidth());
        }
        assertEquals("Running · 3.0 s", RunTestHooks.summary(running));
        assertEquals("Finished · 0.0 s", RunTestHooks.summary(finished));
        paint(pane);

        // Selecting the finished run shows its own events and turns Cancel off.
        log.select(finished);
        RunTestHooks.flush(pane);
        assertEquals(1, events.getModel().getSize());
        assertFalse(((JButton) find(pane, "runCancel")).isEnabled());
        paint(pane);
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest(name = "Redraw before release: {0}")
  @ValueSource(booleans = {true, false})
  void releasingCancelForAFinishedRunDoesNotCancelItsReplacement(boolean redrawBeforeRelease)
      throws Exception {
    onEventThread(() -> {
      var first = log.start("Fetch world", "ae fetch", () -> {});
      var pane = new RunPane(log);
      try {
        pane.setSize(900, 260);
        layout(pane);
        var cancel = (JButton) find(pane, "runCancel");
        mouse(cancel, MouseEvent.MOUSE_PRESSED);
        assertTrue(cancel.getModel().isArmed());

        first.finished(completed());
        var replacement = log.start("Fetch world", "ae fetch", () -> {});
        assertSame(replacement, log.selected());
        if (redrawBeforeRelease) RunTestHooks.flush(pane);
        mouse(cancel, MouseEvent.MOUSE_RELEASED);
        assertEquals(RunLog.State.RUNNING, replacement.state());
        assertFalse(replacement.cancelRequested());

        RunTestHooks.flush(pane);
        var actions = new AtomicInteger();
        cancel.addActionListener(event -> actions.incrementAndGet());
        mouse(cancel, MouseEvent.MOUSE_PRESSED);
        replacement.event(event("First update"));
        RunTestHooks.flush(pane);
        replacement.event(event("Second update"));
        RunTestHooks.flush(pane);
        assertTrue(cancel.getModel().isArmed());
        mouse(cancel, MouseEvent.MOUSE_RELEASED);
        mouse(cancel, MouseEvent.MOUSE_RELEASED);
        assertTrue(replacement.cancelRequested());
        assertEquals(1, actions.get());
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest(name = "Redraw before release: {0}")
  @ValueSource(booleans = {true, false})
  void aHeldSpaceDoesNotCancelAReplacementRun(boolean redrawBeforeRelease) throws Exception {
    onEventThread(() -> {
      var first = log.start("First run", "ae fetch", () -> {});
      var pane = new RunPane(log);
      try {
        var cancel = (JButton) find(pane, "runCancel");
        pane.applyComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
        pane.setSize(900, 260);
        layout(pane);
        space(cancel, KEY_PRESSED);
        assertTrue(cancel.getModel().isArmed());
        first.finished(completed());
        var replacement = log.start("Next run", "ae fetch", () -> {});
        if (redrawBeforeRelease) {
          pane.applyComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
          RunTestHooks.flush(pane);
          layout(pane);
          space(cancel, KEY_PRESSED);
          assertFalse(cancel.getModel().isArmed());
        }
        space(cancel, KEY_RELEASED);
        assertFalse(replacement.cancelRequested());

        RunTestHooks.flush(pane);
        space(cancel, KEY_PRESSED);
        space(cancel, KEY_RELEASED);
        assertTrue(replacement.cancelRequested());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void returningToStopWithSpaceHeldDoesNotCancelTheNewlySelectedRun() throws Exception {
    onEventThread(() -> {
      var first = log.start("First run", "ae fetch", () -> {});
      var second = log.start("Second run", "ae fetch", () -> {});
      var pane = new RunPane(log);
      try {
        var root = new JRootPane();
        root.getContentPane().add(pane);
        var stop = (JButton) find(pane, "runCancel");
        var runs = (JList<?>) find(pane, "runList");
        runs.setSelectedIndex(1);
        RunTestHooks.flush(pane);
        assertSame(first, log.selected());

        var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        dispatchSpace(focus, stop, KEY_PRESSED);
        assertTrue(stop.getModel().isArmed());
        focus.redispatchEvent(stop, new FocusEvent(stop, FocusEvent.FOCUS_LOST, false, runs));
        focus.redispatchEvent(runs, new FocusEvent(runs, FocusEvent.FOCUS_GAINED, false, stop));
        runs.setSelectedIndex(0);
        RunTestHooks.flush(pane);
        assertSame(second, log.selected());
        assertFalse(stop.getModel().isArmed());
        focus.redispatchEvent(runs, new FocusEvent(runs, FocusEvent.FOCUS_LOST, false, stop));
        focus.redispatchEvent(stop, new FocusEvent(stop, FocusEvent.FOCUS_GAINED, false, runs));

        dispatchSpace(focus, stop, KEY_PRESSED);
        assertFalse(stop.getModel().isArmed());
        dispatchSpace(focus, stop, KEY_RELEASED);
        assertFalse(first.cancelRequested());
        assertFalse(second.cancelRequested());

        dispatchSpace(focus, stop, KEY_PRESSED);
        dispatchSpace(focus, stop, KEY_RELEASED);
        assertTrue(second.cancelRequested());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void registeredCancelShortcutStopsTheSelectedRun() throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    onEventThread(() -> {
      var view = new WorkspaceView(DemoSite.open(root.resolve("demo/sites/neotrains-east")));
      try {
        var first = view.runLog().start("First run", "ae fetch", () -> {});
        var second = view.runLog().start("Second run", "ae fetch", () -> {});
        view.runLog().select(second);
        var id = "run.cancel";
        var key = Actions.get(id).keyStroke();
        assertEquals(id, view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key));
        view.getActionMap().get(id).actionPerformed(new ActionEvent(view, 0, id));
        assertTrue(second.cancelRequested());
        assertFalse(first.cancelRequested());
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void releasingAResultActionDoesNotOpenAResultFromAnotherRun(@TempDir Path site) throws Exception {
    var runs = new LocalCommandRuns();
    var first = finishedPlan(runs, site, "p-0123456789abcdef");
    var second = finishedPlan(runs, site, "p-fedcba9876543210");
    onEventThread(() -> {
      var pane = new RunPane(log);
      try {
        var opened = new ArrayList<LocalCommandRuns.Entry>();
        pane.onLocalResult(opened::add);
        pane.showLocalRun(first);
        RunTestHooks.flush(pane);
        var result = (JButton) find(pane, "runLocalResultAction");
        assertTrue(result.isVisible());
        space(result, KEY_PRESSED);
        pane.showLocalRun(second);
        RunTestHooks.flush(pane);
        space(result, KEY_RELEASED);
        assertTrue(result.isVisible());
        assertTrue(opened.isEmpty());

        space(result, KEY_PRESSED);
        space(result, KEY_RELEASED);
        assertEquals(List.of(second), opened);
      } finally {
        pane.close();
      }
    });
  }

  private static LocalCommandRuns.Entry finishedPlan(LocalCommandRuns runs, Path site, String id)
      throws InterruptedException {
    var invocation = new Invocation(site.resolve("ae"), site, List.of("--json", "plan"));
    var outcome = new PlanEvents.Finished(id, ".ae/plans/" + id, List.of());
    var entry =
        runs.submit(
            "planGeneration",
            invocation,
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation command) {
                return new CommandReport(
                    "Plan created.",
                    "",
                    "",
                    ProcessRunner.Lifecycle.notLaunched(),
                    new CommandReport.Plan(outcome));
              }

              public void cancel() {}
            },
            20_000);
    awaitCompletion(entry);
    return entry;
  }

  private static void mouse(JButton button, int event) {
    button.dispatchEvent(new MouseEvent(button, event, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
  }

  @Test
  void commandAndEventsWrapInTheNarrowPaneWithoutChangingTheirText() throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      var line = "0123456789".repeat(50);
      var run = log.start("Fetch snapshot", line, () -> {});
      run.event(event(line));
      pane.setSize(560, 250);
      try {
        RunTestHooks.flush(pane);
        layout(pane);
        layout(pane);
        var command = (JTextArea) find(pane, "runCommand");
        assertEquals(line, command.getText());
        assertTrue(command.getLineWrap());
        var events = (JList<?>) find(pane, "runEvents");
        assertEquals(new RunLog.Line(null, line), events.getModel().getElementAt(0));
        assertTrue(
            events.getCellBounds(0, 0).height > StudioTheme.px("row-height-compact"),
            "an event spanning several visual lines gets a taller row");
        for (var view : List.of(command, events)) {
          var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, view);
          assertFalse(scroll.getHorizontalScrollBar().isVisible());
        }
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aWorkingDirectoryUnderTheHomeFolderIsShownFromTheTildeAndKeptExactInTheRun()
      throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      var home = System.getProperty("user.home");
      var site = Path.of(home, "sites", "harbor").toString();
      var command =
          "Executable: \"/usr/local/bin/ae\"\nWorking directory: \""
              + site
              + "\"\nArguments:\n\"--json\"";
      var run = log.start("Fetch snapshot", command, () -> {});
      pane.setSize(720, 250);
      try {
        RunTestHooks.flush(pane);
        layout(pane);
        layout(pane);
        var shown = ((JTextArea) find(pane, "runCommand")).getText();
        var shortened = "Working directory: \"~" + site.substring(home.length()) + "\"";
        assertTrue(shown.contains(shortened), shown);
        assertFalse(shown.contains(home), shown);
        // Copy command and the receipt read the run, which keeps what was executed.
        assertEquals(command, run.command());
        // So does a selection copied with the system shortcut: the shown `~` copies as the home
        // folder, and a selection that leaves it out copies as shown.
        var text = (JTextArea) find(pane, "runCommand");
        int path = shown.indexOf("~");
        text.select(path, shown.indexOf("\"", path));
        assertEquals(site, copied(text));
        text.select(0, shown.length());
        assertEquals(command, copied(text));
        text.select(path + 1, shown.indexOf("\"", path));
        assertEquals(site.substring(home.length()), copied(text));
        write(pane, "run-pane-home-path");
      } finally {
        pane.close();
      }
    });
  }

  /// What the system copy shortcut puts on the clipboard for the text's selection, through a
  /// private clipboard so the test never touches the account's.
  private static String copied(JTextArea text) {
    var clipboard = new Clipboard("test");
    text.getTransferHandler().exportToClipboard(text, clipboard, TransferHandler.COPY);
    try {
      return (String) clipboard.getData(DataFlavor.stringFlavor);
    } catch (UnsupportedFlavorException | IOException e) {
      throw new AssertionError(e);
    }
  }

  private static void write(Component pane, String name) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      pane.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var output = Files.createDirectories(Path.of(System.getProperty("studio.screenshots")));
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void compactHistoryKeepsTheProcessOutcomeWhenAnEventSaysFinished() throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      pane.setSize(540, 156);
      try {
        var lifecycle = ProcessRunner.Lifecycle.unknown();
        var failed = log.start("Check receipt", "ae check r-1", null);
        failed.event(event("{\"event\":\"finished\"}"));
        failed.finished(new ProcessRunner.Nonzero(1, "", "", lifecycle));
        var stopped = log.start("Fetch snapshot", "ae fetch snapshot", null);
        stopped.event(event("{\"event\":\"finished\"}"));
        var evidence = new ProcessRunner.Evidence(OptionalInt.empty(), new byte[0], new byte[0]);
        stopped.finished(new ProcessRunner.Cancelled(evidence, lifecycle));
        RunTestHooks.flush(pane);
        layout(pane);

        var history = (JList<?>) find(pane, "runList");
        var rows = history.getAccessibleContext();
        assertEquals(
            "Fetch snapshot, Cancelled · 0.0 s",
            rows.getAccessibleChild(0).getAccessibleContext().getAccessibleName());
        assertEquals(
            "Check receipt, Failed · 0.0 s",
            rows.getAccessibleChild(1).getAccessibleContext().getAccessibleName());
        var details = (JToggleButton) find(pane, "runCommandDetails");
        assertTrue(details.getParent().isVisible());
        details.doClick(0);
        assertTrue(details.isSelected());

        history.setSelectedIndex(1);
        RunTestHooks.flush(pane);
        assertFalse(details.isSelected());
        assertSame(failed, log.selected());
        var events = (JList<?>) find(pane, "runEvents");
        assertEquals(new RunLog.Line("finished", ""), events.getModel().getElementAt(0));
        assertFalse(((JButton) find(pane, "runCancel")).isEnabled());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void anEmptyLogShowsNoRunsAndNothingToCancelOrClear() throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      try {
        assertFalse(((JButton) find(pane, "runCancel")).isEnabled());
        assertFalse(((JButton) find(pane, "runClear")).isEnabled());
        assertTrue(
            textIn(pane)
                .contains("An Apply or Roll back is listed under History in the Plan pane."),
            "the empty state says where an Apply or Roll back is recorded: " + textIn(pane));
      } finally {
        pane.close();
      }
    });
  }

  private static String textIn(Component root) {
    var text = new StringBuilder();
    if (root instanceof JTextComponent area) text.append(area.getText());
    if (root instanceof JLabel label) text.append(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) text.append(' ').append(textIn(child));
    return text.toString().replaceAll("\\s+", " ");
  }

  @Test
  void anEmptyRunDrawerOpensFetchReviewWithoutStartingACommand(@TempDir Path site)
      throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var model =
        DemoSiteFixture.localWithFakeLanguage(
            site, new UnavailableLanguageServer(), DemoSite.scanFiles(site));
    var mutations = new MutationRuns();
    var view =
        onEdt(() ->
            WorkspaceView.of(model)
                .changeTheme(theme -> {})
                .mutationRuns(mutations)
                .engine(WorkspaceEngine.fixed(new Engine(site.resolve("ae"))))
                .build());
    var review = new CompletableFuture<CommandForm>();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitState(() -> view.toolbarCommands().contains(CommandFlow.FETCH), "Fetch world step");
      onEventThread(() -> {
        view.configureLocalCommand((form, defaults) -> review.complete(form));
        view.run("view.runs");
        assertEquals("run", view.dockHost().selectedDrawerPane());
        var fetch = (JButton) find(view, "runNext");
        assertTrue(fetch.isVisible() && fetch.isEnabled() && fetch.isFocusable());
        assertEquals("Fetch world…", fetch.getAccessibleContext().getAccessibleName());
        assertFalse(review.isDone());
        space(fetch, KEY_PRESSED);
        space(fetch, KEY_RELEASED);
      });
      assertEquals(CommandForm.FETCH, review.get(5, TimeUnit.SECONDS));
      onEventThread(() -> {
        assertTrue(view.runLog().runs().isEmpty());
        assertTrue(view.commandRuns().history(site, "fetchWorld").isEmpty());
      });
    } finally {
      onEventThread(view::dispose);
    }
  }

  @Test
  void anEmptyRunPaneUsesOnlyKnownAvailableSteps() throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      try {
        var actions = new RunActions();
        pane.attachActions(actions);
        var next = (JButton) find(pane, "runNext");
        assertFalse(next.isVisible(), "No step is ready while the design is being checked");
        actions.show("engine.settings", "server.rollback");
        assertFalse(next.isVisible(), "Other toolbar actions are not suggestions");
        actions.show(CommandFlow.NEW_DESIGN, CommandTestHooks.EXAMPLE_DESIGN);
        assertEquals("New design file…", next.getText());
        assertTrue(next.isVisible());
        actions.show(CommandFlow.PLAN);
        assertEquals("Create plan…", next.getText());
        actions.blocked = CommandFlow.PLAN;
        actions.show(CommandFlow.PLAN);
        assertFalse(next.isVisible(), "Create plan is waiting");
        actions.show(CommandFlow.RENDER);
        assertEquals("Show current plan", next.getText());
        actions.blocked = CommandFlow.APPLY;
        actions.show(CommandFlow.APPLY);
        assertEquals("Show current plan", next.getText());
        assertTrue(next.isVisible());
        assertTrue(actions.requested.isEmpty());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void changingTheEmptyActionCancelsAnActivationInProgress() throws Exception {
    onEventThread(() -> {
      var pane = new RunPane(log);
      try {
        var actions = new RunActions();
        pane.attachActions(actions);
        actions.show(CommandFlow.FETCH);
        var next = (JButton) find(pane, "runNext");
        var button = next.getModel();
        button.setArmed(true);
        button.setPressed(true);
        actions.show(CommandFlow.PLAN);
        button.setPressed(false);
        button.setArmed(false);
        assertTrue(actions.requested.isEmpty(), "Mouse release must not run Create plan");

        space(next, KEY_PRESSED);
        actions.show(CommandFlow.FETCH);
        actions.show(CommandFlow.PLAN);
        space(next, KEY_RELEASED);
        assertTrue(actions.requested.isEmpty(), "A returning action needs a fresh press");

        space(next, KEY_PRESSED);
        actions.commands = List.of(CommandFlow.FETCH);
        space(next, KEY_RELEASED);
        assertTrue(actions.requested.isEmpty(), "The visible action is no longer current");

        actions.show(CommandFlow.FETCH);
        space(next, KEY_PRESSED);
        space(next, KEY_RELEASED);
        assertEquals(List.of(CommandFlow.FETCH), actions.requested);
      } finally {
        pane.close();
      }
    });
  }

  private static void space(JButton button, int event) {
    assertTrue(
        SwingUtilities.processKeyBindings(
            new KeyEvent(button, event, 0, 0, KeyEvent.VK_SPACE, ' ')));
  }

  private static void dispatchSpace(KeyboardFocusManager focus, JButton button, int event) {
    focus.redispatchEvent(button, new KeyEvent(button, event, 0, 0, KeyEvent.VK_SPACE, ' '));
  }

  private static final class RunActions implements ActionContext {
    final List<String> requested = new ArrayList<>();
    List<String> commands = List.of();
    String blocked;
    Runnable changed;

    void show(String... ids) {
      commands = List.of(ids);
      changed.run();
    }

    @Override
    public void run(String id) {
      requested.add(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public String unavailableReason(String id) {
      return id.equals(blocked) ? "Waiting" : null;
    }

    @Override
    public List<String> toolbarCommands() {
      return commands;
    }

    @Override
    public Runnable onAvailabilityChanged(Runnable listener) {
      changed = listener;
      return () -> changed = null;
    }
  }

  @Test
  void theDemoWorkspaceReplaysItsRecordedFetchAsAFinishedRun() throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    onEventThread(() -> {
      var view = new WorkspaceView(DemoSite.open(root.resolve("demo/sites/neotrains-east")));
      try {
        var runs = view.runLog().runs();
        assertEquals(1, runs.size());
        var run = runs.getFirst();
        assertTrue(run.recorded());
        assertEquals(RunLog.State.FINISHED, run.state());
        assertEquals("started", run.lines().getFirst().name());
        assertEquals("finished", run.lines().getLast().name());
        assertTrue(run.command().startsWith("Executable: "));
        assertNull(view.unavailableReason("view.runs"));
        assertNotNull(view.unavailableReason("run.cancel"));
        assertNull(view.unavailableReason("run.clear-finished"));
        view.run("view.runs");
        var clear = (JButton) find(view, "runClear");
        var pane = (RunPane) SwingUtilities.getAncestorOfClass(RunPane.class, clear);
        RunTestHooks.flush(pane);
        assertTrue(clear.isEnabled());
        clear.doClick(0);
        RunTestHooks.flush(pane);
        assertTrue(view.runLog().runs().isEmpty());
        var open = (JButton) find(pane, "runNext");
        assertTrue(open.isVisible());
        assertEquals("Open site…", open.getText());
      } finally {
        view.dispose();
      }
    });
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void paint(Component pane) {
    var size = pane.getSize();
    assertTrue(size.width > 0 && size.height > 0);
    layout(pane);
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    pane.printAll(graphics);
    graphics.dispose();
    var colors = new HashSet<Integer>();
    for (int y = 0; y < size.height; y += 3) {
      for (int x = 0; x < size.width; x += 3) colors.add(image.getRGB(x, y));
    }
    assertTrue(colors.size() > 8, "the pane painted almost nothing");
  }

  private static Component find(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var match = find(child, name);
        if (match != null) return match;
      }
    }
    return null;
  }
}
