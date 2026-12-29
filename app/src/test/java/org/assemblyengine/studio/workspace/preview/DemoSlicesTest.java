package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.view3d.CellRun;
import org.junit.jupiter.api.Test;

class DemoSlicesTest {
  @Test
  void theKindsAreThoseOfTheLastReading() {
    var slices = new DemoSlices();
    assertEquals(Set.of(), slices.kinds());

    set(slices, "held");
    assertEquals(Set.of(CellRun.Kind.HELD), slices.kinds());

    set(slices, "write");
    assertEquals(Set.of(CellRun.Kind.WRITE), slices.kinds());
  }

  private static void set(DemoSlices slices, String role) {
    var cells = Map.of("floor", List.of(new Run(64, 0, 0, 2, role, "stone")));
    slices.set(cells, Overlaps.of(cells, List.of()));
  }
}
