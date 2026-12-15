package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.Level;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LevelGripTest {
  private static final LevelGrip.Footprint AREA = new LevelGrip.Footprint(0, 10, 0, 10);
  private static final Rectangle CLIP = new Rectangle(0, 0, 280, 220);

  @BeforeAll
  static void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void topCaptionMovesBelowTheAnchorWhenTheRoomAboveIsOccupied() {
    var g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
    try {
      g.setFont(StudioTheme.font("ui-caption"));
      var mark =
          grip()
              .mark(
                  AREA,
                  ViewMode.PLAN,
                  (x, y, z) -> new double[] {120, 110},
                  g.getFontMetrics(),
                  CLIP,
                  0,
                  box -> box.getCenterY() <= 110);
      assertNotNull(mark);
      assertNull(mark.plane());
      assertNull(mark.line());
      assertTrue(CLIP.contains(mark.label()));
      assertTrue(mark.label().getCenterY() > mark.y());
      assertTrue(mark.hit((int) mark.label().getCenterX(), (int) mark.label().getCenterY()));
    } finally {
      g.dispose();
    }
  }

  @Test
  void sceneRangeKeepsBothEndLabelsAndEveryBracketSegmentHittable() {
    var g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
    try {
      g.setFont(StudioTheme.font("ui-caption"));
      var mark =
          grip()
              .mark(
                  AREA,
                  new LevelGrip.Range(2, 18),
                  ViewMode.SCENE,
                  (x, y, z) -> new double[] {120 + x + z, 200 - y * 10 + z},
                  g.getFontMetrics(),
                  CLIP,
                  0,
                  box -> false);
      assertNotNull(mark);
      assertNotNull(mark.plane());
      assertNotNull(mark.bracket());
      assertEquals(
          List.of("18", "2", "Reachable"),
          mark.rangeLabels().stream().map(LevelGrip.RangeLabel::text).toList());
      assertEquals(5, mark.bracketHits().size());
      for (var segment : mark.bracketHits()) {
        int x = (int) Math.round((segment.x1 + segment.x2) / 2);
        int y = (int) Math.round((segment.y1 + segment.y2) / 2);
        assertTrue(mark.hit(x, y));
      }
    } finally {
      g.dispose();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void refusalMutesAFocusedLevelAnchorWhileKeepingItsCaption(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var grip = grip();
    int x = 120, y = 110;
    var before = new BufferedImage(CLIP.width, CLIP.height, BufferedImage.TYPE_INT_RGB);
    var g = before.createGraphics();
    LevelGrip.Mark mark;
    try {
      mark =
          grip.mark(
              AREA,
              ViewMode.PLAN,
              (wx, wy, wz) -> new double[] {x, y},
              g.getFontMetrics(StudioTheme.font("ui-caption")),
              CLIP,
              0,
              box -> false);
      assertNotNull(mark);
      grip.paint(g, mark, new GripPaint(true, GripPaint.Pointer.HOVERING, false, false));
    } finally {
      g.dispose();
    }

    var after = new BufferedImage(CLIP.width, CLIP.height, BufferedImage.TYPE_INT_RGB);
    var refused = after.createGraphics();
    try {
      grip.paint(refused, mark, new GripPaint(true, GripPaint.Pointer.HOVERING, false, true));
    } finally {
      refused.dispose();
    }
    assertEquals(StudioTheme.color("cad-selection").getRGB(), before.getRGB(x, y));
    assertEquals(StudioTheme.color("surface-canvas").getRGB(), after.getRGB(x, y));
    int radius = StudioTheme.px("cad-handle") / 2;
    assertEquals(StudioTheme.color("danger-text").getRGB(), after.getRGB(x, y - radius));
    assertArrayEquals(pixels(before, mark.label()), pixels(after, mark.label()));
    View3dPaneTest.write(after, "level-grip-refused-focus-" + theme.id());
  }

  private static int[] pixels(BufferedImage image, Rectangle bounds) {
    return image.getRGB(bounds.x, bounds.y, bounds.width, bounds.height, null, 0, bounds.width);
  }

  private static LevelGrip grip() {
    return new LevelGrip(
        new Level(
            new LevelId("pad", 0, "level"),
            "Level",
            MemberType.INTEGER,
            Optional.of(new MemberValue.IntegerValue(4))));
  }
}
