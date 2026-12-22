package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;

/// A selection's declared box is filled only where the scene draws no cells in it.
class SelectionFillTest {
  // A slab 32 x 1 x 9 that straddles the tile edge at x 128, as a deck declared in a design.
  private static final Span DECK = new Span(new Point(112, 64, -40), new Point(143, 64, -32));

  @Test
  void aDeclaredBoxWithNoCellsDrawnIsFilled() {
    assertEquals(List.of(DECK), SelectionFill.boxesToFill(List.of(DECK), List.of()));
  }

  @Test
  void aDeclaredBoxWithCellsDrawnInItIsNotFilled() {
    // The design tile at x 64 to 127 holds cells at rows 60 to 70, which include the deck's row.
    var design = new Bounds(64, -64, 60, 71);
    assertEquals(List.of(), SelectionFill.boxesToFill(List.of(DECK), List.of(design)));
  }

  @Test
  void cellsInTheSameTileButOtherRowsLeaveTheBoxFilled() {
    // The tile's cells end below the deck: maxY is a height, so 64 means the top cell is at 63.
    var below = new Bounds(64, -64, 40, 64);
    assertEquals(List.of(DECK), SelectionFill.boxesToFill(List.of(DECK), List.of(below)));
  }

  @Test
  void noSelectionIsNeverFilled() {
    assertEquals(List.of(), SelectionFill.boxesToFill(List.of(), List.of()));
  }

  @Test
  void theSceneGetsTheFillOnlyWhileItDrawsNoCellsThere() {
    var scene = new Scene();
    var fill = new SelectionFill(scene);
    assertEquals(List.of(), fill.highlightMeshes(), "nothing is selected");

    assertTrue(fill.select(List.of(DECK)));
    assertFalse(fill.select(List.of(DECK)), "the same box again is no change");
    var filled = fill.highlightMeshes();
    assertEquals(2, filled.size(), "one part in each tile the deck lies in");

    scene.design = List.of(mesh(new Bounds(128, -64, 60, 71)));
    assertEquals(List.of(), fill.highlightMeshes(), "design cells are drawn in the box");

    scene.design = List.of();
    scene.highlight = List.of(mesh(new Bounds(64, -64, 64, 65)));
    assertEquals(
        scene.highlight, fill.highlightMeshes(), "the element's own cells are highlighted");

    scene.highlight = List.of();
    assertTrue(fill.select(List.of()));
    assertEquals(List.of(), fill.highlightMeshes(), "the selection was cleared");
  }

  @Test
  void theFillIsOneShellWithAStrongerTopThatFacesOut() {
    var meshes =
        HighlightMesh.fill(
            "fill",
            DECK,
            MarkStyle.SELECTION,
            SelectionFill.TOP_OPACITY,
            SelectionFill.SIDE_OPACITY);
    assertEquals(2, meshes.size());
    // Top, bottom, north and south in each part, and the box's own west or east end. The faces on
    // the tile edge at x 128 are inside the box and left out.
    assertEquals(5, meshes.get(0).quadCount());
    assertEquals(5, meshes.get(1).quadCount());
    var vertices = meshes.get(0).vertices();
    int top = VertexLayout.OFFSET_TINT;
    int bottom = VertexLayout.BYTES_PER_QUAD + VertexLayout.OFFSET_TINT;
    assertEquals(MarkStyle.SELECTION, vertices.get(top) & 0xff);
    assertEquals(SelectionFill.TOP_OPACITY, vertices.get(top + 1) & 0xff);
    assertEquals(HighlightMesh.FACE_UP, vertices.get(top + 3) & 0xff);
    assertEquals(SelectionFill.SIDE_OPACITY, vertices.get(bottom + 1) & 0xff);
    assertEquals(HighlightMesh.FACE_DOWN, vertices.get(bottom + 3) & 0xff);
    assertTrue(SelectionFill.TOP_OPACITY > SelectionFill.SIDE_OPACITY);
  }

  @Test
  void aBoxOverMostOfASiteIsNotFilled() {
    var site = new Span(new Point(0, 0, 0), new Point(64 * 20 - 1, 10, 64 * 20 - 1));
    assertEquals(List.of(), HighlightMesh.fill("fill", site, MarkStyle.SELECTION, 56, 41));
  }

  private static TileMesh mesh(Bounds bounds) {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    return new TileMesh("cells", 0, vertices, 1, bounds);
  }

  private static final class Scene implements SceneSource {
    List<TileMesh> design = List.of();
    List<TileMesh> highlight = List.of();

    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public List<TileMesh> designMeshes() {
      return design;
    }

    @Override
    public List<TileMesh> highlightMeshes() {
      return highlight;
    }

    @Override
    public void onChange(Runnable listener) {}
  }
}
