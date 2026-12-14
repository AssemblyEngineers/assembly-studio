package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RecoveryInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecoveryPanelTest {
  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container c) {
        var found = named(c, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void inspectionIsExplicitAndOffEdtWithoutHistory(@TempDir Path site) throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var rendered = new CountDownLatch(1);
    var offEdt = new AtomicBoolean();
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new RecoveryPanel(
              site,
              new MutationRuns(),
              path -> {
                offEdt.set(!SwingUtilities.isEventDispatchThread());
                started.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                return RecoveryInspection.inspect(path);
              });
      var details = (JTextArea) named(panel[0], "recoveryRecords");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Inspection started:")) rendered.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      assertTrue(
          ((JTextArea) named(panel[0], "recoveryRunDetails"))
              .getText()
              .contains("Inspect local records to find receipts"));
      assertEquals(1, started.getCount());
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    assertTrue(offEdt.get());
    release.countDown();
    assertTrue(rendered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      String text = ((JTextArea) named(panel[0], "recoveryRecords")).getText();
      assertTrue(text.contains("Receipt store:"));
      assertTrue(text.contains("sampled separately"));
      panel[0].close();
    });
  }

  @Test
  void closeRejectsLateInspection(@TempDir Path site) throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new RecoveryPanel(
              site,
              new MutationRuns(),
              path -> {
                started.countDown();
                while (true) {
                  try {
                    release.await();
                    break;
                  } catch (InterruptedException ignored) {
                  }
                }
                try {
                  return RecoveryInspection.inspect(path);
                } finally {
                  finished.countDown();
                }
              });
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(panel[0]::close);
    release.countDown();
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(
          ((JTextArea) named(panel[0], "recoveryRecords"))
              .getText()
              .contains("Inspection started:"));
      assertFalse(((JButton) named(panel[0], "recoveryInspect")).isEnabled());
    });
  }

  @Test
  void pendingMarkerCanBeInspectedWithoutHistory(@TempDir Path temporary) throws Exception {
    Path site = temporary.toRealPath();
    Files.createDirectories(site.resolve(".ae/index"));
    Files.writeString(site.resolve(".ae/index/pending.json"), "{}");
    var rendered = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] = new RecoveryPanel(site, new MutationRuns(), RecoveryInspection::inspect);
      var details = (JTextArea) named(panel[0], "recoveryRecords");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Inspection started:")) rendered.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(rendered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) named(panel[0], "recoveryRecords"))
              .getText()
              .contains("Pending index marker: Recorded"));
      panel[0].close();
    });
  }

  @Test
  void reopeningObservesActiveRunWithoutCancellingIt(@TempDir Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(".ae").resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path exe = temp.resolve("exe"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var review =
        org.assemblyengine.studio.cli.MutationReview.capture(
            org.assemblyengine.studio.cli.MutationReview.Mode.APPLY,
            exe,
            site,
            config,
            "sandbox",
            "p-49bcd844612d72ac");
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancelled = new AtomicBoolean();
    var runs =
        org.assemblyengine.studio.cli.MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public org.assemblyengine.studio.cli.ProcessRunner.Result run(
                      org.assemblyengine.studio.cli.Invocation invocation) {
                    started.countDown();
                    try {
                      release.await();
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                    return new org.assemblyengine.studio.cli.ProcessRunner.Nonzero(
                        1,
                        stagedRefusal(),
                        "private credential",
                        org.assemblyengine.studio.cli.ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {
                    cancelled.set(true);
                  }
                },
            java.time.Duration.ofMinutes(1));
    var run = runs.submit(review);
    assertTrue(started.await(5, TimeUnit.SECONDS));
    var rendered = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      var first = new RecoveryPanel(site, runs, RecoveryInspection::inspect);
      first.close();
      panel[0] = new RecoveryPanel(site, runs, RecoveryInspection::inspect);
      var details = (JTextArea) named(panel[0], "recoveryRunDetails");
      assertTrue(details.getText().contains("Running"));
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Saved local results read at"))
                    rendered.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
    });
    assertFalse(cancelled.get());
    var inspectionStarted = new CountDownLatch(1);
    var inspectionRelease = new CountDownLatch(1);
    var inspectionFinished = new CountDownLatch(1);
    var selectionPanel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      selectionPanel[0] =
          new RecoveryPanel(
              site,
              runs,
              path -> {
                inspectionStarted.countDown();
                while (true) {
                  try {
                    inspectionRelease.await();
                    break;
                  } catch (InterruptedException ignored) {
                  }
                }
                try {
                  return RecoveryInspection.inspect(path);
                } finally {
                  inspectionFinished.countDown();
                }
              });
      ((JButton) named(selectionPanel[0], "recoveryInspect")).doClick();
    });
    assertTrue(inspectionStarted.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() ->
        ((javax.swing.JList<?>) named(selectionPanel[0], "recoveryHistory")).clearSelection());
    inspectionRelease.countDown();
    assertTrue(inspectionFinished.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) named(selectionPanel[0], "recoveryRecords"))
              .getText()
              .contains("selection changed"));
      assertTrue(((JButton) named(selectionPanel[0], "recoveryInspect")).isEnabled());
      selectionPanel[0].close();
    });
    release.countDown();
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertTrue(rendered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) named(panel[0], "recoveryRunDetails"))
              .getText()
              .contains("Saved local results read at"));
      String text = ((JTextArea) named(panel[0], "recoveryRunDetails")).getText();
      assertTrue(text.contains("Reported stage 1: receipt r-000000000001"));
      assertTrue(text.contains("Finding code: AE6007"));
      assertFalse(text.contains("private credential"));
      assertFalse(text.contains("receipt null"));
      panel[0].close();
      var reopened = new RecoveryPanel(site, runs, RecoveryInspection::inspect);
      assertTrue(
          ((JTextArea) named(reopened, "recoveryRunDetails"))
              .getText()
              .contains("Finding code: AE6007"));
      @SuppressWarnings("unchecked")
      var history = (JList<MutationRuns.Run>) named(reopened, "recoveryHistory");
      var row =
          history
              .getCellRenderer()
              .getListCellRendererComponent(
                  history, history.getModel().getElementAt(0), 0, false, false);
      assertEquals(
          "Apply p-49bcd844612d72ac | Reported refusal",
          org.assemblyengine.studio.WorkspaceTestSupport.component(row, JLabel.class).getText());
      reopened.close();
    });
    assertFalse(cancelled.get());
  }

  @Test
  void historyLabelsPreserveUnknownOutcomeAndTerminationBoundaries() {
    assertEquals(
        "Interrupted; outcome unknown",
        RecoveryPanel.historyStatus(MutationOutcome.Status.INTERRUPTED));
    assertEquals(
        "May still be running",
        RecoveryPanel.historyStatus(MutationOutcome.Status.TERMINATION_UNCONFIRMED));
    assertEquals(
        "Not launched (review refused)",
        RecoveryPanel.historyStatus(MutationOutcome.Status.REVIEW_REFUSED));
    assertEquals(
        "Reported completion",
        RecoveryPanel.historyStatus(MutationOutcome.Status.REPORTED_SUCCESS));
    assertEquals(
        "Reported refusal", RecoveryPanel.historyStatus(MutationOutcome.Status.REPORTED_REFUSAL));
    assertEquals(
        "Reported fault", RecoveryPanel.historyStatus(MutationOutcome.Status.REPORTED_FAULT));
    assertEquals("Outcome unknown", RecoveryPanel.historyStatus(MutationOutcome.Status.UNKNOWN));
  }

  static String stagedRefusal() {
    return "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\"p-49bcd844612d72ac\"}\n"
        + "{\"event\":\"stage_finished\",\"stage\":1,\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\",\"plan_id\":\"p-49bcd844612d72ac\",\"cells\":2}\n"
        + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6007\",\"cause\":\"test\",\"message\":\"private credential\"}]}\n";
  }

  @Test
  void screenshotsInEveryThemeAtBothSizes() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel =
            new RecoveryPanel(Path.of("/site"), new MutationRuns(), RecoveryInspection::inspect);
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
        var size = panel.getPreferredSize();
        panel.setSize(size);
        layout(panel);
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel.printAll(graphics);
        graphics.dispose();
        panel.close();
      });
      javax.imageio.ImageIO.write(
          image.get(),
          "png",
          output
              .resolve("recovery-panel-" + theme.name().toLowerCase(java.util.Locale.ROOT) + ".png")
              .toFile());
    }
  }

  @Test
  void populatedScreenshotsInEveryThemeAtBothSizes(@TempDir Path temporary) throws Exception {
    Path root = temporary.toRealPath();
    Path pending = Files.createDirectory(root.resolve("pending"));
    Files.createDirectories(pending.resolve(".ae/index"));
    Files.writeString(pending.resolve(".ae/index/pending.json"), "{}");
    Path malformed = Files.createDirectory(root.resolve("malformed"));
    Files.createDirectories(malformed.resolve("receipts/invalid"));
    captureInspectedScreenshots(pending, "pending", "Pending index marker: Recorded");
    captureInspectedScreenshots(
        malformed, "malformed", "Receipts needing repair: Unknown; store inspection incomplete");
  }

  private static void captureInspectedScreenshots(Path site, String state, String expected)
      throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    var ready = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] = new RecoveryPanel(site, new MutationRuns(), RecoveryInspection::inspect);
      var details = (JTextArea) named(panel[0], "recoveryRecords");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Inspection started:")) ready.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(ready.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() ->
        assertTrue(((JTextArea) named(panel[0], "recoveryRecords")).getText().contains(expected)));
    for (var theme : Theme.values()) {
      var image = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        SwingUtilities.updateComponentTreeUI(panel[0]);
        var size = panel[0].getPreferredSize();
        panel[0].setSize(size);
        layout(panel[0]);
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel[0].printAll(graphics);
        graphics.dispose();
      });
      javax.imageio.ImageIO.write(
          image.get(),
          "png",
          output
              .resolve(
                  "recovery-panel-"
                      + state
                      + "-"
                      + theme.name().toLowerCase(java.util.Locale.ROOT)
                      + ".png")
              .toFile());
    }
    SwingUtilities.invokeAndWait(panel[0]::close);
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (Component child : parent.getComponents()) if (child instanceof Container c) layout(c);
  }
}
