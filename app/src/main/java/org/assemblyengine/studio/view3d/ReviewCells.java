package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCells.Content;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// The design cells of a review, as the checkpoint has them and as the proposed files do, drawn as
/// the two sides of one [SceneComparison].
///
/// Neither side says what the world holds, so the world keeps its own blocks and the design is
/// drawn over them on both sides. A new pair of sides takes the place of the last once it is built,
/// so a review that is checked again never blinks.
///
/// Safe from any thread.
final class ReviewCells implements AutoCloseable {
  // Every state has one label, so the view keeps its side and its place when a check comes in.
  private static final String REVIEW = "review";
  private static final Content NOTHING = new Content("minecraft:air", Map.of(), null);

  private final ComparisonBuild build;
  private volatile List<Run> before = List.of();
  private volatile List<Run> after = List.of();
  private volatile PlanLayer.@Nullable State state;

  /// @param world the scene whose textures draw the cells
  /// @param changed called, on no particular thread, when what is drawn changes
  ReviewCells(SceneSource world, Runnable changed) {
    build = new ComparisonBuild("studio-review-cells", world, changed);
  }

  /// Draws both sides with `changes` marked. A side is empty when its cells are not known, and the
  /// marks then stand alone.
  void show(List<Run> before, List<Run> after, List<ReviewLayer.Box> changes) {
    this.before = List.copyOf(before);
    this.after = List.copyOf(after);
    var compared =
        new ComparisonBuild.Compared(this.before, this.after, List.copyOf(changes), false, true);
    build.replace(() -> {
      var next = describe(compared);
      return new ComparisonBuild.Work(compared, () -> state = next);
    });
  }

  private static PlanLayer.State describe(ComparisonBuild.Compared compared) {
    var cells = changes(compared, PlanCellFiles.MAX_CELLS);
    return new PlanLayer.State(
        REVIEW,
        count(compared, ReviewLayer.Kind.ADDED),
        count(compared, ReviewLayer.Kind.CHANGED),
        count(compared, ReviewLayer.Kind.REMOVED),
        cells.size() == PlanCellFiles.MAX_CELLS,
        true,
        PlanChangeIndex.of(cells),
        false,
        null);
  }

  private static int count(ComparisonBuild.Compared compared, ReviewLayer.Kind kind) {
    return compared.changes().stream()
        .filter(box -> box.kind() == kind)
        .mapToInt(box -> box.length() * box.depth())
        .sum();
  }

  /// The changed cells with the block each side sets, at most `limit` of them.
  static List<Change> changes(ComparisonBuild.Compared compared, int limit) {
    var was = new RunIndex(compared.before());
    var is = new RunIndex(compared.after());
    var cells = new ArrayList<Change>();
    for (var box : compared.changes())
      for (int z = box.z(); z < box.z() + box.depth(); z++)
        for (int x = box.x(); x < box.x() + box.length(); x++) {
          if (cells.size() == limit) return cells;
          var from = block(was.at(x, box.y(), z));
          var to = block(is.at(x, box.y(), z));
          cells.add(new Change(x, box.y(), z, box.element(), from == null ? NOTHING : from, to));
        }
    return cells;
  }

  /// The block a run sets, or null when it sets none.
  private static @Nullable Content block(@Nullable Run run) {
    if (run == null || run.role() == Role.CLEAR) return null;
    return new Content(run.block(), run.properties(), null);
  }

  /// The world changed, and perhaps its textures.
  void worldChanged() {
    build.worldChanged();
  }

  SceneComparison comparison() {
    return build.comparison();
  }

  /// What is drawn, or null before the first build is ready.
  PlanLayer.@Nullable State state() {
    return state;
  }

  /// The checkpoint's cells, available while they are being built.
  List<Run> before() {
    return before;
  }

  /// The proposed cells, available while they are being built.
  List<Run> after() {
    return after;
  }

  @Override
  public void close() {
    build.close();
  }
}
