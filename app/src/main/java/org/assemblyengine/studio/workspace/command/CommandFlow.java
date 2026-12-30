package org.assemblyengine.studio.workspace.command;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.jspecify.annotations.Nullable;

/// The toolbar offers only the actions useful for the current design.
public record CommandFlow(Facts facts, Inputs used, Activity activity, Design design) {
  public enum Activity {
    OPENING,
    AGENT_TURN,
    REVIEW,
    PENDING_SOLVE,
    DESIGN_ERRORS,
    READY
  }

  public enum Design {
    EMPTY,
    EDITED,
    SAVED
  }

  public static final String FETCH = "server.fetch-world";
  public static final String PLAN = "plan.again";
  public static final String STAGING = "plan.staging";
  public static final String RENDER = "plan.render";
  public static final String APPLY = "server.apply";
  public static final String NEW_DESIGN = "file.new-design";
  static final String EXAMPLE_DESIGN = "file.add-example-design";

  /// The stored files a plan is compiled against besides the design: a world snapshot and a block
  /// list, each by the 64 hexadecimal digits that name its file. A null says it is not known.
  public record Inputs(@Nullable String snapshot, @Nullable String registry) {
    public static final Inputs UNKNOWN = new Inputs(null, null);

    public static Inputs fromSelectors(@Nullable String snapshot, @Nullable String registry) {
      return new Inputs(SiteArtifacts.digest(snapshot), SiteArtifacts.digest(registry));
    }

    public boolean complete() {
      return snapshot != null && registry != null;
    }

    /// Whether the snapshot is known on both sides and is not the same one.
    boolean otherSnapshot(Inputs used) {
      return snapshot != null && used.snapshot() != null && !snapshot.equals(used.snapshot());
    }

    /// Whether the block list is known on both sides and is not the same one.
    boolean otherRegistry(Inputs used) {
      return registry != null && used.registry() != null && !registry.equals(used.registry());
    }

    /// Whether a plan made from these was made from something the site does not use now. What is
    /// not known on either side is not counted, so a site with no engine running calls no plan out
    /// of date on a guess.
    public boolean differFrom(Inputs used) {
      return otherSnapshot(used) || otherRegistry(used);
    }
  }

  /// @param planInputs what the newest plan was made from
  public record Facts(
      List<StoredInputs.Stored> snapshots,
      boolean registry,
      @Nullable String newestPlan,
      boolean applied,
      Inputs planInputs,
      Map<String, PlanDesignMatch> designs,
      @Nullable String builtSnapshot) {
    /// Facts with no snapshot that is known to hold the newest plan.
    public Facts(
        List<StoredInputs.Stored> snapshots,
        boolean registry,
        @Nullable String newestPlan,
        boolean applied,
        Inputs planInputs,
        Map<String, PlanDesignMatch> designs) {
      this(snapshots, registry, newestPlan, applied, planInputs, designs, null);
    }

    /// Whether the world in use is the one the newest plan was made from with that plan built in
    /// it, under the design and block list it was made with.
    public boolean builtSince(Inputs used) {
      return applied
          && builtSnapshot != null
          && design(newestPlan) == PlanDesignMatch.CONFIRMED
          && builtSnapshot.equals(used.snapshot())
          && Objects.equals(planInputs.registry(), used.registry());
    }

    public static final Facts EMPTY =
        new Facts(List.of(), false, null, false, Inputs.UNKNOWN, Map.of());

    Facts withBuiltSnapshot(@Nullable String digest) {
      return new Facts(snapshots, registry, newestPlan, applied, planInputs, designs, digest);
    }

    public PlanDesignMatch design(@Nullable String plan) {
      return plan == null
          ? PlanDesignMatch.UNKNOWN
          : designs.getOrDefault(plan, PlanDesignMatch.UNKNOWN);
    }

    public Facts withoutDesignEvidence() {
      return new Facts(
          snapshots, registry, newestPlan, applied, planInputs, Map.of(), builtSnapshot);
    }

    public Facts preferring(SiteArtifacts.Plan plan, Inputs madeFrom) {
      // What was found for one plan says nothing of another, or of other inputs.
      var built =
          plan.id().equals(newestPlan) && madeFrom.equals(planInputs) ? builtSnapshot : null;
      return new Facts(snapshots, registry, plan.id(), plan.applied(), madeFrom, designs, built);
    }

    public Facts checkingDesign(Set<String> affected) {
      if (affected.stream().allMatch(id -> design(id) == PlanDesignMatch.CHECKING)) return this;
      var pending = new HashMap<>(designs);
      for (var id : affected) pending.put(id, PlanDesignMatch.CHECKING);
      return new Facts(
          snapshots, registry, newestPlan, applied, planInputs, Map.copyOf(pending), builtSnapshot);
    }
  }

  /// A site containing only settings needs a design before a fetch or render can help.
  public List<String> next() {
    if (activity != Activity.READY) return List.of();
    if (design == Design.EMPTY) return List.of(NEW_DESIGN, EXAMPLE_DESIGN);
    if (needsInputs()) return List.of(FETCH);
    if (needsPlan()) return List.of(PLAN);
    return facts.applied() ? List.of(RENDER) : List.of(RENDER, APPLY);
  }

  /// An error keeps Create plan visible but disabled only when fixing it would unblock that step.
  public boolean planWaitsForCorrections() {
    return activity == Activity.DESIGN_ERRORS && !needsInputs() && needsPlan();
  }

  private boolean needsInputs() {
    return facts.snapshots().isEmpty() || !facts.registry();
  }

  private boolean needsPlan() {
    return !current(facts, design == Design.EDITED, used);
  }

  /// Whether the newest plan is the plan of what the site uses now. A plan is the difference
  /// between the design and a world snapshot, read with a block list, so it is out of date when any
  /// of the three is no longer the one it was made from.
  public static boolean current(Facts facts, boolean dirty, Inputs used) {
    return designCurrent(facts, dirty) && !facts.planInputs().differFrom(used);
  }

  /// Whether the newest plan was made from the design as it is saved now.
  static boolean designCurrent(Facts facts, boolean dirty) {
    return !dirty && facts.design(facts.newestPlan()).current();
  }
}
