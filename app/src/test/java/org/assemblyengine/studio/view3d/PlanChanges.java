package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCells.Content;

/// Cells a plan changes, for tests.
final class PlanChanges {
  private PlanChanges() {}

  static Content block(String id) {
    return new Content("minecraft:" + id, Map.of(), null);
  }

  static Change add(int x, int y, int z) {
    return new Change(x, y, z, "a", block("air"), block("oak_planks"));
  }

  static Change replace(int x, int y, int z) {
    return new Change(x, y, z, "a", block("stone"), block("oak_planks"));
  }

  static Change remove(int x, int y, int z) {
    return new Change(x, y, z, "a", block("stone"), null);
  }

  static PlanLayer.Loaded loaded(Change... cells) {
    return new PlanLayer.Loaded(List.of(cells), false, true, null);
  }
}
