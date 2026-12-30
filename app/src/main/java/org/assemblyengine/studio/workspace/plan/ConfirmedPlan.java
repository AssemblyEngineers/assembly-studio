package org.assemblyengine.studio.workspace.plan;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanConfirmations;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.jspecify.annotations.Nullable;

/// The plan the builder confirmed for the site's inputs, remembered for the next time the site
/// opens.
///
/// A plan run that finished, the reuse of a saved plan with the same inputs, or the stage limit of
/// the plan on stage can each change it, by the rules of [PlanConfirmations]. Whenever it changes,
/// the catalog prefers the new plan and the site remembers it. A reuse also retires a catalog read
/// already under way, which was made for the earlier choice and would otherwise replace it.
public final class ConfirmedPlan {
  private final PlanConfirmations confirmations;
  private final @Nullable SiteMemory memory;
  private final SavedArtifactCatalog saved;
  private final SiteArtifactReads reads;
  private final SavedFileRefresh savedFiles;
  private final PlanStanding standing;

  /// @param confirmations the confirmation, which only this changes and the catalog reads prefer
  /// @param memory where the site remembers it, or null for a site that keeps nothing
  /// @param saved the published catalog, which prefers the confirmed plan
  /// @param reads tells whether a catalog read is under way
  /// @param savedFiles starts the catalog read that replaces one made for an earlier choice
  /// @param standing the plan on stage, whose stage limit a confirmation can learn
  public ConfirmedPlan(
      PlanConfirmations confirmations,
      @Nullable SiteMemory memory,
      SavedArtifactCatalog saved,
      SiteArtifactReads reads,
      SavedFileRefresh savedFiles,
      PlanStanding standing) {
    this.confirmations = confirmations;
    this.memory = memory;
    this.saved = saved;
    this.reads = reads;
    this.savedFiles = savedFiles;
    this.standing = standing;
  }

  /// Takes the confirmations of plan runs that have finished, newest last.
  public void finished(List<LocalCommandRuns.Entry> runs) {
    for (var entry : runs)
      if (!entry.running()) confirmations.finished(entry.id, entry.planConfirmation());
    remember();
  }

  /// Confirms a saved plan the builder chose to reuse for the same inputs.
  ///
  /// @return false when the choice was not one the site had observed, so nothing changed
  boolean choose(SiteState.Planned confirmation) {
    var previous = confirmations.active();
    if (!confirmations.choose(confirmation)) return false;
    var active = confirmations.active();
    if (active != null && previous != active) {
      saved.prefer(active);
      remember();
      // A catalog already reading the previous active choice must not replace this decision.
      if (reads.scanning()) savedFiles.refresh();
    }
    return true;
  }

  /// Learns the stage limit of the plan on stage from the inspection a command form chose it with.
  void observeStage(CommandForm.Selection selection) {
    var freshness = standing.freshness();
    // A command form hands on a selection without a refusal only with the target it read.
    var target = Objects.requireNonNull(selection.target());
    if (!target.id().equals(freshness.stagingPlan())) return;
    var previous = confirmations.active();
    confirmations.learnOrigin(freshness.exactConfirmation(target), selection.plan());
    var active = confirmations.active();
    if (active != null && previous != active) saved.prefer(active);
    remember();
  }

  private void remember() {
    var active = confirmations.active();
    if (memory != null && !Objects.equals(active, memory.state().planned()))
      memory.update(state -> state.withPlanned(active));
  }
}
