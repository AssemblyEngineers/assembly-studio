package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_VIEWPORT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;
import static org.lwjgl.opengl.GL11C.glFinish;
import static org.lwjgl.opengl.GL11C.glGetIntegerv;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// Where see-through to an element dims the world, drawn offscreen through real perspective
/// cameras.
///
/// The world is flat red quads and the element a green run 200 blocks long, so a pixel says which
/// was drawn: red for terrain left opaque, green for the element seen through dimmed terrain, and a
/// red thinned over the blue canvas for dimmed terrain with no cell behind it.
@EnabledOnOs(OS.MAC)
class GlSceneSeeThroughTest {
  private static final int SIZE = 512;
  private static final int CANVAS = 0x0000FF;
  private static final int RED = 0xFF0000;
  private static final int GREEN = 0x00FF00;
  private static final int YELLOW = 0xFFFF00;
  // The dimmed red at see-through's opacity of 0.3 over the canvas.
  private static final int DIMMED = 0x4C00B3;
  private static final int ROUNDING = 6;

  private static final int GROUND = 40;
  // Cells 4 to 203 along x, 10 to 13 up and 30 to 33 along z.
  private static final Box RUN = new Box(4, 10, 30, 203, 13, 33);
  private static final List<Box> ELEMENT = List.of(RUN);

  private static final Camera SIDE = new Camera(104, 12, 32, 0, Math.toRadians(35), 200);
  private static final Camera ABOVE = new Camera(104, 12, 32, 0, Math.toRadians(89), 210);

  // Logical pixels per framebuffer pixel as the renderer is told them. At 0 the element's edge is
  // hard, so a pixel near it has one of two colors.
  private float softened;
  private GlContext context;
  private GlScene scene;
  private FrameBuffer surface;

  @BeforeEach
  void open() {
    context = GlContext.create();
    assertNotNull(context.description());
    scene = new GlScene();
    surface = new FrameBuffer();
    surface.resize(SIZE, SIZE);
    surface.bind();
    scene.warmUp();
  }

  @AfterEach
  void close() {
    surface.release();
    scene.release();
    context.close();
  }

  @Test
  void aDeepLongRunShowsEndToEndFromTheSideAndFromAbove() {
    upload(ground(), cells(RUN));
    for (var camera : List.of(SIDE, ABOVE)) {
      var off = draw(camera, List.of(), null);
      var on = draw(camera, ELEMENT, null);
      for (int x = 6; x <= 202; x += 14) {
        double[] top = {x, 14, 32};
        assertColor(RED, off, camera, top, "the ground hides the run at x " + x);
        assertColor(GREEN, on, camera, top, "the run shows at x " + x);
      }
    }
  }

  /// Both features give the shader a texture, and a unit they shared would draw nothing at all.
  @Test
  void aPlansOwnBlocksShowThroughTheGroundOverThem() {
    var none = List.<TileMesh>of();
    var hidden = HiddenCells.of(List.of(HiddenCellsTest.run(4, 10, 30, 200)));
    var plan = new SceneComparison(true, none, none, cells(RUN), none, hidden);
    for (int turn = 0; turn < 8; turn++)
      if (!scene.sync(null, ground(), none, none, none, none, none, false, plan)) break;
    scene.compareAs(ComparisonLook.AFTER, SIZE, SIZE);
    double[] top = {104, 14, 32};
    assertColor(RED, draw(SIDE, List.of(), null), SIDE, top, "the ground hides the plan's blocks");
    assertColor(GREEN, draw(SIDE, ELEMENT, null), SIDE, top, "the plan's blocks show");
  }

  @Test
  void terrainBesideTheElementOnScreenStaysOpaque() {
    upload(ground(), cells(RUN));
    var on = draw(ABOVE, ELEMENT, null);
    for (int x = 20; x <= 180; x += 40) {
      assertColor(RED, on, ABOVE, new double[] {x, GROUND, 8}, "well north of the run at " + x);
      assertColor(RED, on, ABOVE, new double[] {x, GROUND, 58}, "well south of the run at " + x);
      // Directly over the margin the cells are grown by, with no cell under it.
      assertColor(DIMMED, on, ABOVE, new double[] {x, GROUND, 28}, "over the margin at " + x);
    }
  }

