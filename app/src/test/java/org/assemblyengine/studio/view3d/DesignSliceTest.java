package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;

/// The slices the plan and elevation read from the design index, with the runs of a real design
/// file's shape: owned and held cells, clears and conflicts, over two tiles.
class DesignSliceTest {
  private static Run write(String owner, int x, int y, int z, int length) {
    return new Run(x, y, z, length, Role.WRITE, List.of(owner), "minecraft:stone", false, false);
  }

  private static DesignIndex indexOf(List<Run> runs) {
    var index = new DesignIndex();
    index.add(new DesignCellsFile(new Span(new Point(0, -512, 0), new Point(127, 511, 63)), runs));
    return index;
  }

  @Test
  void aLayerHasAllItsRunsPastTheSchematicsCap() {
    var runs = new ArrayList<Run>();
    for (int i = 0; i < 6_000; i++) runs.add(write("floor", (i % 100), 10, i / 100, 1));
    runs.add(write("roof", 0, 20, 0, 4));
    var index = indexOf(runs);
    var layer = index.slice(SliceSource.Plane.LAYER, 10, 50_000);
    assertEquals(6_000, layer.runs().size());
    assertFalse(layer.truncated());
    assertEquals(1, index.slice(SliceSource.Plane.LAYER, 20, 50_000).runs().size());
    assertTrue(index.slice(SliceSource.Plane.LAYER, 15, 50_000).runs().isEmpty());
  }

  @Test
  void aSliceOverTheLimitIsTruncatedAndSaysSo() {
    var runs = new ArrayList<Run>();
    for (int i = 0; i < 100; i++) runs.add(write("floor", i, 3, 1, 1));
    var slice = indexOf(runs).slice(SliceSource.Plane.LAYER, 3, 40);
    assertEquals(40, slice.runs().size());
    assertTrue(slice.truncated());
    assertFalse(indexOf(runs).slice(SliceSource.Plane.LAYER, 3, 100).truncated());
  }

  @Test
  void aSectionHasTheRunsAtOneZAcrossTiles() {
    var runs = new ArrayList<Run>();
    // A run that crosses the tile's edge on x is cut there, and both parts are in the section.
    runs.add(write("wall", 60, 4, 5, 10));
    runs.add(write("wall", 0, 5, 5, 3));
    runs.add(write("other", 0, 4, 6, 3));
    var section = indexOf(runs).slice(SliceSource.Plane.SECTION, 5, 100);
    assertEquals(3, section.runs().size());
    assertEquals(
        10, section.runs().stream().filter(r -> r.y() == 4).mapToInt(CellRun::length).sum());
    assertTrue(indexOf(runs).slice(SliceSource.Plane.SECTION, 63, 100).runs().isEmpty());
  }

  @Test
  void runsKeepTheirStyleAndConflictsKeepEveryContender() {
    var runs =
        List.of(
            write("a", 0, 1, 0, 2),
            new Run(0, 1, 1, 2, Role.CLEAR, List.of("b"), "minecraft:air", false, false),
            new Run(0, 1, 2, 2, Role.WRITE, List.of("c"), "minecraft:stone", true, false),
            new Run(0, 1, 3, 2, Role.WRITE, List.of("d"), "minecraft:stone", false, true),
            new Run(0, 1, 4, 2, Role.CONFLICT, List.of("e", "f"), "", false, false));
    var found = indexOf(runs).slice(SliceSource.Plane.LAYER, 1, 100).runs();
    assertEquals(CellRun.Kind.WRITE, found.get(0).kind());
    assertEquals(CellRun.Kind.CLEAR, found.get(1).kind());
    assertEquals(CellRun.Kind.HELD, found.get(2).kind(), "held out");
    assertEquals(CellRun.Kind.ADOPT, found.get(3).kind(), "already in place");
    assertEquals(CellRun.Kind.CONFLICT, found.get(4).kind());
    assertEquals(List.of("e", "f"), found.get(4).elements());
    assertEquals("e", found.get(4).owner());
  }

