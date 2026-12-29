package org.assemblyengine.studio.artifacts;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Adds up the cells of a plan as they are read, without keeping them.
final class PlanTally {
  private final long[] changes = new long[PlanCellFiles.Kind.values().length];
  private final long[] kinds = new long[PlanCells.Kind.values().length];
  private final Map<String, Long> blocks = new HashMap<>();
  private final Map<@Nullable String, long[]> elements = new HashMap<>();

  static PlanCells.Tally of(List<PlanCells.Cell> cells) {
    var tally = new PlanTally();
    for (var cell : cells) {
      tally.add(
          cell.kind(),
          cell.owner() == null ? null : cell.owner().element(),
          cell.from(),
          cell.to());
    }
    return tally.result();
  }

  /// @param element the element that owns the cell, or null when the plan names none
  /// @param from the block the world held, or null for a conflict
  /// @param to the block a write puts there, or null for any other kind
  void add(
      PlanCells.Kind kind,
      @Nullable String element,
      PlanCells.@Nullable Content from,
      PlanCells.@Nullable Content to) {
    kinds[kind.ordinal()]++;
    if (kind != PlanCells.Kind.WRITE && kind != PlanCells.Kind.CLEAR) return;
    int change = PlanCellFiles.kindOf(from, to).ordinal();
    changes[change]++;
    elements.computeIfAbsent(element, name -> new long[changes.length])[change]++;
    if (kind == PlanCells.Kind.WRITE && to != null) blocks.merge(to.block(), 1L, Long::sum);
  }

  PlanCells.Tally result() {
    int added = PlanCellFiles.Kind.ADDED.ordinal();
    int replaced = PlanCellFiles.Kind.REPLACED.ordinal();
    int removed = PlanCellFiles.Kind.REMOVED.ordinal();
    return new PlanCells.Tally(
        changes[added],
        changes[replaced],
        changes[removed],
        kinds[PlanCells.Kind.WRITE.ordinal()],
        kinds[PlanCells.Kind.CLEAR.ordinal()],
        kinds[PlanCells.Kind.CONFIRM.ordinal()],
        kinds[PlanCells.Kind.CONFLICT.ordinal()],
        blocks,
        elements.entrySet().stream()
            .map(entry ->
                new PlanCells.ElementTally(
                    entry.getKey(),
                    entry.getValue()[added],
                    entry.getValue()[replaced],
                    entry.getValue()[removed]))
            .toList());
  }
}
