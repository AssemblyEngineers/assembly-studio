package org.assemblyengine.studio.workspace;

import java.time.Instant;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;

/// The inputs a saved plan records. The catalog and the pane's inspection can have been read at
/// different times. Each supplies its own manifest time when checking a later confirmation.
record PlanProvenance(String id, Instant modified, CommandFlow.Inputs recorded) {
  static PlanProvenance fromCatalog(SiteArtifacts.Plan plan) {
    return new PlanProvenance(
        plan.id(), plan.modified(), new CommandFlow.Inputs(plan.snapshot(), plan.registry()));
  }

  static PlanProvenance fromInspection(String id, Instant modified, PlanInspection.Result plan) {
    var manifest = plan.manifest();
    var source = manifest == null ? null : manifest.provenance();
    var recorded =
        source == null
            ? CommandFlow.Inputs.UNKNOWN
            : CommandFlow.Inputs.fromSelectors(source.snapshot(), source.registry());
    return new PlanProvenance(id, modified, recorded);
  }

  /// A manifest written after the confirmation is the newer evidence for that plan ID.
  SiteState.Planned confirmation(SiteState.Planned confirmed) {
    if (confirmed == null || !confirmed.planId().equals(id)) return null;
    return modified != null && modified.toEpochMilli() > confirmed.createdAt() ? null : confirmed;
  }

  /// Create plan can return a plan whose files it leaves alone. Its new inputs determine freshness.
  /// The manifest's original inputs are still the saved evidence shown to the user.
  CommandFlow.Inputs lastMadeFrom(SiteState.Planned confirmed) {
    var later = confirmation(confirmed);
    if (later == null) return recorded;
    return new CommandFlow.Inputs(
        later.snapshot() == null ? recorded.snapshot() : later.snapshot(),
        later.registry() == null ? recorded.registry() : later.registry());
  }
}
