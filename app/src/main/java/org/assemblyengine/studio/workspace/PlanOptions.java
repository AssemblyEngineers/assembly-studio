package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;

/// Initial options come from the inspected generation. Only a confirmation of that generation can
/// authorize opening it in place of a new compile.
record PlanOptions(
    CommandTarget target, PlanGenerationPanel.Settings defaults, SiteState.Planned exact) {
  static final String CHANGED = "The plan or its inputs changed. Choose Change stage limit again.";

  static PlanOptions from(PlanFreshness freshness, CommandForm.Selection selection) {
    var target = selection.target();
    var limit =
        selection.plan().manifest().staging().map(staging -> Integer.toString(staging.maxCells()));
    var used = freshness.used();
    return new PlanOptions(
        target,
        new PlanGenerationPanel.Settings(used.snapshot(), used.registry(), limit.orElse("")),
        freshness.exactConfirmation(target));
  }

  boolean matches(PlanGenerationPanel.Settings choices) {
    return exact != null
        && defaults.inputs().equals(choices.inputs())
        && defaults.stage().equals(choices.stage());
  }

  boolean stillAvailable(PlanFreshness freshness) {
    var saved = freshness.plan(target.id());
    return target.id().equals(freshness.stagingPlan())
        && defaults.inputs().equals(freshness.used())
        && Objects.equals(exact, freshness.exactConfirmation(target))
        && saved != null
        && saved.designInputs() != null
        && !target.changed(saved.designInputs().manifestFingerprint());
  }

  /// Recheck the design and every plan companion off the event thread. The manifest version alone
  /// wouldn't notice a changed companion or changed data referenced by the design.
  SiteArtifactReads.PlanDisplay inspectMatch() {
    if (exact == null) return null;
    var site = target.site();
    try {
      var manifest = PlanDesignInputs.read(site, target.id());
      if (target.changed(manifest.manifestFingerprint())
          || !PlanDesignMatches.matchesBytes(
              site, DemoSite.scanFiles(site), manifest, exact.designFingerprint())) return null;
      var displayed = SiteArtifactReads.PlanDisplay.read(site, target.id());
      return target.changed(displayed.plan().version()) ? null : displayed;
    } catch (IOException | UncheckedIOException | IllegalArgumentException | SecurityException e) {
      return null;
    }
  }
}
