package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the window does with the comparison of a plan once the check of its build matches, or once
/// it is closed from its bar.
class BuiltComparisonTest {
  @TempDir Path temporary;
  private StagedOperationFixture fixture;
  private String plan;
  private WorkspaceView view;

  @BeforeEach
  void openThePlan() throws Exception {
    fixture = new StagedOperationFixture(temporary);
    plan = fixture.savePlan(7, 7).id();
    var site = DemoSite.openLocal(fixture.site);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = WorkspaceView.of(site).engine(fixture.engines).build();
      view.setSize(1440, 900);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    var inspected = PlanInspection.inspect(fixture.site, plan);
    SwingUtilities.invokeAndWait(() -> view.showInspectedPlan(plan, inspected));
    await(() -> view.isActionSelected("scene.toggle-plan"), "the plan's comparison");
    await(() -> shown(view.view3dPane(), "planChangesClose") != null, "the bar");
  }

  private void build() throws Exception {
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
    SwingUtilities.invokeAndWait(() -> {
      // No engine draws this window's world, so the test says that the one read is on screen.
      view.drawnWorldForTest(() -> Optional.of(read.manifestDigest()));
      view.operationCompleted(operation, true, 1);
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void aCheckedBuildLeavesTheComparisonAndThePlanPaneOffersIt() throws Exception {
    build();
    await(() -> !view.isActionSelected("scene.toggle-plan"), "the comparison to be put away");
    await(() -> offer() != null, "the offer to show the comparison");
  }

  @Test
  void theOfferOpensTheComparisonAfterThePlanWasLeft() throws Exception {
    build();
    await(() -> offer() != null, "the offer to show the comparison");
    SwingUtilities.invokeAndWait(() -> {
      view.clearInspectedPlan();
      view.refreshArtifacts();
    });
    // The catalog brings the newest plan back as a summary, which the 3D view does not draw.
    await(() -> offer() != null, "the offer beside the plan's summary");
    assertTrue(onUiThread(() -> view.sceneLayers().plan().state() == null));

    SwingUtilities.invokeAndWait(() -> offer().doClick(0));

    await(() -> view.sceneLayers().plan().state() != null, "the plan's cells in the 3D view");
    assertTrue(onUiThread(() -> view.isActionSelected("scene.toggle-plan")));
  }

  @Test
  void closingFromTheBarIsOfThisComparisonAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> barClose().doClick(0));
    await(() -> !view.isActionSelected("scene.toggle-plan"), "the comparison to close");
    await(() -> offer() != null, "the offer to show the comparison");

    SwingUtilities.invokeAndWait(() -> offer().doClick(0));
    await(() -> view.isActionSelected("scene.toggle-plan"), "the comparison again");
    assertTrue(onUiThread(() -> offer() == null));

    SwingUtilities.invokeAndWait(() -> barClose().doClick(0));
    var other = fixture.savePlan(5, 5).id();
    var inspected = PlanInspection.inspect(fixture.site, other);
    SwingUtilities.invokeAndWait(() -> view.showInspectedPlan(other, inspected));
    await(() -> view.isActionSelected("scene.toggle-plan"), "the other plan's comparison");
    assertTrue(onUiThread(() -> offer() == null));
  }

  private AbstractButton barClose() {
    var found = shown(view.view3dPane(), "planChangesClose");
    assertNotNull(found, "the bar's close button");
    return found;
  }

  /// The offer to show the comparison again. The side panel can be on another pane, which hides the
  /// Plan pane as a whole, so the search starts inside it.
  private AbstractButton offer() {
    for (var child : view.planPane().getComponents()) {
      var found = shown(child, "selectedPlanComparison");
      if (found != null) return found;
    }
    return null;
  }

  private static AbstractButton shown(Component component, String name) {
    if (!component.isVisible()) return null;
    if (component instanceof AbstractButton button && name.equals(button.getName())) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = shown(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static boolean onUiThread(BooleanSupplier condition) throws Exception {
    var held = new AtomicReference<Boolean>();
    SwingUtilities.invokeAndWait(() -> held.set(condition.getAsBoolean()));
    return held.get();
  }

  private static void await(BooleanSupplier condition, String what) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!onUiThread(condition)) {
      if (System.nanoTime() > deadline) fail("Waited for " + what + ".");
      Thread.sleep(20);
    }
  }
}
