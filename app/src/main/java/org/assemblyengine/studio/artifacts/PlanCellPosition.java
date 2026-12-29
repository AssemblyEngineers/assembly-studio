package org.assemblyengine.studio.artifacts;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Engine coordinates retain their full range until a Studio view needs integer coordinates.
record PlanCellPosition(long x, long y, long z) {
  static PlanCellPosition fromValidatedCell(Map<?, ?> cell) {
    var at = Objects.requireNonNull((List<?>) cell.get("at"));
    return new PlanCellPosition((Long) at.get(0), (Long) at.get(1), (Long) at.get(2));
  }

  boolean fitsPreview() {
    return fitsInt(x) && fitsInt(y) && fitsInt(z);
  }

  private static boolean fitsInt(long value) {
    return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
  }
}
