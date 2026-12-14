package org.assemblyengine.studio.artifacts;

import java.util.List;
import java.util.Map;
import java.util.Objects;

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

  public record Content(String block, Map<String, String> properties, String payload) {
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
      Owner owner,
      List<String> coOwners,
      List<String> contenders,
      Content from,
      Content to) {
    public Cell {
      Objects.requireNonNull(kind);
      coOwners = List.copyOf(coOwners);
      contenders = List.copyOf(contenders);
    }
  }

  public record Result(Status status, String reason, List<Cell> cells) {
    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      cells = List.copyOf(cells);
      if (status != Status.AVAILABLE && !cells.isEmpty())
        throw new IllegalArgumentException("Unavailable plan cells cannot contain partial data");
    }
  }

  static Result unavailable() {
    return new Result(Status.UNAVAILABLE, "Plan cells are unavailable.", List.of());
  }
}
