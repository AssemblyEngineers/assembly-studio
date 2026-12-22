package org.assemblyengine.studio.workspace.plan;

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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormatCheckPanelTest {
  @TempDir Path temporary;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void requiresAnExplicitRunAndCapturesExactInvocationAndSite() throws Exception {
    var runsCreated = new AtomicInteger();
    var invocation = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var published = new CountDownLatch(1);
    var panelRef = new AtomicReference<FormatCheckPanel>();
    Path site = Files.createDirectories(temporary.resolve("my saved site"));
    Path executable = temporary.resolve("tools/ae executable");
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new FormatCheckPanel(
              site,
              () -> {
                runsCreated.incrementAndGet();
                return new FormatCheckPanel.Run() {
                  public CommandReport run(Invocation request) {
                    invocation.set(request);
                    entered.countDown();
                    awaitUninterruptibly(release);
                    return new CommandReport("Finished: 1 file", "raw stdout", "raw stderr");
                  }

                  public void cancel() {}
                };
              },
              () -> {});
      panelRef.set(panel);
      result(panel)
          .getDocument()
          .addDocumentListener(
              onChange(() -> {
                if (result(panel).getText().contains("raw stderr")) published.countDown();
              }));
      BlockedButtons.assertInert(button(panel, "formatCheckRun"));
      setEngine(panel, executable);
      assertTrue(Buttons.acts(button(panel, "formatCheckRun")));
      assertEquals(0, runsCreated.get(), "choosing an engine must not execute the command");
    });

    try {
      SwingUtilities.invokeAndWait(() -> button(panelRef.get(), "formatCheckRun").doClick());
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      Invocation captured = invocation.get();
      assertNotNull(captured);
      assertEquals(executable.toAbsolutePath().normalize(), captured.executable());
      assertEquals(site.toAbsolutePath().normalize(), captured.directory());
      assertEquals(List.of("--json", "fmt", "--check"), captured.arguments());

      var edtResponsive = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(edtResponsive::countDown);
      assertTrue(edtResponsive.await(1, TimeUnit.SECONDS), "the check must not block the EDT");
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert(button(panelRef.get(), "formatCheckRun"));
        assertFalse(button(panelRef.get(), "formatCheckChooseEngine").isEnabled());
      });

      release.countDown();
      assertTrue(published.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        String text = result(panelRef.get()).getText();
        assertTrue(text.contains("Finished: 1 file"));
        assertTrue(text.contains("raw stdout"));
        assertTrue(text.contains("raw stderr"));
        assertTrue(Buttons.acts(button(panelRef.get(), "formatCheckRun")));
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panelRef.get().close());
    }
  }

  @Test
  void cancellationKeepsRunLockedUntilOwnedWorkCompletes() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancellationRequested = new CountDownLatch(1);
    var cancelled = new AtomicInteger();
    var panelRef = new AtomicReference<FormatCheckPanel>();
    Files.createDirectories(temporary.resolve("site"));
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new FormatCheckPanel(
              temporary.resolve("site"),
              () ->
                  new FormatCheckPanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      entered.countDown();
                      awaitUninterruptibly(release);
                      return new CommandReport("Finished: 1 file", "raw stdout", "raw stderr");
                    }

                    public void cancel() {
                      cancelled.incrementAndGet();
                      cancellationRequested.countDown();
                    }
                  },
              () -> {});
      panelRef.set(panel);
      setEngine(panel, temporary.resolve("ae"));
      button(panel, "formatCheckRun").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> button(panelRef.get(), "formatCheckCancel").doClick());
      assertTrue(cancellationRequested.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(1, cancelled.get());
        BlockedButtons.assertInert(button(panelRef.get(), "formatCheckRun"));
        assertFalse(button(panelRef.get(), "formatCheckChooseEngine").isEnabled());
        assertFalse(button(panelRef.get(), "formatCheckCancel").isEnabled());
        assertTrue(
            result(panelRef.get())
                .getText()
                .contains("Cancellation requested; waiting for the command to finish…"));
      });
      var unlocked = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() ->
          result(panelRef.get())
              .getDocument()
              .addDocumentListener(
                  onChange(() -> {
                    if (result(panelRef.get()).getText().contains("raw stderr"))
                      unlocked.countDown();
                  })));
      release.countDown();
      assertTrue(unlocked.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(
          () -> assertTrue(Buttons.acts(button(panelRef.get(), "formatCheckRun"))));
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panelRef.get().close());
    }
  }

  @Test
  void closeCancelsOwnedRunAndIgnoresLateResult() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var returned = new CountDownLatch(1);
    var cancellationRequested = new CountDownLatch(1);
    var panelRef = new AtomicReference<FormatCheckPanel>();
    Files.createDirectories(temporary.resolve("site"));
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new FormatCheckPanel(
              temporary.resolve("site"),
              () ->
                  new FormatCheckPanel.Run() {
                    public CommandReport run(Invocation request) {
                      entered.countDown();
                      awaitUninterruptibly(release);
                      returned.countDown();
                      return new CommandReport("late result", "late stdout", "late stderr");
                    }

                    public void cancel() {
                      cancellationRequested.countDown();
                    }
                  },
              () -> {});
      panelRef.set(panel);
      setEngine(panel, temporary.resolve("ae"));
      button(panel, "formatCheckRun").doClick();
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    try {
      SwingUtilities.invokeAndWait(() -> panelRef.get().close());
      assertTrue(cancellationRequested.await(5, TimeUnit.SECONDS));
      release.countDown();
      assertTrue(returned.await(5, TimeUnit.SECONDS));
      var publicationBarrier = new CountDownLatch(1);
      SwingUtilities.invokeLater(publicationBarrier::countDown);
      assertTrue(publicationBarrier.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(button(panelRef.get(), "formatCheckRun").isEnabled());
        assertFalse(result(panelRef.get()).getText().contains("late result"));
        assertFalse(result(panelRef.get()).getText().contains("late stdout"));
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panelRef.get().close());
    }
  }

  @Test
  void blockedCancellationDoesNotBlockEdtOrRepeatWhenClosed() throws Exception {
    var runEntered = new CountDownLatch(1);
    var releaseRun = new CountDownLatch(1);
    var runReturned = new CountDownLatch(1);
    var cancellationEntered = new CountDownLatch(1);
    var releaseCancellation = new CountDownLatch(1);
    var cancellationFinished = new CountDownLatch(1);
    var cancelCalls = new AtomicInteger();
    var panelRef = new AtomicReference<FormatCheckPanel>();
    Files.createDirectories(temporary.resolve("site"));
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new FormatCheckPanel(
              temporary.resolve("site"),
              () ->
                  new FormatCheckPanel.Run() {
                    public CommandReport run(Invocation request) {
                      runEntered.countDown();
                      awaitUninterruptibly(releaseRun);
                      runReturned.countDown();
                      return new CommandReport("late report", "late stdout", "late stderr");
                    }

                    public void cancel() {
                      cancelCalls.incrementAndGet();
                      cancellationEntered.countDown();
                      awaitUninterruptibly(releaseCancellation);
                      cancellationFinished.countDown();
                    }
                  },
              () -> {});
      panelRef.set(panel);
      setEngine(panel, temporary.resolve("ae"));
      button(panel, "formatCheckRun").doClick();
    });
    try {
      assertTrue(runEntered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> button(panelRef.get(), "formatCheckCancel").doClick());
      assertTrue(cancellationEntered.await(5, TimeUnit.SECONDS));

      var edtPulse = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        edtPulse.countDown();
        panelRef.get().close();
      });
      assertTrue(edtPulse.await(1, TimeUnit.SECONDS));
      assertEquals(1, cancelCalls.get(), "closing after cancel must reuse the outstanding signal");

      releaseCancellation.countDown();
      assertTrue(cancellationFinished.await(5, TimeUnit.SECONDS));
      releaseRun.countDown();
      assertTrue(runReturned.await(5, TimeUnit.SECONDS));
      var publicationBarrier = new CountDownLatch(1);
      SwingUtilities.invokeLater(publicationBarrier::countDown);
      assertTrue(publicationBarrier.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(1, cancelCalls.get());
        assertFalse(result(panelRef.get()).getText().contains("late report"));
        assertFalse(result(panelRef.get()).getText().contains("late stdout"));
      });
    } finally {
      releaseCancellation.countDown();
      releaseRun.countDown();
      SwingUtilities.invokeAndWait(() -> panelRef.get().close());
    }
  }

  @Test
  void shortDeadlineSignalsCancellationAndPreservesFinishedReport() throws Exception {
    var runEntered = new CountDownLatch(1);
    var releaseRun = new CountDownLatch(1);
    var cancellationRequested = new CountDownLatch(1);
    var releaseCancellation = new CountDownLatch(1);
    var reportPublished = new CountDownLatch(1);
    var panelRef = new AtomicReference<FormatCheckPanel>();
    Files.createDirectories(temporary.resolve("site"));
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new FormatCheckPanel(
              temporary.resolve("site"),
              () ->
                  new FormatCheckPanel.Run() {
                    public CommandReport run(Invocation request) {
                      runEntered.countDown();
                      awaitUninterruptibly(releaseRun);
                      return new CommandReport(
                          "Finished: 1 file", "captured output", "captured diagnostic");
                    }

                    public void cancel() {
                      cancellationRequested.countDown();
                      awaitUninterruptibly(releaseCancellation);
                    }
                  },
              () -> {},
              1000);
      panelRef.set(panel);
      result(panel)
          .getDocument()
          .addDocumentListener(
              onChange(() -> {
                if (result(panel)
                        .getText()
                        .contains("Time limit reached; cancellation has been requested.")
                    && result(panel).getText().contains("Finished: 1 file"))
                  reportPublished.countDown();
              }));
      setEngine(panel, temporary.resolve("ae"));
      button(panel, "formatCheckRun").doClick();
    });
    try {
      assertTrue(runEntered.await(5, TimeUnit.SECONDS));
      assertTrue(cancellationRequested.await(5, TimeUnit.SECONDS));
      releaseCancellation.countDown();
      releaseRun.countDown();
      assertTrue(reportPublished.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        String text = result(panelRef.get()).getText();
        assertTrue(text.contains("Time limit reached; cancellation has been requested."));
        assertTrue(text.contains("Finished: 1 file"));
        assertTrue(text.contains("captured output"));
        assertTrue(text.contains("captured diagnostic"));
        assertFalse(text.contains("Stopped"));
        assertFalse(text.contains("Check cancelled."));
      });
    } finally {
      releaseCancellation.countDown();
      releaseRun.countDown();
      SwingUtilities.invokeAndWait(() -> panelRef.get().close());
    }
  }

  @Test
  void panelScreenshotsAtTheCompactWidthInEveryTheme() throws Exception {
    Path longSite =
        temporary
            .resolve("a-really-long-directory-name-for-preview-and-layout-checks")
            .resolve("another long directory")
            .resolve("site");
    for (Theme theme : Theme.values()) {
      for (String state : List.of("command-preview", "result")) {
        var panelRef = new AtomicReference<FormatCheckPanel>();
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var panel =
              new FormatCheckPanel(
                  longSite,
                  () ->
                      new FormatCheckPanel.Run() {
                        public CommandReport run(Invocation invocation) {
                          throw new AssertionError();
                        }

                        public void cancel() {}
                      },
                  () -> {});
          panelRef.set(panel);
          setEngine(panel, temporary.resolve("an executable with a long name"));
          if (state.equals("result"))
            result(panel)
                .setText(
                    "Formatting check refused: 2 finding(s).\nFMT001: saved file has a boundary warning.\n\nStandard output\n"
                        + "x".repeat(1200)
                        + "\n\nStandard error\n"
                        + "diagnostic ".repeat(60));
        });
        SwingUtilities.invokeAndWait(() -> {
          var panel = panelRef.get();
          StudioTheme.refreshTree(panel);
          settle(panel);
          var run = button(panel, "formatCheckRun");
          var cancel = button(panel, "formatCheckCancel");
          var close = panel.closeButton();
          for (var control : List.of(run, cancel, close)) assertInside(panel, control);
          if (state.equals("command-preview")) {
            var details = area(panel, "formatCheckArguments").getText();
            assertTrue(details.startsWith("Engine: "));
            assertTrue(details.contains("another long directory"));
            assertTextBottomVisible(area(panel, "formatCheckBoundary"));
            var preview = area(panel, "formatCheckPreview");
            assertFalse(preview.isEditable());
            var block = SwingUtilities.getAncestorOfClass(CommandBlock.class, preview);
            assertInside(panel, block);
            ((JButton) find(panel, "formatCheckFullCommand")).doClick();
            var disclosure = (AbstractButton) find(panel, "formatCheckDetails");
            if (!disclosure.isSelected()) disclosure.doClick();
            settle(panel);
            assertInside(panel, block);
            assertInside(panel, area(panel, "formatCheckArguments").getParent().getParent());
          } else {
            assertTrue(result(panel).getText().contains("Standard error"));
          }
          paint(panel, "format-check-" + state + "-" + theme.id());
        });
        SwingUtilities.invokeAndWait(() -> panelRef.get().close());
      }
    }
  }

  @Test
  void commandFailureHasACleanHeadlineAndCopyableDetailsInEveryTheme() throws Exception {
    for (Theme theme : Theme.values()) {
      var settled = new CountDownLatch(1);
      var panelRef = new AtomicReference<FormatCheckPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel =
            new FormatCheckPanel(
                temporary,
                () ->
                    new FormatCheckPanel.Run() {
                      public CommandReport run(Invocation invocation) {
                        return new CommandReport(
                            "Engine error (state): example failure",
                            "exact command output",
                            "",
                            org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched(),
                            null,
                            "The formatting check failed.");
                      }

                      public void cancel() {}
                    },
                () -> {});
        panelRef.set(panel);
        setEngine(panel, temporary.resolve("ae"));
        result(panel)
            .getDocument()
            .addDocumentListener(
                onChange(() -> {
                  if (result(panel).getText().contains("example failure")) settled.countDown();
                }));
        button(panel, "formatCheckRun").doClick();
      });
      try {
        assertTrue(settled.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
          var panel = panelRef.get();
          var summary = area(panel, "formatCheckSummary");
          assertEquals("The formatting check failed.", summary.getText());
          var details = (AbstractButton) find(panel, "formatCheckRawResult");
          assertFalse(details.isSelected());
          details.doClick();
          assertTrue(result(panel).getText().contains("exact command output"));
          assertTrue(button(panel, "formatCheckRawResultCopy").isVisible());
          settle(panel);
          paint(panel, "format-check-failure-details-" + theme.id());
        });
      } finally {
        SwingUtilities.invokeAndWait(() -> panelRef.get().close());
      }
    }
  }

  @Test
  void engineDetailsAndCommandPreviewFitTheCompactWidthInEveryTheme() throws Exception {
    Path executable = temporary.resolve("tools/an engine with a long executable name");
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<FormatCheckPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new FormatCheckPanel(
                temporary,
                () -> {
                  throw new AssertionError();
                },
                () -> {}));
        setEngine(panel.get(), executable);
      });
      SwingUtilities.invokeAndWait(() -> {
        settle(panel.get());
        var details = area(panel.get(), "formatCheckArguments").getText();
        assertTrue(details.startsWith("Engine: "));
        assertTrue(details.contains(executable.toString()));
        assertInside(panel.get(), button(panel.get(), "formatCheckChooseEngine"));
        assertEquals(
            "Studio will check the formatting of every saved design and kit file in "
                + temporary.getFileName()
                + ". No file is changed.",
            area(panel.get(), "formatCheckEffect").getText());
        var preview = area(panel.get(), "formatCheckPreview");
        var expected =
            new Invocation(executable, temporary, List.of("--json", "fmt", "--check"))
                .with(new Engine(executable));
        assertEquals(CommandConfirmation.commands(List.of(expected)), preview.getText());
        assertTrue(details.endsWith(expected.preview()));
        var block = (CommandBlock) SwingUtilities.getAncestorOfClass(CommandBlock.class, preview);
        block.foldToggle().doClick();
        settle(panel.get());
        assertTrue(preview.getParent().getHeight() > 0);
        assertTrue(Buttons.acts(button(panel.get(), "formatCheckRun")));
        paint(panel.get(), "format-check-engine-" + theme.id());
        panel.get().close();
      });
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
      var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    boolean interrupted = false;
    while (true) {
      try {
        latch.await();
        break;
      } catch (InterruptedException ignored) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  private static void assertInside(Container root, Component child) {
    Point point = SwingUtilities.convertPoint(child.getParent(), child.getLocation(), root);
    assertTrue(point.x >= 0 && point.y >= 0);
    assertTrue(
        point.x + child.getWidth() <= root.getWidth(), child.getName() + " exceeds panel width");
    assertTrue(
        point.y + child.getHeight() <= root.getHeight(), child.getName() + " exceeds panel height");
  }

  private static void assertTextBottomVisible(JTextArea area) {
    assertTrue(area.getHeight() > 0, "boundary warning has no visible height");
    try {
      var finalCharacter = area.modelToView2D(area.getDocument().getLength() - 1);
      assertNotNull(finalCharacter, "boundary warning has no final character bounds");
      assertTrue(
          finalCharacter.getMaxY() <= area.getHeight() - area.getInsets().bottom,
          "boundary warning text is clipped at its final line");
    } catch (javax.swing.text.BadLocationException exception) {
      fail("could not locate the final boundary warning character", exception);
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }

  private static DocumentListener onChange(Runnable action) {
    return new DocumentListener() {
      public void insertUpdate(DocumentEvent event) {
        action.run();
      }

      public void removeUpdate(DocumentEvent event) {
        action.run();
      }

      public void changedUpdate(DocumentEvent event) {
        action.run();
      }
    };
  }

  private static void setEngine(FormatCheckPanel panel, Path executable) {
    LocalCommandPanel.withEngine(
        panel, WorkspaceEngine.fixed(new Engine(executable.toAbsolutePath().normalize())));
  }

  private static JTextArea result(Container root) {
    return area(root, "formatCheckResult");
  }

  private static JTextArea area(Container root, String name) {
    return (JTextArea) find(root, name);
  }

  private static JButton button(Container root, String name) {
    return (JButton) find(root, name);
  }

  private static Component find(Container root, String name) {
    for (Component component : root.getComponents()) {
      if (name.equals(component.getName())) return component;
      if (component instanceof Container nested) {
        Component found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
