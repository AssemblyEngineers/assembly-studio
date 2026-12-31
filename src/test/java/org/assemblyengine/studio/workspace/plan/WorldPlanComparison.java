package org.assemblyengine.studio.workspace.plan;

import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.workspace.site.SiteScope;

/// Uses the same scoped plan readers as the comparison browser.
public final class WorldPlanComparison {
  private WorldPlanComparison() {}

  public static PlanGenerationPanel panel(SiteScope scope) {
    return new PlanGenerationPanel(scope, () -> {});
  }

  public static String describe(SiteScope scope, String from, String to) {
    return PlanCellComparison.describe(
        scope,
        from,
        to,
        PlanInspection.inspect(scope.world(), from),
        PlanInspection.inspect(scope.world(), to));
  }
}
