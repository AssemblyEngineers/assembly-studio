package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// A see-through solid inside each box the selected element declares, drawn where the scene draws
/// no cells in that box. A selection whose plan renders nothing then reads as an object under its
/// outline, not as an empty wire. It previews the declared box and says nothing about blocks: no
/// pick, bound, framing or text reads it.
///
/// The render thread draws the scene through this source. Every mesh passes through unchanged, and
/// the fill joins the highlight, which is blended, tested against depth and does not write it. The
/// pane paints the outline and grips over the frame, so they stay on top of the fill.
///
/// Threads. The event thread sets the boxes with [#select]. The render thread reads
/// [#highlightMeshes] when it syncs, which is when a scene's meshes change and not every frame.
final class SelectionFill implements SceneSource {
  /// The opacity of a fill's top face, 0.22 of 255. It is stronger than the sides so the box has a
  /// lit top and reads as a solid, and well under the highlight's 0.45 so it stays quiet.
  static final int TOP_OPACITY = 56;

  /// The opacity of a fill's other faces, 0.16 of 255.
  static final int SIDE_OPACITY = 41;

  private record Fill(long generation, Map<Span, List<TileMesh>> meshes) {
    static final Fill NONE = new Fill(0, Map.of());
  }

  private final SceneSource scene;
  // Written on the event thread, read on the render thread.
  private volatile Fill fill = Fill.NONE;

  SelectionFill(SceneSource scene) {
    this.scene = scene;
  }

  /// Takes the boxes the selection declares, none when nothing is selected, and builds their
  /// meshes. Returns whether they changed, so the caller asks the renderer to sync only then. Call
  /// on the event thread.
  boolean select(List<Span> boxes) {
    var wanted = boxes.stream().distinct().toList();
    var current = fill;
    if (List.copyOf(current.meshes().keySet()).equals(wanted)) return false;
    long generation = current.generation() + 1;
    var meshes = new LinkedHashMap<Span, List<TileMesh>>();
    // Two shapes that declare the same box would otherwise tint it twice.
    for (var box : wanted)
      meshes.put(
          box,
          HighlightMesh.fill(
              "selection-fill:" + generation + ":" + meshes.size(),
              box,
              MarkStyle.SELECTION,
              TOP_OPACITY,
              SIDE_OPACITY));
    fill = new Fill(generation, Collections.unmodifiableMap(meshes));
    return true;
  }

  /// The declared boxes that get a fill: those no drawn cells reach. `drawn` is where the scene
  /// draws cells, by tile, so a box that shares a tile and its rows with any drawn cell is left as
  /// a wire. That errs toward the outline alone, which is how a selection looked before, rather
  /// than toward a solid over real cells.
  static List<Span> boxesToFill(List<Span> declared, List<Bounds> drawn) {
    var out = new ArrayList<Span>();
    for (var box : declared) if (drawn.stream().noneMatch(tile -> reaches(tile, box))) out.add(box);
    return List.copyOf(out);
  }

  // A tile's x and z reach from its low edge up to, not including, its high one, and its maxY is a
  // height, so a box's last cell reaches one past its max on every axis.
  private static boolean reaches(Bounds tile, Span box) {
    long minX = Math.min(box.min().x(), box.max().x());
    long maxX = Math.max(box.min().x(), box.max().x());
    long minY = Math.min(box.min().y(), box.max().y());
    long maxY = Math.max(box.min().y(), box.max().y());
    long minZ = Math.min(box.min().z(), box.max().z());
    long maxZ = Math.max(box.min().z(), box.max().z());
    return minX < tile.maxX()
        && maxX + 1 > tile.minX()
        && minY < tile.maxY()
        && maxY + 1 > tile.minY()
        && minZ < tile.maxZ()
        && maxZ + 1 > tile.minZ();
  }

  /// Where the scene draws cells: its design tiles and the selected element's own highlight, which
  /// a review may draw with the design tiles hidden. A tile with no quads draws nothing.
  static List<Bounds> drawnCells(List<TileMesh> design, List<TileMesh> highlight) {
    var out = new ArrayList<Bounds>();
    for (var mesh : design) if (mesh.quadCount() > 0) out.add(mesh.bounds());
    for (var mesh : highlight) if (mesh.quadCount() > 0) out.add(mesh.bounds());
    return List.copyOf(out);
  }

  @Override
  public List<TileMesh> highlightMeshes() {
    var highlight = scene.highlightMeshes();
    var current = fill;
    if (current.meshes().isEmpty()) return highlight;
    var filled =
        boxesToFill(
            List.copyOf(current.meshes().keySet()), drawnCells(scene.designMeshes(), highlight));
    if (filled.isEmpty()) return highlight;
    var out = new ArrayList<TileMesh>(highlight);
    for (var box : filled) out.addAll(current.meshes().get(box));
    return List.copyOf(out);
  }

  @Override
  public @Nullable TextureAtlas atlas() {
    return scene.atlas();
  }

  @Override
  public List<TileMesh> meshes() {
    return scene.meshes();
  }

  @Override
  public List<TileMesh> designMeshes() {
    return scene.designMeshes();
  }

  @Override
  public @Nullable BlockMeshes blocks() {
    return scene.blocks();
  }

  @Override
  public DesignCells designCells() {
    return scene.designCells();
  }

  @Override
  public SceneComparison comparison() {
    return scene.comparison();
  }

  @Override
  public List<TileMesh> planMeshes() {
    return scene.planMeshes();
  }

  @Override
  public List<TileMesh> findingMeshes() {
    return scene.findingMeshes();
  }

  @Override
  public List<TileMesh> annotationMeshes() {
    return scene.annotationMeshes();
  }

  @Override
  public boolean annotationsThroughTerrain() {
    return scene.annotationsThroughTerrain();
  }

  @Override
  public void onChange(Runnable listener) {
    scene.onChange(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    scene.removeChangeListener(listener);
  }
}
