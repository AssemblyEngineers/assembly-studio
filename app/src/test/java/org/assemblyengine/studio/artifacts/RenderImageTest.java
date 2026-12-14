package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderImageTest {
  private static final String PLAN = "p-0000000000000001";
  @TempDir Path site;

  @Test
  void decodesBothRealEngineImagesAndRejectsAChangedPngOrRecordedHash() throws Exception {
    Path directory = RealRenderFixture.install(site);
    var index = RenderInspection.inspect(site, RealRenderFixture.PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, index.status(), index.reason());
    for (var item : index.entries()) {
      var entry = (RenderInspection.Rendered) item;
      var decoded = RenderImage.read(site, RealRenderFixture.PLAN, entry);
      assertEquals(RenderImage.Status.UNVERIFIED, decoded.status(), decoded.reason());
      assertNotNull(decoded.image());
      assertEquals(1600, decoded.image().getWidth());
      assertEquals(900, decoded.image().getHeight());
      var expected = javax.imageio.ImageIO.read(directory.resolve(entry.filename()).toFile());
      for (int y : new int[] {0, 225, 450, 675, 899})
        for (int x : new int[] {0, 400, 800, 1200, 1599})
          assertEquals(expected.getRGB(x, y), decoded.image().getRGB(x, y), entry.filename());
      var wrongHash =
          new RenderInspection.Rendered(
              entry.view(),
              entry.image(),
              new RenderInspection.Provenance(
                  entry.provenance().assets(), "sha256:" + "0".repeat(64)),
              entry.frame(),
              entry.counts());
      var invalid = RenderImage.read(site, RealRenderFixture.PLAN, wrongHash);
      assertEquals(RenderImage.Status.MALFORMED, invalid.status());
      assertEquals("Render SHA-256 does not match image", invalid.reason());
      Path file = directory.resolve(entry.filename());
      byte[] changed = Files.readAllBytes(file);
      changed[changed.length - 1] ^= 1;
      Files.write(file, changed);
      assertEquals(
          RenderImage.Status.MALFORMED,
          RenderImage.read(site, RealRenderFixture.PLAN, entry).status());
    }
  }

  @Test
  void decodesSelectedPngWithoutClaimingVerification() throws Exception {
    var image = new BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB);
    image.setRGB(5, 7, 0x123456);
    var file = imagePath();
    Files.createDirectories(file.getParent());
    Files.write(file, RenderPngTest.encode(image));
    var result = RenderImage.read(site, PLAN, entry("iso", "after"));
    assertEquals(RenderImage.Status.UNVERIFIED, result.status());
    assertNotNull(result.image());
    assertEquals(0x123456, result.image().getRGB(5, 7) & 0xffffff);
  }

  @Test
  void rejectsBadPathsAndBoundedOrInvalidImages() throws Exception {
    assertEquals(
        RenderImage.Status.REFUSED,
        RenderImage.read(site, PLAN, entry("../escape", "after")).status());
    assertEquals(
        RenderImage.Status.REFUSED,
        RenderImage.read(site, "../escape", entry("iso", "after")).status());
    assertEquals(
        RenderImage.Status.REFUSED, RenderImage.read(site, PLAN, entry("iso", "other")).status());
    assertEquals(
        RenderImage.Status.ABSENT, RenderImage.read(site, PLAN, entry("iso", "after")).status());
    var file = imagePath();
    Files.createDirectories(file.getParent());
    Files.write(file, new byte[16 * 1024 * 1024 + 1]);
    assertEquals(
        RenderImage.Status.REFUSED, RenderImage.read(site, PLAN, entry("iso", "after")).status());
    Files.write(file, new byte[] {1, 2, 3});
    assertEquals(
        RenderImage.Status.MALFORMED, RenderImage.read(site, PLAN, entry("iso", "after")).status());
    var header = new byte[33];
    System.arraycopy(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10}, 0, header, 0, 8);
    ByteBuffer.wrap(header)
        .putInt(8, 13)
        .putInt(12, 0x49484452)
        .putInt(16, Integer.MAX_VALUE)
        .putInt(20, Integer.MAX_VALUE);
    header[24] = 8;
    header[25] = 2;
    Files.write(file, header);
    assertEquals(
        RenderImage.Status.MALFORMED, RenderImage.read(site, PLAN, entry("iso", "after")).status());
  }

  @Test
  void interruptedAdmissionPreservesInterrupt() {
    Thread.currentThread().interrupt();
    try {
      assertEquals(
          RenderImage.Status.REFUSED, RenderImage.read(site, PLAN, entry("iso", "after")).status());
      org.junit.jupiter.api.Assertions.assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void refusesStaticSymlink() throws Exception {
    var file = imagePath();
    Files.createDirectories(file.getParent());
    var target = site.resolve("outside.png");
    Files.write(target, new byte[] {1});
    Files.createSymbolicLink(file, target);
    assertEquals(
        RenderImage.Status.REFUSED, RenderImage.read(site, PLAN, entry("iso", "after")).status());
  }

  @Test
  void distinguishesUnreadableImageFromMissingImage() throws Exception {
    var file = imagePath();
    Files.createDirectories(file);
    var chosen = entry("iso", "after");
    var unreadable = RenderImage.read(site, PLAN, chosen);
    assertEquals(RenderImage.Status.UNREADABLE, unreadable.status());
    assertNotNull(unreadable.reason());
    Files.delete(file);
    assertEquals(RenderImage.Status.ABSENT, RenderImage.read(site, PLAN, chosen).status());
  }

  private Path imagePath() {
    return site.resolve(".ae/plans/" + PLAN + "/renders/iso.after.png");
  }

  private static RenderInspection.Rendered entry(String view, String image) {
    var origin = new RenderInspection.Position(0, 0, 0);
    return new RenderInspection.Rendered(
        view,
        image,
        new RenderInspection.Provenance("assets", "8000000000000000"),
        new RenderInspection.Frame(origin, origin),
        new RenderInspection.Counts(0, 0, 0, 0));
  }
}
