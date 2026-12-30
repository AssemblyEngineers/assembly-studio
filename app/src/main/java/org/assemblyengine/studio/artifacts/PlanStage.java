package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;

/// Retain the exact ordered coordinates and unit boundaries only for a staged world lookup. The
/// plan reader checks both files and their fingerprints before this evidence is used.
final class PlanStage {
  private final LongStream.Builder coordinates = LongStream.builder();
  private final IntStream.Builder unitStarts = IntStream.builder();
  private int cells;

  void unit(List<?> positions) {
    unitStarts.add(cells);
    for (Object position : positions) {
      for (Object axis : (List<?>) position) coordinates.add((Long) axis);
      cells++;
    }
  }

  Order finish(List<?> counts) {
    unitStarts.add(cells);
    int[] stages = new int[counts.size() + 1];
    for (int i = 0; i < counts.size(); i++)
      stages[i + 1] = stages[i] + ((Long) counts.get(i)).intValue();
    return new Order(coordinates.build().toArray(), unitStarts.build().toArray(), stages);
  }

  record Order(long[] positions, int[] units, int[] stages) {
    boolean matches(ReceiptStoreEntry entry) throws IOException, Failure {
      var stage = entry.receipt().stage();
      var request = entry.request();
      if (request == null || stage.isEmpty() || stage.getAsLong() >= stages.length - 1)
        return false;
      int index = (int) stage.getAsLong();
      int first = stages[index];
      int end = stages[index + 1];
      if (request.units() != end - first) return false;
      var check = new Match(this, first, end);
      request.cells(check);
      return check.unit == end;
    }
  }

  private static final class Match implements RecordReader.Cells {
    private final Order order;
    private final int end;
    private int unit;
    private int cell;

    Match(Order order, int first, int end) {
      this.order = order;
      this.end = end;
      unit = first;
      cell = order.units()[first];
    }

    @Override
    public void cell(Map<?, ?> value) {
      if (unit >= end || cell >= order.units()[unit + 1]) throw mismatch();
      var at = (List<?>) Objects.requireNonNull(value.get("at"));
      for (int axis = 0; axis < 3; axis++)
        if (order.positions()[3 * cell + axis] != (Long) at.get(axis)) throw mismatch();
      cell++;
    }

    @Override
    public void endUnit() {
      if (unit >= end || cell != order.units()[unit + 1]) throw mismatch();
      unit++;
    }

    private static IllegalArgumentException mismatch() {
      return new IllegalArgumentException("Request does not match the staged order");
    }
  }
}
