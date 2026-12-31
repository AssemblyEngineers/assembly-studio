package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Zooming out on real terrain, with the tiles the pinned Engine builds for a copy of the saved
/// local site: a snapshot of 32 by 32 chunks, which is 8 by 8 tiles.
///
/// A site of 4 by 4 tiles lost its snow, the walls of its corner tiles and then all its sides as
/// the camera moved from 230 blocks away to 288, 450 and 563, and stayed that way with nothing
/// loading. The engine's tile of detail 1 holds no cell that is not a cube, and a tile far from the
/// camera was drawn as the tops of that tile with nothing between them. So the checks here are that
/// the engine is asked for detail 0 only, that the camera's distance replaces no tile, that every
/// column of the snapshot has ground drawn over it, and that the ground of tiles drawn as skins is
/// closed on every side.
class RealZoomOutTest {
  private static final Path AE = LinkSite.runtime().resolve("ae");
  private static final Path SITE = RealTerrainFixture.localWorld();
  private static final Path ARCHIVE = RealTerrainFixture.archive();
  private static final String SNAPSHOT = RealTerrainFixture.LOCAL_SNAPSHOT;
  private static final Pattern BOX =
      Pattern.compile(
          "\"box\":\\{\"count_x\":(\\d+),\"count_z\":(\\d+),\"cx\":(-?\\d+),\"cz\":(-?\\d+)}");
  private static final int UNITS = VertexLayout.UNITS;
  // The lowest face of an overworld snapshot stands on the bottom of the world.
  private static final int WORLD_BOTTOM = -64 * UNITS;

  @TempDir Path temp;
  private Path site;
  private LanguageServerSession session;
  private final List<Integer> details = new CopyOnWriteArrayList<>();
  // The engine's answers to tiles requests wait for this, so a test can look while they are out.
  private volatile CompletableFuture<Void> answers = CompletableFuture.completedFuture(null);
  private final List<Throwable> failures = new CopyOnWriteArrayList<>();
  private final List<TileStreamer> opened = new ArrayList<>();
  // The snapshot's columns, in blocks.
  private int minX;
  private int minZ;
  private int sizeX;
  private int sizeZ;

  @BeforeEach
  void connect() throws Exception {
    RealTerrainFixture.requireLocalCapture();
    assertTrue(Files.isExecutable(AE), "Install the pinned Engine runtime at " + AE);
    assertTrue(Files.isRegularFile(ARCHIVE), RealTerrainFixture.instructions());
    // A clone, so the engine's writes under `.ae-world` never touch the saved site. `cp -cR` makes
    // it
    // with copy-on-write on APFS.
    site = temp.resolve("site");
    var copy =
        new ProcessBuilder("cp", "-cR", SITE.toString(), site.toString()).inheritIO().start();
    assertEquals(0, copy.waitFor(), "cp -cR");
    String head;
    try (var in =
        new RandomAccessFile(
            site.resolve(".ae-world/snapshots/" + SNAPSHOT + ".json").toFile(), "r")) {
      byte[] first = new byte[200];
      in.readFully(first);
      head = new String(first, StandardCharsets.ISO_8859_1);
    }
    var box = BOX.matcher(head);
    assertTrue(box.find(), "the snapshot says which chunks it holds: " + head);
    sizeX = 16 * Integer.parseInt(box.group(1));
    sizeZ = 16 * Integer.parseInt(box.group(2));
    minX = 16 * Integer.parseInt(box.group(3));
    minZ = 16 * Integer.parseInt(box.group(4));

    session = WorldServeFixture.connect(AE, site);
    EngineWaits.awaitResponsive(session, 300);
  }

  @AfterEach
  void close() throws Exception {
    for (var streamer : opened) streamer.close();
    for (var streamer : opened) assertTrue(streamer.awaitStopped(30));
    if (session != null) session.close();
  }

