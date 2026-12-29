package org.assemblyengine.studio.artifacts;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** A bounded snapshot of the selected plan's cells, not a current world or design. */
public final class PlanCells {
  private PlanCells() {}

  public enum Status {
    AVAILABLE,
    UNAVAILABLE,
    LIMIT_EXCEEDED,
    UNSUPPORTED_COORDINATE
  }

  public enum Kind {
    WRITE,
    CLEAR,
    CONFIRM,
    CONFLICT
  }

  public record Owner(String element, String role) {
    public Owner {
      Objects.requireNonNull(element);
      Objects.requireNonNull(role);
    }
  }

  public record Content(String block, Map<String, String> properties, @Nullable String payload) {
    public Content {
      Objects.requireNonNull(block);
      properties = Map.copyOf(properties);
    }
  }

  /**
   * Null fields are absent in the plan contract; contenders and co-owners have no inferred role.
   */
  public record Cell(
      int x,
      int y,
      int z,
      Kind kind,
      @Nullable Owner owner,
      List<String> coOwners,
      List<String> contenders,
      @Nullable Content from,
      @Nullable Content to) {
    public Cell {
      Objects.requireNonNull(kind);
      coOwners = List.copyOf(coOwners);
      contenders = List.copyOf(contenders);
    }
  }

  /// What all the cells of a plan add up to. It is counted as the plan is read, so it is whole even
  /// when the plan has more cells than Studio lists.
  ///
  /// @param added cells that put a block where there was none
  /// @param replaced cells that put a block in place of another
  /// @param removed cells that take a block away
  /// @param writes cells the plan writes
  /// @param clears cells the plan clears
  /// @param confirms cells the world already holds as the design sets them
  /// @param conflicts cells more than one element claims
  /// @param blocks how many cells write each block
  /// @param elements what each element changes, in no particular order
  public record Tally(
      long added,
      long replaced,
      long removed,
      long writes,
      long clears,
      long confirms,
      long conflicts,
      Map<String, Long> blocks,
      List<ElementTally> elements) {
    public Tally {
      blocks = Map.copyOf(blocks);
      elements = List.copyOf(elements);
    }

    /// The cells of every kind.
    public long cells() {
      return writes + clears + confirms + conflicts;
    }
  }

  /// How many cells one element changes in each way.
  ///
  /// @param element the element, or null for cells the plan names no owner of
  public record ElementTally(@Nullable String element, long added, long replaced, long removed) {}

  /// The cells of a plan, one by one and added up.
  ///
  /// @param status whether `cells` lists the plan's cells, and if not, why
  /// @param cells every cell of the plan when the status is AVAILABLE, and otherwise empty
  /// @param tally null when the plan's cells were not read, and otherwise whole whatever the status
  public record Result(Status status, String reason, List<Cell> cells, @Nullable Tally tally) {
    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      cells = List.copyOf(cells);
      if (status != Status.AVAILABLE && !cells.isEmpty())
        throw new IllegalArgumentException("Unavailable plan cells cannot contain partial data");
      if (status == Status.AVAILABLE) Objects.requireNonNull(tally);
      if (status == Status.UNAVAILABLE && tally != null)
        throw new IllegalArgumentException("Unread plan cells cannot be counted");
    }

    /// A result whose list is all there is to count.
    public Result(Status status, String reason, List<Cell> cells) {
      this(status, reason, cells, status == Status.AVAILABLE ? PlanTally.of(cells) : null);
    }
  }

  static Result unavailable() {
    return new Result(Status.UNAVAILABLE, "Plan cells are unavailable.", List.of());
  }
}
