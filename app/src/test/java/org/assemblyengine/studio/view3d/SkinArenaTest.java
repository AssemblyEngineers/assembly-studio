package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Skins drawn from the shared buffers look as the same tiles drawn one by one do.
class SkinArenaTest {
  private static final int SIZE = 256;

  private static SceneSource source(AtomicReference<List<TileMesh>> meshes) {
    var scene = new TestScene();
    return new SceneSource() {
      @Override
      public TextureAtlas atlas() {
        return scene.atlas();
      }

      @Override
      public List<TileMesh> meshes() {
        return meshes.get();
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  // The bytes of the shared buffers when the last picture was drawn.
  private static volatile long bufferBytes;
  // The bytes the frames of the last picture counted as sent to the graphics card.
  private static final java.util.concurrent.atomic.AtomicLong sentBytes =
      new java.util.concurrent.atomic.AtomicLong();
  // Run on the render thread's reports once the first picture has settled, before the next.
  private static volatile Runnable betweenPictures = () -> {};

  /// The picture of the meshes, once the render thread has sent them all and drawn them.
  private static BufferedImage picture(List<TileMesh> meshes) throws Exception {
    return picture(meshes, null, List.of());
  }

  /// The picture of `meshes`, and then of `next` in their place when it is given, drawn with the
  /// colors `marks` of a theme.
  private static BufferedImage picture(
      List<TileMesh> meshes, List<TileMesh> next, List<Integer> marks) throws Exception {
    var shown = new AtomicReference<>(meshes);
    var failures = new CopyOnWriteArrayList<Throwable>();
    var latest = new AtomicReference<BufferedImage>();
    var camera = new Camera(14, 3, 6, Math.toRadians(145), Math.toRadians(30), 40);
    var params =
        new RenderThread.Params(
            camera, RenderThread.NO_CUT, SIZE, SIZE, 1f, 0.1f, 0.2f, 0.3f, 0f, marks);
    var holder = new RenderThread[1];
    sentBytes.set(0);
    try (var thread =
        new RenderThread(
            source(shown),
            params,
            new RenderThread.Sink() {
              @Override
              public void frame(RenderThread.Frame frame) {
                var copy = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
                copy.getGraphics().drawImage(frame.image(), 0, 0, null);
                latest.set(copy);
                var running = holder[0];
                if (running != null) running.release(frame);
              }

              @Override
              public void failed(Throwable cause) {
                failures.add(cause);
              }
            })) {
      holder[0] = thread;
      thread.timing(
          new RenderThread.Timing() {
            @Override
            public void parts(RenderThread.Parts parts) {
              bufferBytes = parts.skinBufferBytes();
              sentBytes.addAndGet(parts.uploadBytes());
            }

            @Override
            public void frame(long syncNanos, long totalNanos) {}
          });
      settle(thread, failures);
      if (next != null) {
        betweenPictures.run();
        shown.set(next);
        thread.sceneChanged();
        settle(thread, failures);
      }
      assertEquals(List.of(), failures);
    }
    return latest.get();
  }

  /// Waits until the render thread has drawn and delivered everything the scene asked for.
  private static void settle(RenderThread thread, List<Throwable> failures) throws Exception {
    boolean rested = thread.awaitRest(TimeUnit.SECONDS.toMillis(30));
    assertEquals(List.of(), failures);
    assertTrue(rested, "The view did not settle");
  }

  private static TileMesh asSkin(TileMesh mesh) {
    return new TileMesh(
        mesh.key(),
        TilePlan.SKIN,
        mesh.vertices(),
        mesh.quadCount(),
        mesh.translucentQuads(),
        mesh.bounds());
  }

  @Test
  void tilesDrawnAsSkinsFromTheSharedBuffersLookAsTheSameTilesDrawnOneByOne() throws Exception {
    var meshes = new TestScene().meshes();

    var whole = picture(meshes);
    var skins = picture(meshes.stream().map(SkinArenaTest::asSkin).toList());

    int different = 0;
    int covered = 0;
    int background = new Color(0.1f, 0.2f, 0.3f).getRGB() & 0xffffff;
    for (int y = 0; y < SIZE; y++) {
      for (int x = 0; x < SIZE; x++) {
        int a = whole.getRGB(x, y) & 0xffffff;
        if (a != background) covered++;
        if (a != (skins.getRGB(x, y) & 0xffffff)) different++;
      }
    }
    assertTrue(covered > SIZE * SIZE / 40, "the scene is in the picture: " + covered);
    assertTrue(different < SIZE * SIZE / 200, different + " pixels differ");
    // The few small skins of this scene are in buffers of the least size, not of the most.
    assertTrue(bufferBytes > 0, "the skins are in the shared buffers");
    assertTrue(
        bufferBytes <= 4L * SkinArena.GROWTH_VERTICES * SkinArena.VERTEX_BYTES,
        bufferBytes + " bytes of buffers");
  }

  /// A skin of as many quads as fill one step of a buffer, none of which covers a pixel.
  private static TileMesh filler(int index) {
    int quads = SkinArena.GROWTH_VERTICES / 4;
    return new TileMesh(
        "filler-" + index,
        TilePlan.SKIN,
        ByteBuffer.allocateDirect(quads * 4 * TileMesh.VERTEX_BYTES),
        quads,
        new Bounds(64 * index, 192, 0, 1));
  }

  @Test
  void theSkinsOfABufferThatHasGrownAreStillDrawn() throws Exception {
    var skins = new TestScene().meshes().stream().map(SkinArenaTest::asSkin).toList();
    for (var skin : skins) {
      // The fillers are of the block of tiles the scene is in, so they share its buffer.
      assertEquals(0, Math.floorDiv(skin.bounds().ox(), 256), skin.key());
      assertEquals(0, Math.floorDiv(skin.bounds().oz(), 256), skin.key());
    }
    var alone = picture(skins);
    long least = bufferBytes;

    // Each filler is a step of the buffer, so the buffer the scene's skins went into first is
    // made larger three times after them.
    var crowded = new ArrayList<>(skins);
    for (int index = 0; index < 3; index++) crowded.add(filler(index));
    var grown = picture(crowded);

    assertTrue(
        bufferBytes >= least + 3L * SkinArena.GROWTH_VERTICES * SkinArena.VERTEX_BYTES,
        "the buffers grew from " + least + " to " + bufferBytes);
    int covered = 0;
    int background = new Color(0.1f, 0.2f, 0.3f).getRGB() & 0xffffff;
    for (int y = 0; y < SIZE; y++) {
      for (int x = 0; x < SIZE; x++) {
        if ((alone.getRGB(x, y) & 0xffffff) != background) covered++;
        assertEquals(alone.getRGB(x, y), grown.getRGB(x, y), "the pixel at " + x + ", " + y);
      }
    }
    assertTrue(covered > SIZE * SIZE / 40, "the scene is in the picture: " + covered);
  }

  @Test
  void aSkinThatIsGoneIsNotDrawnAgainWhenItsBufferGrows() throws Exception {
    var skins = new TestScene().meshes().stream().map(SkinArenaTest::asSkin).toList();
    assertEquals(2, skins.size());
    var kept = List.of(skins.get(0));
    var alone = picture(kept);

    // Both skins, and then the first with fillers in place of the second, which make the buffer
    // larger while the mesh of the second is still held here.
    var crowded = new ArrayList<>(kept);
    for (int index = 0; index < 3; index++) crowded.add(filler(index));
    var after = picture(skins, crowded, List.of());

    for (int y = 0; y < SIZE; y++)
      for (int x = 0; x < SIZE; x++)
        assertEquals(alone.getRGB(x, y), after.getRGB(x, y), "the pixel at " + x + ", " + y);
  }

  /// The source has dropped a skin and the collector has taken its mesh, and the scene has not
  /// taken the skin out yet when its buffer grows for the tiles that came in its place. There is no
  /// mesh to write again, so its room is left as zeros and nothing fails. The collector takes a
  /// mesh when it likes, so the arena's hold on the second skin is one the test lets go of.
  @Test
  void aBufferGrowsOverASkinWhoseMeshTheCollectorHasTaken() throws Exception {
    var skins = new TestScene().meshes().stream().map(SkinArenaTest::asSkin).toList();
    assertEquals(2, skins.size());
    var kept = List.of(skins.get(0));
    var alone = picture(kept);

    var taken = new java.util.concurrent.atomic.AtomicBoolean();
    var asked = new java.util.concurrent.atomic.AtomicInteger();
    var dropped = skins.get(1);
    SkinArena.holding =
        mesh ->
            mesh != dropped
                ? SkinArena.weakly(mesh)
                : () -> {
                  if (!taken.get()) return mesh;
                  asked.incrementAndGet();
                  return null;
                };
    betweenPictures = () -> taken.set(true);
    try {
      var crowded = new ArrayList<>(kept);
      for (int index = 0; index < 3; index++) crowded.add(filler(index));
      // The picture fails on anything the render thread throws.
      var after = picture(skins, crowded, List.of());

      assertTrue(asked.get() > 0, "the buffer grew while the skin was still in it");
      for (int y = 0; y < SIZE; y++)
        for (int x = 0; x < SIZE; x++)
          assertEquals(alone.getRGB(x, y), after.getRGB(x, y), "the pixel at " + x + ", " + y);
    } finally {
      SkinArena.holding = SkinArena::weakly;
      betweenPictures = () -> {};
    }
  }

  /// A buffer that grows is written again whole, and those bytes are sent to the graphics card as
  /// much as a skin's own. The frames count them, since what a frame may send is counted in bytes.
  @Test
  void theBytesABufferWritesAgainWhenItGrowsAreCountedAsSent() throws Exception {
    var skins = new TestScene().meshes().stream().map(SkinArenaTest::asSkin).toList();
    picture(skins);
    long own = 0;
    for (var skin : skins) own += (long) skin.quadCount() * 4 * SkinArena.VERTEX_BYTES;
    assertEquals(own, sentBytes.get(), "with no growth, the skins and nothing more");

    var crowded = new ArrayList<>(skins);
    for (int index = 0; index < 3; index++) crowded.add(filler(index));
    picture(crowded);
    long step = (long) SkinArena.GROWTH_VERTICES * SkinArena.VERTEX_BYTES;
    // The buffer grows for each filler but the last to fit, and what it held is sent again each
    // time: the scene's skins every time and the first filler at least once.
    long again = sentBytes.get() - own - 3 * step;
    assertTrue(again >= step + 2 * own, again + " bytes were counted for growth");
  }

  /// A mesh of one quad that is the floor under a tile, wide enough to fill the picture.
  private static TileMesh floor(int detail) {
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{-100, -100}, {-100, 164}, {164, 164}, {164, -100}};
    for (int[] corner : corners) {
      vertices.putShort((short) (corner[0] * VertexLayout.UNITS)).putShort((short) 0);
      vertices.putShort((short) (corner[1] * VertexLayout.UNITS)).putInt(0);
      vertices.putShort((short) (TileMesh.UNTEXTURED | VertexLayout.FLAG_BACKSTOP));
      // A tint no theme has, which a floor is not drawn in.
      vertices.put((byte) 255).put((byte) 0).put((byte) 255).put((byte) 255);
    }
    vertices.flip();
    return new TileMesh("floor", detail, vertices, 1, new Bounds(0, 0, 0, 1));
  }

  @Test
  void theFloorUnderATileIsTheThemesInkWithNoShadingAsAWholeTileAndAsASkin() throws Exception {
    for (var theme : Theme.values()) {
      var marks = new AtomicReference<List<Integer>>();
      var ink = new AtomicReference<Color>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        marks.set(MarkStyle.fromTheme());
        ink.set(StudioTheme.color("brand-ink"));
      });
      for (int detail : new int[] {TilePlan.WHOLE, TilePlan.SKIN}) {
        var picture = picture(List.of(floor(detail)), null, marks.get());

        assertEquals(
            ink.get().getRGB() & 0xffffff,
            picture.getRGB(SIZE / 2, SIZE / 2) & 0xffffff,
            theme + ", detail " + detail);
      }
    }
  }

