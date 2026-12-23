package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Optional;
import java.util.function.DoublePredicate;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Bounds;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.TextureAtlas;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;

/// The pointer in a recorded scene, where the design is drawn tiles like the world and not cells
/// held by the engine.
class RecordedPointerTest {
  // Straight down on the ground's surface at y 40, over a face of the design at y 30.
  private static final Ray DOWN = new Ray(new double[] {4.5, 100, 4.5}, new double[] {0, -1, 0});
  private static final Optional<View3dPane.Pointed> GROUND =
      Optional.of(new View3dPane.Pointed(new Point(4, 39, 4), null));
  private static final Optional<View3dPane.Pointed> DESIGN =
      Optional.of(new View3dPane.Pointed(new Point(4, 29, 4), "tunnel"));
  // The design's cell read through the ground, which the camera still goes by.
  private static final Optional<View3dPane.Pointed> THROUGH =
      DESIGN.map(cell -> cell.shownThrough(GROUND));

  @Test
  void aFaceOfTheDesignIsReadThroughDimmedGroundAndHiddenByWholeGround() {
    assertEquals(THROUGH, read(List.of(face(40)), distance -> true), "behind dimmed ground");
    assertEquals(GROUND, read(List.of(face(40)), distance -> false), "behind whole ground");
    assertEquals(
        GROUND,
        read(List.of(face(40), face(35)), distance -> distance < 62),
        "behind dimmed ground with whole ground under it");
  }

  @Test
  void theSceneIsReadWithTheDimmingThePreviewShows() throws Exception {
    var scene =
        new SceneSource() {
          @Override
          public TextureAtlas atlas() {
            return null;
          }

          @Override
          public void onChange(Runnable listener) {}

          @Override
          public List<TileMesh> meshes() {
            return List.of(face(40));
          }

          @Override
          public List<TileMesh> designMeshes() {
            return List.of(face(30));
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var preview = new View3dPane(new TestScene(), text -> {});
      try {
        Function<Point, Optional<String>> owner = cell -> Optional.of("tunnel");
        var whole = WorkspaceView.recordedPointer(DOWN, preview, scene, owner);
        assertEquals(GROUND, whole.find(() -> false), "see-through off");
        preview.moveTo(new Camera(4, 40, 4, 0, 1, 60));
        preview.setSeeThrough(true);
        var seen = WorkspaceView.recordedPointer(DOWN, preview, scene, owner);
        assertEquals(THROUGH, seen.find(() -> false), "see-through on");
      } finally {
        preview.close();
      }
    });
  }

  private static Optional<View3dPane.Pointed> read(List<TileMesh> world, DoublePredicate dimmed) {
    return WorkspaceView.recordedPick(
            DOWN, null, world, List.of(face(30)), dimmed, cell -> Optional.of("tunnel"))
        .find(() -> false);
  }

  private static TileMesh face(int y) {
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{0, 0}, {0, 8}, {8, 8}, {8, 0}};
    for (var corner : corners) {
      vertices
          .putShort((short) (corner[0] * 64))
          .putShort((short) (y * 64))
          .putShort((short) (corner[1] * 64));
      vertices.putInt(0).putShort((short) 0).putInt(-1);
    }
    vertices.flip();
    return new TileMesh("face" + y, 0, vertices, 1, new Bounds(0, 0, y, y));
  }
}
