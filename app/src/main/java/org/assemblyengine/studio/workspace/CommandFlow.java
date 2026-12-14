package org.assemblyengine.studio.workspace;

import java.time.Instant;
import java.util.List;

/// The toolbar offers only the actions useful for the current design.
final class CommandFlow {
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

  private CommandFlow() {}

  static List<String> next(
      Facts facts, boolean dirty, boolean error, boolean turn, boolean proposal, boolean opening) {
    return next(facts, Inputs.UNKNOWN, dirty, error, turn, proposal, opening);
  }

  /// The next steps of a site whose checked design may have no element. With none, the first step
  /// is to write one: a plan of an empty design writes nothing and its render draws nothing, so the
  /// toolbar does not lead a new builder there.
  static List<String> next(
      Facts facts,
      Inputs used,
      boolean dirty,
      boolean error,
      boolean turn,
      boolean proposal,
      boolean opening,
      boolean noElements) {
    if (!opening && !turn && !proposal && !error && noElements)
      return List.of(NEW_DESIGN, EXAMPLE_DESIGN);
    return next(facts, used, dirty, error, turn, proposal, opening);
  }

  /// @param used the world snapshot and block list the site uses now
  static List<String> next(
      Facts facts,
      Inputs used,
      boolean dirty,
      boolean error,
      boolean turn,
      boolean proposal,
      boolean opening) {
    if (opening || turn || proposal || error) return List.of();
    if (facts.snapshots().isEmpty() || !facts.registry()) return List.of(FETCH);
    if (!current(facts, dirty, used)) return List.of(PLAN);
    return facts.applied() ? List.of(RENDER) : List.of(RENDER, APPLY);
  }

  /// Whether the newest plan is the plan of what the site uses now. A plan is the difference
  /// between the design and a world snapshot, read with a block list, so it is out of date when any
  /// of the three is no longer the one it was made from.
  static boolean current(Facts facts, boolean dirty, Inputs used) {
    return designCurrent(facts, dirty) && !facts.planInputs().differFrom(used);
  }

  /// Whether the design saved now differs from the one an older plan was made from. The newest
  /// plan's own check settles it when that plan matches the saved design and both manifests record
  /// a model hash: the same hash is the same design. A design file saved again with what it held
  /// before, as an edit and its undo leave it, is then not called a change. Only without that is a
  /// design file modified after the plan taken as a change.
  static boolean olderPlanDesignChanged(
      List<org.assemblyengine.studio.artifacts.SiteArtifacts.Plan> plans,
      String id,
      String newest,
      boolean newestCurrent,
      Instant designTime) {
    org.assemblyengine.studio.artifacts.SiteArtifacts.Plan plan = null;
    org.assemblyengine.studio.artifacts.SiteArtifacts.Plan latest = null;
    for (var candidate : plans) {
      if (candidate.id().equals(id)) plan = candidate;
      if (candidate.id().equals(newest)) latest = candidate;
    }
    if (plan == null) return false;
    if (newestCurrent && latest != null && latest.model() != null && plan.model() != null)
      return !plan.model().equals(latest.model());
    return plan.modified().isBefore(designTime);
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
