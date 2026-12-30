package org.assemblyengine.studio.workspace.command;

import java.time.Instant;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.jspecify.annotations.Nullable;

/// The inputs a saved plan records. The catalog and the pane's inspection can have been read at
/// different times. Each supplies the identity of the manifest it actually read.
public record PlanProvenance(
    String id,
    @Nullable Instant modified,
    @Nullable String manifestFingerprint,
    CommandFlow.Inputs recorded) {
  public static PlanProvenance fromCatalog(SiteArtifacts.Plan plan) {
    return new PlanProvenance(
        plan.id(),
        plan.modified(),
        plan.designInputs() == null ? null : plan.designInputs().manifestFingerprint(),
        new CommandFlow.Inputs(plan.snapshot(), plan.registry()));
  }

  public static PlanProvenance fromInspection(
      String id, @Nullable Instant modified, PlanInspection.Result plan) {
    var manifest = plan.manifest();
    var source = manifest == null ? null : manifest.provenance();
    var recorded =
        source == null
            ? CommandFlow.Inputs.UNKNOWN
            : CommandFlow.Inputs.fromSelectors(source.snapshot(), source.registry());
    return new PlanProvenance(id, modified, plan.version(), recorded);
  }

  /// Older preferences can only distinguish a later write by its date. A new confirmation binds to
  /// exact manifest bytes, so replacing and restoring a generation also restores its evidence.
  SiteState.@Nullable Planned confirmation(SiteState.@Nullable Planned confirmed) {
    if (confirmed == null) return null;
    if (!confirmed.planId().equals(id)) {
      for (var variant : confirmed.alternatives())
        if (variant.planId().equals(id)
            && Objects.equals(variant.manifestFingerprint(), manifestFingerprint))
          return confirmed.confirmationOf(variant);
      return null;
    }
    if (confirmed.manifestFingerprint() != null)
      return confirmed.manifestFingerprint().equals(manifestFingerprint) ? confirmed : null;
    return modified != null && modified.toEpochMilli() > confirmed.createdAt() ? null : confirmed;
  }

  /// Create plan can return a plan whose files it leaves alone. Its new inputs determine freshness.
  /// The manifest's original inputs are still the saved evidence shown to the user.
  public CommandFlow.Inputs lastMadeFrom(SiteState.@Nullable Planned confirmed) {
    var later = confirmation(confirmed);
    if (later == null) return recorded;
    return new CommandFlow.Inputs(
        later.snapshot() == null ? recorded.snapshot() : later.snapshot(),
        later.registry() == null ? recorded.registry() : later.registry());
  }
}
