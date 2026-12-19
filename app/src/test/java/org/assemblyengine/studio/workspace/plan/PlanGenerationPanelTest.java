package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitHistoryChange;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanGenerationPanelTest {
  @TempDir Path temporary;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void missingWorldFilesOfferAWorkingFetchButton() throws Exception {
    var requested = new ArrayList<String>();
    var defaults =
        CommandTestHooks.loadDefaults(temporary, null, null, null, null, SiteState.empty());
    SwingUtilities.invokeAndWait(() -> {
      var panel = new PlanGenerationPanel(temporary, () -> {});
      try {
        setEngine(panel, temporary.resolve("ae"));
        LocalCommandPanel.withDefaults(panel, defaults);
        panel.attachActions(
            new ActionContext() {
              public void run(String id) {
                requested.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
        assertTrue(area(panel, "RunReason").getText().contains("world snapshot and block list"));
        assertTrue(area(panel, "SnapshotHint").isVisible());
        assertTrue(area(panel, "RegistryHint").isVisible());
        BlockedButtons.assertInert(button(panel, "Run"));
        var fetch = (JButton) find(panel, "planGenerationRemedy");
        assertEquals("Fetch world…", fetch.getText());
        assertTrue(fetch.isVisible() && Buttons.acts(fetch));
        fetch.doClick();
        assertEquals(List.of("server.fetch-world"), requested);
      } finally {
        panel.close();
      }
    });
  }

  @Test
  void validatesInputsAndRunsOnlyOnClickWithExactInvocation() throws Exception {
    var created = new AtomicInteger();
    var captured = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<PlanGenerationPanel>();
    Path site = Files.createDirectories(temporary.resolve("saved site"));
    Path executable = temporary.resolve("ae executable");
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new PlanGenerationPanel(
              site,
              () -> {
                created.incrementAndGet();
                return new PlanGenerationPanel.Run() {
                  public CommandReport run(Invocation invocation) {
                    captured.set(invocation);
                    entered.countDown();
                    await(release);
                    return new CommandReport("finished", "stdout", "stderr");
                  }

                  public void cancel() {}
                };
              },
              () -> {}));
      var p = panel.get();
      setEngine(p, executable);
      BlockedButtons.assertInert(button(p, "Run"));
      field(p, "Snapshot").setText("sha256:abc123");
      field(p, "Registry").setText("def456");
      assertTrue(Buttons.acts(button(p, "Run")));
      for (String invalid : List.of("ABC", "sha256:", "abc ", "g")) {
        field(p, "Snapshot").setText(invalid);
        BlockedButtons.assertInert(button(p, "Run"));
      }
      field(p, "Snapshot").setText("sha256:abc123");
      for (String invalid : List.of("0", "01", "-1", "2000001", "1.5")) {
        field(p, "Stage").setText(invalid);
        BlockedButtons.assertInert(button(p, "Run"));
      }
      field(p, "Stage").setText("42");
      assertTrue(Buttons.acts(button(p, "Run")));
      assertEquals(
          "Studio will create a plan of the saved design in "
              + site.getFileName()
              + ", using world snapshot abc123 and block list def456. The plan is saved in this"
              + " site. No server is contacted and the world is not changed. The plan is split"
              + " into stages of at most 42 cells.",
          area(p, "Effect").getText());
      assertEquals(0, created.get());
      button(p, "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertEquals(executable.toAbsolutePath().normalize(), captured.get().executable());
      assertEquals(site.toAbsolutePath().normalize(), captured.get().directory());
      assertEquals(
          List.of(
              "--json",
              "plan",
              "--snapshot",
              "sha256:abc123",
              "--registry",
              "def456",
              "--stage",
              "42"),
          captured.get().arguments());
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Snapshot", "Registry", "Stage"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void repeatingSettingsRunsTheirExactPlanAndRefusesWhatTheFormWouldRefuse() throws Exception {
    var captured = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var reported = new AtomicReference<PlanGenerationPanel.Settings>();
    var panel = new AtomicReference<PlanGenerationPanel>();
    Path site = Files.createDirectories(temporary.resolve("repeat site"));
    var settings = new PlanGenerationPanel.Settings("sha256:abc123", "def456", "10");
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new PlanGenerationPanel(
              site,
              () ->
                  new PlanGenerationPanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      captured.set(invocation);
                      entered.countDown();
                      await(release);
                      return new CommandReport("finished", "stdout", "stderr");
                    }

                    public void cancel() {}
                  },
              () -> {}));
      var p = panel.get();
      setEngine(p, temporary.resolve("ae"));
      p.onSubmitted((made, run) -> reported.set(made));
      assertFalse(
          p.repeat(new PlanGenerationPanel.Settings("sha256:abc123", "def456", "0"), () -> true),
          "a stage limit the form refuses is refused here too");
      assertTrue(p.repeat(settings, () -> true));
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertEquals(
          List.of(
              "--json",
              "plan",
              "--snapshot",
              "sha256:abc123",
              "--registry",
              "def456",
              "--stage",
              "10"),
          captured.get().arguments());
      assertEquals(settings, reported.get());
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void completedRunUnlocksInputsAndKeepsTheCapturedEvidence() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<PlanGenerationPanel>();
    var owner = new LocalCommandRuns();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new PlanGenerationPanel(
              temporary,
              () ->
                  new PlanGenerationPanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      entered.countDown();
                      await(release);
                      return new CommandReport(
                          "finished report", "captured stdout", "captured stderr");
                    }

                    public void cancel() {}
                  },
              () -> {}));
      CommandTestHooks.attachOwner(panel.get(), owner);
      setEngine(panel.get(), temporary.resolve("ae"));
      field(panel.get(), "Snapshot").setText("abc");
      field(panel.get(), "Registry").setText("def");
      button(panel.get(), "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Snapshot", "Registry", "Stage"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
      });
      release.countDown();
      awaitPlanResult(panel.get(), "captured stderr");
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Snapshot", "Registry", "Stage"))
          assertTrue(field(panel.get(), name).isEnabled(), name);
        assertTrue(Buttons.acts(button(panel.get(), "Run")));
        var details = resultDetails(panel.get());
        assertTrue(details.isVisible(), "Completed output has a Details control");
        assertFalse(details.content().isVisible(), "Output stays collapsed by default");
        details.toggle().doClick();
        assertTrue(details.content().isVisible());
        assertTrue(button(panel.get(), "RawResultCopy").isVisible());
        String evidence = area(panel.get(), "Result").getText();
        assertTrue(evidence.contains("--snapshot"));
        assertTrue(evidence.contains("abc"));
        assertTrue(evidence.contains("def"));
        assertTrue(evidence.contains("finished report"));
        assertTrue(evidence.contains("captured stdout"));
        assertTrue(evidence.contains("captured stderr"));
        field(panel.get(), "Snapshot").setText("123");
        assertEquals(evidence, area(panel.get(), "Result").getText());
        details.toggle().doClick();
        assertFalse(details.content().isVisible());
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void unconfirmedTerminationBlocksResubmissionAndSurvivesReopening() throws Exception {
    var entered = new CountDownLatch(1);
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<PlanGenerationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new PlanGenerationPanel(
              temporary,
              () ->
                  new PlanGenerationPanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      entered.countDown();
                      return new CommandReport(
                          "The command may still be running. Its output does not prove world changes.",
                          "terminal event",
                          "diagnostic",
                          ProcessLifecycleFixtures.unknown());
                    }

                    public void cancel() {}
                  },
              () -> {}));
      CommandTestHooks.attachOwner(panel.get(), owner);
      setValidInputs(panel.get(), temporary);
      button(panel.get(), "Run").doClick();
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    awaitPlanResult(panel.get(), "The command may still be running");
    SwingUtilities.invokeAndWait(() -> {
      String result = area(panel.get(), "Result").getText();
      assertTrue(result.contains("This site stays blocked in this Studio session."));
      assertTrue(result.contains("Check and stop it"));
      assertTrue(result.contains("terminal event"));
      BlockedButtons.assertInert(button(panel.get(), "Run"));
      assertTrue(result.startsWith("The command may still be running"));
      panel.get().close();
    });

    for (Theme theme : Theme.values()) {
      var reopened = new AtomicReference<PlanGenerationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        reopened.set(new PlanGenerationPanel(temporary, () -> {}));
        CommandTestHooks.attachOwner(reopened.get(), owner);
        setValidInputs(reopened.get(), temporary);
        String result = area(reopened.get(), "Result").getText();
        assertTrue(result.contains("The command may still be running"));
        assertTrue(result.contains("This site stays blocked in this Studio session."));
        assertTrue(result.contains("terminal event"));
        BlockedButtons.assertInert(button(reopened.get(), "Run"));
        assertTrue(result.startsWith("The command may still be running"));
        StudioTheme.refreshTree(reopened.get());
        settle(reopened.get());
        assertInside(reopened.get(), button(reopened.get(), "Run"));
        assertInside(reopened.get(), find(reopened.get(), "planGenerationHistory"));
        JTextArea resultArea = area(reopened.get(), "Result");
        resultArea.setCaretPosition(result.indexOf("The command may still be running"));
        paint(reopened.get(), "plan-termination-unconfirmed-" + theme.id());
      });
      SwingUtilities.invokeAndWait(() -> reopened.get().close());
    }
  }

  @Test
  void cancellationRunsOffEdtOnceAndCloseSuppressesLateResult() throws Exception {
    var command = new LatePlanRun();
    var owner = new LocalCommandRuns();
    var panel =
        onEdt(() -> {
          var planning = new PlanGenerationPanel(temporary, () -> command, () -> {});
          CommandTestHooks.attachOwner(planning, owner);
          setValidInputs(planning, temporary);
          button(planning, "Run").doClick();
          return planning;
        });
    try {
      assertTrue(command.entered.await(5, TimeUnit.SECONDS), "Plan did not start");
      SwingUtilities.invokeAndWait(() -> button(panel, "Cancel").doClick());
      assertTrue(command.cancelEntered.await(5, TimeUnit.SECONDS), "Cancellation did not start");
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Snapshot", "Registry", "Stage"))
          assertFalse(field(panel, name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel, "Run"));
        panel.close();
      });
      assertFalse(command.cancelOnEdt.get());
      assertEquals(1, command.cancellations.get());
      assertEquals(
          0, CommandTestHooks.historyListenerCount(owner), "Closing detaches the original form");

      assertReopeningWhileCancellationIsPending(command, owner);
      var retained = owner.history(temporary, "planGeneration").getFirst();
      assertFalse(retained.running());
      assertTrue(retained.cancellationRequested());
      assertEquals("late output", retained.report().stdout());
      SwingUtilities.invokeAndWait(() -> {
        assertReopenedPlanShowsCancelledResult(owner);
        var original = area(panel, "Result").getText();
        assertFalse(original.contains("late report"), original);
        assertFalse(original.contains("late output"), original);
        assertFalse(button(panel, "Run").isEnabled());
      });
      assertEquals(1, command.cancellations.get(), "Reopening must not cancel the run again");
    } finally {
      command.release.countDown();
      command.releaseCancel.countDown();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static final class LatePlanRun implements PlanGenerationPanel.Run {
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch cancelEntered = new CountDownLatch(1);
    private final CountDownLatch releaseCancel = new CountDownLatch(1);
    private final AtomicInteger cancellations = new AtomicInteger();
    private final AtomicBoolean cancelOnEdt = new AtomicBoolean();

    public CommandReport run(Invocation invocation) {
      entered.countDown();
      await(release);
      return new CommandReport("late report", "late output", "late error");
    }

    public void cancel() {
      cancelOnEdt.set(SwingUtilities.isEventDispatchThread());
      cancellations.incrementAndGet();
      cancelEntered.countDown();
      await(releaseCancel);
    }
  }

  private void assertReopeningWhileCancellationIsPending(
      LatePlanRun command, LocalCommandRuns owner) throws Exception {
    var observing = onEdt(() -> reopenPlan(owner));
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(area(observing, "Result").getText().contains("Running."));
        BlockedButtons.assertInert(button(observing, "Run"));
        assertFalse(button(observing, "ChooseEngine").isEnabled());
      });
      // Publication to the open observer is later than the worker returning its report.
      awaitText(
          onEdt(() -> area(observing, "Result")),
          text -> text.contains("late report"),
          command.release::countDown,
          "the late plan report");
    } finally {
      SwingUtilities.invokeAndWait(observing::close);
    }
  }

  private void assertReopenedPlanShowsCancelledResult(LocalCommandRuns owner) {
    var reopened = reopenPlan(owner);
    try {
      var result = area(reopened, "Result").getText();
      assertTrue(result.contains("late report"), result);
      assertTrue(result.contains("Cancellation was requested"), result);
    } finally {
      reopened.close();
    }
  }

  private PlanGenerationPanel reopenPlan(LocalCommandRuns owner) {
    var panel = new PlanGenerationPanel(temporary, () -> {});
    setEngine(panel, temporary.resolve("ae"));
    CommandTestHooks.attachOwner(panel, owner);
    return panel;
  }

  @Test
  void boundaryAndScreenshotsInEveryTheme() throws Exception {
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<PlanGenerationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new PlanGenerationPanel(
                temporary.resolve("a long saved site directory"),
                () -> {
                  throw new AssertionError();
                },
                () -> {}));
        String boundary = area(panel.get(), "Boundary").getText();
        assertTrue(boundary.contains("saved design files"));
        assertTrue(boundary.contains("local plan files and protections"));
        assertTrue(boundary.contains("without contacting a server or changing the world"));
        setEngine(panel.get(), temporary.resolve("ae executable"));
        field(panel.get(), "Snapshot").setText("sha256:abcdef");
        field(panel.get(), "Registry").setText("123456");
      });
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.refreshTree(panel.get());
        settle(panel.get());
        assertInside(panel.get(), button(panel.get(), "Run"));
        assertInside(panel.get(), button(panel.get(), "Cancel"));
        assertFalse(find(panel.get(), "planGenerationHistory").getParent().isVisible());
        assertFalse(resultDetails(panel.get()).isVisible(), "No output before a run");
        var preview = area(panel.get(), "Preview");
        assertFalse(preview.isEditable());
        assertTrue(
            preview.getFont().getFamily().equals(StudioTheme.font("code-small").getFamily()));
        JButton close = panel.get().closeButton();
        assertEquals("Cancel", close.getText());
        assertInside(panel.get(), close);
        JTextArea boundary = area(panel.get(), "Boundary");
        try {
          var end = boundary.modelToView2D(boundary.getDocument().getLength() - 1);
          assertNotNull(end);
          assertTrue(
              end.getMaxY() <= boundary.getHeight() - boundary.getInsets().bottom,
              "boundary text is clipped");
        } catch (BadLocationException e) {
          fail(e);
        }
        paint(panel.get(), "plan-generation-" + theme.id());
      });
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void openHistoryDropsEvictedResultsAndReattachmentDetachesOldOwner() throws Exception {
    var firstOwner = CommandTestHooks.runs(1, 1000);
    var secondOwner = CommandTestHooks.runs(1, 1000);
    var invocation = new Invocation(Path.of("/ae"), temporary, List.of("plan"));
    LocalCommandPanel.Run first =
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation ignored) {
            return new CommandReport("old observation", "", "");
          }

          public void cancel() {}
        };
    var entry = firstOwner.submit("planGeneration", invocation, first, 10000);
    awaitCompletion(entry);
    var panel = new AtomicReference<PlanGenerationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new PlanGenerationPanel(temporary, () -> {}));
      setEngine(panel.get(), temporary.resolve("ae"));
      CommandTestHooks.attachOwner(panel.get(), firstOwner);
      assertTrue(area(panel.get(), "Result").getText().contains("old observation"));
    });
    Files.createDirectories(temporary.resolve("other"));
    Path otherSite = temporary.resolve("other");
    firstOwner.submit(
        "other", new Invocation(Path.of("/ae"), otherSite, List.of("check")), first, 10000);
    awaitPlanResult(panel.get(), "no longer listed");
    for (Theme theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        StudioTheme.refreshTree(panel.get());
        settle(panel.get());
        assertInside(panel.get(), find(panel.get(), "planGenerationHistory"));
        assertTrue(area(panel.get(), "Result").getText().contains("no longer listed"));
        paint(panel.get(), "plan-evicted-" + theme.id());
      });
    }
    LocalCommandPanel.Run second =
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation ignored) {
            return new CommandReport("second owner report", "", "");
          }

          public void cancel() {}
        };
    var secondEntry = secondOwner.submit("planGeneration", invocation, second, 10000);
    awaitCompletion(secondEntry);
    SwingUtilities.invokeAndWait(() -> {
      var combo = (JComboBox<?>) find(panel.get(), "planGenerationHistory");
      assertEquals(0, combo.getItemCount());
      CommandTestHooks.attachOwner(panel.get(), secondOwner);
      assertEquals(0, CommandTestHooks.historyListenerCount(firstOwner));
      assertEquals(1, CommandTestHooks.historyListenerCount(secondOwner));
      assertTrue(area(panel.get(), "Result").getText().contains("second owner report"));
    });
    Path thirdSite = Files.createDirectories(temporary.resolve("third"));
    awaitHistoryChange(
        firstOwner,
        () ->
            firstOwner.history(otherSite, "other").isEmpty()
                && firstOwner.history(thirdSite, "other").stream().anyMatch(run -> !run.running()),
        () ->
            firstOwner.submit(
                "other", new Invocation(Path.of("/ae"), thirdSite, List.of("check")), first, 10000),
        "eviction from the previous owner");
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(area(panel.get(), "Result").getText().contains("second owner report"));
      assertEquals(1, ((JComboBox<?>) find(panel.get(), "planGenerationHistory")).getItemCount());
      panel.get().close();
      assertEquals(0, CommandTestHooks.historyListenerCount(secondOwner));
    });
  }

  private static void awaitPlanResult(PlanGenerationPanel panel, String expected) throws Exception {
    awaitText(
        onEdt(() -> area(panel, "Result")), text -> text.contains(expected), () -> {}, expected);
  }

  private static void setValidInputs(PlanGenerationPanel panel, Path site) {
    setEngine(panel, site.resolve("ae"));
    field(panel, "Snapshot").setText("abc");
    field(panel, "Registry").setText("def");
  }

  private static void setEngine(PlanGenerationPanel panel, Path executable) {
    LocalCommandPanel.withEngine(
        panel, WorkspaceEngine.fixed(new Engine(executable.toAbsolutePath().normalize())));
  }

  private static void settle(JComponent panel) {
    var size = panel.getPreferredSize();
    assertEquals(DialogScaffold.Width.COMPACT.pixels(), size.width);
    panel.setSize(size);
    layout(panel);
  }

  private static void paint(JComponent panel, String name) {
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    panel.printAll(graphics);
    graphics.dispose();
    try {
      Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void assertInside(Container root, Component child) {
    Point point = SwingUtilities.convertPoint(child.getParent(), child.getLocation(), root);
    assertTrue(point.x >= 0 && point.y >= 0, child.getName());
    assertTrue(point.x + child.getWidth() <= root.getWidth(), child.getName());
    assertTrue(point.y + child.getHeight() <= root.getHeight(), child.getName());
  }

  private static void await(CountDownLatch latch) {
    boolean interrupted = false;
    while (true) {
      try {
        latch.await();
        break;
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  private static JTextField field(Container root, String suffix) {
    return (JTextField) find(root, "planGeneration" + suffix);
  }

  private static JTextArea area(Container root, String suffix) {
    return (JTextArea) find(root, "planGeneration" + suffix);
  }

  private static Disclosure resultDetails(PlanGenerationPanel panel) {
    return (Disclosure)
        SwingUtilities.getAncestorOfClass(Disclosure.class, find(panel, "planGenerationRawResult"));
  }

  private static JButton button(Container root, String suffix) {
    return (JButton) find(root, "planGeneration" + suffix);
  }

  private static Component find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        Component found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }
}
