package org.assemblyengine.studio.artifacts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** A bounded summary of full-plan write destinations from already accepted plan cells. */
public final class PlanMaterials {
  /** Maximum number of block IDs included in the display rows. */
  public static final int MAX_ROWS = 1000;

  private PlanMaterials() {}

  public record Count(String block, long count) {
    public Count {
      Objects.requireNonNull(block);
      if (count < 1) throw new IllegalArgumentException("A material count must be positive");
    }
  }

  /**
   * Counts are for the complete accepted plan. Rows contain the first block IDs in lexical order;
   * omittedBlockIds makes a bounded display explicit without changing the totals.
   */
  public record Summary(
      PlanCells.Status status,
      String reason,
      List<Count> rows,
      long writes,
      long clears,
      long confirms,
      long conflicts,
      long omittedBlockIds) {
    public Summary {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      rows = List.copyOf(rows);
      if (rows.size() > MAX_ROWS || omittedBlockIds < 0)
        throw new IllegalArgumentException("Invalid bounded material summary");
      if (status != PlanCells.Status.AVAILABLE
          && (!rows.isEmpty()
              || writes != 0
              || clears != 0
              || confirms != 0
              || conflicts != 0
              || omittedBlockIds != 0))
        throw new IllegalArgumentException("Unavailable material summary cannot contain counts");
    }

    public boolean truncated() {
      return omittedBlockIds > 0;
    }
  }

  /** Summarizes only complete, available cell data; refused results never expose partial counts. */
  public static Summary summarize(PlanCells.Result cells) {
    Objects.requireNonNull(cells);
    if (cells.status() != PlanCells.Status.AVAILABLE) {
      return new Summary(cells.status(), cells.reason(), List.of(), 0, 0, 0, 0, 0);
    }

    Map<String, Long> byBlock = new TreeMap<>();
    long writes = 0;
    long clears = 0;
    long confirms = 0;
    long conflicts = 0;
    for (PlanCells.Cell cell : cells.cells()) {
      if (Thread.currentThread().isInterrupted())
        throw new java.util.concurrent.CancellationException();
      switch (cell.kind()) {
        case WRITE -> {
          writes++;
          String block =
              Objects.requireNonNull(cell.to(), "Write cell must have destination content").block();
          byBlock.merge(block, 1L, Long::sum);
        }
        case CLEAR -> clears++;
        case CONFIRM -> confirms++;
        case CONFLICT -> conflicts++;
      }
    }

    var rows = new ArrayList<Count>(Math.min(MAX_ROWS, byBlock.size()));
    long omittedBlockIds = Math.max(0, byBlock.size() - MAX_ROWS);
    byBlock.entrySet().stream()
        .limit(MAX_ROWS)
        .forEach(entry -> rows.add(new Count(entry.getKey(), entry.getValue())));
    return new Summary(
        PlanCells.Status.AVAILABLE,
        cells.reason(),
        rows,
        writes,
        clears,
        confirms,
        conflicts,
        omittedBlockIds);
  }
}
