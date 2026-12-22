package org.assemblyengine.studio.workspace.command;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;

/// Immutable observations about one saved plan. Receipt and snapshot evidence can change after
/// inspection, so callers supply them anew each time they ask whether to open Apply.
public record PlanEvidence(
    String readProblem,
    boolean retryRead,
    boolean blocking,
    CellState cells,
    boolean releases,
    boolean renamed,
    String summary) {
  public enum CellState {
    EMPTY,
    /// Empty cells with complete positive evidence from the plan's own world snapshot.
    IN_WORLD,
    NO_BLOCK_CHANGES,
    UNKNOWN,
    CHANGES
  }

  public enum Findings {
    NONE,
    SOME_IN_PLACE,
    ALL_IN_PLACE
  }

  public enum Recovery {
    NONE,
    ROLL_BACK,
    RETRY_READ,
    FINDINGS,
    FETCH_WORLD,
    CREATE_PLAN
  }

  public record Decision(String reason, Recovery recovery) {
    private static final Decision AVAILABLE = new Decision(null, Recovery.NONE);

    public Decision withCommandReason(String reason) {
      if (this.reason != null || reason == null) return this;
      return new Decision(reason, Recovery.CREATE_PLAN);
    }
  }

  public static final PlanEvidence UNREAD =
      new PlanEvidence(null, false, false, CellState.UNKNOWN, false, false, "");

  static final String NO_CELLS = "This plan has no cells to apply.";

  public static final String FINDINGS = "This plan records findings that prevent Apply.";

  /// An empty plan of a design with no element, which is not one whose cells are already placed.
  static final String NO_ELEMENTS =
      "This plan has no cells because the design has no elements yet. Add a design file or the"
          + " example, then plan again.";

  /// A finished Apply takes precedence over cell counts, which still describe the changes the plan
  /// originally requested.
  static String applied(String receipt) {
    return "Apply "
        + CommandDefaults.shortId(receipt)
        + " wrote this plan to the world. Roll back to undo it, or create a new plan for the next"
        + " change.";
  }

  /// What the summary says of a plan whose design is already in the world, where Apply is off.
  public static final String IN_WORLD =
      "Already in place. The world snapshot holds every cell set by this plan’s design, so there"
          + " is nothing to apply.";

  public static PlanEvidence inspect(PlanInspection.Result result) {
    var manifest = result.manifest();
    if (manifest == null) {
      return new PlanEvidence(
          readReason(result), result.readFailed(), false, CellState.UNKNOWN, false, false, "");
    }

    var counts = CellCounts.of(result.cells());
    var cells = counts == null ? CellState.UNKNOWN : counts.state();
    var summary = new StringBuilder(counts == null ? "Change counts not available" : counts.text());
    manifest.staging().ifPresent(staging -> summary.append('\n').append(stagingText(staging)));
    if (manifest.releases()) summary.append("\nThis plan releases elements.");
    return new PlanEvidence(
        null, false, manifest.blocking(), cells, manifest.releases(), false, summary.toString());
  }

  /// The catalog can supply findings after the cell inspection. Keep the inspected counts and
  /// distinguish a release from an empty plan whose elements were all found in place.
  public PlanEvidence withFindings(Findings findings) {
    if (findings == Findings.NONE) return this;
    if (releases) {
      return new PlanEvidence(readProblem, retryRead, blocking, cells, true, true, summary);
    }
    if (!blocking && cells == CellState.EMPTY && findings == Findings.ALL_IN_PLACE) {
      return new PlanEvidence(
          readProblem, retryRead, false, CellState.IN_WORLD, false, false, summary);
    }
    return this;
  }

  private static String stagingText(PlanInspection.Staging staging) {
    return String.format(
        Locale.ROOT,
        "%,d %s, up to %,d %s per stage",
        staging.stageCount(),
        staging.stageCount() == 1 ? "stage" : "stages",
        staging.maxCells(),
        staging.maxCells() == 1 ? "cell" : "cells");
  }

  public boolean drawsNothing() {
    return readProblem == null
        && !releases
        && (cells == CellState.EMPTY || cells == CellState.IN_WORLD);
  }

  public String renderReason(String commandReason) {
    if (readProblem != null) return readProblem;
    return drawsNothing() ? "This plan has no cells to render." : commandReason;
  }

  public Decision apply(String receipt, PlanHistory.World world, boolean designEmpty) {
    if (receipt != null) {
      return new Decision(applied(receipt), Recovery.ROLL_BACK);
    }
    if (readProblem != null) {
      return new Decision(readProblem, retryRead ? Recovery.RETRY_READ : Recovery.CREATE_PLAN);
    }
    if (blocking) {
      return new Decision(FINDINGS, Recovery.FINDINGS);
    }
    // Releasing an element changes ownership even when there are no block writes.
    if (releases) return Decision.AVAILABLE;
    return switch (cells) {
      case EMPTY -> new Decision(designEmpty ? NO_ELEMENTS : NO_CELLS, Recovery.CREATE_PLAN);
      case IN_WORLD ->
          switch (world.kind()) {
            case CURRENT -> new Decision(IN_WORLD, Recovery.NONE);
            case CHANGED -> new Decision(NO_CELLS + " " + world.changed(), Recovery.FETCH_WORLD);
            case OTHER_SNAPSHOT, UNKNOWN, NO_SNAPSHOT ->
                new Decision(NO_CELLS, Recovery.CREATE_PLAN);
          };
      default -> Decision.AVAILABLE;
    };
  }

  static String readReason(PlanInspection.Result result) {
    if (result.usesOlderFormat()) return "This plan uses an older format. Create a new plan.";
    return switch (result.status()) {
      case ABSENT -> "The plan file is missing.";
      case MALFORMED -> "The saved plan is not valid.";
      case UNSUPPORTED -> "This plan uses a format Studio can’t read.";
      case REFUSED -> "Studio didn’t open this plan.";
      default -> "Studio couldn’t read this plan.";
    };
  }

  /// The cells of a saved plan by what each one does, or null when the cells were not read. The
  /// Plan pane shows them as figures, and [CellCounts#text] is the sentence the summary leads with.
  public static CellCounts counts(PlanCells.Result cells) {
    return CellCounts.of(cells);
  }

  /// How many cells one element changes in each way.
  ///
  /// @param element the element, or null for cells the plan names no owner of
  public record ElementChanges(String element, long added, long replaced, long removed) {
    private long total() {
      return added + replaced + removed;
    }

    /// The ways the element changes cells, leaving out those it has none of.
    public String text() {
      return changes(added, replaced, removed);
    }
  }

  private static String changes(long added, long replaced, long removed) {
    var parts = new ArrayList<String>();
    if (added > 0) parts.add(String.format(Locale.ROOT, "%,d added", added));
    if (replaced > 0) parts.add(String.format(Locale.ROOT, "%,d replaced", replaced));
    if (removed > 0) parts.add(String.format(Locale.ROOT, "%,d removed", removed));
    return parts.isEmpty() ? "No blocks changed" : String.join(", ", parts);
  }

  /// What each element changes, the most changed first, as the 3D view steps through them.
  public static List<ElementChanges> elements(PlanCells.Result cells) {
    if (cells.status() != PlanCells.Status.AVAILABLE) return List.of();
    var counts = new HashMap<String, long[]>();
    for (var cell : cells.cells()) {
      if (cell.kind() != PlanCells.Kind.WRITE && cell.kind() != PlanCells.Kind.CLEAR) continue;
      var element = cell.owner() == null ? null : cell.owner().element();
      counts
          .computeIfAbsent(element, name -> new long[PlanCellFiles.Kind.values().length])[
          PlanCellFiles.kindOf(cell.from(), cell.to()).ordinal()]++;
    }
    return counts.entrySet().stream()
        .map(entry ->
            new ElementChanges(
                entry.getKey(), entry.getValue()[0], entry.getValue()[1], entry.getValue()[2]))
        .sorted(
            Comparator.comparingLong(ElementChanges::total)
                .reversed()
                .thenComparing(ElementChanges::element, Comparator.nullsFirst(String::compareTo)))
        .toList();
  }

  /// How many cells of a plan change in each way, are already as the design has them, or conflict.
  public record CellCounts(long added, long replaced, long removed, long inPlace, long conflicts) {
    static CellCounts of(PlanCells.Result cells) {
      if (cells.status() != PlanCells.Status.AVAILABLE) return null;
      var changes = new long[PlanCellFiles.Kind.values().length];
      long inPlace = 0;
      long conflicts = 0;
      for (var cell : cells.cells()) {
        switch (cell.kind()) {
          case WRITE, CLEAR -> changes[PlanCellFiles.kindOf(cell.from(), cell.to()).ordinal()]++;
          case CONFIRM -> inPlace++;
          case CONFLICT -> conflicts++;
        }
      }
      return new CellCounts(changes[0], changes[1], changes[2], inPlace, conflicts);
    }

    /// The cells whose block changes.
    public long changed() {
      return added + replaced + removed;
    }

    CellState state() {
      if (changed() > 0) return CellState.CHANGES;
      if (inPlace > 0 || conflicts > 0) return CellState.NO_BLOCK_CHANGES;
      return CellState.EMPTY;
    }

    /// The counts as one sentence, which leaves out what there is none of.
    public String text() {
      return changes(added, replaced, removed)
          + (inPlace == 0 ? "" : String.format(Locale.ROOT, ", %,d already in place", inPlace))
          + conflictText();
    }

    /// The same sentence without the cells that stay as they are.
    public String changeText() {
      return changes(added, replaced, removed) + conflictText();
    }

    private String conflictText() {
      if (conflicts == 0) return "";
      return String.format(
          Locale.ROOT, ", %,d %s", conflicts, conflicts == 1 ? "conflict" : "conflicts");
    }
  }
}
