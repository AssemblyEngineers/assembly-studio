package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.RepaintManager;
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
  void oneBuildRunsAtATimeAndOnlyTheNewestWaits() throws Exception {
    var builds = new ArrayList<Runnable>();
    var shown = new ArrayList<Integer>();
    var painted =
        new ArrayDeque<>(
            List.of(bay("minecraft:stone", 2, 1, null), bay("minecraft:stone", 3, 1, null)));
    var made = new AtomicReference<KitPreviewCanvas>();
    onEdt(() -> {
      made.set(
          new KitPreviewCanvas(
              new KitPreviewFixtures.Scene(null),
              builds::add,
              Runnable::run,
              () -> {
                var canvas = made.get();
                shown.add(quads(canvas));
                // Painting on while the first build still runs.
                while (!painted.isEmpty()) canvas.show(painted.poll());
                assertEquals(1, builds.size(), "one build runs");
              },
              cause -> {}));
      var canvas = made.get();
      canvas.show(bay("minecraft:stone", 1, 1, null));
      builds.get(0).run();
      // Cubes in a row: the two ends and four sides each.
      assertEquals(List.of(6, 14), shown, "the bay painted over while it waited is not built");
      canvas.show(bay("minecraft:stone", 4, 1, null));
      canvas.show(bay("minecraft:stone", 5, 1, null));
      assertEquals(2, builds.size(), "nothing runs, so a build is started, and only one");
      canvas.close();
      builds.get(1).run();
      assertEquals(2, shown.size(), "a closed preview builds nothing");
    });
  }

  @Test
  void theBayIsDrawnAlongThePathWithItsRowsDownAndItsColumnsToTheRight() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    var cell = new KitPreviewCanvas.Cell(2, 0, "minecraft:stone", Map.of(), PAINT);
    onEdt(() -> {
      // The top right cell of a section 3 wide and 2 high, in a bay of 4.
      canvas.show(new KitPreviewCanvas.Bay(3, 2, 4, List.of(cell), null));
      assertArrayEquals(new int[] {0, 4, 1, 2, 2, 3}, box(canvas));
      canvas.close();
    });
  }

  @Test
  void airIsDrawnAsNothingAndALiquidAsItsPaintColor() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      for (var air : List.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air")) {
        canvas.show(bay(air, 2, 1, null));
        assertEquals(0, quads(canvas), air);
        assertEquals(List.of(), canvas.plain(), air);
      }
      canvas.show(bay("minecraft:water", 1, 1, null));
      assertEquals(6, quads(canvas));
      assertEquals(List.of("minecraft:water"), canvas.plain());
      canvas.close();
    });
  }

  @Test
  void aPropertyTheKitWritesStaysOverTheBlockListsDefault() {
    var list = BlockList.read(KitPreviewFixtures.blockList(temporary), null);
    var complete = list.complete(WALL, Map.of("up", "false"));
    assertEquals("false", complete.get("up"));
    assertEquals("none", complete.get("north"));
  }

  @Test
  void aFinishedBuildAsksForAPaint() throws Exception {
    var events = new ArrayList<Runnable>();
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, events::add);
    var asked = new AtomicInteger();
    onEdt(() -> {
      var before = RepaintManager.currentManager(canvas);
      RepaintManager.setCurrentManager(
          new RepaintManager() {
            @Override
            public void addDirtyRegion(JComponent component, int x, int y, int w, int h) {
              if (component == canvas) asked.incrementAndGet();
            }
          });
      try {
        canvas.show(bay("minecraft:stone", 1, 1, null));
        asked.set(0);
        events.forEach(Runnable::run);
        assertTrue(asked.get() > 0);
      } finally {
        RepaintManager.setCurrentManager(before);
        canvas.close();
      }
    });
  }

  @Test
  void aBuildThatFailsEndsThePreviewAndSaysWhy() throws Exception {
    var scene = new KitPreviewFixtures.Scene(null);
    var cause = new AtomicReference<Throwable>();
    var made = new AtomicReference<KitPreviewCanvas>();
    onEdt(() -> {
      made.set(new KitPreviewCanvas(scene, Runnable::run, Runnable::run, () -> {}, cause::set));
      // A cell with no block is no cell, so the build fails on it.
      var cell = new KitPreviewCanvas.Cell(0, 0, null, Map.of(), PAINT);
      made.get().show(new KitPreviewCanvas.Bay(1, 1, 1, List.of(cell), null));
      assertNotNull(cause.get());
      assertEquals(0, scene.listening());
    });
  }

  @Test
  void aDragTurnsTheView() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.setSize(200, 200);
      var start = canvas.view();
      int held = InputEvent.BUTTON1_DOWN_MASK;
      canvas.dispatchEvent(
          new MouseEvent(
              canvas, MouseEvent.MOUSE_PRESSED, 0, held, 50, 50, 1, false, MouseEvent.BUTTON1));
      canvas.dispatchEvent(
          new MouseEvent(
              canvas, MouseEvent.MOUSE_DRAGGED, 1, held, 90, 70, 0, false, MouseEvent.NOBUTTON));
      assertNotEquals(start.yaw(), canvas.view().yaw());
      assertNotEquals(start.pitch(), canvas.view().pitch());
      canvas.close();
    });
  }

  @Test
  void theFrameAskedForHasThePixelsOfTheScreenThePreviewIsOn() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    var doubled = new DoubledScreen();
    onEdt(() -> {
      // What a container says its screen is becomes the screen of what is added to it.
      var on =
          new JPanel() {
            @Override
            public GraphicsConfiguration getGraphicsConfiguration() {
              return doubled;
            }
          };
      on.add(canvas);
      canvas.setSize(100, 80);
      var params = canvas.params();
      assertEquals(200, params.width());
      assertEquals(160, params.height());
      assertEquals(2f, params.scale());
      canvas.close();
    });
  }

  @Test
  void anErrorInABuildEndsThePreviewWithItsMessage() throws Exception {
    var scene = new KitPreviewFixtures.Scene(null);
    var cause = new AtomicReference<Throwable>();
    // Not an OutOfMemoryError, which JUnit passes on rather than report against a test.
    var spent = new StackOverflowError("no stack left");
    var properties =
        new AbstractMap<String, String>() {
          @Override
          public Set<Map.Entry<String, String>> entrySet() {
            throw spent;
          }
        };
    onEdt(() -> {
      var canvas = new KitPreviewCanvas(scene, Runnable::run, Runnable::run, () -> {}, cause::set);
      var cell = new KitPreviewCanvas.Cell(0, 0, "minecraft:stone", properties, PAINT);
      canvas.show(new KitPreviewCanvas.Bay(1, 1, 1, List.of(cell), null));
      assertSame(spent, cause.get());
      assertEquals("no stack left", cause.get().getMessage());
      assertEquals(0, scene.listening());
    });
  }

  @Test
  void theRendererDrawsEachNewBuild() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    var red = new KitPreviewCanvas.Cell(0, 0, "mod:missing", Map.of(), PAINT);
    var green = new KitPreviewCanvas.Cell(0, 0, "mod:missing", Map.of(), 0x20D040);
    onEdt(() -> {
      canvas.setSize(200, 200);
      canvas.show(new KitPreviewCanvas.Bay(1, 1, 2, List.of(red), null));
      paintOnce(canvas);
    });
    var first = new Color(awaitFrame(canvas));
    assertTrue(first.getRed() > first.getGreen(), first.toString());
    // The same size of bay, so the view asks for nothing new by itself.
    onEdt(() -> canvas.show(new KitPreviewCanvas.Bay(1, 1, 2, List.of(green), null)));
    await(() -> {
      var seen = new Color(middle(canvas));
      return seen.getGreen() > 2 * seen.getRed();
    });
    onEdt(canvas::close);
  }

  @Test
  void aPreviewLongOffScreenLetsItsRendererGoUntilItIsPaintedAgain() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 2, 2, null));
      canvas.setSize(120, 120);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    onEdt(() -> {
      canvas.keepHiddenForTest(50);
      hide(canvas);
    });
    await(() -> !renderer.isAlive());
    onEdt(() -> assertNull(canvas.rendererForTest()));
    onEdt(() -> paintOnce(canvas));
    awaitFrame(canvas);
    assertNotEquals(renderer, canvas.rendererForTest());
    onEdt(canvas::close);
  }

  @Test
  void aPreviewShownAgainSoonKeepsItsRenderer() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 2, 2, null));
      canvas.setSize(120, 120);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    // Hidden and painted in one turn of the event thread, so the time it is kept for, however
    // short, can't pass in between.
    onEdt(() -> {
      canvas.keepHiddenForTest(200);
      hide(canvas);
      paintOnce(canvas);
    });
    Thread.sleep(600);
    onEdt(() -> assertSame(renderer, canvas.rendererForTest()));
    assertTrue(renderer.isAlive());
    onEdt(canvas::close);
  }

  @Test
  void aHiddenPreviewKeepsItsRendererAndDrawsNothingUntilItIsPainted() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    var red = new KitPreviewCanvas.Cell(0, 0, "mod:missing", Map.of(), PAINT);
    var green = new KitPreviewCanvas.Cell(0, 0, "mod:missing", Map.of(), 0x20D040);
    onEdt(() -> {
      canvas.setSize(120, 120);
      canvas.show(new KitPreviewCanvas.Bay(1, 1, 2, List.of(red), null));
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    assertTrue(renderer.awaitRest(30_000));
    long turns = renderer.turns();
    onEdt(() -> {
      hide(canvas);
      canvas.show(new KitPreviewCanvas.Bay(1, 1, 2, List.of(green), null));
    });
    assertTrue(renderer.awaitRest(30_000));
    assertEquals(turns, renderer.turns(), "a build shown while hidden is not drawn");
    await(() -> {
      var seen = new Color(middle(canvas));
      return seen.getGreen() > 2 * seen.getRed();
    });
    onEdt(() -> assertSame(renderer, canvas.rendererForTest()));
    onEdt(canvas::close);
  }

  // A world loaded again, or an engine started again, reads the same archive anew while the
  // renderer of a hidden preview still holds the textures it read before.
  @Test
  void aWorldLoadedAgainWhileHiddenIsDrawnWithItsOwnTextures() throws Exception {
    var archive = KitPreviewFixtures.archive(temporary);
    var scene = new KitPreviewFixtures.Scene(archive);
    var cells =
        List.of(
            new KitPreviewCanvas.Cell(0, 0, "minecraft:smooth_stone", Map.of(), PAINT),
            new KitPreviewCanvas.Cell(1, 0, "minecraft:stone_bricks", Map.of(), PAINT));
    var both = new KitPreviewCanvas.Bay(2, 1, 2, cells, null);
    var canvas = canvas(scene, Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.setSize(200, 200);
      canvas.show(both);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    var before = canvas.atlas();
    // Another reader, for which something else asked for the textures in the other order.
    var again = KitPreviewFixtures.reader(archive);
    again.slots(List.of("minecraft:block/stone_bricks", "minecraft:block/smooth_stone"));
    onEdt(() -> {
      hide(canvas);
      scene.textures(again);
    });
    // The preview builds again on a later turn of the event thread.
    onEdt(() -> {});
    var after = canvas.atlas();
    assertEquals(before.width(), after.width());
    assertNotEquals(before.rgba(), after.rgba(), "the textures are in other places");
    int[] shown = picture(canvas);
    onEdt(() -> assertSame(renderer, canvas.rendererForTest()));

    var fresh = canvas(scene, Runnable::run, Runnable::run);
    onEdt(() -> {
      fresh.setSize(200, 200);
      fresh.show(both);
    });
    int[] expected = picture(fresh);
    // The software renderer now and then rounds one color the other way, in either preview.
    // Textures from the wrong places differ in every draw.
    for (int i = 0;
        i < View3dPaneTest.DRAWS_BEFORE_COMPARING && !Arrays.equals(expected, shown);
        i++) {
      shown = drawnAgain(canvas);
      expected = drawnAgain(fresh);
    }
    assertArrayEquals(expected, shown, "as a new preview of the same world draws it");
    onEdt(() -> {
      canvas.close();
      fresh.close();
    });
  }

  @Test
  void aPreviewPaintedAgainWithNothingNewDrawsNothing() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 2, 2, null));
      canvas.setSize(120, 120);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    assertTrue(renderer.awaitRest(30_000));
    long turns = renderer.turns();
    onEdt(() -> paintOnce(canvas));
    assertTrue(renderer.awaitRest(30_000));
    assertEquals(turns, renderer.turns());
    onEdt(canvas::close);
  }

  @Test
  void aHiddenPreviewKeepsItsRendererForTwoMinutes() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      assertEquals(Duration.ofMinutes(2).toMillis(), canvas.keptHiddenForTest());
      canvas.close();
    });
  }

  // Swing tells a hidden preview again each time something around it is shown or hidden.
  @Test
  void showingAndHidingAroundAHiddenPreviewDoesNotStartItsTimeAgain() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 2, 2, null));
      canvas.setSize(120, 120);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    onEdt(() -> {
      canvas.keepHiddenForTest(1500);
      hide(canvas);
    });
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (renderer.isAlive()) {
      assertTrue(System.nanoTime() < deadline, "not ended in 30 seconds");
      onEdt(() -> hide(canvas));
      Thread.sleep(100);
    }
    onEdt(canvas::close);
  }

  @Test
  void closingAHiddenPreviewEndsItsRenderer() throws Exception {
    var canvas = canvas(new KitPreviewFixtures.Scene(null), Runnable::run, Runnable::run);
    onEdt(() -> {
      canvas.show(bay("minecraft:stone", 2, 2, null));
      canvas.setSize(120, 120);
      paintOnce(canvas);
    });
    var renderer = canvas.rendererForTest();
    awaitFrame(canvas);
    onEdt(() -> {
      hide(canvas);
      canvas.close();
    });
    await(() -> !renderer.isAlive());
  }

  /// Tells the preview it left the screen, which a canvas in no window never does by itself.
  private static void hide(KitPreviewCanvas canvas) {
    canvas.dispatchEvent(
        new HierarchyEvent(
            canvas,
            HierarchyEvent.HIERARCHY_CHANGED,
            canvas,
            null,
            HierarchyEvent.SHOWING_CHANGED));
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
  void theBlocksTheBlockListDoesNotHaveAreTold() throws Exception {
    var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(temporary));
    var canvas = canvas(scene, Runnable::run, Runnable::run);
    var list = KitPreviewFixtures.blockList(temporary);
    var older = KitPreviewFixtures.blockListWithoutWall(temporary);
    onEdt(() -> {
      canvas.show(bay(WALL, 1, 1, older));
      assertEquals(List.of(WALL), canvas.unlisted());
      canvas.show(bay(WALL, 1, 1, list));
      assertEquals(List.of(), canvas.unlisted());
      canvas.show(bay("minecraft:air", 1, 1, older));
      assertEquals(List.of(), canvas.unlisted(), "air is nothing to draw");
      canvas.show(bay(WALL, 1, 1, null));
      assertEquals(List.of(), canvas.unlisted(), "no list");
      canvas.show(bay(WALL, 1, 1, temporary.resolve("gone.json")));
      assertEquals(List.of(), canvas.unlisted(), "a list that can't be read");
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
    var seen = new AtomicReference<Integer>();
    var background = canvas.getBackground().getRGB();
    await(() -> {
      seen.set(middle(canvas));
      return seen.get() != background;
    });
    return seen.get();
  }

  /// Every pixel of the preview once it has drawn all it was told of.
  private static int[] picture(KitPreviewCanvas canvas) throws Exception {
    var settled = new AtomicBoolean();
    await(() -> {
      try {
        onEdt(() -> settled.set(KitPreviewFixtures.settled(canvas)));
      } catch (Exception failure) {
        throw new IllegalStateException(failure);
      }
      return settled.get();
    });
    var pixels = new AtomicReference<int[]>();
    // A turn after the frame arrived, so the preview has taken it.
    onEdt(() -> {
      var image =
          new BufferedImage(canvas.getWidth(), canvas.getHeight(), BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      canvas.paint(g);
      g.dispose();
      pixels.set(
          image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
    });
    return pixels.get();
  }

  /// The picture of a new draw, which a preview makes only when something about it changed.
  private static int[] drawnAgain(KitPreviewCanvas canvas) throws Exception {
    var size = canvas.getSize();
    onEdt(() -> canvas.setSize(size.width + 1, size.height));
    picture(canvas);
    onEdt(() -> canvas.setSize(size));
    return picture(canvas);
  }

  /// The middle pixel of the preview as it paints now.
  private static int middle(KitPreviewCanvas canvas) {
    var middle = new AtomicReference<Integer>();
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
    return middle.get();
  }

  /// The least and greatest x, y and z of the corners drawn, in blocks.
  private static int[] box(KitPreviewCanvas canvas) {
    var box = new int[] {99, -99, 99, -99, 99, -99};
    for (var mesh : canvas.designMeshes()) {
      var vertices = mesh.vertices();
      for (int vertex = 0; vertex < 4 * mesh.quadCount(); vertex++) {
        int at = vertices.position() + vertex * TileMesh.VERTEX_BYTES;
        var corner =
            new int[] {
              mesh.bounds().ox() + vertices.getShort(at) / 64,
              vertices.getShort(at + 2) / 64,
              mesh.bounds().oz() + vertices.getShort(at + 4) / 64
            };
        for (int axis = 0; axis < 3; axis++) {
          box[2 * axis] = Math.min(box[2 * axis], corner[axis]);
          box[2 * axis + 1] = Math.max(box[2 * axis + 1], corner[axis]);
        }
      }
    }
    return box;
  }

  private static void await(BooleanSupplier until) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!until.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "not in 30 seconds");
      Thread.sleep(5);
    }
  }

  /// A screen with two device pixels to each of the window's, which a test has no other way to get.
  private static final class DoubledScreen extends GraphicsConfiguration {
    private final GraphicsDevice device =
        new GraphicsDevice() {
          @Override
          public int getType() {
            return TYPE_RASTER_SCREEN;
          }

          @Override
          public String getIDstring() {
            return "doubled";
          }

          @Override
          public GraphicsConfiguration[] getConfigurations() {
            return new GraphicsConfiguration[] {DoubledScreen.this};
          }

          @Override
          public GraphicsConfiguration getDefaultConfiguration() {
            return DoubledScreen.this;
          }
        };

    @Override
    public GraphicsDevice getDevice() {
      return device;
    }

    @Override
    public ColorModel getColorModel() {
      return ColorModel.getRGBdefault();
    }

    @Override
    public ColorModel getColorModel(int transparency) {
      return ColorModel.getRGBdefault();
    }

    @Override
    public AffineTransform getDefaultTransform() {
      return AffineTransform.getScaleInstance(2, 2);
    }

    @Override
    public AffineTransform getNormalizingTransform() {
      return new AffineTransform();
    }

    @Override
    public Rectangle getBounds() {
      return new Rectangle(0, 0, 800, 600);
    }
  }
}
