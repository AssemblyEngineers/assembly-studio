package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class WorldChangeReviewTest {
  private static final String PLAN = "p-e97e74ba688be2ce";
  @TempDir Path temp;
  private Path dir;

  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  /// A second Apply must not close a review whose command is still running. The running review
  /// comes forward and nothing else opens.
  @Test
  void aSecondApplyWhileAReviewIsBusyBringsThatReviewForward() throws Exception {
    // A review refuses a path through a symbolic link, which the system's temporary folder can be.
    dir = temp.toRealPath();
    var site = Path.of("src/test/resources/contracts/plan-directory/staged").toRealPath();
    var config = dir.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var engine = dir.resolve("ae");
    Files.writeString(
        engine,
        """
        #!/bin/sh
        printf '%s\\n' '{"command":"apply","event":"started","server":"sandbox","plan_id":"PLAN"}'
        while [ ! -e "$(dirname "$0")/finish-run" ]; do sleep 0.1; done
        printf '%s\\n' '{"event":"finished","plan_id":"PLAN","cells":0}'
        """
            .replace("PLAN", PLAN));
    assertTrue(engine.toFile().setExecutable(true));
    var runs = new MutationRuns();
    var engines = WorkspaceEngine.fixed(new Engine(engine));
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY, new Engine(engine), site, config, "sandbox", PLAN));
    var opened = new ArrayList<String>();
    var shown = new FakeReview();
    var parts = new Object[2];
    try {
      SwingUtilities.invokeAndWait(() -> {
        var panel =
            new MutationPanel(
                site, null, runs, MutationReview.Mode.APPLY, engines, MutationReview::capture);
        var reads =
            CommandTestHooks.formReads(
                forms -> () -> CommandFixture.recorded(site, Map.of()), (failure, retry) -> {});
        var slots = new FormSlots(reads, new StatusBar(), (form, id, result) -> null, id -> {});
        var review = new WorldChangeReview(slots, site, null, runs, engines, null, connected -> {});
        review.panelForTest(panel);
        review.openerForTest((root, preferences, owner, mode, target) -> {
          opened.add(target);
          return () -> opened.add("closed " + target);
        });
        slots.track(CommandForm.APPLY, shown, () -> {});
        parts[0] = review;
        parts[1] = panel;
      });
      var review = (WorldChangeReview) parts[0];
      var panel = (MutationPanel) parts[1];
      SwingTestSignals.awaitState(panel::busyDialog, "the review lists its running Apply", 10);

      SwingUtilities.invokeAndWait(() ->
          review.open(
              MutationReview.Mode.APPLY, new CommandTarget(site, "p-0000000000000002", null)));

      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of(), opened);
        assertEquals(1, shown.raised);
        assertSame(panel, review.panel());
      });
    } finally {
      Files.createFile(dir.resolve("finish-run"));
      run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
      if (parts[0] != null) SwingUtilities.invokeAndWait(((WorldChangeReview) parts[0])::close);
    }
  }

  private static final class FakeReview implements FormSlots.Shown {
    private int raised;

    @Override
    public boolean displayable() {
      return true;
    }

    @Override
    public void toFront() {
      raised++;
    }

    @Override
    public Container content() {
      return null;
    }

    @Override
    public void refreshDefaults(CommandDefaults defaults) {}

    @Override
    public void close() {}

    @Override
    public void whenClosed(Runnable closed) {}
  }
}
