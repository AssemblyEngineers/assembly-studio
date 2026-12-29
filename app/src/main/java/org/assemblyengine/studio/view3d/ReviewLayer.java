package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// What a review of a proposal draws over the design: the cells that changed, in one color for each
/// way a cell changes, or the design cells of the checkpoint or of today, whichever the reviewer is
/// comparing.
///
/// A change is a box of cells that were added, removed or changed. Added cells take the color of
/// cells a plan writes, removed ones the color of an error and changed ones the color of a warning,
/// and removed cells are hatched as cleared cells are, so a kind is never told by hue alone. Design
/// cells take the colors the design layer marks them with: written, in place, held out, cleared and
/// in conflict.
///
/// Boxes are built on a thread of its own (see [LayerBuild]), and a call supersedes the one before
/// it. At most [#MAX_RUNS] boxes are drawn, so a design with a great many cells is a mesh of
/// bounded size; [#omitted] says how many were left out. The box list is available immediately.
/// Picking waits for the associated meshes to be published, and does no I/O.
///
/// Safe from any thread.
public final class ReviewLayer implements AutoCloseable {
  /// How a box of cells changed.
  public enum Kind {
    ADDED,
    REMOVED,
    CHANGED
  }

  /// A box of cells the layer holds: `length` cells along X from `x` and `depth` along Z from `z`,
  /// at one `y`.
  ///
  /// @param element the element the cells belong to
  /// @param index which of the element's changed boxes this is, or -1 for design cells
  /// @param kind how the cells changed, or null for design cells
  public record Box(
      @Nullable String element,
      int index,
      @Nullable Kind kind,
      int x,
      int y,
      int z,
      int length,
      int depth) {}

  /// The most boxes the layer draws, so the mesh is of bounded size however large the design is.
  static final int MAX_RUNS = 100_000;

  private static final int ADDED_OPACITY = 150;
  private static final int REMOVED_OPACITY = 190;
  private static final int CHANGED_OPACITY = 170;
  private static final int DESIGN_OPACITY = 140;
  private static final int MARGIN = 3;
  private static final int DESIGN_MARGIN = 2;
  // The design's own marks that are hatched, as the shader hatches them in the design layer.
  private static final int HELD = 3;
  private static final int CLEARED = 4;

  private final Runnable changed;
  private final LayerBuild build;
  private volatile Contents contents = Contents.EMPTY;
  private volatile boolean visible = true;

  /// The runs retain the design's marks. A null run list means the boxes describe changes.
  private record Contents(List<Box> boxes, @Nullable List<Run> runs) {
    static final Contents EMPTY = new Contents(List.of(), null);

    List<TileMesh> meshes() {
      return runs == null ? changeMeshes(boxes) : cellMeshes(runs);
    }
  }

  /// @param changed called, on no particular thread, when the boxes change
  public ReviewLayer(Runnable changed) {
    this(changed, SwingUtilities::invokeLater);
  }

  ReviewLayer(Runnable changed, Executor publishOn) {
    this.changed = changed;
    this.build = new LayerBuild("studio-review-layer", changed, publishOn);
  }

  /// Draws the boxes that changed, replacing whatever was drawn.
  public void showChanges(List<Box> next) {
    show(new Contents(List.copyOf(next), null));
  }

  /// Draws design cells with the design layer's colors, replacing whatever was drawn.
  public void showCells(List<Run> runs) {
    var held = List.copyOf(runs);
    var all = new ArrayList<Box>(held.size());
    for (var run : held)
      all.add(new Box(run.owner(), -1, null, run.x(), run.y(), run.z(), run.length(), 1));
    show(new Contents(List.copyOf(all), held));
  }

  private synchronized void show(Contents next) {
    if (build.isClosed()) return;
    if (contents.equals(next) && (build.isBuilding() || !build.meshes().isEmpty())) {
      // The row associated with an existing mesh can change without its cells moving.
      changed.run();
      return;
    }
    contents = next;
    if (next.boxes().isEmpty()) build.clear();
    else build.replace(next::meshes);
  }

  /// Draws nothing.
  public void clear() {
    show(Contents.EMPTY);
  }

  /// Shows or hides the boxes. Hidden boxes are not drawn and not picked.
  public synchronized void setVisible(boolean show) {
    if (visible == show) return;
    visible = show;
    changed.run();
  }

  public boolean isVisible() {
    return visible;
  }

  /// Whether this visible layer is still preparing the meshes for its current boxes.
  public synchronized boolean isBuilding() {
    return visible && build.isBuilding();
  }

