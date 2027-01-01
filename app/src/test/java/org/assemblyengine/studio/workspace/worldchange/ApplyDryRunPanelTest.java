package org.assemblyengine.studio.workspace.worldchange;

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
import java.util.List;
import java.util.Set;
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
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplyDryRunPanelTest {
  @TempDir Path temporary;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void validatesInputsAndRunsOnlyOnClickWithExactInvocation() throws Exception {
    var created = new AtomicInteger();
    var captured = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<ApplyDryRunPanel>();
    Path site = Files.createDirectories(temporary.resolve("saved site"));
    Path executable = temporary.resolve("ae executable").toAbsolutePath();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ApplyDryRunPanel(
              site,
              () -> {
                created.incrementAndGet();
                return new ApplyDryRunPanel.Run() {
                  public CommandReport run(Invocation invocation) {
                    captured.set(invocation);
                    entered.countDown();
                    await(release);
                    return new CommandReport("finished", "stdout", "stderr");
                  }

                  public void cancel() {}
                };
              },
              () -> {},
              120_000));
      var p = panel.get();
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(new Engine(executable)));
      BlockedButtons.assertInert(button(p, "Run"));
      field(p, "Configuration").setText(temporary.resolve("server config.json").toString());
      inputs(p);
      for (String invalid : List.of("", "UPPER", "bad name", "-invalid")) {
        field(p, "Server").setText(invalid);
        BlockedButtons.assertInert(button(p, "Run"));
      }
      field(p, "Server").setText("main");
      inputs(p);
      for (String invalid : List.of("p-", "p-ABC", "abc", "p-12345678901234567")) {
        field(p, "Plan").setText(invalid);
        BlockedButtons.assertInert(button(p, "Run"));
      }
      field(p, "Plan").setText("p-abc");
      assertTrue(Buttons.acts(button(p, "Run")));
      assertTrue(Buttons.acts(button(p, "Run")));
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
              "apply",
              "p-abc",
              "--dry-run",
              "--server",
              "main",
              "--servers",
              temporary.resolve("server config.json").toString()),
          captured.get().arguments());
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Configuration", "Server", "Plan"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void savedReferencePrefillsWithoutRunning() throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("preferences"));
    Path config = temporary.resolve("servers.json");
    java.nio.file.Files.writeString(
        config,
        """
        {"main":{"key":"abc","port":25565,"sandbox":true,"sites":["%s"]}}
        """
            .formatted(temporary.resolve("site").toAbsolutePath().normalize()));
    preferences.setServerSelection(config, "main");
    // The servers file is beside the site and not in it, where Studio would refuse it.
    Path site = java.nio.file.Files.createDirectories(temporary.resolve("site"));
    var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, null);
    var realConfig = config.toRealPath();
    SwingUtilities.invokeAndWait(() -> {
      var panel = new ApplyDryRunPanel(site, preferences, () -> {});
      LocalCommandPanel.withEngine(
          panel, WorkspaceEngine.fixed(new Engine(temporary.resolve("ae").toAbsolutePath())));
      panel.refreshDefaults(defaults);
      assertEquals(realConfig.toString(), field(panel, "Configuration").getText());
      assertEquals("main", field(panel, "Server").getText());
      BlockedButtons.assertInert(button(panel, "Run"));
      panel.close();
    });
  }

  @Test
  void completedRunUnlocksInputsAndKeepsTheCapturedEvidence() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<ApplyDryRunPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ApplyDryRunPanel(
              temporary,
              () ->
                  new ApplyDryRunPanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      entered.countDown();
                      await(release);
                      return new CommandReport(
                          "finished report", "captured stdout", "captured stderr");
                    }

                    public void cancel() {}
                  },
              () -> {},
              120_000));
      LocalCommandPanel.withEngine(
          panel.get(), WorkspaceEngine.fixed(new Engine(temporary.resolve("ae").toAbsolutePath())));
      field(panel.get(), "Configuration").setText(temporary.resolve("servers.json").toString());
      field(panel.get(), "Server").setText("main");
      inputs(panel.get());
      button(panel.get(), "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Configuration", "Server", "Plan"))
          assertFalse(field(panel.get(), name).isEnabled(), name);
        BlockedButtons.assertInert(button(panel.get(), "Run"));
      });
      release.countDown();
      waitFor(() -> area(panel.get(), "Result").getText().contains("captured stderr"));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Configuration", "Server", "Plan"))
          assertTrue(field(panel.get(), name).isEnabled(), name);
        assertTrue(Buttons.acts(button(panel.get(), "Run")));
        String evidence = area(panel.get(), "Result").getText();
        assertTrue(evidence.contains("--servers"));
        assertTrue(evidence.contains("servers.json"));
        assertTrue(evidence.contains("main"));
        assertTrue(evidence.contains("finished report"));
        assertTrue(evidence.contains("captured stdout"));
        assertTrue(evidence.contains("captured stderr"));
        field(panel.get(), "Server").setText("other");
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
    var panel = new AtomicReference<ApplyDryRunPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ApplyDryRunPanel(
              temporary,
              () ->
                  new ApplyDryRunPanel.Run() {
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
              () -> {},
              120_000));
      LocalCommandPanel.withEngine(
          panel.get(), WorkspaceEngine.fixed(new Engine(temporary.resolve("ae").toAbsolutePath())));
      field(panel.get(), "Configuration").setText(temporary.resolve("servers.json").toString());
      field(panel.get(), "Server").setText("main");
      inputs(panel.get());
      button(panel.get(), "Run").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "Cancel").doClick());
      assertTrue(cancelEntered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        for (String name : List.of("Configuration", "Server", "Plan"))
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
  void anUnreachableServerNamesTheFailureAndOffersRetryWithoutChangingTheWorld() throws Exception {
    var fixture = EarthworksPlanFixture.create(temporary);
    var site = fixture.scope().root();
    var engine = fixture.engine();
    var plan = fixture.planId();
    var config = temporary.resolve("servers.json");
    var panel = new AtomicReference<ApplyDryRunPanel>();
    try (var offline = new java.net.Socket()) {
      offline.bind(new java.net.InetSocketAddress("127.0.0.1", 0));
      Files.writeString(
          config,
          org.assemblyengine.studio.json.Json.encode(
              java.util.Map.of(
                  "offline",
                  java.util.Map.of(
                      "key",
                      "local-test-key",
                      "port",
                      offline.getLocalPort(),
                      "sandbox",
                      true,
                      "sites",
                      List.of(site.toString())))));
      var defaults = offlineDefaults(fixture, config);
      SwingUtilities.invokeAndWait(() -> {
        var p =
            LocalCommandPanel.withEngine(
                new ApplyDryRunPanel(
                    site, (org.assemblyengine.studio.settings.StudioPreferences) null, () -> {}),
                WorkspaceEngine.fixed(engine));
        LocalCommandPanel.withDefaults(p, defaults);
        panel.set(p);
        field(p, "Configuration").setText(config.toString());
        field(p, "Server").setText("offline");
        field(p, "Plan").setText(plan);
        var run = button(p, "Run");
        assertTrue(Buttons.acts(run));
        run.doClick(0);
      });
      waitFor(() -> "Retry".equals(button(panel.get(), "Run").getText()), 45);
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        var heading = area(p, "Summary").getText();
        var exact = area(p, "Result").getText();
        var cause =
            exact.contains("HttpConnectTimeoutException")
                ? "the connection timed out"
                : "the connection could not be opened";
        assertEquals(
            "Couldn’t reach the server offline: "
                + cause
                + " while getting server information. Check that the server is running and its address in your servers file, then retry.",
            heading);
        assertTrue(exact.contains("Connect") && exact.contains("/v1/info"));
        assertTrue(exact.contains("--dry-run"));
        for (Theme theme : Theme.values()) {
          StudioTheme.install(theme);
          StudioTheme.refreshTree(p);
          settle(p);
          paint(p, "apply-dry-run-offline-" + theme.id());
        }
        var retry = button(p, "Run");
        assertTrue(Buttons.acts(retry));
        retry.doClick(0);
        BlockedButtons.assertInert(retry);
      });
      waitFor(() -> "Retry".equals(button(panel.get(), "Run").getText()), 45);
      assertTrue(
          org.assemblyengine.studio.artifacts.ReceiptInspection.discover(fixture.scope().world())
              .receiptIds()
              .isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (panel.get() != null) panel.get().close();
      });
    }
  }

  private CommandDefaults offlineDefaults(EarthworksPlanFixture fixture, Path config)
      throws IOException {
    return CommandTestHooks.loadDefaults(
        fixture.scope(),
        new StudioPreferences(temporary.resolve("preferences")),
        new LanguageContext(0, null, null),
        SiteState.empty().withServers(config, "offline", null),
        Set.of(CommandForm.DRY_RUN));
  }

  @Test
  void boundaryAndScreenshotsInEveryTheme() throws Exception {
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<ApplyDryRunPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new ApplyDryRunPanel(
                temporary.resolve("a long saved site directory"),
                () -> {
                  throw new AssertionError();
                },
                () -> {},
                120_000));
        String boundary = area(panel.get(), "Boundary").getText();
        assertTrue(boundary.contains("without changing the world"));
        assertTrue(boundary.contains("first unapplied stage"));
        assertTrue(boundary.contains("a later apply still checks the world again"));
        LocalCommandPanel.withEngine(
            panel.get(),
            WorkspaceEngine.fixed(new Engine(temporary.resolve("ae executable").toAbsolutePath())));
        field(panel.get(), "Configuration").setText(temporary.resolve("servers.json").toString());
        field(panel.get(), "Server").setText("main");
        inputs(panel.get());
      });
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.refreshTree(panel.get());
        settle(panel.get());
        for (String name : List.of("Configuration", "Server", "Plan")) {
          assertInside(panel.get(), field(panel.get(), name));
        }
        assertTrue(area(panel.get(), "Effect").getText().startsWith("Studio will ask "));
        assertTrue(area(panel.get(), "Effect").getText().endsWith("The world is not changed."));
        assertInside(
            panel.get(),
            SwingUtilities.getAncestorOfClass(CommandBlock.class, area(panel.get(), "Preview")));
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
        paint(panel.get(), "apply-dry-run-" + theme.id());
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

  private static void inputs(Container panel) {
    field(panel, "Plan").setText("p-abc");
  }

  private static void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
    waitFor(condition, 5);
  }

  private static void waitFor(java.util.function.BooleanSupplier condition, int seconds)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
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

  private static JTextField field(Container root, String suffix) {
    return (JTextField) find(root, "applyDryRun" + suffix);
  }

  private static JTextArea area(Container root, String suffix) {
    return (JTextArea) find(root, "applyDryRun" + suffix);
  }

  private static JButton button(Container root, String suffix) {
    return (JButton) find(root, "applyDryRun" + suffix);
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