  @Test
  void terrainBehindTheElementStaysOpaque() {
    // A wall beyond the far side of the grown cells, and nothing in front of them.
    upload(List.of(wall(0, 45, 0xFF, 0xFF, 0x00)), List.of());
    var camera = new Camera(32, 12, 32, 0, 0, 40);
    var on = draw(camera, ELEMENT, null);
    assertColor(YELLOW, on, camera, new double[] {32, 12, 45}, "behind the element");
  }

  @Test
  void terrainBetweenTheEyeAndTheElementIsDimmedHoweverFarFromIt() {
    // A wall far short of the element, where no shape around the element in the world would reach.
    upload(List.of(wall(0, -40, 0xFF, 0x00, 0x00)), cells(RUN));
    var camera = new Camera(32, 12, 32, 0, 0, 100);
    var on = draw(camera, ELEMENT, null);
    assertColor(GREEN, on, camera, new double[] {32, 12, 30}, "the element through the far wall");
    assertColor(RED, on, camera, new double[] {32, 24, -40}, "the wall above the element");
  }

  @Test
  void theCameraInsideTheGrownCellsSeesThroughWhatIsStillBetween() {
    var inside = new Camera(32, 12, 30, 0, 0, 2);
    // The eye is at z 28, inside the margin; the wall at z 29 stands between it and the cells.
    upload(List.of(wall(0, 29, 0xFF, 0x00, 0x00)), cells(RUN));
    assertColor(RED, draw(inside, List.of(), null), inside, new double[] {32, 12, 30}, "off");
    for (int i = 0; i < View3dPaneTest.DRAWS_BEFORE_COMPARING; i++) draw(inside, ELEMENT, null);
    assertColor(GREEN, draw(inside, ELEMENT, null), inside, new double[] {32, 12, 30}, "on");
  }

  @Test
  void anElementOfSeparateRunsDimsOnlyInFrontOfEachOfThem() {
    var west = new Box(10, 10, 30, 30, 13, 33);
    var east = new Box(100, 10, 30, 130, 13, 33);
    upload(ground(), cells(west, east));
    var on = draw(ABOVE, List.of(west, east), null);
    assertColor(GREEN, on, ABOVE, new double[] {20, 14, 32}, "the western run");
    assertColor(GREEN, on, ABOVE, new double[] {115, 14, 32}, "the eastern run");
    assertColor(RED, on, ABOVE, new double[] {65, GROUND, 32}, "between the runs");
  }

  @Test
  void aCutRegionStillRemovesWhatItRemoves() {
    upload(ground(), cells(RUN));
    var cut = CutRegion.section(CutRegion.Face.MIN_X, 104);
    var on = draw(ABOVE, ELEMENT, cut);
    assertColor(GREEN, on, ABOVE, new double[] {60, 14, 32}, "kept, seen through the ground");
    assertColor(DIMMED, on, ABOVE, new double[] {60, GROUND, 28}, "kept and dimmed");
    // The tile from 64 to 128 straddles the cut, so it is drawn and cut fragment by fragment.
    assertColor(CANVAS, on, ABOVE, new double[] {120, 14, 32}, "the element is cut in the tile");
    assertColor(CANVAS, on, ABOVE, new double[] {120, GROUND, 8}, "the ground is cut in the tile");
    assertColor(CANVAS, on, ABOVE, new double[] {160, 14, 32}, "the element is cut");
    assertColor(CANVAS, on, ABOVE, new double[] {160, GROUND, 8}, "the ground is cut");
  }