  /// The boxes to draw: none while hidden.
  public List<TileMesh> meshes() {
    return visible ? build.meshes() : List.of();
  }

  /// The requested boxes, available to callers while their meshes are still being built.
  public List<Box> boxes() {
    return contents.boxes();
  }

  /// How many boxes have no mesh because there are more than [#MAX_RUNS].
  public int omitted() {
    return Math.max(0, boxes().size() - MAX_RUNS);
  }

  /// The box the ray enters first outside the cut region, or empty for none.
  public Optional<Box> pick(Ray ray, @Nullable CutRegion cut) {
    double[] low = new double[3];
    double[] high = new double[3];
    double best = Double.POSITIVE_INFINITY;
    Box found = null;
    int seen = 0;
    for (Box box : pickableBoxes()) {
      if (seen++ >= MAX_RUNS) break;
      // A region can take part of a box, so only the cells outside it can be pointed at.
      var visible =
          cut == null
              ? List.of(
                  new long[] {
                    box.x(), box.x() + box.length() - 1L, box.z(), box.z() + box.depth() - 1L
                  })
              : cut.outsideCells(
                  box.x(),
                  box.x() + box.length() - 1L,
                  box.y(),
                  box.z(),
                  box.z() + box.depth() - 1L);
      for (var piece : visible) {
        low[0] = piece[0];
        low[1] = box.y();
        low[2] = piece[2];
        high[0] = piece[1] + 1;
        high[1] = box.y() + 1;
        high[2] = piece[3] + 1;
        var crossing = ray.crossing(low, high);
        if (crossing != null && crossing[0] < best) {
          best = crossing[0];
          found = box;
        }
      }
    }
    return Optional.ofNullable(found);
  }

  private synchronized List<Box> pickableBoxes() {
    return meshes().isEmpty() ? List.of() : contents.boxes();
  }

  private static List<TileMesh> changeMeshes(List<Box> boxes) {
    var byKind = new LinkedHashMap<Kind, List<Run>>();
    int taken = 0;
    for (var box : boxes) {
      for (int dz = 0; dz < box.depth(); dz++) {
        if (taken++ >= MAX_RUNS) break;
        byKind
            .computeIfAbsent(box.kind(), k -> new ArrayList<>())
            .add(
                new Run(
                    box.x(),
                    box.y(),
                    box.z() + dz,
                    box.length(),
                    box.kind() == Kind.REMOVED ? Role.CLEAR : Role.WRITE,
                    List.of(),
                    "",
                    false,
                    false));
      }
    }
    var tiles = new ArrayList<TileMesh>();
    for (var entry : byKind.entrySet()) {
      var look =
          switch (entry.getKey()) {
            case ADDED -> HighlightMesh.Look.layer(MarkStyle.ADDED, ADDED_OPACITY, false, MARGIN);
            case REMOVED ->
                HighlightMesh.Look.layer(MarkStyle.REMOVED, REMOVED_OPACITY, true, MARGIN + 1);
            case CHANGED ->
                HighlightMesh.Look.layer(MarkStyle.CHANGED, CHANGED_OPACITY, false, MARGIN);
          };
      tiles.addAll(
          HighlightMesh.build(
              "review:" + entry.getKey().name().toLowerCase(java.util.Locale.ROOT),
              entry.getValue(),
              look,
              MAX_RUNS));
    }
    return List.copyOf(tiles);
  }

  private static List<TileMesh> cellMeshes(List<Run> runs) {
    // One build for each mark, since a quad carries its color and a mesh is one tile's quads.
    var byMark = new LinkedHashMap<Integer, List<Run>>();
    int taken = 0;
    for (var run : runs) {
      if (taken++ >= MAX_RUNS) break;
      byMark.computeIfAbsent(run.mark(), m -> new ArrayList<>()).add(run);
    }
    var tiles = new ArrayList<TileMesh>();
    for (var entry : byMark.entrySet()) {
      int mark = entry.getKey();
      tiles.addAll(
          HighlightMesh.build(
              "review:cells:" + mark,
              entry.getValue(),
              HighlightMesh.Look.layer(
                  mark, DESIGN_OPACITY, mark == HELD || mark == CLEARED, DESIGN_MARGIN),
              MAX_RUNS));
    }
    return List.copyOf(tiles);
  }

  @Override
  public synchronized void close() {
    boolean hadBoxes = !boxes().isEmpty();
    contents = Contents.EMPTY;
    build.close();
    if (hadBoxes) changed.run();
  }
}
