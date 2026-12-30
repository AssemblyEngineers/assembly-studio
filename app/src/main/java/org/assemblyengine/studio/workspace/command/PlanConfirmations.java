package org.assemblyengine.studio.workspace.command;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.settings.SiteState;
import org.jspecify.annotations.Nullable;

/// The active observation of one site. A newly completed run or a deliberate stage choice can
/// change the active plan. Replaying the run history after reopening a site cannot undo a choice.
public final class PlanConfirmations {
  private SiteState.@Nullable Planned active;
  private long lastRun;

  public PlanConfirmations(SiteState.@Nullable Planned saved) {
    active = saved;
  }

  public SiteState.@Nullable Planned active() {
    return active;
  }

  public void finished(long run, SiteState.@Nullable Planned observed) {
    if (run <= lastRun || observed == null) return;
    lastRun = run;
    if (active == null
        || observed.createdAt() >= active.latestConfirmationAt()
            && !active.alreadyObserved(observed))
      active = active == null ? observed : observed.retaining(active);
  }

  public boolean choose(SiteState.Planned choice) {
    if (active == null || !active.alreadyObserved(choice)) return false;
    if (!active.planId().equals(choice.planId())) active = choice.retaining(active);
    return true;
  }

  /// A legacy run with exact input evidence can learn the stage from the same manifest. A modern
  /// run with an unverified stage already failed to establish that evidence.
  public void learnOrigin(
      SiteState.@Nullable Planned exact, PlanInspection.@Nullable Result inspected) {
    if (exact == null
        || !exact.equals(active)
        || exact.stageChoice() != null
        || !exact.hasExactInputs()
        || inspected == null
        || inspected.manifest() == null
        || !exact.planId().equals(inspected.manifest().planId())
        // hasExactInputs covers the fingerprint.
        || !Objects.requireNonNull(exact.manifestFingerprint()).equals(inspected.version())) return;
    active = exact.withStage(inspectedStage(inspected.manifest()), List.of());
  }

  public static SiteState.StageChoice inspectedStage(PlanInspection.Manifest manifest) {
    return new SiteState.StageChoice(
        manifest.staging().map(PlanInspection.Staging::maxCells).orElse(0));
  }

  public static String stageArgument(int limit) {
    return limit == 0 ? "" : Integer.toString(limit);
  }
}
