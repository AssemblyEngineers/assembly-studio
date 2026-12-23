package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.ApplyReceiptFixture;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckEvidencePanelTest {
  private static final String RECEIPT = "r-123456789012";
  @TempDir Path temporary;

  // Run alone, the class would otherwise build its forms before any theme gives them fonts.
  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void validatesInputsAndRunsOnlyOnClickWithExactInvocation() throws Exception {
    var created = new AtomicInteger();
    var captured = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<CheckEvidencePanel>();
    Path site = Files.createDirectories(temporary.resolve("saved site"));
    new ApplyReceiptFixture(RECEIPT, CommandFixture.PLAN_A, "sandbox").save(site);
    Path executable = temporary.resolve("ae executable").toAbsolutePath();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new CheckEvidencePanel(
              site,
              () -> {
                created.incrementAndGet();
                return new CheckEvidencePanel.Run() {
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
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(new Engine(executable)));
      BlockedButtons.assertInert(button(p, "Run"));
      field(p, "Snapshot").setText("sha256:abc123");
      for (String invalid : List.of("", "r-123", "R-123456789012", "r-12345678901a")) {
        field(p, "Receipt").setText(invalid);
        BlockedButtons.assertInert(button(p, "Run"));
      }
      field(p, "Receipt").setText("r-123456789012");
      assertTrue(Buttons.acts(button(p, "Run")));
      for (String invalid : List.of("ABC", "sha256:", "abc ", "g")) {
        field(p, "Snapshot").setText(invalid);
        BlockedButtons.assertInert(button(p, "Run"));
      }
      field(p, "Snapshot").setText("sha256:abc123");
      assertTrue(Buttons.acts(button(p, "Run")));
      assertEquals(
          "Studio will compare applied change r-123456789012 with world snapshot abc123. It reads saved"
              + " files only and does not contact a server.",
          area(p, "Effect").getText());
      assertEquals(0, created.get());
      button(p, "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertEquals(executable.toAbsolutePath().normalize(), captured.get().executable());
      assertEquals(site.toAbsolutePath().normalize(), captured.get().directory());
      assertEquals(
          List.of("--json", "check", "r-123456789012", "--snapshot", "sha256:abc123"),
          captured.get().arguments());
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Receipt", "Snapshot"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void anUncheckedChangeShowsEveryFindingAndOffersThem() throws Exception {
    var receipt = "r-000000000001";
    new ApplyReceiptFixture(receipt, CommandFixture.PLAN_A, "sandbox").save(temporary);
    String stream;
    try (var in =
        CheckEvidencePanelTest.class.getResourceAsStream(
            "/cli/check/check-not-checked-failed-not-put-back-capped.jsonl")) {
      stream = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    var result = CheckEvents.parse(stream, 0, receipt, "3490");
    var report =
        new CommandReport(
            "Checked",
            stream,
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            new CommandReport.Check(result));
    var panel = new AtomicReference<CheckEvidencePanel>();
    var opened = new AtomicReference<List<EngineFinding>>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new CheckEvidencePanel(
              temporary,
              () ->
                  new CheckEvidencePanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      return report;
                    }

                    public void cancel() {}
                  },
              () -> {}));
      var p = panel.get();
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(new Engine(temporary.resolve("ae"))));
      p.bindResultAction(entry -> opened.set(entry.uncheckedFindings()));
      field(p, "Receipt").setText(receipt);
      field(p, "Snapshot").setText("3490");
      button(p, "Run").doClick();
    });
    try {
      SwingTestSignals.awaitState(
          () -> area(panel.get(), "Summary").getText().startsWith("This applied change"),
          "the check's summary");
      SwingUtilities.invokeAndWait(() -> {
        var summary = area(panel.get(), "Summary").getText();
        assertTrue(summary.contains("was not checked: not_done."), summary);
        assertTrue(summary.contains("left cells that could not be put back"), summary);
        assertTrue(
            summary.contains(
                "X\u00a015,\u00a0Y\u00a00,\u00a0Z\u00a00; X\u00a00,\u00a0Y\u00a00,\u00a0Z\u00a01."),
            summary);
        assertTrue(summary.endsWith("4 more cells are not listed."), summary);
        var action = button(panel.get(), "ResultAction");
        assertEquals("Show findings", action.getText());
        assertTrue(action.isVisible());
        action.doClick(0);
      });
      assertEquals(
          List.of("AE6010", "AE6019"), opened.get().stream().map(EngineFinding::code).toList());
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  @Test
  void completedRunUnlocksInputsAndKeepsTheCapturedEvidence() throws Exception {
    new ApplyReceiptFixture(RECEIPT, CommandFixture.PLAN_A, "sandbox").save(temporary);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<CheckEvidencePanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new CheckEvidencePanel(
              temporary,
              () ->
                  new CheckEvidencePanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      entered.countDown();
                      await(release);
                      return new CommandReport(
                          "finished report", "captured stdout", "captured stderr");
                    }

                    public void cancel() {}
                  },
              () -> {}));
      LocalCommandPanel.withEngine(
          panel.get(), WorkspaceEngine.fixed(new Engine(temporary.resolve("ae").toAbsolutePath())));
      field(panel.get(), "Snapshot").setText("abc");
      field(panel.get(), "Receipt").setText("r-123456789012");
      button(panel.get(), "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Receipt", "Snapshot"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
      });
      release.countDown();
      waitFor(() -> area(panel.get(), "Result").getText().contains("captured stderr"));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Receipt", "Snapshot"))
          assertTrue(field(panel.get(), name).isEnabled(), name);
        assertTrue(Buttons.acts(button(panel.get(), "Run")));
        String evidence = area(panel.get(), "Result").getText();
        assertTrue(evidence.contains("--snapshot"));
        assertTrue(evidence.contains("abc"));
        assertTrue(evidence.contains("r-123456789012"));
        assertTrue(evidence.contains("finished report"));
        assertTrue(evidence.contains("captured stdout"));
        assertTrue(evidence.contains("captured stderr"));
        field(panel.get(), "Snapshot").setText("123");
        assertEquals(evidence, area(panel.get(), "Result").getText());
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void allClaimedReceiptShowsNoMatchInTheCheckFormOrRun() throws Exception {
    Path site = temporary.toRealPath();
    new ApplyReceiptFixture(RECEIPT, CommandFixture.PLAN_A, "sandbox").save(site);
    String stdout =
        """
        {"command":"check","event":"started","receipt_id":"%s","snapshot":"abc"}
        {"cells_claimed":2,"cells_judged":0,"event":"finished","not_checked":[],"plan_id":"%s","receipt_id":"%s","verdict":"landed"}
        """
            .formatted(RECEIPT, CommandFixture.PLAN_A, RECEIPT);
    Path executable =
        Files.writeString(
            site.resolve("ae"), "#!/bin/sh\ncat <<'END'\n" + stdout + "END\nprintf warning >&2\n");
    assertTrue(executable.toFile().setExecutable(true));
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<CheckEvidencePanel>();
    SwingUtilities.invokeAndWait(() -> {
      var check = new CheckEvidencePanel(site, () -> {});
      panel.set(check);
      LocalCommandPanel.withOwner(check, owner);
      LocalCommandPanel.withEngine(check, WorkspaceEngine.fixed(new Engine(executable)));
      field(check, "Receipt").setText(RECEIPT);
      field(check, "Snapshot").setText("abc");
      assertTrue(Buttons.acts(button(check, "Run")));
      button(check, "Run").doClick(0);
    });
    try {
      waitFor(() -> area(panel.get(), "Result").getText().contains(stdout));
      SwingUtilities.invokeAndWait(() -> {
        var entry = owner.history(site, "checkEvidence").getFirst();
        assertEquals(stdout, entry.report().stdout());
        assertEquals("warning", entry.report().stderr());
        var log = new RunLog();
        RunTestHooks.refreshLocalRuns(log, owner.runHistoryForCanonical(site));
        RunTestHooks.selectLocal(log, entry);
        assertSame(entry, RunTestHooks.localEntry(log.selected()));
        var run = new RunPane(log);
        try {
          String output = ((JTextArea) find(run, "runLocalOutput")).getText();
          assertAll(
              () -> assertNoReceiptMatch(area(panel.get(), "Summary").getText()),
              () -> assertNoReceiptMatch(area(panel.get(), "Result").getText()),
              () -> assertNoReceiptMatch(output));
          assertTrue(output.contains(stdout));
          assertTrue(output.contains("warning"));
        } finally {
          run.close();
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  private static void assertNoReceiptMatch(String text) {
    assertFalse(text.toLowerCase(Locale.ROOT).contains("match"), text);
    assertTrue(text.contains("No cells were checked"), text);
  }

  @Test
  void cancellationRunsOffEdtOnceAndCloseSuppressesLateResult() throws Exception {
    new ApplyReceiptFixture(RECEIPT, CommandFixture.PLAN_A, "sandbox").save(temporary);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancelEntered = new CountDownLatch(1);
    var releaseCancel = new CountDownLatch(1);
    var returned = new CountDownLatch(1);
    var calls = new AtomicInteger();
    var cancelOnEdt = new AtomicBoolean();
    var panel = new AtomicReference<CheckEvidencePanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new CheckEvidencePanel(
              temporary,
              () ->
                  new CheckEvidencePanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      entered.countDown();
                      await(release);
                      returned.countDown();
                      return new CommandReport("late report", "late output", "late error");
                    }

                    public void cancel() {
                      cancelOnEdt.set(SwingUtilities.isEventDispatchThread());
                      calls.incrementAndGet();
                      cancelEntered.countDown();
                      await(releaseCancel);
                    }
                  },
              () -> {}));
      LocalCommandPanel.withEngine(
          panel.get(), WorkspaceEngine.fixed(new Engine(temporary.resolve("ae").toAbsolutePath())));
      field(panel.get(), "Snapshot").setText("abc");
      field(panel.get(), "Receipt").setText("r-123456789012");
      button(panel.get(), "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "Cancel").doClick());
      assertTrue(cancelEntered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Receipt", "Snapshot"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
        panel.get().close();
      });
      assertFalse(cancelOnEdt.get());
      assertEquals(1, calls.get());
      release.countDown();
      assertTrue(returned.await(5, TimeUnit.SECONDS));
      // SwingWorker batches done callbacks on a timer; allow that callback to be dispatched.
      waitForSwingWorkerCallbacks();
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(area(panel.get(), "Result").getText().contains("late report"));
        assertFalse(area(panel.get(), "Result").getText().contains("late output"));
        assertFalse(button(panel.get(), "Run").isEnabled());
      });
    } finally {
      release.countDown();
      releaseCancel.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void boundaryAndScreenshotsInEveryTheme() throws Exception {
    var rolledBack = "r-000000000003";
    var snapshot = "sha256:abcdef";
    var defaults =
        new CommandFixture(temporary.resolve("a long saved site directory"))
            .snapshots(List.of(snapshot), snapshot)
            .receipts(List.of(RECEIPT, rolledBack), RECEIPT)
            .receiptStatuses(
                Map.of(
                    RECEIPT, new RecordedStatus("apply", "done"),
                    rolledBack, new RecordedStatus("apply", "rolled_back")))
            .build();
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<CheckEvidencePanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new CheckEvidencePanel(
                defaults.site(),
                () -> {
                  throw new AssertionError();
                },
                () -> {}));
        String boundary = area(panel.get(), "Boundary").getText();
        assertTrue(boundary.contains("world snapshot fetched after Apply"));
        assertTrue(boundary.contains("saved files only"));
        assertTrue(boundary.contains("cannot confirm the server’s current state"));
        LocalCommandPanel.withEngine(
            panel.get(),
            WorkspaceEngine.fixed(new Engine(temporary.resolve("ae executable").toAbsolutePath())));
        LocalCommandPanel.withDefaults(panel.get(), defaults);
      });
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.refreshTree(panel.get());
        settle(panel.get());
        assertInside(panel.get(), button(panel.get(), "Run"));
        assertInside(panel.get(), button(panel.get(), "Cancel"));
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
        paint(panel.get(), "check-evidence-" + theme.id());
        var picker = (JComboBox<?>) find(panel.get(), "checkEvidenceReceiptPicker");
        assertRefusal(
            picker, button(panel.get(), "Run"), rolledBack, CommandTestHooks.CHECK_ROLLED_BACK);
        settle(panel.get());
        paint(panel.get(), "check-evidence-rolled-back-" + theme.id());
      });
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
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

  private static void waitFor(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var satisfied = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> satisfied.set(condition.getAsBoolean()));
      if (satisfied.get()) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for Swing completion");
  }

  private static void waitForSwingWorkerCallbacks() throws Exception {
    var timerFired = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var timer = new Timer(150, event -> timerFired.countDown());
      timer.setRepeats(false);
      timer.start();
    });
    assertTrue(timerFired.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {});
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

  @Test
  void openingAnotherReceiptRespectsANewerChoiceInsideTheForm() throws Exception {
    var defaults = CommandFixture.recorded(temporary, Map.of());
    SwingUtilities.invokeAndWait(() -> {
      var panel = new CheckEvidencePanel(temporary, () -> null, () -> {});
      try {
        LocalCommandPanel.withDefaults(panel, defaults);
        var first = CommandTestHooks.selectedTarget(panel);
        var other = defaults.receipts().all().ids().getLast();
        var otherTarget = new CommandTarget(temporary, other, "sha256:" + "a".repeat(64));
        var firstTarget = new CommandTarget(temporary, first, null);
        assertTrue(panel.chooseTarget(panel.targetRevision(), otherTarget, defaults));
        assertEquals(otherTarget, CommandTestHooks.selectedArtifact(panel));
        var beforeEdit = panel.targetRevision();
        ((JComboBox<?>) find(panel, "checkEvidenceReceiptPicker")).setSelectedItem(first);
        assertFalse(panel.chooseTarget(beforeEdit, otherTarget, defaults));
        assertEquals(firstTarget, CommandTestHooks.selectedArtifact(panel));
      } finally {
        panel.close();
      }
    });
  }

  @Test
  void keepsIneligibleReceiptsVisibleAndExplainsWhyEachCannotRun() throws Exception {
    var done = "r-000000000001";
    var rolledBack = "r-000000000002";
    var failed = "r-000000000003";
    var prepared = "r-000000000004";
    var rollback = "r-000000000005";
    var unknown = "r-000000000006";
    var defaults =
        new CommandFixture(temporary)
            .snapshots(List.of("sha256:abc123"), "sha256:abc123")
            .receipts(List.of(rollback, prepared, failed, rolledBack, done, unknown), rollback)
            .receiptStatuses(
                Map.of(
                    done, new RecordedStatus("apply", "done"),
                    rolledBack, new RecordedStatus("apply", "rolled_back"),
                    failed, new RecordedStatus("apply", "failed"),
                    prepared, new RecordedStatus("apply", "prepared"),
                    rollback, new RecordedStatus("rollback", "done")))
            .build();
    SwingUtilities.invokeAndWait(() -> {
      var panel = new CheckEvidencePanel(temporary, () -> null, () -> {});
      try {
        LocalCommandPanel.withEngine(
            panel, WorkspaceEngine.fixed(new Engine(temporary.resolve("ae"))));
        LocalCommandPanel.withDefaults(panel, defaults);
        var picker = (JComboBox<?>) find(panel, "checkEvidenceReceiptPicker");
        var run = button(panel, "Run");
        assertEquals(done, picker.getSelectedItem());
        assertTrue(Buttons.acts(run));
        assertRefusal(picker, run, rollback, CommandTestHooks.CHECK_ROLLBACK);
        assertRefusal(picker, run, rolledBack, CommandTestHooks.CHECK_ROLLED_BACK);
        LocalCommandPanel.withDefaults(panel, defaults);
        assertEquals(rolledBack, picker.getSelectedItem());
        assertEquals(CommandTestHooks.CHECK_ROLLED_BACK, run.getToolTipText());
        assertRefusal(picker, run, failed, CommandTestHooks.CHECK_FAILED);
        assertRefusal(picker, run, prepared, CommandTestHooks.CHECK_PREPARED);
        picker.setSelectedItem(unknown);
        assertTrue(Buttons.acts(run), "An unread header has no recorded-state refusal");
      } finally {
        panel.close();
      }
    });
  }

  private static void assertRefusal(JComboBox<?> picker, JButton run, String id, String reason) {
    picker.setSelectedItem(id);
    assertEquals(id, picker.getSelectedItem());
    BlockedButtons.assertInert(run);
    assertEquals(reason, run.getToolTipText());
    assertEquals(id + " · " + reason, picker.getToolTipText());
  }

  private static JTextField field(Container root, String suffix) {
    return (JTextField) find(root, "checkEvidence" + suffix);
  }

  private static JTextArea area(Container root, String suffix) {
    return (JTextArea) find(root, "checkEvidence" + suffix);
  }

  private static JButton button(Container root, String suffix) {
    return (JButton) find(root, "checkEvidence" + suffix);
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