  @Test
  void waterOverTheElementFadesWithTheGroundAndStaysWholeBesideIt() {
    var world = new ArrayList<>(ground());
    world.addAll(water());
    upload(world, cells(RUN));
    var off = draw(ABOVE, List.of(), null);
    var on = draw(ABOVE, ELEMENT, null);
    double[] beside = {60, GROUND + 4, 8};
    assertEquals(rgb(off, ABOVE, beside), rgb(on, ABOVE, beside), "water beside the element");
    // 0.63 of white water fades to 0.19 of it, over the element's green.
    assertColor(0x30FF30, on, ABOVE, new double[] {40, 14, 32}, "water over the element");
  }

  @Test
  void farTerrainDrawnAsSkinsIsDimmedAsTiles() {
    var skins =
        ground().stream()
            .map(mesh ->
                new TileMesh(
                    mesh.key(), TilePlan.SKIN, mesh.vertices(), mesh.quadCount(), mesh.bounds()))
            .toList();
    upload(skins, cells(RUN));
    var on = draw(ABOVE, ELEMENT, null);
    assertColor(GREEN, on, ABOVE, new double[] {104, 14, 32}, "seen through a skin");
    assertColor(RED, on, ABOVE, new double[] {104, GROUND, 8}, "a skin beside the element");
  }

  @Test
  void theDimmingFadesInFromTheElementsEdgeAndNeverReachesBesideIt() {
    upload(ground(), cells(RUN));
    softened = 1;
    var on = draw(ABOVE, ELEMENT, null);
    // Seen from above, the grown cells end just short of z 27 on the ground and the cells
    // themselves begin near z 29. Outside is opaque and the margin between fades in.
    assertColor(RED, on, ABOVE, new double[] {60, GROUND, 24}, "beside the element");
    int edge = rgb(on, ABOVE, new double[] {60, GROUND, 27.5});
    assertTrue((edge >> 16) > 0x60 && (edge >> 16) < 0xF0, Integer.toHexString(edge));
    // The run is only a few pixels wide here, so the fade stays within the margin and has all but
    // finished before the cells.
    int near = rgb(on, ABOVE, new double[] {60, GROUND, 28.5});
    assertTrue((near >> 16) < 0x70, Integer.toHexString(near));
    softened = 0;
    assertColor(
        DIMMED, draw(ABOVE, ELEMENT, null), ABOVE, new double[] {60, GROUND, 27.5}, "unsoftened");
  }

  @Test
  void seeThroughThatIsOffMakesNoPassForTheFarSide() {
    upload(ground(), cells(RUN));
    draw(SIDE, List.of(), null);
    assertFalse(scene.hasFarDepth(), "off");
    draw(SIDE, ELEMENT, null);
    assertTrue(scene.hasFarDepth(), "on");
  }

  @Test
  void theDepthFollowsTheViewportAsItGrows() {
    upload(ground(), cells(RUN));
    surface.resize(SIZE / 2, SIZE / 2);
    var small = draw(ABOVE, ELEMENT, null);
    assertColor(GREEN, small, ABOVE, new double[] {180, 14, 32}, "at half the size");
    assertColor(RED, small, ABOVE, new double[] {180, GROUND, 8}, "beside, at half the size");
    surface.resize(SIZE, SIZE);
    var large = draw(ABOVE, ELEMENT, null);
    assertColor(GREEN, large, ABOVE, new double[] {180, 14, 32}, "at twice that");
    assertColor(RED, large, ABOVE, new double[] {180, GROUND, 8}, "beside, at twice that");
    // South of the run is the upper half, which a texture left at the first size does not reach.
    assertColor(RED, large, ABOVE, new double[] {180, GROUND, 58}, "south, at twice that");
  }

  @Test
  void theRulePickingUsesIsTheOneTheShaderDraws() {
    var world = ground();
    var design = cells(RUN);
    upload(world, design);
    var element = new GlScene.SeeThrough(0, 0, 0, 0, ELEMENT);
    // A sphere on the ground that both cameras look through at the run: straight over it from
    // above, and north of it from the side.
    var nearby = new GlScene.SeeThrough(104, GROUND, 14, 24);
    for (var see : List.of(element, nearby))
      for (var camera : List.of(SIDE, ABOVE)) assertPickingAgrees(camera, see, world, design);
  }

