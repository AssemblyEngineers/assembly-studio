package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckEvidencePanelTest {
  @TempDir Path temporary;

  // Run alone, the class would otherwise build its forms before any theme gives them fonts.
  @org.junit.jupiter.api.BeforeAll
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
      assertFalse(button(p, "Run").isEnabled());
      field(p, "Snapshot").setText("sha256:abc123");
      for (String invalid : List.of("", "r-123", "R-123456789012", "r-12345678901a")) {
        field(p, "Receipt").setText(invalid);
        assertFalse(button(p, "Run").isEnabled(), invalid);
      }
      field(p, "Receipt").setText("r-123456789012");
      assertTrue(button(p, "Run").isEnabled());
      for (String invalid : List.of("ABC", "sha256:", "abc ", "g")) {
        field(p, "Snapshot").setText(invalid);
        assertFalse(button(p, "Run").isEnabled(), invalid);
      }
      field(p, "Snapshot").setText("sha256:abc123");
      assertTrue(button(p, "Run").isEnabled());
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
        assertFalse(button(panel.get(), "Run").isEnabled());
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void completedRunUnlocksInputsAndKeepsTheCapturedEvidence() throws Exception {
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
        assertFalse(button(panel.get(), "Run").isEnabled());
      });
      release.countDown();
      waitFor(() -> area(panel.get(), "Result").getText().contains("captured stderr"));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Receipt", "Snapshot"))
          assertTrue(field(panel.get(), name).isEnabled(), name);
        assertTrue(button(panel.get(), "Run").isEnabled());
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
  void cancellationRunsOffEdtOnceAndCloseSuppressesLateResult() throws Exception {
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
        assertFalse(button(panel.get(), "Run").isEnabled());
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
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<CheckEvidencePanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new CheckEvidencePanel(
                temporary.resolve("a long saved site directory"),
                () -> {
                  throw new AssertionError();
                },
                () -> {}));
        String boundary = area(panel.get(), "Boundary").getText();
        assertTrue(boundary.contains("world snapshot fetched after Apply"));
        assertTrue(boundary.contains("saved files only"));
        assertTrue(boundary.contains("cannot confirm the server's current state"));
        LocalCommandPanel.withEngine(
            panel.get(),
            WorkspaceEngine.fixed(new Engine(temporary.resolve("ae executable").toAbsolutePath())));
        field(panel.get(), "Snapshot").setText("sha256:abcdef");
        field(panel.get(), "Receipt").setText("r-123456789012");
      });
      SwingUtilities.invokeAndWait(() -> {
        SwingUtilities.updateComponentTreeUI(panel.get());
        recolor(panel.get());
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
        } catch (javax.swing.text.BadLocationException e) {
          fail(e);
        }
        paint(panel.get(), "check-evidence-" + theme.id());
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
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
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
    var defaults = CommandDefaultsTest.defaults(temporary, java.util.Map.of());
    SwingUtilities.invokeAndWait(() -> {
      var panel = new CheckEvidencePanel(temporary, () -> null, () -> {});
      try {
        LocalCommandPanel.withDefaults(panel, defaults);
        var first = panel.selectedTarget();
        var other = defaults.receipts().getLast();
        assertTrue(panel.chooseTarget(first, other, defaults));
        assertEquals(other, field(panel, "Receipt").getText());
        assertFalse(panel.chooseTarget(first, first, defaults));
        assertEquals(other, field(panel, "Receipt").getText());
      } finally {
        panel.close();
      }
    });
  }

  /// The engine's Check refuses a rollback receipt, so the form offers an Apply receipt first and
  /// says why a chosen rollback receipt cannot run, naming the comparison to make instead.
  @Test
  void refusesARollbackReceiptWithTheWayToCompare() throws Exception {
    Path site = Files.createDirectories(temporary.resolve("rolled back site"));
    Path executable = temporary.resolve("ae").toAbsolutePath();
    var defaults =
        new CommandDefaults(
                site,
                List.of("sha256:abc123"),
                List.of(),
                List.of(),
                List.of("r-000000000006", "r-000000000003"),
                List.of(),
                java.util.Map.of(),
                java.util.Map.of(),
                site.resolveSibling("servers.json"),
                List.of(),
                "",
                null,
                java.util.Map.of(),
                AssetArchiveStore.NONE,
                "",
                new InspectorStore(null),
                "sha256:abc123",
                "",
                "",
                "r-000000000006")
            .withReceiptKinds(
                java.util.Map.of("r-000000000006", "rollback", "r-000000000003", "apply"));
    SwingUtilities.invokeAndWait(() -> {
      var p = new CheckEvidencePanel(site, () -> null, () -> {});
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(new Engine(executable)));
      LocalCommandPanel.withDefaults(p, defaults);
      assertEquals("r-000000000003", field(p, "Receipt").getText());
      assertTrue(button(p, "Run").isEnabled());
      field(p, "Receipt").setText("r-000000000006");
      assertFalse(button(p, "Run").isEnabled());
      assertTrue(defaults.checkable("r-000000000003"));
      assertFalse(defaults.checkable("r-000000000006"));
    });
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

  private static void recolor(Component component) {
    if (component instanceof JComponent styled) {
      if (styled.getClientProperty("studio.fg") instanceof String token)
        styled.setForeground(StudioTheme.color(token));
      if (styled.getClientProperty("studio.bg") instanceof String token)
        styled.setBackground(StudioTheme.color(token));
    }
    if (component instanceof Container container)
      for (Component child : container.getComponents()) recolor(child);
  }
}
