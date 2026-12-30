package org.assemblyengine.studio.workspace.plan;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.jspecify.annotations.Nullable;

/// The saved plans of a site as far as Studio can vouch for them: the ones the last completed read
/// listed, and the ones created or opened since, which that read may not list yet.
///
/// Plans are read in the background, so the list can be unread or trail a plan that was just
/// created. Neither is evidence that a site has no plan, or only one. Only a completed read that
/// lists nothing newer than what Studio has seen can say so.
///
/// @param read whether a catalog read has completed for this site
/// @param reading whether a read is in flight, which will list any plan written before it began
/// @param listed the plan IDs the last completed read listed
/// @param unlisted plan IDs Studio has seen created or selected that `listed` does not contain
public record KnownPlans(boolean read, boolean reading, Set<String> listed, Set<String> unlisted) {
  static final String READING = "Studio is reading this site’s saved plans.";
  static final String UNREAD =
      "Studio couldn’t read this site’s saved plans. Retry the read from the status bar.";

  public KnownPlans {
    listed = Set.copyOf(listed);
    unlisted = Set.copyOf(unlisted);
  }

  /// The plans the last read listed, and those created or selected since that it may not list yet.
  ///
  /// @param selected the plan selected in the Plan pane, or null
  /// @param reading whether a read is in flight
  /// @param planRuns the site's plan runs. Run history outlives a deleted plan, so a finished run
  ///   counts only while a read is in flight, which settles it.
  public static KnownPlans of(
      SavedArtifactCatalog saved,
      @Nullable String selected,
      boolean reading,
      Supplier<List<LocalCommandRuns.Entry>> planRuns) {
    var listed = new HashSet<String>();
    for (var plan : saved.artifacts().plans()) listed.add(plan.id());
    var unlisted = new HashSet<String>();
    if (selected != null) unlisted.add(selected);
    if (reading)
      for (var entry : planRuns.get())
        if (!entry.running()
            && entry.report() != null
            && entry.report().observation() instanceof CommandReport.Plan plan
            && plan.result() instanceof PlanEvents.Finished finished)
          unlisted.add(finished.planId());
    unlisted.removeAll(listed);
    return new KnownPlans(saved.loaded(), reading, listed, unlisted);
  }

  /// Why a command that works on one saved plan has nothing to work on, or null. Only a read that
  /// listed none, with no plan seen since, can refuse: an unread list leaves the form to decide.
  public @Nullable String noneReason(String verb) {
    return read && listed.isEmpty() && unlisted.isEmpty()
        ? "No saved plans to " + verb + " yet. Create a plan first."
        : null;
  }

  /// Why a comparison cannot open yet, or null when it can. A comparison needs two listed plans,
  /// since it reads both from the list. Until a site has them, the reason says what the next plan
  /// makes possible, because that is the step the person can take.
  public @Nullable String compareReason() {
    if (!read) return reading ? READING : UNREAD;
    if (listed.size() >= 2) return null;
    int known = listed.size() + unlisted.size();
    if (known >= 2 && reading) return READING;
    return known == 0
        ? "No saved plans yet. " + create("a plan") + " to save the first. Comparing needs two."
        : "One saved plan. "
            + create("another plan")
            + " to compare the two and see which elements and cells change.";
  }

  private static String create(String plan) {
    var keys = Actions.get(CommandFlow.PLAN).keyText();
    return "Create " + plan + (keys.isEmpty() ? "" : " (" + keys + ")");
  }
}