  /// The engine, with the detail of every tiles request written down.
  private ServeChannel engine() {
    var real = ServeChannel.over(session);
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        if (!method.equals("ae/scene/tiles")) return real.request(method, params);
        details.add((int) (long) (Long) params.get("detail"));
        var held = answers;
        return real.request(method, params).thenCombine(held, (reply, released) -> reply);
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
        return real.notify(method, params, coalesceKey);
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
        return real.subscribe(method, listener);
      }
    };
  }

  private TileStreamer streamer(TileStreamer.Config config) {
    var streamer = new TileStreamer(new SceneClient(engine()), config);
    streamer.onFailure(failures::add);
    opened.add(streamer);
    return streamer;
  }

  private static void await(String what, Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(300);
    while (!condition.holds()) {
      assertTrue(System.nanoTime() < deadline, "Timed out waiting until " + what);
      Thread.sleep(20);
    }
  }

  @FunctionalInterface
  private interface Condition {
    boolean holds() throws Exception;
  }

  /// One quad of a mesh in blocks and units of the world, not of its tile.
  ///
  /// @param slot the place of its texture in the atlas
  private record Quad(
      int minX, int maxX, int minY, int maxY, int minZ, int maxZ, boolean translucent, int slot) {}

  private static List<Quad> quads(TileMesh mesh) {
    return quads(mesh, null);
  }

  /// The quads of a mesh, with the slot of each one's texture when `atlas` is given. The dark floor
  /// under a mesh is left out: it is under the ground and none of it.
  private static List<Quad> quads(TileMesh mesh, AtlasBuilder atlas) {
    var vertices = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    int start = vertices.position();
    var quads = new ArrayList<Quad>(mesh.quadCount());
    int originX = mesh.bounds().ox() * UNITS;
    int originZ = mesh.bounds().oz() * UNITS;
    for (int quad = 0; quad < mesh.quadCount(); quad++) {
      int flags = vertices.getShort(start + quad * 4 * TileMesh.VERTEX_BYTES + 10) & 0xffff;
      if ((flags & VertexLayout.FLAG_BACKSTOP) != 0) continue;
      int[] low = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
      int[] high = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
      for (int k = 0; k < 4; k++) {
        for (int axis = 0; axis < 3; axis++) {
          int value = vertices.getShort(start + (quad * 4 + k) * TileMesh.VERTEX_BYTES + 2 * axis);
          low[axis] = Math.min(low[axis], value);
          high[axis] = Math.max(high[axis], value);
        }
      }
      int slot = -1;
      if (atlas != null) {
        // The texture's corner in the atlas, as a vertex has it, is inside the texture's cell.
        int at = start + quad * 4 * TileMesh.VERTEX_BYTES;
        long u = vertices.getShort(at + 6) & 0xffff;
        long v = vertices.getShort(at + 8) & 0xffff;
        int grid = atlas.side() / atlas.cell();
        slot =
            (int) (v * atlas.side() / 65535 / atlas.cell()) * grid
                + (int) (u * atlas.side() / 65535 / atlas.cell());
      }
      quads.add(
          new Quad(
              low[0] + originX,
              high[0] + originX,
              low[1],
              high[1],
              low[2] + originZ,
              high[2] + originZ,
              quad >= mesh.quadCount() - mesh.translucentQuads(),
              slot));
    }
    return quads;
  }

  /// The snapshot's columns that no quad of `meshes` lies over.
  private int uncovered(List<TileMesh> meshes) {
    var covered = new boolean[sizeZ][sizeX];
    for (var mesh : meshes) {
      for (var quad : quads(mesh)) {
        if (quad.minX() == quad.maxX() || quad.minZ() == quad.maxZ()) continue;
        int x0 = Math.floorDiv(quad.minX(), UNITS) - minX;
        int x1 = Math.floorDiv(quad.maxX() - 1, UNITS) - minX;
        int z0 = Math.floorDiv(quad.minZ(), UNITS) - minZ;
        int z1 = Math.floorDiv(quad.maxZ() - 1, UNITS) - minZ;
        for (int z = Math.max(z0, 0); z <= Math.min(z1, sizeZ - 1); z++)
          for (int x = Math.max(x0, 0); x <= Math.min(x1, sizeX - 1); x++) covered[z][x] = true;
      }
    }
    int missing = 0;
    for (var row : covered) for (boolean one : row) if (!one) missing++;
    return missing;
  }

  /// The cells of the four sides of the snapshot that no face of `meshes` stands on and that are
  /// shut in: a cave the side cuts through, which showed the canvas where the inside of the cave is
  /// not drawn. A cell is shut in when the sky does not reach it along the side, through cells with
  /// no face or with one that does not hide what is behind it. Leaves hide nothing, so the air
  /// under the leaves of a tree at the side is not counted, and neither is the air under an
  /// overhang.
  private int openSides(List<TileMesh> meshes, AtlasBuilder atlas) {
    // Lowest and highest x, then lowest and highest z, in the same order as the diagnostics.
    var sides =
        new SideFaces[] {
          new SideFaces(sizeZ), new SideFaces(sizeZ), new SideFaces(sizeX), new SideFaces(sizeX)
        };
    for (var mesh : meshes) {
      for (var quad : quads(mesh, atlas)) {
        var wall = boundaryWall(quad);
        if (wall != null) sides[wall.side()].add(wall, atlas.hides(quad.slot()));
      }
    }
    int openings = 0;
    for (int side = 0; side < sides.length; side++) openings += sides[side].openings(side);
    return openings;
  }

  private record BoundaryWall(int side, int from, int to, int low, int high) {}

  private BoundaryWall boundaryWall(Quad quad) {
    if (quad.translucent() || quad.minY() == quad.maxY()) return null;
    if (quad.minX() == quad.maxX()) {
      return boundaryWall(
          quad, boundarySide(quad.minX(), minX, sizeX, 0), quad.minZ(), quad.maxZ(), minZ);
    }
    if (quad.minZ() == quad.maxZ()) {
      return boundaryWall(
          quad, boundarySide(quad.minZ(), minZ, sizeZ, 2), quad.minX(), quad.maxX(), minX);
    }
    return null;
  }

  private static int boundarySide(int at, int origin, int length, int firstSide) {
    if (at == origin * UNITS) return firstSide;
    if (at == (origin + length) * UNITS) return firstSide + 1;
    return -1;
  }

  private static BoundaryWall boundaryWall(Quad quad, int side, int from, int to, int origin) {
    if (side < 0) return null;
    // Mesh bounds are half-open. Record the last block touched, even on a negative coordinate.
    return new BoundaryWall(
        side,
        Math.floorDiv(from, UNITS) - origin,
        Math.floorDiv(to - 1, UNITS) - origin,
        Math.floorDiv(quad.minY() - WORLD_BOTTOM, UNITS),
        Math.floorDiv(quad.maxY() - 1 - WORLD_BOTTOM, UNITS));
  }

  private static final class SideFaces {
    private record Cell(int column, int height) {}

    private final BitSet[] covered;
    private final BitSet[] hidden;
    private int rows = 1;

    SideFaces(int length) {
      covered = columns(length);
      hidden = columns(length);
    }

    private static BitSet[] columns(int length) {
      var cells = new BitSet[length];
      Arrays.setAll(cells, unused -> new BitSet());
      return cells;
    }

    void add(BoundaryWall wall, boolean hides) {
      rows = Math.max(rows, wall.high() + 2);
      for (int along = Math.max(wall.from(), 0);
          along <= Math.min(wall.to(), covered.length - 1);
          along++) {
        covered[along].set(wall.low(), wall.high() + 1);
        if (hides) hidden[along].set(wall.low(), wall.high() + 1);
      }
    }

    int openings(int side) {
      var sky = skyReach();
      int open = 0;
      for (int column = 0; column < covered.length; column++) {
        // An entirely bare column has no wall at the bottom of the world.
        if (covered[column].isEmpty()) open++;
        for (int height = 0; height < rows; height++) {
          if (sky[column].get(height) || covered[column].get(height)) continue;
          open++;
          System.out.println("open: side " + side + ", column " + column + ", cell " + height);
        }
      }
      return open;
    }

    private BitSet[] skyReach() {
      var sky = columns(covered.length);
      var reached = new ArrayDeque<Cell>();
      // Above every column's highest hiding face, the side is already open to the sky.
      for (int column = 0; column < covered.length; column++) {
        for (int height = hidden[column].length(); height < rows; height++) {
          visitSky(column, height, sky, reached);
        }
      }
      while (!reached.isEmpty()) {
        var cell = reached.remove();
        visitSky(cell.column(), cell.height() - 1, sky, reached);
        visitSky(cell.column(), cell.height() + 1, sky, reached);
        visitSky(cell.column() - 1, cell.height(), sky, reached);
        visitSky(cell.column() + 1, cell.height(), sky, reached);
      }
      return sky;
    }

    private void visitSky(int column, int height, BitSet[] sky, ArrayDeque<Cell> reached) {
      if (column < 0 || column >= covered.length || height < 0 || height >= rows) return;
      if (sky[column].get(height) || hidden[column].get(height)) return;
      sky[column].set(height);
      reached.add(new Cell(column, height));
    }
  }

  /// Counts the holes in pictures of the snapshot made in each theme from one camera.
  ///
  /// A hole is a pixel of the color of the canvas that the canvas round the world does not reach,
  /// and whose line of sight comes down inside the snapshot: it went through the ground and met
  /// nothing, where the dark floor of a whole tile or the side of the terrain should have been. The
  /// canvas round the world is every pixel of its color joined to the edge of the view. A pixel of
  /// the canvas in the leaves of a tree against the sky is shut in too, but its line of sight comes
  /// down outside the snapshot, and it is no hole.
  ///
  /// In the high contrast theme the floor is the color of the canvas, so a pixel that is the floor
  /// in the dark picture, which is made from the same place, is not counted there.
  private final class Holes {
    private final Camera camera;
    private BufferedImage dark;
    private int darkFloor;

    Holes(Camera camera) {
      this.camera = camera;
    }

    /// The holes in `image`, which shows the theme installed. The dark theme comes first.
    int in(BufferedImage image) {
      int canvas = StudioTheme.color("surface-canvas").getRGB() & 0xffffff;
      int floor = StudioTheme.color("brand-ink").getRGB() & 0xffffff;
      if (dark == null) {
        dark = image;
        darkFloor = floor;
      }
      var region = new CanvasRegion(image, canvas);
      var outside = region.outside();
      int holes = 0;
      for (int y = region.top(); y < region.bottom(); y++) {
        for (int x = 0; x < image.getWidth(); x++) {
          if (outside[y][x] || !region.isCanvas(x, y)) continue;
          if (floor == canvas && rgb(dark, x, y) == darkFloor) continue;
          if (besideFloor(image, x, y, floor)) continue;
          if (comesDownInside(x, y, image.getWidth(), image.getHeight())) holes++;
        }
      }
      return holes;
    }

    /// Whether a pixel touches the floor under a tile. The frame is multisampled, so an edge pixel
    /// between that floor and a dark texel can resolve to the canvas color by chance, a pixel of
    /// what is drawn and not a hole. A real hole is wider and still counts inside.
    private static boolean besideFloor(BufferedImage image, int x, int y, int floor) {
      return x > 0 && rgb(image, x - 1, y) == floor
          || x + 1 < image.getWidth() && rgb(image, x + 1, y) == floor
          || y > 0 && rgb(image, x, y - 1) == floor
          || y + 1 < image.getHeight() && rgb(image, x, y + 1) == floor;
    }

    /// Whether the line of sight of a pixel is at the bottom of the world inside the snapshot.
    private boolean comesDownInside(int x, int y, int width, int height) {
      var ray =
          camera.rayThrough(
              2 * (x + 0.5) / width - 1, 1 - 2 * (y + 0.5) / height, (double) width / height);
      double fall = ray.direction()[1];
      if (fall >= 0) return false;
      double along = (WORLD_BOTTOM / (double) UNITS - ray.origin()[1]) / fall;
      double atX = ray.origin()[0] + along * ray.direction()[0];
      double atZ = ray.origin()[2] + along * ray.direction()[2];
      return atX >= minX && atX < minX + sizeX && atZ >= minZ && atZ < minZ + sizeZ;
    }
  }

  private static int rgb(BufferedImage image, int x, int y) {
    return image.getRGB(x, y) & 0xffffff;
  }

  private record CanvasRegion(BufferedImage image, int canvas) {
    private record Pixel(int x, int y) {}

    // The toolbar over the view and the readout under it are outside the measured region.
    int top() {
      return 40;
    }

    int bottom() {
      return image.getHeight() - 40;
    }

    boolean isCanvas(int x, int y) {
      return rgb(image, x, y) == canvas;
    }

    boolean[][] outside() {
      int width = image.getWidth();
      var outside = new boolean[image.getHeight()][width];
      var reached = new ArrayDeque<Pixel>();
      for (int x = 0; x < width; x++) {
        visit(x, top(), outside, reached);
        visit(x, bottom() - 1, outside, reached);
      }
      for (int y = top() + 1; y < bottom() - 1; y++) {
        visit(0, y, outside, reached);
        visit(width - 1, y, outside, reached);
      }
      // Diagonally touching canvas pixels also connect to the outside.
      while (!reached.isEmpty()) {
        var pixel = reached.remove();
        for (int dy = -1; dy <= 1; dy++)
          for (int dx = -1; dx <= 1; dx++) visit(pixel.x() + dx, pixel.y() + dy, outside, reached);
      }
      return outside;
    }

    private void visit(int x, int y, boolean[][] outside, ArrayDeque<Pixel> reached) {
      if (x < 0 || x >= image.getWidth() || y < top() || y >= bottom()) return;
      if (outside[y][x] || !isCanvas(x, y)) return;
      outside[y][x] = true;
      reached.add(new Pixel(x, y));
    }
  }

  /// The meshes over the snapshot, by tile.
  private Map<String, TileMesh> inSnapshot(TileStreamer streamer) {
    var found = new HashMap<String, TileMesh>();
    for (var mesh : streamer.meshes()) {
      int x = mesh.bounds().ox();
      int z = mesh.bounds().oz();
      if (x + 64 <= minX || x >= minX + sizeX || z + 64 <= minZ || z >= minZ + sizeZ) continue;
      assertEquals(null, found.put(x / 64 + "," + z / 64, mesh), "one mesh a tile");
    }
    return found;
  }

  @Test
  void zoomingOutKeepsEveryTileAsItWasDrawnAndLeavesNoColumnOfTheSnapshotBare() throws Exception {
    var config = TileStreamer.Config.world(site, Optional.of(ARCHIVE.toString()), SNAPSHOT);
    var streamer = streamer(config);
    double centerX = minX + sizeX / 2.0;
    double centerZ = minZ + sizeZ / 2.0;
    int tiles = (sizeX / 64) * (sizeZ / 64);

    Map<String, TileMesh> before = null;
    // The distances of the two journeys. The pane asks for a view of twice the distance.
    for (double distance : new double[] {230, 288, 450, 563}) {
      // The engine's answers are held, so the tiles of the wider view are on their way for as
      // long as it takes to see that the view says so. Its loading notice reads this.
      var held = new CompletableFuture<Void>();
      answers = held;
      streamer.view(centerX, centerZ, 2 * distance);
      await("loading is announced at " + distance, () -> streamer.worldProgress().loading());
      held.complete(null);
      await("the tiles for " + distance + " are in", streamer::idle);
      assertFalse(streamer.worldProgress().loading());
      assertEquals(List.of(), failures);

      var now = inSnapshot(streamer);
      assertEquals(tiles, now.size(), "every tile of the snapshot is drawn at " + distance);
      assertEquals(0, uncovered(streamer.meshes()), "bare columns at " + distance);
      assertEquals(
          0,
          openSides(streamer.meshes(), streamer.textures()),
          "open cells of the sides at " + distance);
      for (var tile : now.entrySet()) {
        var mesh = tile.getValue();
        boolean near =
            TilePlan.distance(centerX, centerZ, mesh.bounds().ox() / 64, mesh.bounds().oz() / 64)
                <= config.near();
        assertEquals(near ? TilePlan.WHOLE : TilePlan.SKIN, mesh.detail(), tile.getKey());
        if (before != null)
          assertSame(
              before.get(tile.getKey()),
              mesh,
              "tile " + tile.getKey() + " was drawn again at " + distance);
      }
      before = now;
    }
    assertFalse(details.isEmpty());
    assertTrue(details.stream().allMatch(detail -> detail == 0), "details asked for: " + details);

    // The picture a person has at the farthest of those distances, in each theme.
    var camera = new Camera(centerX, 70, centerZ, Math.toRadians(145), Math.toRadians(30), 563);
    var holes = new Holes(camera);
    for (var theme : Theme.values()) {
      var pane = new View3dPane[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        pane[0] = View3dPaneTest.sized(streamer);
        pane[0].frameCamera(camera);
        // The camera's numbers are longer than the ones the pane was first laid out with.
        View3dPaneTest.layoutAfresh(pane[0]);
        assertTrue(pane[0].readoutText().startsWith("3D X "), pane[0].readoutText());
        assertTrue(pane[0].readoutText().contains("Distance 563"), pane[0].readoutText());
        assertEquals(
            List.of(), View3dPaneTest.cutShort(pane[0]), "the row shows its numbers whole");
      });
      try {
        View3dPaneTest.awaitFrame(pane[0]);
        awaitRenderedTerrain(pane[0]);
        var image = View3dPaneTest.paint(pane[0]);
        View3dPaneTest.write(
            image, "view3d-real-zoomed-out-" + theme.name().toLowerCase(Locale.ROOT));
        assertTrue(View3dPaneTest.distinctColors(image) > 50, "terrain is drawn");
        // The mouth of a cave shows the dark under the ground and never the canvas, which in the
        // light theme was a white blot in the rock.
        assertEquals(0, holes.in(image), "pixels of the canvas inside the world, " + theme);
      } finally {
        SwingUtilities.invokeAndWait(pane[0]::close);
      }
    }
  }

  /// The picture of `streamer` from `camera`, in the theme installed.
  private static BufferedImage picture(TileStreamer streamer, Camera camera) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      pane[0] = View3dPaneTest.sized(streamer);
      pane[0].frameCamera(camera);
      View3dPaneTest.layoutAfresh(pane[0]);
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      awaitRenderedTerrain(pane[0]);
      return View3dPaneTest.paint(pane[0]);
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// How far two pictures of one size are apart: the mean difference of a color channel, of 255,
  /// between the pictures averaged over squares of `square` pixels. A square of one pixel compares
  /// the pixels themselves. The toolbar and the readout round the picture are left out.
  private static double difference(BufferedImage a, BufferedImage b, int square) {
    int top = 40;
    int bottom = a.getHeight() - 40;
    double sum = 0;
    int count = 0;
    for (int y = top; y + square <= bottom; y += square) {
      for (int x = 0; x + square <= a.getWidth(); x += square) {
        long[] one = new long[3];
        long[] other = new long[3];
        for (int dy = 0; dy < square; dy++) {
          for (int dx = 0; dx < square; dx++) {
            int p = a.getRGB(x + dx, y + dy);
            int q = b.getRGB(x + dx, y + dy);
            for (int channel = 0; channel < 3; channel++) {
              one[channel] += (p >> (8 * channel)) & 0xff;
              other[channel] += (q >> (8 * channel)) & 0xff;
            }
          }
        }
        for (int channel = 0; channel < 3; channel++) {
          sum += Math.abs(one[channel] - other[channel]) / (double) (square * square);
          count++;
        }
      }
    }
    return sum / count;
  }

  @Test
  void thePictureIsTheSameWithWholeTilesAndWithSkinsWhereTheOneGivesWayToTheOther()
      throws Exception {
    var streamer =
        streamer(TileStreamer.Config.world(site, Optional.of(ARCHIVE.toString()), SNAPSHOT));
    double centerX = minX + sizeX / 2.0;
    double centerZ = minZ + sizeZ / 2.0;
    // The distance at which a block is the size the switch is made at, in the pane these pictures
    // are made in. A camera on its way out has whole tiles here and one on its way in has skins,
    // so both are pictures a person sees from this place.
    int[] paneHeight = new int[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = View3dPaneTest.sized(streamer);
      paneHeight[0] = pane.getHeight();
      pane.close();
    });
    double distance = Camera.blockPixels(paneHeight[0], 1) / TilePlan.SKIN_PIXELS;
    var camera =
        new Camera(centerX, 70, centerZ, Math.toRadians(145), Math.toRadians(30), distance);

    streamer.view(centerX, centerZ, 2 * distance, 1.01 * TilePlan.SKIN_PIXELS);
    await("the whole tiles are in", streamer::idle);
    assertFalse(streamer.allSkins());
    assertTrue(streamer.meshes().stream().anyMatch(mesh -> mesh.detail() == TilePlan.WHOLE));
    var whole = new EnumMap<Theme, BufferedImage>(Theme.class);
    var holes = new Holes(camera);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
      whole.put(theme, picture(streamer, camera));
      assertEquals(
          0, holes.in(whole.get(theme)), "pixels of the canvas inside the world, " + theme);
    }
    long wholeQuads = streamer.meshes().stream().mapToLong(TileMesh::quadCount).sum();

    // The seam between a whole tile and a skin, from near the ground on either side of it: the
    // corner tile of the snapshot is a skin from here and the tile beside it along x is whole.
    var corner = inSnapshot(streamer).get(minX / 64 + "," + minZ / 64);
    assertEquals(TilePlan.SKIN, corner.detail());
    assertEquals(
        TilePlan.WHOLE, inSnapshot(streamer).get((minX / 64 + 1) + "," + minZ / 64).detail());
    int seam = (minX + 64) * UNITS;
    double ground =
        quads(corner).stream()
                .filter(q -> q.minY() == q.maxY() && !q.translucent() && q.maxX() == seam)
                .mapToInt(Quad::minY)
                .max()
                .orElseThrow()
            / (double) UNITS;
    for (int yaw : new int[] {60, 240}) {
      var close =
          new Camera(minX + 64, ground, minZ + 32, Math.toRadians(yaw), Math.toRadians(40), 60);
      var seamHoles = new Holes(close);
      for (var theme : Theme.values()) {
        SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
        var image = picture(streamer, close);
        String name = "view3d-real-seam-" + yaw;
        if (theme != Theme.DARK) name += "-" + theme.name().toLowerCase(Locale.ROOT);
        View3dPaneTest.write(image, name);
        assertTrue(View3dPaneTest.distinctColors(image) > 50, "terrain is drawn");
        assertEquals(0, seamHoles.in(image), "pixels of the canvas inside the world, " + name);
      }
    }

    streamer.view(centerX, centerZ, 2 * distance, 0.99 * TilePlan.SKIN_PIXELS);
    await(
        "the skins are in",
        () ->
            streamer.idle()
                && streamer.meshes().stream().allMatch(mesh -> mesh.detail() == TilePlan.SKIN));
    assertTrue(streamer.allSkins());
    assertEquals(List.of(), failures);
    long skinQuads = streamer.meshes().stream().mapToLong(TileMesh::quadCount).sum();

    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
      var skins = picture(streamer, camera);
      String name = theme.name().toLowerCase(Locale.ROOT);
      View3dPaneTest.write(whole.get(theme), "view3d-real-switch-whole-" + name);
      View3dPaneTest.write(skins, "view3d-real-switch-skins-" + name);
      double pixels = difference(whole.get(theme), skins, 1);
      double squares = difference(whole.get(theme), skins, 8);
      System.out.printf(
          "switch to skins, %s: %d quads whole, %d as skins, difference %.2f a pixel and %.2f a"
              + " square of 8%n",
          name, wholeQuads, skinQuads, pixels, squares);
      // Measured at 0.8 a square of 8, of 255. Squares of 8 pixels are what a glance takes in: the
      // two pictures have the same colors in the same places. With the switch at a whole pixel a
      // block they were 3.9 apart, and with the walls of a skin drawn as one stretched texture,
      // 1.6. The pixels themselves are printed and not held to a bound: a skin's cell is a pixel
      // here, so which of two blocks a pixel shows differs between the pictures by design.
      assertTrue(squares < 1.2, "the pictures are " + squares + " apart by squares of 8 pixels");
    }
  }

  private static void awaitRenderedTerrain(View3dPane pane) throws InterruptedException {
    // A first frame can arrive while more cached meshes are still being uploaded.
    assertTrue(pane.awaitRest(120_000), "The render thread did not finish drawing the terrain");
  }

  @Test
  void theGroundOfFarTilesIsClosedOnEverySideAndCoversEveryColumn() throws Exception {
    // No tile is near, so every tile of the snapshot is a skin.
    var world = TileStreamer.Config.world(site, Optional.of(ARCHIVE.toString()), SNAPSHOT);
    var config =
        new TileStreamer.Config(
            world.site(),
            world.assets(),
            world.compile(),
            world.registry(),
            world.snapshot(),
            world.layers(),
            -1,
            world.maxTiles(),
            world.budgetBytes(),
            world.workers(),
            world.maxRequests());
    var streamer = streamer(config);
    streamer.view(minX + sizeX / 2.0, minZ + sizeZ / 2.0, 460);
    await("the skins are in", streamer::idle);
    assertEquals(List.of(), failures);
    var meshes = inSnapshot(streamer);
    assertEquals((sizeX / 64) * (sizeZ / 64), meshes.size());

    var ground = new SkinGround();
    ground.addMeshes(meshes.values());
    ground.assertClosed();
    assertTrue(details.stream().allMatch(detail -> detail == 0), "details asked for: " + details);
  }

  private enum Direction {
    WEST(-1, 0),
    EAST(1, 0),
    NORTH(0, -1),
    SOUTH(0, 1);

    private final int dx;
    private final int dz;

    Direction(int dx, int dz) {
      this.dx = dx;
      this.dz = dz;
    }

    SkinEdge edgeOf(int x, int z, int span) {
      if (dx != 0) return new SkinEdge(true, x + (dx > 0 ? span : 0), z);
      return new SkinEdge(false, z + (dz > 0 ? span : 0), x);
    }
  }

  /// An edge is keyed by its fixed coordinate and where it starts along the other axis.
  private record SkinEdge(boolean alongZ, int fixed, int start) {}

  /// One top per two-by-two block cell, and wall bands on the edges of those cells.
  private final class SkinGround {
    private static final int CELL = 2 * UNITS;
    private static final int MISSING = Integer.MIN_VALUE;
    private static final List<Direction> DIRECTIONS = List.of(Direction.values());
    private final int cellsX = sizeX / 2;
    private final int cellsZ = sizeZ / 2;
    private final int[][] tops = new int[cellsZ][cellsX];
    private final Map<SkinEdge, List<Quad>> walls = new HashMap<>();

    SkinGround() {
      for (var row : tops) Arrays.fill(row, MISSING);
    }

    void addMeshes(Collection<TileMesh> meshes) {
      long quadsInAll = 0;
      int most = 0;
      for (var mesh : meshes) {
        assertEquals(TilePlan.SKIN, mesh.detail());
        quadsInAll += mesh.quadCount();
        most = Math.max(most, mesh.quadCount());
        for (var quad : quads(mesh)) {
          if (!quad.translucent()) add(quad);
        }
      }
      System.out.printf(
          "real skins: %d tiles, %d quads, %d in the largest%n", meshes.size(), quadsInAll, most);
      // The skins of 16 tiles share buffers with room for 4,096 quads a tile.
      long average = quadsInAll / meshes.size();
      assertTrue(average < 4096, "quads a skin: " + average);
    }

    private void add(Quad quad) {
      if (quad.minY() == quad.maxY()) {
        addTop(quad);
        return;
      }
      walls.computeIfAbsent(edgeOfWall(quad), unused -> new ArrayList<>()).add(quad);
    }

    private void addTop(Quad quad) {
      int cx = Math.floorDiv(quad.minX(), CELL) - minX / 2;
      int cz = Math.floorDiv(quad.minZ(), CELL) - minZ / 2;
      assertEquals(CELL, quad.maxX() - quad.minX(), "a top fills its cell");
      assertEquals(CELL, quad.maxZ() - quad.minZ(), "a top fills its cell");
      assertEquals(MISSING, tops[cz][cx], "one top a cell");
      tops[cz][cx] = quad.minY();
    }

    private static SkinEdge edgeOfWall(Quad quad) {
      if (quad.minX() == quad.maxX()) return new SkinEdge(true, quad.minX(), quad.minZ());
      assertEquals(quad.minZ(), quad.maxZ(), "a wall stands along x or along z");
      return new SkinEdge(false, quad.minZ(), quad.minX());
    }

    void assertClosed() {
      int open = 0;
      String first = null;
      for (int cz = 0; cz < cellsZ; cz++) {
        for (int cx = 0; cx < cellsX; cx++) {
          int height = tops[cz][cx];
          assertTrue(height != MISSING, "no ground over cell " + cx + "," + cz);
          int x = (cx + minX / 2) * CELL;
          int z = (cz + minZ / 2) * CELL;
          for (var side : DIRECTIONS) {
            int foot = adjacentHeight(cx + side.dx, cz + side.dz);
            if (foot == MISSING || foot >= height) continue;
            var bands = walls.getOrDefault(side.edgeOf(x, z, CELL), List.of());
            if (reaches(bands, foot, height)) continue;
            open++;
            if (first == null) {
              first =
                  "cell "
                      + cx
                      + ","
                      + cz
                      + " toward "
                      + side.dx
                      + ","
                      + side.dz
                      + ", from "
                      + height
                      + " down to "
                      + foot
                      + ", with "
                      + bands;
            }
          }
        }
      }
      assertEquals(0, open, "steps with no wall, the first at " + first);
    }

    private int adjacentHeight(int x, int z) {
      // An interior wall reaches the lower ground. At the capture edge it reaches world bottom.
      if (x < 0 || x >= cellsX || z < 0 || z >= cellsZ) return WORLD_BOTTOM;
      return tops[z][x];
    }

    private static boolean reaches(List<Quad> bands, int foot, int height) {
      // A tall wall can have several bands. Only contiguous bands extend the covered interval.
      var sorted = new ArrayList<>(bands);
      sorted.sort(Comparator.comparingInt(Quad::minY));
      int reached = foot;
      for (var band : sorted) {
        if (band.minY() > reached) break;
        reached = Math.max(reached, band.maxY());
      }
      return reached >= height;
    }
  }
}