  // What picking says a pixel of the frame shows.
  private enum Seen {
    NOTHING,
    DESIGN,
    DIMMED_GROUND,
    WHOLE_GROUND
  }

  private void assertPickingAgrees(
      Camera camera, GlScene.SeeThrough see, List<TileMesh> world, List<TileMesh> design) {
    var image = draw(camera, see, null);
    var found = EnumSet.noneOf(Seen.class);
    int size = image.getWidth();
    for (int y = 3; y < size - 3; y += 5)
      for (int x = 3; x < size - 3; x += 5) {
        var seen = seen(camera, size, x, y, see, world, design);
        // A pixel on an edge is blended from both sides of it.
        if (seen != seen(camera, size, x - 1, y - 1, see, world, design)
            || seen != seen(camera, size, x + 1, y + 1, see, world, design)
            || seen != seen(camera, size, x - 1, y + 1, see, world, design)
            || seen != seen(camera, size, x + 1, y - 1, see, world, design)) continue;
        found.add(seen);
        int rgb = image.getRGB(x, y) & 0xFFFFFF;
        int green = (rgb >> 8) & 0xFF;
        String at = seen + " at " + x + ", " + y + " is " + Integer.toHexString(rgb);
        switch (seen) {
          case NOTHING -> assertTrue(near(CANVAS, rgb), at);
          case DESIGN -> assertTrue(near(GREEN, rgb), at);
          case WHOLE_GROUND -> assertTrue(near(RED, rgb), at);
          // The sphere's dimming rises to opaque at its rim, so only the element's is one color.
          case DIMMED_GROUND ->
              assertTrue(see.element().isEmpty() ? green <= ROUNDING : near(DIMMED, rgb), at);
        }
      }
    assertTrue(
        found.containsAll(EnumSet.of(Seen.DESIGN, Seen.DIMMED_GROUND, Seen.WHOLE_GROUND)),
        "the frame shows " + found + " with " + see + " from " + camera);
  }

  private static Seen seen(
      Camera camera,
      int size,
      int x,
      int y,
      GlScene.SeeThrough see,
      List<TileMesh> world,
      List<TileMesh> design) {
    var ray = SceneProjection.rayAt(camera, size, size, x, y);
    var ground = WorldCellPick.pick(ray, null, world);
    var cell = WorldCellPick.pick(ray, null, design);
    var dimmed = see.dimmed(ray);
    if (cell != null
        && (ground == null
            || cell.distance() < ground.distance()
            || WorldCellPick.showsThrough(
                ray, null, world, ground, cell.distance(), dimmed, () -> false)))
      return Seen.DESIGN;
    if (ground == null) return Seen.NOTHING;
    return dimmed.test(ground.distance()) ? Seen.DIMMED_GROUND : Seen.WHOLE_GROUND;
  }

  @Test
  void theRenderThreadHandsTheElementsBoxesToTheScene() throws Exception {
    var frames = new LinkedBlockingQueue<RenderThread.Frame>();
    var sink =
        new RenderThread.Sink() {
          @Override
          public void frame(RenderThread.Frame frame) {
            frames.add(frame);
          }

          @Override
          public void failed(Throwable cause) {
            throw new AssertionError(cause);
          }
        };
    double[] top = {104, 14, 32};
    try (var thread = new RenderThread(buriedRun(), params(List.of()), sink)) {
      int off = rgb(whole(frames, List.of()), ABOVE, top);
      assertTrue((off >> 16) > ((off >> 8) & 0xFF), Integer.toHexString(off));
      thread.update(params(ELEMENT));
      int on = rgb(whole(frames, ELEMENT), ABOVE, top);
      assertTrue(((on >> 8) & 0xFF) > (on >> 16), Integer.toHexString(on));
    }
  }

