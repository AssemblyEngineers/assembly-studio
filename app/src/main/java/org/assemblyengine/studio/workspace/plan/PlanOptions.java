package org.assemblyengine.studio.workspace.plan;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.PlanConfirmations;
import org.assemblyengine.studio.workspace.command.PlanDesignMatches;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.jspecify.annotations.Nullable;

/// Initial options come from the inspected origin. Each saved choice binds to its own confirmed
/// generation, and the origin remains the target of any reviewed compile.
record PlanOptions(
    CommandTarget target,
    PlanGenerationPanel.Settings defaults,
    SiteState.@Nullable Planned origin) {
  static final String CHANGED = "The plan or its inputs changed. Choose Change stage limit again.";

  static PlanOptions from(PlanFreshness freshness, CommandForm.Selection selection) {
    // Staging reads its target, and a selection without a refusal carries both and a manifest.
    var target = Objects.requireNonNull(selection.target());
    var manifest = Objects.requireNonNull(Objects.requireNonNull(selection.plan()).manifest());
    var used = freshness.used();
    // Inputs that are no longer known leave no stage to change, and stillAvailable says so.
    return new PlanOptions(
        target,
        new PlanGenerationPanel.Settings(
            Objects.requireNonNullElse(used.snapshot(), ""),
            Objects.requireNonNullElse(used.registry(), ""),
            stageOf(manifest)),
        freshness.exactConfirmation(target));
  }

  @Nullable Match match(PlanFreshness freshness, PlanGenerationPanel.Settings choices) {
    if (origin == null || !defaults.inputs().equals(choices.inputs()) || !stillAvailable(freshness))
      return null;
    var stage = choices.stage();
    if (origin.stageLimit() != null
        && defaults.stage().equals(stage)
        && stage.equals(PlanConfirmations.stageArgument(origin.stageLimit())))
      return new Match(target, origin, stage);
    // stillAvailable found origin to be the confirmation still, so there is one.
    for (var alternative : Objects.requireNonNull(freshness.confirmed()).alternatives()) {
      if (!stage.equals(PlanConfirmations.stageArgument(alternative.stageLimit()))) continue;
      var candidate =
          new CommandTarget(
              target.scope(), alternative.planId(), alternative.manifestFingerprint());
      var evidence = freshness.exactConfirmation(candidate);
      if (evidence != null) return new Match(candidate, evidence, stage);
    }
    return null;
  }

  boolean stillAvailable(PlanFreshness freshness) {
    var saved = freshness.plan(target.id());
    return target.id().equals(freshness.stagingPlan())
        && defaults.inputs().equals(freshness.used())
        && Objects.equals(origin, freshness.exactConfirmation(target))
        && saved != null
        && saved.designInputs() != null
        && !target.changed(saved.designInputs().manifestFingerprint());
  }

  private static String stageOf(PlanInspection.Manifest manifest) {
    // An inspected stage always has a limit, which is zero without stages.
    return PlanConfirmations.stageArgument(
        Objects.requireNonNull(PlanConfirmations.inspectedStage(manifest).limit()));
  }

  record Match(CommandTarget target, SiteState.Planned confirmation, String stage) {
    /// The command origin and the match may be different generations. Check both on disk, since
    /// neither a catalog read nor a matching manifest version detects a changed companion.
    SiteArtifactReads.@Nullable PlanDisplay inspect(CommandTarget origin) {
      var site = target.site();
      try {
        if (!target.scope().sameScope(origin.scope()) || !site.equals(site.toRealPath()))
          return null;
        if (!origin.equals(target) && CommandForm.PLAN.recheck(origin) != null) return null;
        var world = target.scope().world();
        var manifest =
            world == null
                ? PlanDesignInputs.read(site, target.id())
                : PlanDesignInputs.read(world, target.id());
        var fingerprint = confirmation.designFingerprint();
        if (fingerprint == null
            || target.changed(manifest.manifestFingerprint())
            || !PlanDesignMatches.matchesBytes(target.scope(), manifest, fingerprint)) return null;
        var display = SiteArtifactReads.PlanDisplay.read(target.scope(), target.id());
        return display.plan().manifest() != null
                && !display.plan().manifest().historical()
                && !target.changed(display.plan().version())
                && stage.equals(stageOf(display.plan().manifest()))
            ? display
            : null;
      } catch (IOException
          | UncheckedIOException
          | IllegalArgumentException
          | SecurityException e) {
        return null;
      }
    }
  }
}
