package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace.Point;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.junit.jupiter.api.Test;

class SolveSliceChangesTest {
  @Test
  void theSameFootprintAtThisHeightDoesNotHideAChangeAboveIt() {
    var before = overlay(-63, -60, "earth-fill-muted", "Fill");
    var proposed = overlay(-63, -61, "earth-fill", "Fill");
    var changes = SolveSliceChanges.compare(before, proposed);

    assertEquals(-61, changes.nearest(Mode.PLAN, -62));
    assertEquals(-61, changes.nearest(Mode.PLAN, -60));
    assertEquals(6, changes.nearest(Mode.ELEVATION, 4));
    assertEquals(7, changes.nearest(Mode.ELEVATION, 10));
  }

  @Test
  void theSameGeometryAndRoleCanUseADifferentBeforeTint() {
    var before = overlay(-63, -60, "earth-fill-muted", "Fill");
    var proposed = overlay(-63, -60, "earth-fill", "Fill");
    var changes = SolveSliceChanges.compare(before, proposed);

    assertNull(changes.nearest(Mode.PLAN, -62));
    assertNull(changes.nearest(Mode.ELEVATION, 6));
  }

  @Test
  void changingWhatTheSameAreaDoesCountsOnEveryLayerItCrosses() {
    var before = overlay(-63, -60, "earth-fill-muted", "Fill");
    var proposed = overlay(-63, -60, "earth-cut", "Cut");
    var changes = SolveSliceChanges.compare(before, proposed);

    assertEquals(-62, changes.nearest(Mode.PLAN, -62));
    assertEquals(6, changes.nearest(Mode.ELEVATION, 6));
  }

  private static Viewport.Overlay overlay(int bottom, int top, String tint, String role) {
    return new Viewport.Overlay(
        List.of(new Viewport.ShadedColumn(new Point(4, bottom, 6), new Point(5, top, 8), tint)),
        List.of(new Viewport.LegendEntry(role, tint)));
  }
}