  private static SceneSource buriedRun() {
    var world = ground();
    var design = cells(RUN);
    return new SceneSource() {
      @Override
      public TextureAtlas atlas() {
        return null;
      }

      @Override
      public List<TileMesh> meshes() {
        return world;
      }

      @Override
      public List<TileMesh> designMeshes() {
        return design;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  private static RenderThread.Params params(List<Box> element) {
    return new RenderThread.Params(
        ABOVE,
        null,
        SIZE,
        SIZE,
        1f,
        0f,
        0f,
        1f,
        0f,
        List.of(),
        0,
        0,
        false,
        ComparisonLook.AFTER,
        element);
  }

  // The first frame drawn for `element` with every mesh uploaded.
  private static BufferedImage whole(
      LinkedBlockingQueue<RenderThread.Frame> frames, List<Box> element)
      throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(View3dPaneTest.WAIT_MILLIS);
    while (System.nanoTime() < deadline) {
      var frame = frames.poll(100, TimeUnit.MILLISECONDS);
      if (frame != null
          && frame.params().element().equals(element)
          && frame.params().sceneRevision() >= 0) return frame.image();
    }
    throw new AssertionError("no whole frame for " + element);
  }

  private void upload(List<TileMesh> world, List<TileMesh> design) {
    var none = List.<TileMesh>of();
    for (int turn = 0; turn < 8; turn++)
      if (!scene.sync(null, world, design, none, none, none, none, false)) break;
  }

  private BufferedImage draw(Camera camera, List<Box> element, CutRegion cut) {
    var see =
        element.isEmpty() ? GlScene.SeeThrough.OFF : new GlScene.SeeThrough(0, 0, 0, 0, element);
    return draw(camera, see, cut);
  }

  private BufferedImage draw(Camera camera, GlScene.SeeThrough see, CutRegion cut) {
    surface.bind();
    glClearColor(0, 0, 1, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    float pixel = softened * 2f / surfaceWidth();
    scene.draw(
        camera.viewProjection(1, false),
        camera.eye(),
        cut,
        new float[3 * GlScene.MARKS],
        see,
        pixel,
        pixel);
    surface.issue(false, System.nanoTime());
    glFinish();
    var ready = surface.newest();
    assertNotNull(ready);
    var image = ready.newImage();
    surface.copy(ready, image);
    return image;
  }

  private static int surfaceWidth() {
    var viewport = new int[4];
    glGetIntegerv(GL_VIEWPORT, viewport);
    return viewport[2];
  }

  private static int rgb(BufferedImage image, Camera camera, double[] at) {
    float[] m = camera.viewProjection(1, false);
    var clip = new double[4];
    for (int row = 0; row < 4; row++)
      clip[row] = m[row] * at[0] + m[4 + row] * at[1] + m[8 + row] * at[2] + m[12 + row];
    int x = (int) ((clip[0] / clip[3] + 1) / 2 * image.getWidth());
    int y = (int) ((1 - clip[1] / clip[3]) / 2 * image.getHeight());
    return image.getRGB(x, y) & 0xFFFFFF;
  }

  private static void assertColor(
      int expected, BufferedImage image, Camera camera, double[] at, String what) {
    int actual = rgb(image, camera, at);
    if (!near(expected, actual))
      assertEquals(Integer.toHexString(expected), Integer.toHexString(actual), what);
  }

  private static boolean near(int expected, int actual) {
    for (int shift = 0; shift <= 16; shift += 8) {
      int difference = Math.abs(((expected >> shift) & 0xFF) - ((actual >> shift) & 0xFF));
      if (difference > ROUNDING) return false;
    }
    return true;
  }

  /// The ground's top over the run and far enough north of it to stand between it and the eye.
  private static List<TileMesh> ground() {
    var tiles = new ArrayList<TileMesh>();
    for (int tx = 0; tx < 4; tx++)
      for (int tz = -3; tz < 1; tz++) {
        var vertices = quads(1);
        top(vertices, 0, 64, GROUND, 0, 64, 0xFF, 0x00, 0x00, 0);
        var bounds = new Bounds(64 * tx, 64 * tz, GROUND - 1, GROUND);
        tiles.add(new TileMesh("ground" + tx + "." + tz, 0, vertices.flip(), 1, bounds));
      }
    return tiles;
  }

  /// White water four blocks over the ground of the first tile.
  private static List<TileMesh> water() {
    var vertices = quads(1);
    top(vertices, 0, 64, GROUND + 4, 0, 64, 0xFF, 0xFF, 0xFF, VertexLayout.FLAG_TRANSLUCENT);
    return List.of(mesh("water", vertices, 1, 1, 0, GROUND + 3, GROUND + 4));
  }

  /// A wall facing north, toward an eye at yaw 0, across the first tile.
  private static TileMesh wall(int tile, int z, int red, int green, int blue) {
    var vertices = quads(1);
    north(vertices, 0, 64, 0, 40, z, red, green, blue);
    return mesh("wall" + z, vertices, 1, 0, 64 * tile, 0, 40);
  }

  /// The top and north faces of each box, split by tile as the mesher splits them.
  private static List<TileMesh> cells(Box... boxes) {
    var meshes = new ArrayList<TileMesh>();
    int part = 0;
    for (var box : boxes)
      for (int ox = Math.floorDiv(box.minX(), 64) * 64; ox <= box.maxX(); ox += 64) {
        int low = Math.max(box.minX(), ox) - ox;
        int high = Math.min(box.maxX() + 1, ox + 64) - ox;
        var vertices = quads(2);
        top(vertices, low, high, box.maxY() + 1, box.minZ(), box.maxZ() + 1, 0x00, 0xFF, 0x00, 0);
        north(vertices, low, high, box.minY(), box.maxY() + 1, box.minZ(), 0x00, 0xFF, 0x00);
        meshes.add(mesh("cells" + part++, vertices, 2, 0, ox, box.minY(), box.maxY() + 1));
      }
    return meshes;
  }

  private static ByteBuffer quads(int count) {
    return ByteBuffer.allocateDirect(count * VertexLayout.BYTES_PER_QUAD)
        .order(ByteOrder.LITTLE_ENDIAN);
  }

  private static TileMesh mesh(
      String key, ByteBuffer vertices, int quads, int translucent, int ox, int minY, int maxY) {
    return new TileMesh(key, 0, vertices.flip(), quads, translucent, new Bounds(ox, 0, minY, maxY));
  }

  private static void top(
      ByteBuffer out, int x0, int x1, int y, int z0, int z1, int r, int g, int b, int kind) {
    vertex(out, x0, y, z0, r, g, b, kind);
    vertex(out, x0, y, z1, r, g, b, kind);
    vertex(out, x1, y, z1, r, g, b, kind);
    vertex(out, x1, y, z0, r, g, b, kind);
  }

  private static void north(
      ByteBuffer out, int x0, int x1, int y0, int y1, int z, int r, int g, int b) {
    vertex(out, x0, y0, z, r, g, b, 0);
    vertex(out, x0, y1, z, r, g, b, 0);
    vertex(out, x1, y1, z, r, g, b, 0);
    vertex(out, x1, y0, z, r, g, b, 0);
  }

  private static void vertex(ByteBuffer out, int x, int y, int z, int r, int g, int b, int kind) {
    int flags = VertexLayout.flags(VertexLayout.FLAG_UNTEXTURED | kind, 0, 255);
    out.putShort((short) (x * VertexLayout.UNITS))
        .putShort((short) (y * VertexLayout.UNITS))
        .putShort((short) (z * VertexLayout.UNITS))
        .putShort((short) 0)
        .putShort((short) 0)
        .putShort((short) flags)
        .put((byte) r)
        .put((byte) g)
        .put((byte) b)
        .put((byte) 255);
  }
}
