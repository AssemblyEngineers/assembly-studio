package org.assemblyengine.studio.workspace.plan;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.jspecify.annotations.Nullable;

/// The saved plans a comparison can choose between, as one site read listed them. [KnownPlans] says
/// whether there are enough to compare.
///
/// @param plans each plan's publication, by plan ID
record ComparablePlans(Map<String, Publication> plans) {
  static final ComparablePlans NONE = new ComparablePlans(Map.of());

  ComparablePlans {
    plans = Map.copyOf(plans);
  }

  /// One saving of a plan. A plan saved again under the same ID is another publication, whose files
  /// a comparison has not read.
  record Publication(Instant modified, @Nullable String manifest) {}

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
}
