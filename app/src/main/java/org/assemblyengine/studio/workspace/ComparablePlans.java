package org.assemblyengine.studio.workspace;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.SiteArtifacts;

/// The saved plans a comparison can choose between, as one site read listed them.
///
/// A comparison needs two. Until a site has them, the reason says what the next plan makes
/// possible, because that is the step the person can take.
///
/// @param plans each plan's publication, by plan ID
record ComparablePlans(Map<String, Publication> plans) {
  static final ComparablePlans NONE = new ComparablePlans(Map.of());

  ComparablePlans {
    plans = Map.copyOf(plans);
  }

  /// One saving of a plan. A plan saved again under the same ID is another publication, whose files
  /// a comparison has not read.
  record Publication(Instant modified, String manifest) {}

  static ComparablePlans of(List<SiteArtifacts.Plan> catalog) {
    var plans = new LinkedHashMap<String, Publication>();
    for (var plan : catalog) {
      var inputs = plan.designInputs();
      plans.put(
          plan.id(),
          new Publication(plan.modified(), inputs == null ? null : inputs.manifestFingerprint()));
    }
    return new ComparablePlans(plans);
  }

  /// Why a comparison cannot open yet, or null when it can.
  String unavailableReason() {
    return switch (plans.size()) {
      case 0 ->
          "No saved plans yet. " + create("a plan") + " to save the first. Comparing needs two.";
      case 1 ->
          "One saved plan. "
              + create("another plan")
              + " to compare the two and see which elements and cells change.";
      default -> null;
    };
  }

  private static String create(String plan) {
    var keys = Actions.get(CommandFlow.PLAN).keyText();
    return "Create " + plan + (keys.isEmpty() ? "" : " (" + keys + ")");
  }
}
