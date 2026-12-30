package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormatRewritePanelTest {
  @TempDir Path temp;

  private Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private Engine fixture() throws Exception {
    var ae = Files.writeString(temp.resolve("ae"), "#!/bin/sh\nexit 0\n");
    assertTrue(ae.toFile().setExecutable(true));
    return Engine.of(ae);
  }

  private void select(FormatRewritePanel panel, Engine engine) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> LocalCommandPanel.withEngine(panel, WorkspaceEngine.fixed(engine)));
    await(() -> Buttons.acts((JButton) named(panel, "formatRewriteRun")));
  }

  private void await(java.util.function.BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < end) {
      var ok = new boolean[1];
      SwingUtilities.invokeAndWait(() -> ok[0] = condition.getAsBoolean());
      if (ok[0]) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for panel state");
  }

  @Test
  void worldFormattingIsBlockedBeforeEitherLegacyDialogOpens() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var owner = new SiteCommandOwnership();
      var operations = new SessionOperations();
      var session = new FormatSession(owner, operations);
      var runs = new LocalCommandRuns(owner);
      for (boolean world : List.of(false, true)) {
        var bindings = new CommandBindings();
        var format =
            new FormatCommands(
                new javax.swing.JPanel(),
                temp,
                false,
                world,
                runs,
                session,
                WorkspaceEngine.none(),
                operations,
                dialog -> fail("Unexpected dialog"));
        format.bind(bindings);
        for (var id : List.of("edit.check-format", "edit.format")) {
          var reason = bindings.unavailableReason(id);
          if (world) {
            assertTrue(reason.contains("world"));
            assertEquals(reason, bindings.dispatch(id, null, null));
          } else assertEquals(null, reason);
        }
        format.close();
      }
    });
  }

  @Test
  void frozenPreviewReachesRunnerAndHistorySurvivesClose() throws Exception {
    var selection = fixture();
    var site = Files.createDirectory(temp.resolve("site"));
    var owner = new SiteCommandOwnership();
    var session = new FormatSession(owner, new SessionOperations());
    var runs = new LocalCommandRuns(owner);
    var captured = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new FormatRewritePanel[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] =
          LocalCommandPanel.withOwner(
              new FormatRewritePanel(
                  site,
                  session,
                  () ->
                      new LocalCommandPanel.Run() {
                        public CommandReport run(Invocation invocation) {
                          captured.set(invocation);
                          entered.countDown();
                          try {
                            release.await();
                          } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                          }
                          return new CommandReport("done", "output", "");
                        }

                        public void cancel() {
                          release.countDown();
                        }
                      },
                  () -> {}),
              runs);
    });
    select(panel[0], selection);
    var preview = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) named(panel[0], "formatRewriteEffect"))
              .getText()
              .startsWith(
                  "Studio will rewrite the formatting of every saved design and kit file in "));
      preview.set(((JTextArea) named(panel[0], "formatRewritePreview")).getText());
      ((JButton) named(panel[0], "formatRewriteRun")).doClick();
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertSame(selection, captured.get().engine());
    assertEquals(List.of("--json", "fmt"), captured.get().arguments());
    assertEquals(CommandConfirmation.commands(List.of(captured.get())), preview.get());
    SwingUtilities.invokeAndWait(panel[0]::close);
    await(() -> !runs.active());
    assertEquals("output", runs.history(site, "formatRewrite").getFirst().report().stdout());
  }

  @Test
  void closedDuringAdmissionNeverLaunchesAndReleasesReservation() throws Exception {
    var selection = fixture();
    var site = Files.createDirectory(temp.resolve("site"));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var owner =
        new SiteCommandOwnership(path -> {
          entered.countDown();
          try {
            release.await();
          } catch (InterruptedException e) {
            throw new java.io.IOException(e);
          }
          return path.toRealPath();
        });
    var operations = new SessionOperations();
    var session = new FormatSession(owner, operations);
    var runs = new LocalCommandRuns(owner);
    var launched = new java.util.concurrent.atomic.AtomicBoolean();
    var panel = new FormatRewritePanel[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] =
          LocalCommandPanel.withOwner(
              new FormatRewritePanel(
                  site,
                  session,
                  () ->
                      new LocalCommandPanel.Run() {
                        public CommandReport run(Invocation i) {
                          launched.set(true);
                          return new CommandReport("done", "", "");
                        }

                        public void cancel() {}
                      },
                  () -> {}),
              runs);
    });
    select(panel[0], selection);
    SwingUtilities.invokeAndWait(() -> ((JButton) named(panel[0], "formatRewriteRun")).doClick());
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(panel[0]::close);
    release.countDown();
    await(() -> !operations.formatLocked());
    assertFalse(launched.get());
    assertTrue(runs.history(site, "formatRewrite").isEmpty());
    assertTrue(owner.prepareQuit());
  }

  @Test
  void missingEngineAndBusyAdmissionCannotStart() throws Exception {
    var selection = fixture();
    var site = Files.createDirectory(temp.resolve("site"));
    var owner = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(owner, operations);
    var panel = new FormatRewritePanel[1];
    var token = new SessionOperations.Token[1];
    var created = new java.util.concurrent.atomic.AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] =
          LocalCommandPanel.withOwner(
              new FormatRewritePanel(
                  site,
                  session,
                  () -> {
                    created.set(true);
                    throw new AssertionError("must not create command");
                  },
                  () -> {}),
              new LocalCommandRuns(owner));
      BlockedButtons.assertInert((JButton) named(panel[0], "formatRewriteRun"));
      assertTrue(
          ((JTextArea) named(panel[0], "formatRewriteRunReason")).getText().contains("No engine"));
    });
    select(panel[0], selection);
    SwingUtilities.invokeAndWait(() -> {
      token[0] = operations.begin();
      ((JButton) named(panel[0], "formatRewriteRun")).doClick();
      assertTrue(
          ((JTextArea) named(panel[0], "formatRewriteResult")).getText().contains("Wait for site"));
      token[0].workerExited();
      token[0].published();
      panel[0].close();
    });
    assertFalse(created.get());
  }

  @Test
  void failedSubmissionReconcilesAndReleasesReservation() throws Exception {
    var selection = fixture();
    var site = Files.createDirectory(temp.resolve("site"));
    var owner = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(owner, operations);
    var runs = new LocalCommandRuns(owner);
    var panel = new FormatRewritePanel[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] =
          LocalCommandPanel.withOwner(
              new FormatRewritePanel(
                  site,
                  session,
                  () -> {
                    throw new IllegalStateException("cannot create runner");
                  },
                  () -> {}),
              runs);
    });
    select(panel[0], selection);
    SwingUtilities.invokeAndWait(() -> ((JButton) named(panel[0], "formatRewriteRun")).doClick());
    await(() ->
        ((JTextArea) named(panel[0], "formatRewriteResult"))
            .getText()
            .contains("cannot create runner"));
    SwingUtilities.invokeAndWait(() -> assertFalse(operations.formatLocked()));
    assertFalse(runs.active());
    assertTrue(owner.prepareQuit());
    SwingUtilities.invokeAndWait(panel[0]::close);
  }

  @Test
  void dirtyEditorRefusesBeforeRunnerCreation() throws Exception {
    var selection = fixture();
    var site = Files.createDirectory(temp.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var owner = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(owner, operations);
    var runs = new LocalCommandRuns(owner);
    var opened = new CountDownLatch(1);
    var editor = new EditorPanel[1];
    var panel = new FormatRewritePanel[1];
    var created = new java.util.concurrent.atomic.AtomicBoolean();
    var data = org.assemblyengine.studio.demo.DemoSite.openLocal(site);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      editor[0] = new EditorPanel(data, ignored -> {}, ignored -> null, operations);
      session.register(editor[0].formatParticipant());
      editor[0].onStateChanged(() -> {
        if (!editor[0].isBusy() && editor[0].currentFile() != null) opened.countDown();
      });
      editor[0].open(Path.of("site.ae"));
      panel[0] =
          LocalCommandPanel.withOwner(
              new FormatRewritePanel(
                  site,
                  session,
                  () -> {
                    created.set(true);
                    throw new AssertionError();
                  },
                  () -> {}),
              runs);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    await(() -> !operations.pending());
    select(panel[0], selection);
    SwingUtilities.invokeAndWait(() -> {
      var area = findType(editor[0], org.fife.ui.rsyntaxtextarea.RSyntaxTextArea.class);
      area.append("dirty");
      ((JButton) named(panel[0], "formatRewriteRun")).doClick();
      assertTrue(
          ((JTextArea) named(panel[0], "formatRewriteResult"))
              .getText()
              .contains("unsaved changes"));
      panel[0].close();
      editor[0].dispose();
    });
    assertFalse(created.get());
  }

  private static <T extends Component> T findType(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findType(child, type);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void missingEngineScreenshotsInEveryTheme() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var owner = new SiteCommandOwnership();
      var panel = new FormatRewritePanel[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel[0] =
            new FormatRewritePanel(
                temp, new FormatSession(owner, new SessionOperations()), () -> {});
      });
      var image = new java.util.concurrent.atomic.AtomicReference<java.awt.image.BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        var size = panel[0].getPreferredSize();
        assertEquals(
            org.assemblyengine.studio.ui.DialogScaffold.Width.COMPACT.pixels(), size.width);
        panel[0].setSize(size);
        layout(panel[0]);
        var boundary = (JTextArea) named(panel[0], "formatRewriteBoundary");
        assertEquals(0, boundary.getRows(), "Explanation follows its text, not reserved rows");
        assertEquals(boundary.getPreferredSize().height, boundary.getHeight());
        assertTrue(
            ((JTextArea) named(panel[0], "formatRewriteRunReason"))
                .getText()
                .contains("No engine"));
        BlockedButtons.assertInert((JButton) named(panel[0], "formatRewriteRun"));
        image.set(
            new java.awt.image.BufferedImage(
                size.width, size.height, java.awt.image.BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel[0].printAll(graphics);
        graphics.dispose();
        panel[0].close();
      });
      javax.imageio.ImageIO.write(
          image.get(), "png", output.resolve("format-rewrite-" + theme.id() + ".png").toFile());
    }
  }

  private static void layout(Container container) {
    container.doLayout();
    for (Component child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }
}
