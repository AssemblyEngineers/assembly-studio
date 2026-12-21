package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

class PreviewReadinessTest {
  private static final Rectangle AREA = new Rectangle(20, 20, 120, 80);

  @Test
  void aClearColorUnderAnOverlayIsBlank() {
    var image = new BufferedImage(200, 120, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.setColor(Color.DARK_GRAY);
    graphics.fillRect(0, 0, 200, 120);
    graphics.setColor(Color.PINK);
    graphics.drawRect(40, 40, 30, 30);
    graphics.dispose();
    assertNotNull(PreviewReadiness.blank(image, AREA));
  }

  @Test
  void colorsOutsideTheViewDoNotMakeItDrawn() {
    var image = shaded();
    for (int y = AREA.y; y < AREA.y + AREA.height; y++)
      for (int x = AREA.x; x < AREA.x + AREA.width; x++) image.setRGB(x, y, 0);
    assertNotNull(PreviewReadiness.blank(image, AREA));
  }

  @Test
  void aShadedSceneIsDrawn() {
    assertNull(PreviewReadiness.blank(shaded(), AREA));
  }

  @Test
  void aViewWithNoAreaIsAFailure() {
    assertNotNull(PreviewReadiness.blank(shaded(), new Rectangle(500, 500, 10, 10)));
  }

  private static BufferedImage shaded() {
    var image = new BufferedImage(200, 120, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < 120; y++)
      for (int x = 0; x < 200; x++) image.setRGB(x, y, x << 16 | y << 8 | 60);
    return image;
  }
}
