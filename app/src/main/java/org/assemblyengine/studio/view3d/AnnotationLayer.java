package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;

/// Pins anchored to spatial annotations. Nonspatial notes remain the list's concern.
///
/// Meshes are built off the event thread. Each vertex holds a cell anchor and a screen-pixel
/// offset, so pins remain legible without rebuilding their meshes as the camera moves.
public final class AnnotationLayer implements AutoCloseable {
  private static final int QUADS_PER_PIN = 2;
  private final LayerBuild build;
  private final Runnable changed;
  private final int height = StudioTheme.px("annotation-pin-height");
  private final int radius = StudioTheme.px("annotation-pin-radius");
  private final int stroke = StudioTheme.px("stroke-selection");
  private volatile List<Annotation> notes = List.of();
  private volatile boolean visible = true;
  private volatile boolean throughTerrain = true;

  public AnnotationLayer(Runnable changed) {
    this.changed = changed;
    build = new LayerBuild("studio-annotation-layer", changed);
  }

  public void show(List<Annotation> next) {
    var held = List.copyOf(next);
    notes = held;
    build.replace(() -> meshes(held));
  }

  public void setVisible(boolean show) {
    visible = show;
    changed.run();
  }

  public boolean isVisible() {
    return visible;
  }

  public void setThroughTerrain(boolean through) {
    throughTerrain = through;
    changed.run();
  }

  public boolean isThroughTerrain() {
    return throughTerrain;
  }

  public List<TileMesh> meshes() {
    return visible ? build.meshes() : List.of();
  }

  public List<Annotation> notes() {
    return notes;
  }

  public int count() {
    return (int) notes.stream().filter(Annotation::isSpatial).count();
  }

  private record Tile(int x, int y, int z) {}

  private List<TileMesh> meshes(List<Annotation> held) {
    var tiles = new LinkedHashMap<Tile, List<Annotation>>();
    for (var note : held) {
      var anchor = note.anchor();
      if (anchor.isEmpty()) continue;
      var at = anchor.get();
      var tile =
          new Tile(
              Math.floorDiv(at.x(), TilePlan.TILE_BLOCKS),
              Math.floorDiv(at.y(), TilePlan.TILE_BLOCKS),
              Math.floorDiv(at.z(), TilePlan.TILE_BLOCKS));
      tiles.computeIfAbsent(tile, key -> new ArrayList<>()).add(note);
    }
    var result = new ArrayList<TileMesh>(tiles.size());
    // The outline and fill share a world anchor; only their screen-space offsets differ.
    for (var entry : tiles.entrySet()) {
      var tile = entry.getKey();
      int ox = tile.x() * TilePlan.TILE_BLOCKS;
      int oy = tile.y() * TilePlan.TILE_BLOCKS;
      int oz = tile.z() * TilePlan.TILE_BLOCKS;
      var vertices =
          ByteBuffer.allocateDirect(
                  entry.getValue().size() * QUADS_PER_PIN * VertexLayout.BYTES_PER_QUAD)
              .order(ByteOrder.LITTLE_ENDIAN);
      int maxY = oy;
      for (var note : entry.getValue()) {
        var at = note.anchor().orElseThrow();
        int yOffset = note.box().isPresent() ? VertexLayout.UNITS : VertexLayout.UNITS / 2;
        int y = (at.y() - oy) * VertexLayout.UNITS + yOffset;
        int x = (at.x() - ox) * VertexLayout.UNITS + VertexLayout.UNITS / 2;
        int z = (at.z() - oz) * VertexLayout.UNITS + VertexLayout.UNITS / 2;
        int swatch =
            note.status() == Annotation.Status.DONE
                ? MarkStyle.ANNOTATION_DONE
                : MarkStyle.ANNOTATION;
        pin(vertices, MarkStyle.ANNOTATION_OUTLINE, x, y, z, 0, radius, height);
        pin(vertices, swatch, x, y, z, stroke * 2, radius - stroke, height - stroke);
        maxY = Math.max(maxY, (int) Math.min(Integer.MAX_VALUE, (long) at.y() + 1));
      }
      vertices.flip();
      int quads = entry.getValue().size() * QUADS_PER_PIN;
      result.add(
          new TileMesh(
              "annotation:" + tile.x() + ":" + tile.y() + ":" + tile.z(),
              0,
              vertices,
              quads,
              new Bounds(ox, oz, oy, maxY)));
    }
    return List.copyOf(result);
  }

  private void pin(
      ByteBuffer out, int swatch, int x, int y, int z, int tip, int halfWidth, int top) {
    int middle = height * 2 / 3;
    vertex(out, swatch, x, y, z, 0, tip);
    vertex(out, swatch, x, y, z, -halfWidth, middle);
    vertex(out, swatch, x, y, z, 0, top);
    vertex(out, swatch, x, y, z, halfWidth, middle);
  }

  private static void vertex(
      ByteBuffer out, int swatch, int x, int y, int z, int pixelX, int pixelY) {
    int flags =
        VertexLayout.flags(
            VertexLayout.FLAG_UNTEXTURED | VertexLayout.FLAG_TINTED, HighlightMesh.LAYER, 255);
    // Annotation UVs encode signed pixel offsets, not atlas positions.
    out.putShort((short) x)
        .putShort((short) y)
        .putShort((short) z)
        .putShort((short) (pixelX + 32768))
        .putShort((short) (pixelY + 32768))
        .putShort((short) flags)
        .put((byte) swatch)
        .put((byte) 255)
        .put((byte) 0)
        .put((byte) 255);
  }

  @Override
  public void close() {
    notes = List.of();
    build.close();
  }
}
