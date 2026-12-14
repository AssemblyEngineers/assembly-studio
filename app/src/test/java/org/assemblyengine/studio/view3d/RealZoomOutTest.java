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
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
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
  private static final Path SITE = RealTerrainFixture.localSite();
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
    // A clone, so the engine's writes under `.ae` never touch the saved site. `cp -cR` makes it
    // with copy-on-write on APFS.
    site = temp.resolve("site");
    var copy =
        new ProcessBuilder("cp", "-cR", SITE.toString(), site.toString()).inheritIO().start();
    assertEquals(0, copy.waitFor(), "cp -cR");
    String head;
    try (var in =
        new RandomAccessFile(site.resolve(".ae/snapshots/" + SNAPSHOT + ".json").toFile(), "r")) {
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

    session = new LanguageServerSession();
    session.connect(List.of(AE.toString(), "serve"), site);
    await(
        "the engine is ready",
        () ->
            session.state() == LanguageServer.State.READY
                || session.state() == LanguageServer.State.PAUSED);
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
    // The sides at the lowest x and the highest, by block along z, and the same for z. For each
    // column of a side, the cells with a face and the cells with a face that hides.
    int[] lengths = {sizeZ, sizeZ, sizeX, sizeX};
    var covered = new BitSet[4][];
    var hidden = new BitSet[4][];
    int rows = 0;
    for (int side = 0; side < 4; side++) {
      covered[side] = new BitSet[lengths[side]];
      hidden[side] = new BitSet[lengths[side]];
      for (int along = 0; along < lengths[side]; along++) {
        covered[side][along] = new BitSet();
        hidden[side][along] = new BitSet();
      }
    }
    for (var mesh : meshes) {
      for (var quad : quads(mesh, atlas)) {
        if (quad.translucent() || quad.minY() == quad.maxY()) continue;
        int side;
        int from;
        int to;
        if (quad.minX() == quad.maxX()) {
          side = quad.minX() == minX * UNITS ? 0 : quad.minX() == (minX + sizeX) * UNITS ? 1 : -1;
          from = Math.floorDiv(quad.minZ(), UNITS) - minZ;
          to = Math.floorDiv(quad.maxZ() - 1, UNITS) - minZ;
        } else if (quad.minZ() == quad.maxZ()) {
          side = quad.minZ() == minZ * UNITS ? 2 : quad.minZ() == (minZ + sizeZ) * UNITS ? 3 : -1;
          from = Math.floorDiv(quad.minX(), UNITS) - minX;
          to = Math.floorDiv(quad.maxX() - 1, UNITS) - minX;
        } else {
          continue;
        }
        if (side < 0) continue;
        int low = Math.floorDiv(quad.minY() - WORLD_BOTTOM, UNITS);
        int high = Math.floorDiv(quad.maxY() - 1 - WORLD_BOTTOM, UNITS);
        rows = Math.max(rows, high + 2);
        for (int along = Math.max(from, 0); along <= Math.min(to, lengths[side] - 1); along++) {
          covered[side][along].set(low, high + 1);
          if (atlas.hides(quad.slot())) hidden[side][along].set(low, high + 1);
        }
      }
    }
    int open = 0;
    for (int side = 0; side < 4; side++) {
      int length = lengths[side];
      // The sky is over the highest hiding face of each column, and goes where nothing hides.
      var sky = new boolean[length][rows];
      var reached = new ArrayDeque<int[]>();
      for (int along = 0; along < length; along++) {
        // A column with no face on the side at all has nothing where the bottom of the world is.
        if (covered[side][along].isEmpty()) open++;
        for (int cell = hidden[side][along].length(); cell < rows; cell++) {
          sky[along][cell] = true;
          reached.add(new int[] {along, cell});
        }
      }
      while (!reached.isEmpty()) {
        int[] at = reached.poll();
        int[][] beside = {
          {at[0], at[1] - 1}, {at[0], at[1] + 1}, {at[0] - 1, at[1]}, {at[0] + 1, at[1]}
        };
        for (int[] to : beside) {
          if (to[0] < 0 || to[0] >= length || to[1] < 0 || to[1] >= rows) continue;
          if (sky[to[0]][to[1]] || hidden[side][to[0]].get(to[1])) continue;
          sky[to[0]][to[1]] = true;
          reached.add(to);
        }
      }
      for (int along = 0; along < length; along++)
        for (int cell = 0; cell < rows; cell++)
          if (!sky[along][cell] && !covered[side][along].get(cell)) {
            open++;
            System.out.println("open: side " + side + ", column " + along + ", cell " + cell);
          }
    }
    return open;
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
      // The toolbar over the view and the readout under it are left out.
      int top = 40;
      int bottom = image.getHeight() - 40;
      int width = image.getWidth();
      var outside = new boolean[image.getHeight()][width];
      var reached = new ArrayDeque<int[]>();
      for (int y = top; y < bottom; y++) {
        for (int x = 0; x < width; x++) {
          boolean edge = y == top || y == bottom - 1 || x == 0 || x == width - 1;
          if (edge && (image.getRGB(x, y) & 0xffffff) == canvas) {
            outside[y][x] = true;
            reached.add(new int[] {x, y});
          }
        }
      }
      while (!reached.isEmpty()) {
        int[] at = reached.poll();
        for (int dy = -1; dy <= 1; dy++) {
          for (int dx = -1; dx <= 1; dx++) {
            int x = at[0] + dx;
            int y = at[1] + dy;
            if (x < 0 || x >= width || y < top || y >= bottom || outside[y][x]) continue;
            if ((image.getRGB(x, y) & 0xffffff) != canvas) continue;
            outside[y][x] = true;
            reached.add(new int[] {x, y});
          }
        }
      }
      int holes = 0;
      for (int y = top; y < bottom; y++) {
        for (int x = 0; x < width; x++) {
          if (outside[y][x] || (image.getRGB(x, y) & 0xffffff) != canvas) continue;
          if (floor == canvas && (dark.getRGB(x, y) & 0xffffff) == darkFloor) continue;
          if (comesDownInside(x, y, width, image.getHeight())) holes++;
        }
      }
      return holes;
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
        awaitStill(pane[0]);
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
      awaitStill(pane[0]);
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

  /// Waits for the render thread to stop drawing, which it does once every tile has been sent to
  /// the graphics card and drawn. The picture is for looking at and nothing is asserted of it but
  /// that it has terrain.
  private static void awaitStill(View3dPane pane) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    long frames = -1;
    long since = System.nanoTime();
    while (System.nanoTime() - since < 1_000_000_000L) {
      assertTrue(System.nanoTime() < deadline, "The render thread never came to rest");
      long now = pane.framesDrawn();
      if (now != frames) {
        frames = now;
        since = System.nanoTime();
      }
      Thread.sleep(20);
    }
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

    // The top of each cell of two by two blocks, and the walls by the edge of a cell they stand
    // on: `x` for one along z at that x, and the same for `z`.
    int cell = 2 * UNITS;
    int cellsX = sizeX / 2;
    int cellsZ = sizeZ / 2;
    var top = new int[cellsZ][cellsX];
    for (var row : top) Arrays.fill(row, Integer.MIN_VALUE);
    var walls = new HashMap<String, List<Quad>>();
    long quadsInAll = 0;
    int most = 0;
    for (var mesh : meshes.values()) {
      assertEquals(TilePlan.SKIN, mesh.detail());
      quadsInAll += mesh.quadCount();
      most = Math.max(most, mesh.quadCount());
      for (var quad : quads(mesh)) {
        if (quad.translucent()) continue;
        if (quad.minY() == quad.maxY()) {
          int cx = Math.floorDiv(quad.minX(), cell) - minX / 2;
          int cz = Math.floorDiv(quad.minZ(), cell) - minZ / 2;
          assertEquals(cell, quad.maxX() - quad.minX(), "a top fills its cell");
          assertEquals(cell, quad.maxZ() - quad.minZ(), "a top fills its cell");
          assertEquals(Integer.MIN_VALUE, top[cz][cx], "one top a cell");
          top[cz][cx] = quad.minY();
        } else if (quad.minX() == quad.maxX()) {
          walls
              .computeIfAbsent("x" + quad.minX() + "," + quad.minZ(), k -> new ArrayList<>())
              .add(quad);
        } else {
          assertEquals(quad.minZ(), quad.maxZ(), "a wall stands along x or along z");
          walls
              .computeIfAbsent("z" + quad.minZ() + "," + quad.minX(), k -> new ArrayList<>())
              .add(quad);
        }
      }
    }
    System.out.printf(
        "real skins: %d tiles, %d quads, %d in the largest%n", meshes.size(), quadsInAll, most);
    // A skin is a small part of its tile, which is tens of thousands of quads, and the skins of a
    // block of 16 tiles share buffers with room for 4,096 quads each.
    assertTrue(quadsInAll / meshes.size() < 4096, "quads a skin: " + quadsInAll / meshes.size());

    int open = 0;
    String first = null;
    for (int cz = 0; cz < cellsZ; cz++) {
      for (int cx = 0; cx < cellsX; cx++) {
        assertTrue(top[cz][cx] != Integer.MIN_VALUE, "no ground over cell " + cx + "," + cz);
        int x = (cx + minX / 2) * cell;
        int z = (cz + minZ / 2) * cell;
        int[][] sides = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int[] side : sides) {
          int nx = cx + side[0];
          int nz = cz + side[1];
          boolean outside = nx < 0 || nx >= cellsX || nz < 0 || nz >= cellsZ;
          // Beside lower ground the wall must reach it. At the edge of the snapshot it must reach
          // the bottom of the world, as the side of a whole tile does.
          int foot = outside ? WORLD_BOTTOM : top[nz][nx];
          if (foot == Integer.MIN_VALUE || foot >= top[cz][cx]) continue;
          String edge =
              side[0] != 0
                  ? "x" + (side[0] > 0 ? x + cell : x) + "," + z
                  : "z" + (side[1] > 0 ? z + cell : z) + "," + x;
          int height = top[cz][cx];
          // A tall wall is drawn in bands, one over another, and they leave nothing between them.
          var bands = new ArrayList<>(walls.getOrDefault(edge, List.of()));
          bands.sort(Comparator.comparingInt(Quad::minY));
          int reached = foot;
          for (var band : bands)
            if (band.minY() <= reached) reached = Math.max(reached, band.maxY());
          boolean closed = !bands.isEmpty() && bands.get(0).minY() <= foot && reached >= height;
          if (!closed) {
            open++;
            if (first == null)
              first =
                  "cell "
                      + cx
                      + ","
                      + cz
                      + " toward "
                      + side[0]
                      + ","
                      + side[1]
                      + ", from "
                      + height
                      + " down to "
                      + foot
                      + ", with "
                      + walls.getOrDefault(edge, List.of());
          }
        }
      }
    }
    assertEquals(0, open, "steps with no wall, the first at " + first);
    assertTrue(details.stream().allMatch(detail -> detail == 0), "details asked for: " + details);
  }
}
