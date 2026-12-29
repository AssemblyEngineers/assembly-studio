package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// The cells of one side of a comparison, drawn as the blocks they hold, with the cells that
/// changed marked over them.
///
/// A changed cell takes a faint tint and its group an outline, in the color [ReviewLayer] gives the
/// kind of change, so the blocks stay readable under the mark. Removed cells and cells the design
/// clears are hatched. Liquids, and cells held out or in conflict, keep a see-through box in the
/// design layer's color. Clearing a cell that already holds nothing is not marked, since nothing
/// happens there.
///
/// Drawing a large design takes a while, so [ComparisonBuild] does it off the event thread.
final class ComparedCells {
  private static final int TINT_OPACITY = 44;
  private static final int HATCH_OPACITY = 56;
  private static final int EDGE_OPACITY = 235;
  private static final int BOX_OPACITY = 140;
  private static final int BOX_MARGIN = 2;
  private static final int TINT_MARGIN = 3;
  private static final int HELD = 3;
  // Plain cubes take no texture, so they draw before a scene has any, and without a scene at all.
  static final BlockMeshes PLAIN = AtlasBuilder.flat("plain", AtlasBuilder.RGB).blocks();
  private static final String BLOCKS = "compared:blocks";
  private static final String MARKS = "compared:marks";
  private static final String CHANGES = "compared:changes";

  private ComparedCells() {}

  /// Builds cells with the textures of `world`, or as plain cubes while it has none.
  static BlockMeshes blocksOf(SceneSource world) {
    var blocks = world.blocks();
    return blocks == null ? PLAIN : blocks;
  }

  /// The cells of one side, ready to draw.
  record Drawn(List<TileMesh> blocks, List<TileMesh> marks) {}

  /// Builds a side's cells at once, off the event thread. The runs are empty when the side's cells
  /// are not known, and the marks then stand alone.
  ///
  /// @param side starts every mesh's key
  /// @param changes the changed boxes of this side
  /// @param blocks builds the cells, with the scene's textures once it has them
  static Drawn draw(
      String side, List<Run> runs, List<ReviewLayer.Box> changes, BlockMeshes blocks) {
    var built = blocks.build(side + BLOCKS, runs);
    var marks = new ArrayList<TileMesh>();
    addBoxes(marks, side, built.left());
    marked(runs, changes).forEach((mark, cells) -> addMarks(marks, side, mark, cells));
    return new Drawn(built.meshes(), List.copyOf(marks));
  }

  /// Whether the design sets the cells to the nothing they already hold.
  private static boolean nothingHappens(Run run) {
    return run.role() == Role.CLEAR && run.inPlace();
  }

  private static void addBoxes(List<TileMesh> out, String side, List<Run> left) {
    var byMark = new TreeMap<Integer, List<Run>>();
    for (var run : left)
      if (run.held() || run.role() != Role.CLEAR)
        byMark.computeIfAbsent(run.mark(), mark -> new ArrayList<>()).add(run);
    for (var entry : byMark.entrySet()) {
      int mark = entry.getKey();
      var look = HighlightMesh.Look.layer(mark, BOX_OPACITY, mark == HELD, BOX_MARGIN);
      out.addAll(
          HighlightMesh.build(
              side + MARKS + ":cells:" + mark, entry.getValue(), look, ReviewLayer.MAX_RUNS));
    }
  }

  /// Whether the mesh called `key` marks a change, and is not one of the cells themselves.
  static boolean marksChange(String key) {
    return key.contains(CHANGES);
  }

  /// How changed cells are marked: by the kind of change, and hatched where they hold no block or
  /// lose it.
  private record Mark(ReviewLayer.@Nullable Kind kind, boolean hatched) {
    int swatch() {
      // Only changed cells are marked, and every change has a kind.
      return switch (Objects.requireNonNull(kind)) {
        case ADDED -> MarkStyle.ADDED;
        case REMOVED -> MarkStyle.REMOVED;
        case CHANGED -> MarkStyle.CHANGED;
      };
    }
  }

  private static void addMarks(List<TileMesh> out, String side, Mark mark, List<Run> cells) {
    var name = side + CHANGES + ":" + mark.kind() + ":" + mark.hatched();
    int opacity = mark.hatched() ? HATCH_OPACITY : TINT_OPACITY;
    var tint = HighlightMesh.Look.layer(mark.swatch(), opacity, mark.hatched(), TINT_MARGIN);
    var edge = HighlightMesh.Look.layer(mark.swatch(), EDGE_OPACITY, false, 0);
    out.addAll(HighlightMesh.build(name + ":tint", cells, tint, ReviewLayer.MAX_RUNS));
    out.addAll(CellEdges.build(name + ":edges", cells, edge));
  }

  /// The changed cells that something happens to on this side, as runs, by how they are marked.
  private static Map<Mark, List<Run>> marked(List<Run> runs, List<ReviewLayer.Box> changes) {
    var known = new RunIndex(runs);
    var marked = new LinkedHashMap<Mark, List<Run>>();
    int taken = 0;
    for (var box : changes) {
      for (int z = box.z(); z < box.z() + box.depth(); z++) {
        if (taken++ >= ReviewLayer.MAX_RUNS) return marked;
        int end = box.x() + box.length();
        for (int x = box.x(); x < end; ) {
          var run = known.at(x, box.y(), z);
          int next =
              run == null ? known.nextStart(x, box.y(), z, end) : Math.min(end, run.lastX() + 1);
          if (run == null || !nothingHappens(run))
            marked
                .computeIfAbsent(new Mark(box.kind(), hatched(box, run)), mark -> new ArrayList<>())
                .add(cells(x, box.y(), z, next - x));
          x = next;
        }
      }
    }
    return marked;
  }

  private static boolean hatched(ReviewLayer.Box box, @Nullable Run run) {
    return box.kind() == ReviewLayer.Kind.REMOVED || run != null && run.role() == Role.CLEAR;
  }

  /// The cells of the box's row `row`, which is `length` cells long.
  static Run cells(ReviewLayer.Box box, int row, int length) {
    return cells(box.x(), box.y(), box.z() + row, length);
  }

  private static Run cells(int x, int y, int z, int length) {
    return new Run(x, y, z, length, Role.WRITE, List.of(), "", false, false);
  }
}
