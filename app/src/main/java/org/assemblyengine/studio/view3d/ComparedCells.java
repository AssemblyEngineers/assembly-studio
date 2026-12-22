package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// The design cells of one side of a review's comparison, drawn as the blocks they set, with the
/// cells that changed marked over them.
///
/// A changed cell takes a faint tint and its group an outline, in the color [ReviewLayer] gives the
/// kind of change, so the blocks stay readable under the mark. Removed cells and cells the design
/// clears are hatched. Liquids, and cells held out or in conflict, keep a see-through box in the
/// design layer's color. Clearing a cell that already holds nothing is not marked, since nothing
/// happens there.
///
/// Everything is built on a thread of its own (see [LayerBuild]). Safe from any thread.
final class ComparedCells implements AutoCloseable {
  private static final int TINT_OPACITY = 44;
  private static final int HATCH_OPACITY = 56;
  private static final int EDGE_OPACITY = 235;
  private static final int BOX_OPACITY = 140;
  private static final int BOX_MARGIN = 2;
  private static final int TINT_MARGIN = 3;
  private static final int HELD = 3;
  // Plain cubes take no texture, so they draw before a scene has any, and without a scene at all.
  private static final BlockMeshes PLAIN = AtlasBuilder.flat("plain", AtlasBuilder.RGB).blocks();
  // One build makes the meshes of every pass, and a mesh's key says which pass draws it.
  private static final String BLOCKS = "compared:blocks";
  private static final String MARKS = "compared:marks";

  /// @param changes the changed boxes of this side
  /// @param blocks builds the cells, with the scene's textures once it has them
  private record Contents(List<Run> runs, List<ReviewLayer.Box> changes, BlockMeshes blocks) {
    static final Contents EMPTY = new Contents(List.of(), List.of(), PLAIN);
  }

  private final SceneSource world;
  private final LayerBuild build;
  private volatile Contents contents = Contents.EMPTY;

  /// @param world the scene whose textures draw the cells
  /// @param changed called, on no particular thread, when the meshes change
  ComparedCells(SceneSource world, Runnable changed) {
    this.world = world;
    this.build = new LayerBuild("studio-compared-cells", changed);
  }

  /// Draws `runs` with `changes` marked, replacing whatever was drawn. The runs are empty when the
  /// side's cells are not known, and the marks then stand alone.
  synchronized void show(List<Run> runs, List<ReviewLayer.Box> changes) {
    draw(new Contents(List.copyOf(runs), List.copyOf(changes), worldBlocks()));
  }

  /// The scene changed. The cells are built again only when its textures did.
  synchronized void worldChanged() {
    var now = contents;
    var blocks = worldBlocks();
    if (now.blocks() != blocks) draw(new Contents(now.runs(), now.changes(), blocks));
  }

  private BlockMeshes worldBlocks() {
    return blocksOf(world);
  }

  /// Builds cells with the textures of `world`, or as plain cubes while it has none.
  static BlockMeshes blocksOf(SceneSource world) {
    var blocks = world.blocks();
    return blocks == null ? PLAIN : blocks;
  }

  private void draw(Contents next) {
    contents = next;
    if (next.runs().isEmpty() && next.changes().isEmpty()) build.clear();
    else build.replace(() -> meshes(next));
  }

  /// The blocks, which hide what is behind them.
  List<TileMesh> blocks() {
    return pass(BLOCKS);
  }

  /// The see-through boxes and the outlines over the blocks.
  List<TileMesh> marks() {
    return pass(MARKS);
  }

  /// The cells of one side, ready to draw.
  record Drawn(List<TileMesh> blocks, List<TileMesh> marks) {}

  /// Builds a side's cells at once, off the event thread. `side` starts every mesh's key.
  static Drawn draw(
      String side, List<Run> runs, List<ReviewLayer.Box> changes, BlockMeshes blocks) {
    var built = blocks.build(side + BLOCKS, runs);
    var marks = new ArrayList<TileMesh>();
    addBoxes(marks, side, built.left());
    marked(new Contents(runs, changes, blocks))
        .forEach((mark, cells) -> addMarks(marks, side, mark, cells));
    return new Drawn(built.meshes(), List.copyOf(marks));
  }

  private List<TileMesh> pass(String key) {
    return build.meshes().stream().filter(mesh -> mesh.key().startsWith(key)).toList();
  }

  /// The cells asked for, available while their meshes are being built.
  List<Run> runs() {
    return contents.runs();
  }

  /// Whether the meshes of the cells asked for are still being built.
  boolean isBuilding() {
    return build.isBuilding();
  }

  private static List<TileMesh> meshes(Contents contents) {
    var drawn = draw("", contents.runs(), contents.changes(), contents.blocks());
    var out = new ArrayList<>(drawn.blocks());
    out.addAll(drawn.marks());
    return List.copyOf(out);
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

  /// How changed cells are marked: by the kind of change, and hatched where they hold no block or
  /// lose it.
  private record Mark(ReviewLayer.Kind kind, boolean hatched) {
    int swatch() {
      return switch (kind) {
        case ADDED -> MarkStyle.ADDED;
        case REMOVED -> MarkStyle.REMOVED;
        case CHANGED -> MarkStyle.CHANGED;
      };
    }
  }

  private static void addMarks(List<TileMesh> out, String side, Mark mark, List<Run> cells) {
    var name = side + MARKS + ":" + mark.kind() + ":" + mark.hatched();
    int opacity = mark.hatched() ? HATCH_OPACITY : TINT_OPACITY;
    var tint = HighlightMesh.Look.layer(mark.swatch(), opacity, mark.hatched(), TINT_MARGIN);
    var edge = HighlightMesh.Look.layer(mark.swatch(), EDGE_OPACITY, false, 0);
    out.addAll(HighlightMesh.build(name + ":tint", cells, tint, ReviewLayer.MAX_RUNS));
    out.addAll(CellEdges.build(name + ":edges", cells, edge));
  }

  /// The changed cells that something happens to on this side, as runs, by how they are marked.
  private static Map<Mark, List<Run>> marked(Contents contents) {
    var known = new RunIndex(contents.runs());
    var marked = new LinkedHashMap<Mark, List<Run>>();
    int taken = 0;
    for (var box : contents.changes()) {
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

  private static boolean hatched(ReviewLayer.Box box, Run run) {
    return box.kind() == ReviewLayer.Kind.REMOVED || run != null && run.role() == Role.CLEAR;
  }

  /// The cells of the box's row `row`, which is `length` cells long.
  static Run cells(ReviewLayer.Box box, int row, int length) {
    return cells(box.x(), box.y(), box.z() + row, length);
  }

  private static Run cells(int x, int y, int z, int length) {
    return new Run(x, y, z, length, Role.WRITE, List.of(), "", false, false);
  }

  @Override
  public synchronized void close() {
    contents = Contents.EMPTY;
    build.close();
  }
}