  @Test
  void takenRunsJoinTheirCutAsTakenMarksOwnedByTheElementThatLostThem() {
    var index = indexOf(List.of(write("gate", 0, 1, 0, 2), write("floor", 0, 2, 0, 2)));
    var source = new DesignIndexSource(index);
    var lost = new CellRun(1, 1, 0, 3, CellRun.Kind.TAKEN, List.of("floor"), "minecraft:stone");
    var elsewhere =
        new CellRun(1, 9, 0, 3, CellRun.Kind.TAKEN, List.of("floor"), "minecraft:stone");
    var cut =
        new DesignSlice.Cut(org.assemblyengine.studio.schematic.SchematicView.Mode.PLAN, 1, false);
    var extent = index.extent().orElseThrow();

    var plain = DesignSlice.read(source, cut, extent, 100).marks(false, null);
    assertEquals(
        0,
        plain.roles() >> org.assemblyengine.studio.schematic.SchematicView.Role.TAKEN.ordinal()
            & 1);

    var slice = DesignSlice.read(source, cut, extent, 100, List.of(lost, elsewhere));
    var marks = slice.marks(false, null);
    var floor = marks.runs().get("floor");
    assertEquals(1, floor.size());
    assertEquals("taken", floor.getFirst().role());
    assertEquals(3, floor.getFirst().length());
    assertEquals(
        1,
        marks.roles() >> org.assemblyengine.studio.schematic.SchematicView.Role.TAKEN.ordinal()
            & 1);
  }

  @Test
  void theKindsHeldFollowTheTilesAsTheyArriveAndLeave() {
    var index = indexOf(List.of(write("a", 0, 1, 0, 2)));
    assertEquals(Set.of(CellRun.Kind.WRITE), index.kinds());
    var held = new Run(130, 1, 0, 1, Role.WRITE, List.of("b"), "minecraft:stone", true, false);
    index.add(
        new DesignCellsFile(
            new Span(new Point(128, -512, 0), new Point(191, 511, 63)), List.of(held)));
    assertEquals(Set.of(CellRun.Kind.WRITE, CellRun.Kind.HELD), index.kinds());
    index.retain(0, 0, 2);
    assertEquals(Set.of(CellRun.Kind.WRITE), index.kinds());
  }

  /// Serves the design index to the code that reads slices from a source.
  private record DesignIndexSource(DesignIndex index) implements SliceSource {
    @Override
    public Slice slice(Plane plane, int at, int limit) {
      return index.slice(plane, at, limit);
    }

    @Override
    public java.util.Optional<Extent> extent() {
      return index.extent();
    }

    @Override
    public int nearest(Plane plane, int midpoint) {
      return index.nearest(plane, midpoint);
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  @Test
  void sparseOccupiedPlanesPreferTheLowerEquidistantCoordinate() {
    var index = indexOf(List.of(write("a", 0, -10, 4, 3), write("b", 65, 10, 60, 1)));
    assertEquals(-10, index.nearest(SliceSource.Plane.LAYER, 0));
    assertEquals(4, index.nearest(SliceSource.Plane.SECTION, 32));
    assertEquals(60, index.nearest(SliceSource.Plane.SECTION, 33));
    assertEquals(10, index.nearest(SliceSource.Plane.LAYER, Integer.MAX_VALUE));
  }

  @Test
  void theExtentIsTheBoxOfTheCellsHeldAndEmptyBeforeAny() {
    assertTrue(new DesignIndex().extent().isEmpty());
    var index = indexOf(List.of(write("a", 70, -3, 8, 5), write("b", 2, 40, 50, 1)));
    var extent = index.extent().orElseThrow();
    assertEquals(new SliceSource.Extent(2, -3, 8, 74, 40, 50), extent);
  }
}
