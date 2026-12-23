package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KitPreviewCanvasTest {
  private static final int PAINT = 0xD04020;
  private static final String WALL = "minecraft:stone_brick_wall";

  @TempDir Path temporary;

  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  /// A row of `width` cells of one block, `length` cells long.
  private static KitPreviewCanvas.Bay bay(String block, int width, int length, Path blockList) {
    var cells = new ArrayList<KitPreviewCanvas.Cell>();
    for (int column = 0; column < width; column++)
      cells.add(new KitPreviewCanvas.Cell(column, 0, block, Map.of(), PAINT));
    return new KitPreviewCanvas.Bay(width, 1, length, cells, blockList);
  }

  private static int quads(KitPreviewCanvas canvas) {
    return canvas.designMeshes().stream().mapToInt(TileMesh::quadCount).sum();
  }

  private static void onEdt(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }

  private KitPreviewCanvas canvas(SceneSource world, Executor builds, Executor events)
      throws Exception {
    var made = new AtomicReference<KitPreviewCanvas>();
    onEdt(() -> made.set(new KitPreviewCanvas(world, builds, events, () -> {}, cause -> {})));
    return made.get();
  }

  @Test
  void anOlderBuildThatArrivesLateDoesNotReplaceANewerOne() throws Exception {
    var events = new ArrayList<Runnable>();
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, events::add);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 1, 1, null));
      canvas.show(bay("minecraft:stone", 3, 1, null));
      assertEquals(2, events.size());
      events.get(1).run();
      int newer = quads(canvas);
      events.get(0).run();
      assertEquals(newer, quads(canvas));
      canvas.close();
    });
  }

  @Test
  void aBuildThatPaintingHasOvertakenIsNotStarted() throws Exception {
    var builds = new ArrayList<Runnable>();
    var events = new ArrayList<Runnable>();
    var canvas = canvas(new KitPreviewFixtures.Scene(null), builds::add, events::add);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 1, 1, null));
      canvas.show(bay("minecraft:stone", 3, 1, null));
      builds.get(0).run();
      assertTrue(events.isEmpty());
      builds.get(1).run();
      assertEquals(1, events.size());
      canvas.close();
    });
  }

  @Test
  void theSameBayIsNotBuiltTwiceAndNewTexturesBuildItAgain() throws Exception {
    var builds = new ArrayList<Runnable>();
    var scene = new KitPreviewFixtures.Scene(null);
    var canvas = canvas(scene, builds::add, Runnable::run);
    onEdt(() -> {
      canvas.show(bay(WALL, 1, 1, null));
      canvas.show(bay(WALL, 1, 1, null));
      assertEquals(1, builds.size());
      builds.get(0).run();
      assertFalse(canvas.textured());
      scene.textures(KitPreviewFixtures.archive(temporary));
    });
    onEdt(() -> {
      assertEquals(2, builds.size());
      builds.get(1).run();
      assertTrue(canvas.textured());
      canvas.close();
    });
  }

  @Test
  void aBlockWithNoAssetIsItsPaintColorAndIsNamed() throws Exception {
    var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(temporary));
    var canvas = canvas(scene, Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:smooth_stone", 1, 2, null));
      assertEquals(List.of(), canvas.plain());
      canvas.show(bay("mod:missing", 1, 2, null));
      assertEquals(List.of("mod:missing"), canvas.plain());
      // A cube of two cells: the ends, and two faces for each of the four long sides.
      assertEquals(10, quads(canvas));
      canvas.setSize(200, 200);
      paintOnce(canvas);
    });
    var shade = awaitFrame(canvas);
    var seen = new Color(shade);
    assertTrue(
        seen.getRed() > 2 * seen.getGreen() && seen.getRed() > 2 * seen.getBlue(),
        "the cube takes the paint color, not the engine's gray: " + Integer.toHexString(shade));
    onEdt(canvas::close);
  }

  @Test
  void theBlockListCompletesAWallTheKitWritesWithNoProperties() throws Exception {
    var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(temporary));
    var canvas = canvas(scene, Runnable::run, Runnable::run);
    var list = KitPreviewFixtures.blockList(temporary);
    onEdt(() -> {
      canvas.show(bay(WALL, 1, 1, null));
      assertEquals(List.of(WALL), canvas.plain(), "no part of a wall fits no properties");
      canvas.show(bay(WALL, 1, 1, list));
      assertEquals(List.of(), canvas.plain());
      canvas.close();
    });
  }

  @Test
  void closingReleasesTheRendererAndLetsGoOfTheScene() throws Exception {
    var scene = new KitPreviewFixtures.Scene(null);
    var canvas = canvas(scene, Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 2, 2, null));
      canvas.setSize(120, 120);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    assertNotNull(renderer);
    awaitFrame(canvas);
    onEdt(canvas::close);
    // The thread ends once it has released its GL objects and its context.
    await(() -> !renderer.isAlive());
    assertEquals(0, scene.listening());
    assertTrue(canvas.designMeshes().isEmpty());
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 1, 1, null));
      paintOnce(canvas);
      assertTrue(canvas.rendererForTest() == null, "a closed preview starts no renderer");
    });
  }

  @Test
  void eachOrbitActionHasAKeyOnTheFocusedPreviewAndTurnsItsOwnWay() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      var start = canvas.view();
      var turned = new ArrayList<Camera>();
      for (var id : KitPreviewCanvas.ORBIT_ACTIONS) {
        var key = Actions.get(id).keyStroke();
        assertEquals(id, canvas.getInputMap(JComponent.WHEN_FOCUSED).get(key), id);
        canvas.getActionMap().get(id).actionPerformed(new ActionEvent(canvas, 0, id));
        var after = canvas.view();
        turned.add(after);
        assertNotEquals(start, after, id);
        // The opposite action is the next one or the one before.
        var opposite = KitPreviewCanvas.ORBIT_ACTIONS.get(turned.size() - 1 ^ 1);
        canvas.orbit(opposite);
        assertEquals(start.yaw(), canvas.view().yaw(), 1e-9, opposite);
        assertEquals(start.pitch(), canvas.view().pitch(), 1e-9, opposite);
      }
      assertEquals(4, turned.stream().distinct().count());
      canvas.close();
    });
  }

  private static void paintOnce(KitPreviewCanvas canvas) {
    var image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    canvas.paint(g);
    g.dispose();
  }

  /// The middle pixel of the first frame the preview paints that shows a block there.
  private static int awaitFrame(KitPreviewCanvas canvas) throws Exception {
    var middle = new AtomicReference<Integer>();
    var background = canvas.getBackground().getRGB();
    await(() -> {
      try {
        onEdt(() -> {
          var image =
              new BufferedImage(canvas.getWidth(), canvas.getHeight(), BufferedImage.TYPE_INT_RGB);
          var g = image.createGraphics();
          canvas.paint(g);
          g.dispose();
          middle.set(image.getRGB(image.getWidth() / 2, image.getHeight() / 2));
        });
      } catch (Exception failure) {
        throw new IllegalStateException(failure);
      }
      return middle.get() != background;
    });
    return middle.get();
  }

  private static void await(BooleanSupplier until) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!until.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "not in 30 seconds");
      Thread.sleep(5);
    }
  }
}
