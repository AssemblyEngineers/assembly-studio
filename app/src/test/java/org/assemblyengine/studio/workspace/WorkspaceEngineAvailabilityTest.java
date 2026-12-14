package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceEngineAvailabilityTest {
  @TempDir Path directory;

  @Test
  void choosingAnEngineEnablesMutationActionsAndRefreshesTheExistingToolbar() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(directory);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var engines = WorkspaceEngine.none();
      var runs = new MutationRuns();
      var view =
          new WorkspaceView(
              site,
              path -> {},
              theme -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines);
      try {
        var toolbar = new WorkspaceToolbar("Site", WorkspaceToolbar.Mode.LOCAL, view);
        var apply = button(toolbar, "workspaceApply");
        for (var id : java.util.List.of("server.apply", "server.rollback")) {
          assertTrue(view.unavailableReason(id).contains("Choose an engine"));
        }
        assertFalse(apply.isVisible());

        // No executable is launched: this site has no automatic language startup.
        engines.use(new Engine(directory.resolve("chosen-engine/ae")));

        assertNull(view.unavailableReason("server.apply"));
        assertNull(view.unavailableReason("server.rollback"));
        assertFalse(apply.isVisible());
        assertFalse(button(toolbar, "workspacePlanAgain").isVisible());
        assertFalse(button(toolbar, "workspaceRender").isVisible());
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void workspaceChooserButtonsOpenSettingsInsteadOfAnotherFileChooser() {
    var opened = new AtomicInteger();
    var engines =
        new WorkspaceEngine(
            null,
            Optional::empty,
            () -> fail("The workspace must use Engine settings"),
            reason -> fail(reason),
            reason -> fail(reason),
            Runnable::run,
            Runnable::run);
    engines.bindSettings(opened::incrementAndGet);

    assertFalse(engines.choose(), "modeless settings have not chosen an engine yet");
    assertEquals(1, opened.get());
    assertTrue(engines.current().isEmpty());
    assertFalse(engines.searching());
  }

  @Test
  void replacingAGatedDiscoveryDoesNotWaitOrPublishItsLateResult() throws Exception {
    var folder = Files.createDirectories(directory.resolve("chosen"));
    var executable = folder.resolve("ae");
    Files.writeString(executable, "#!/bin/sh\n");
    assertTrue(executable.toFile().setExecutable(true));
    var entered = new java.util.concurrent.CountDownLatch(1);
    var finished = new java.util.concurrent.CountDownLatch(1);
    var resume = new java.util.concurrent.CompletableFuture<Void>();
    var chosen = new java.util.concurrent.CompletableFuture<Engine>();
    var engines =
        new WorkspaceEngine(
            null,
            () -> {
              entered.countDown();
              resume.join();
              finished.countDown();
              return Optional.of(new Engine(directory.resolve("old/ae")));
            },
            () -> Optional.of(folder),
            reason -> fail(reason),
            reason -> fail(reason),
            task -> Thread.ofVirtual().start(task),
            SwingUtilities::invokeLater);
    try {
      SwingUtilities.invokeAndWait(engines::locate);
      assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(engines.searching());
        engines.chooseInstallation(chosen::complete);
      });
      assertEquals(Engine.of(folder), chosen.get(5, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(1, finished.getCount());
    } finally {
      resume.complete(null);
    }
    assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(engines.searching());
      assertEquals(chosen.join(), engines.current().orElseThrow());
    });
  }

  @Test
  void standaloneFlowsStillChooseValidateAndCancelAnEngineDirectly() throws Exception {
    var folder = Files.createDirectories(directory.resolve("engine"));
    var executable = folder.resolve("ae");
    Files.writeString(executable, "#!/bin/sh\n");
    assertTrue(executable.toFile().setExecutable(true));
    var selected = new AtomicReference<Optional<Path>>(Optional.empty());
    var refused = new AtomicReference<String>();
    var engines =
        new WorkspaceEngine(
            null,
            Optional::empty,
            selected::get,
            refused::set,
            reason -> fail(reason),
            Runnable::run,
            Runnable::run);

    assertFalse(engines.choose());
    assertTrue(engines.current().isEmpty());
    selected.set(Optional.of(folder));
    assertTrue(engines.choose());
    assertEquals(Engine.of(folder), engines.current().orElseThrow());
    selected.set(Optional.of(directory.resolve("missing")));
    assertFalse(engines.choose());
    assertNotNull(refused.get());
    assertEquals(Engine.of(folder), engines.current().orElseThrow());
    selected.set(Optional.empty());
    assertFalse(engines.choose());
    assertEquals(Engine.of(folder), engines.current().orElseThrow());
  }

  private static JButton button(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container nested) {
        var found = button(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
