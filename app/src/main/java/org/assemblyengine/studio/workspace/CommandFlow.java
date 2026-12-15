package org.assemblyengine.studio.workspace;

import java.time.Instant;
import java.util.List;
import org.assemblyengine.studio.artifacts.SiteArtifacts;

/// The toolbar offers only the actions useful for the current design.
record CommandFlow(Facts facts, Inputs used, Activity activity, Design design) {
  enum Activity {
    OPENING,
    AGENT_TURN,
    REVIEW,
    PENDING_SOLVE,
    DESIGN_ERRORS,
    READY
  }

  enum Design {
    EMPTY,
    EDITED,
    SAVED
  }

  static final String FETCH = "server.fetch-world";
  static final String PLAN = "plan.again";
  static final String RENDER = "plan.render";
  static final String APPLY = "server.apply";
  static final String NEW_DESIGN = "file.new-design";
  static final String EXAMPLE_DESIGN = "file.add-example-design";

  /// The stored files a plan is compiled against besides the design: a world snapshot and a block
  /// list, each by the 64 hexadecimal digits that name its file. A null says it is not known.
  record Inputs(String snapshot, String registry) {
    static final Inputs UNKNOWN = new Inputs(null, null);

    static Inputs fromSelectors(String snapshot, String registry) {
      return new Inputs(SiteArtifacts.digest(snapshot), SiteArtifacts.digest(registry));
    }

    boolean complete() {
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
    boolean differFrom(Inputs used) {
      return otherSnapshot(used) || otherRegistry(used);
    }
  }

  /// @param planInputs what the newest plan was made from
  record Facts(
      List<StoredInputs.Stored> snapshots,
      boolean registry,
      String newestPlan,
      Instant planTime,
      Instant designTime,
      boolean applied,
      Boolean confirmedCurrent,
      Inputs planInputs) {
    static final Facts EMPTY =
        new Facts(List.of(), false, null, Instant.MIN, Instant.MIN, false, null, Inputs.UNKNOWN);

    Facts(
        List<StoredInputs.Stored> snapshots,
        boolean registry,
        String newestPlan,
        Instant planTime,
        Instant designTime,
        boolean applied,
        Boolean confirmedCurrent) {
      this(
          snapshots,
          registry,
          newestPlan,
          planTime,
          designTime,
          applied,
          confirmedCurrent,
          Inputs.UNKNOWN);
    }
  }

  /// A site containing only settings needs a design before a fetch or render can help.
  List<String> next() {
    if (activity != Activity.READY) return List.of();
    if (design == Design.EMPTY) return List.of(NEW_DESIGN, EXAMPLE_DESIGN);
    if (needsInputs()) return List.of(FETCH);
    if (needsPlan()) return List.of(PLAN);
    return facts.applied() ? List.of(RENDER) : List.of(RENDER, APPLY);
  }

  /// An error keeps Create plan visible but disabled only when fixing it would unblock that step.
  boolean planWaitsForCorrections() {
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
  static boolean current(Facts facts, boolean dirty, Inputs used) {
    return designCurrent(facts, dirty) && !facts.planInputs().differFrom(used);
  }

  /// Whether the newest plan was made from the design as it is saved now.
  static boolean designCurrent(Facts facts, boolean dirty) {
    return facts.newestPlan() != null
        && !dirty
        && (facts.confirmedCurrent() != null
            ? facts.confirmedCurrent()
            : !facts.planTime().isBefore(facts.designTime()));
  }
}
