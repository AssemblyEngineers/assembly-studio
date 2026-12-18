package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WorkspaceCommandSitesTest {
  @TempDir Path directory;
  private final MutationRuns mutations = new MutationRuns();
  private final LocalCommandRuns commands = new LocalCommandRuns(mutations.ownership());

  @Test
  void aCommandInAnotherSiteLeavesFindingsFocusAndCatalogAlone() throws Exception {
    var first = site("first");
    var second = site("second");
    awaitCompletion(submit(second, "renderGeneration", WorkspaceCommandSitesTest::earlierFinding));
    var firstWindow = workspace(first);
    var secondStandIns = new StandIns();
    var secondWindow = workspace(second, secondStandIns);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var reads = new LinkedBlockingQueue<Path>();
    var focus = new TestFocus();
    try {
      awaitLoaded(firstWindow);
      awaitLoaded(secondWindow);
      watchCatalogReads(secondWindow, secondStandIns, second, reads);
      var detail = onEdt(() -> focusFinding(secondWindow, focus));
      var running =
          submit(
              first,
              "renderGeneration",
              () -> {
                entered.countDown();
                await(release);
                return new CommandReport(
                    "Render interrupted", "", "", ProcessLifecycleFixtures.exited());
              });
      await(entered);
      assertTrue(running.running());
      assertUnaffected(secondWindow, focus, detail, reads);
      release.countDown();
      awaitCompletion(running);
      assertUnaffected(secondWindow, focus, detail, reads);
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> {
        focus.close();
        secondWindow.dispose();
        firstWindow.dispose();
      });
    }
  }

  @ParameterizedTest
  @CsvSource({"checkEvidence, false", "renderGeneration, true"})
  void anAliasRoutesOnlyPossibleWritesToTheOpenSitesCatalog(String operation, boolean writes)
      throws Exception {
    var root = site("first");
    var other = site("second");
    var alias = alias(root);
    var standIns = new StandIns();
    var window = workspace(root, standIns);
    var reads = new LinkedBlockingQueue<Path>();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var completed = new CountDownLatch(1);
    var unsubscribe =
        commands.onHistoryChange(
            root,
            change -> {
              if (change != LocalCommandRuns.HistoryChange.ACTIVITY) completed.countDown();
            });
    try {
      awaitLoaded(window);
      watchCatalogReads(window, standIns, root, reads);
      var command =
          submit(
              alias,
              operation,
              () -> {
                entered.countDown();
                await(release);
                return new CommandReport(
                    "Command interrupted", "", "", ProcessLifecycleFixtures.exited());
              });
      await(entered);
      Files.delete(alias);
      Files.createSymbolicLink(alias, other);
      assertEquals(other, alias.toRealPath());
      assertEquals(List.of(command), commands.historyForCanonical(root, operation));
      assertTrue(commands.historyForCanonical(other, operation).isEmpty());
      assertTrue(commands.historyForCanonical(alias, operation).isEmpty());
      assertEquals(List.of(command), commands.history(alias, operation));
      assertNull(reads.poll(750, TimeUnit.MILLISECONDS), "The command is still running");
      release.countDown();
      await(completed);
      assertFalse(command.succeeded());
      assertEquals(List.of(command), commands.runHistoryForCanonical(root));
      assertTrue(commands.runHistoryForCanonical(other).isEmpty());
      assertTrue(commands.runHistoryForCanonical(alias).isEmpty());
      if (writes) assertEquals(root, reads.poll(5, TimeUnit.SECONDS));
      else assertNull(reads.poll(750, TimeUnit.MILLISECONDS), "The check only reads saved files");
    } finally {
      release.countDown();
      unsubscribe.run();
      SwingUtilities.invokeAndWait(window::dispose);
    }
  }

  private static void watchCatalogReads(
      WorkspaceView window, StandIns standIns, Path site, LinkedBlockingQueue<Path> reads)
      throws Exception {
    var catalog = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      standIns.catalog.set(catalog::add);
      window.refreshArtifacts();
    });
    var publish = catalog.poll(5, TimeUnit.SECONDS);
    assertNotNull(publish, "Initial catalog did not finish");
    SwingUtilities.invokeAndWait(() -> {
      standIns.catalog.set(Runnable::run);
      publish.run();
      window.fileDiscoveryForTest(
          () -> {
            reads.add(site);
            return List.of(Path.of("site.ae"));
          },
          () -> {});
    });
  }

  private static JButton focusFinding(WorkspaceView window, TestFocus focus) {
    window.run("view.findings");
    var button = findingButton(window);
    assertNotNull(button);
    focus.install(button);
    return button;
  }

  private static void assertUnaffected(
      WorkspaceView window, TestFocus focus, JButton detail, LinkedBlockingQueue<Path> reads)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
    var read = reads.poll(750, TimeUnit.MILLISECONDS);
    SwingUtilities.invokeAndWait(() ->
        assertAll(
            () -> assertSame(detail, focus.getFocusOwner(), "The Findings detail lost focus"),
            () -> assertSame(detail, findingButton(window), "The focused detail was replaced"),
            () -> assertNull(read, "The unrelated site's catalog was read")));
  }

  private static JButton findingButton(WorkspaceView window) {
    return findingButton(FindingsTestHooks.surface(window.allFindings()));
  }

  private static JButton findingButton(Component component) {
    if (component instanceof JButton button && "view.runs".equals(button.getActionCommand()))
      return button;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = findingButton(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  private Path site(String parent) throws Exception {
    var site = Files.createDirectories(directory.resolve(parent).resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return site.toRealPath();
  }

  private Path alias(Path site) throws Exception {
    var link = site.getParent().resolve("site-link");
    try {
      return Files.createSymbolicLink(link, site);
    } catch (UnsupportedOperationException | IOException failure) {
      assumeTrue(false, () -> "Symbolic links are unavailable: " + failure.getMessage());
      throw failure;
    }
  }

  private WorkspaceView workspace(Path site) throws Exception {
    var local = DemoSite.openLocal(site);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var window =
          WorkspaceView.of(local)
              .changeTheme(theme -> {})
              .mutationRuns(mutations)
              .commandRuns(commands)
              .build();
      // With the watcher stopped, command-triggered catalog reads are observable as they start.
      window.stopWatchingSiteForTest();
      return window;
    });
  }

  private WorkspaceView workspace(Path site, StandIns standIns) throws Exception {
    var local = DemoSite.openLocal(site);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var window =
          WorkspaceView.of(local)
              .changeTheme(theme -> {})
              .mutationRuns(mutations)
              .commandRuns(commands)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      // With the watcher stopped, command-triggered catalog reads are observable as they start.
      window.stopWatchingSiteForTest();
      return window;
    });
  }

  private LocalCommandRuns.Entry submit(
      Path site, String operation, Supplier<CommandReport> result) {
    return commands.submit(
        operation,
        new Invocation(site.resolve("ae"), site, List.of("render")),
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation invocation) {
            return result.get();
          }

          public void cancel() {}
        },
        10000);
  }

  private static CommandReport earlierFinding() {
    var finding =
        new EngineFinding(
            "AE7001", "no_cells", "The plan has no cells to render.", null, null, null, null);
    return new CommandReport(
        "Render unavailable",
        "",
        "",
        ProcessRunner.Lifecycle.notLaunched(),
        new CommandReport.Render(List.of(finding)));
  }

  private static void await(CountDownLatch signal) {
    try {
      assertTrue(signal.await(5, TimeUnit.SECONDS));
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new AssertionError(failure);
    }
  }

  private static final class TestFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private KeyboardFocusManager previous;

    void install(Component button) {
      previous = getCurrentKeyboardFocusManager();
      setCurrentKeyboardFocusManager(this);
      grant(button);
    }

    @Override
    public void grant(Component target) {
      setGlobalFocusOwner(target);
    }

    void close() {
      if (previous == null) return;
      setGlobalFocusOwner(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
