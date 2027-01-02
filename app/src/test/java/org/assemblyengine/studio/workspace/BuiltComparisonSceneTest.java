package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The window's own scene, drawing through a stand-in engine, tells it that the checked world is on
/// screen.
class BuiltComparisonSceneTest {
  @TempDir Path temporary;

  @Test
  void theComparisonStaysUntilTheSceneHasDrawnTheCheckedWorld() throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7).id();
    serveTheScene(fixture);
    var preferences = new StudioPreferences(fixture.root.resolve("config/preferences.properties"));
    preferences.setSiteTrust(fixture.site, true);
    var local = DemoSite.openLocal(fixture.site);
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] =
          WorkspaceView.of(local)
              .preferences(preferences)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report))
              .engine(fixture.engines)
              .build();
      view[0].setSize(1440, 900);
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      var inspected = PlanInspection.inspect(fixture.site, plan);
      SwingUtilities.invokeAndWait(() -> view[0].showInspectedPlan(plan, inspected));
      await(() -> view[0].isActionSelected("scene.toggle-plan"), "the plan's comparison");

      // The stand-in answers for no world while this file is there, so the world after the build
      // is read and checked before the scene can draw it.
      var hold = Files.createFile(fixture.root.resolve("received.jsonl.hold"));
      build(fixture, plan, view[0]);
      await(() -> text(view[0], "selectedPlanResult").contains("and checked"), "the check");
      SwingUtilities.invokeAndWait(() -> assertTrue(view[0].isActionSelected("scene.toggle-plan")));

      Files.delete(hold);

      await(() -> !view[0].isActionSelected("scene.toggle-plan"), "the comparison to be put away");
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  /// Gives the stand-in engine's serve command the scene of `StandInServe`.
  private static void serveTheScene(StagedOperationFixture fixture) throws Exception {
    StandInServe.install(
        fixture.root.resolve("standin"), fixture.root, fixture.root.resolve("received.jsonl"));
    Files.writeString(
        fixture.root.resolve("compare.py"),
        """
        import runpy, sys
        root = sys.argv[1]
        sys.argv = ['serve.py', root + '/received.jsonl']
        runpy.run_path(root + '/serve.py', run_name='__main__')
        """);
  }

  private static void build(StagedOperationFixture fixture, String plan, WorkspaceView view)
      throws Exception {
    var read = fixture.allowRefreshAfterApply();
    fixture.reply(
        """
        {"event":"started","command":"check","receipt_id":"%1$s","snapshot":"%2$s"}
        {"event":"finished","receipt_id":"%1$s","plan_id":"%3$s","verdict":"landed","not_checked":[]}
        """
            .formatted(StagedOperationFixture.SECOND, read.manifestDigest(), plan));
    var engine = fixture.engines.current().orElseThrow();
    var reviewed =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            engine,
            fixture.site,
            fixture.config,
            StagedOperationFixture.SERVER,
            plan);
    var operation =
        WorldChangeTestHooks.operation(
            true,
            StagedOperationFixture.SERVER,
            FetchWorld.invocations(
                engine,
                fixture.site,
                fixture.config,
                StagedOperationFixture.SERVER,
                StagedOperationFixture.DIMENSION,
                "0,0,1,1"),
            List.of(StagedOperationFixture.SECOND),
            engine.executable(),
            fixture.site,
            plan,
            null,
            reviewed.readTarget());
    SwingUtilities.invokeAndWait(() -> view.operationCompleted(operation, true, 1));
  }

  /// The words the component of a name shows.
  private static String text(Component root, String name) {
    if (name.equals(root.getName())) return words(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = text(child, name);
        if (!found.isEmpty()) return found;
      }
    return "";
  }

  private static String words(Component root) {
    var words = new StringBuilder();
    if (root instanceof JLabel label) words.append(label.getText()).append(' ');
    if (root instanceof JTextComponent area) words.append(area.getText()).append(' ');
    if (root instanceof Container container)
      for (var child : container.getComponents()) words.append(words(child));
    return words.toString();
  }

  private static void await(BooleanSupplier condition, String what) throws Exception {
    long deadline = System.nanoTime() + 30_000_000_000L;
    var met = new AtomicBoolean();
    while (!met.get()) {
      SwingUtilities.invokeAndWait(() -> met.set(condition.getAsBoolean()));
      if (System.nanoTime() > deadline) fail("Timed out waiting for " + what);
      if (!met.get()) Thread.sleep(20);
    }
  }
}