  @Test
  void aBufferIsAsLargeAsItsSkinsNeedInStepsAndNeverMoreThanItsMost() {
    int step = SkinArena.GROWTH_VERTICES;
    assertEquals(step, SkinArena.grown(0, 256, 8 * step), "the first skin makes the least buffer");
    assertEquals(step, SkinArena.grown(step, step, 8 * step), "room that is there is used");
    assertEquals(2 * step, SkinArena.grown(step, step + 256, 8 * step));
    assertEquals(5 * step, SkinArena.grown(step, 4 * step + 1, 8 * step), "enough in one go");
    assertEquals(
        6 * step, SkinArena.grown(4 * step, 4 * step + 256, 8 * step), "half as much again");
    assertEquals(8 * step, SkinArena.grown(7 * step, 8 * step, 8 * step));
    assertEquals(-1, SkinArena.grown(7 * step, 8 * step + 256, 8 * step), "no room past the most");
    assertEquals(step + 512, SkinArena.grown(step, step + 256, step + 512), "cut at the most");
  }

  /// Growing writes again everything a buffer holds. A buffer filled a small skin at a time, to the
  /// most the opaque quads of a block may have, writes again little more than twice that most in
  /// all, where one grown a step at a time wrote four times it.
  @Test
  void aBufferFilledToItsMostWritesAgainLittleMoreThanTwiceWhatItHolds() {
    int most = 288 * 1024;
    int capacity = 0;
    long writtenAgain = 0;
    int growths = 0;
    for (int held = 0; held + 256 <= most; held += 256) {
      int next = SkinArena.grown(capacity, held + 256, most);
      assertTrue(next >= held + 256, "room for the skin");
      if (next != capacity) {
        writtenAgain += held;
        growths++;
        capacity = next;
      }
    }
    assertEquals(most, capacity);
    // Half as much again each time is twice the most in all, and rounding up to whole steps adds
    // a little to it.
    assertTrue(writtenAgain <= 9L * most / 4, writtenAgain + " vertices written again");
    assertTrue(growths <= 6, growths + " growths");
  }
}
