package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import org.junit.jupiter.api.Test;

class AppIconTest {
  @Test
  void everySizeIsSquareAndInOrder() {
    var widths = AppIcon.images().stream().map(image -> image.getWidth(null)).toList();
    assertEquals(List.of(16, 32, 64, 128, 256, 512), widths);
    for (var image : AppIcon.images()) {
      assertEquals(image.getWidth(null), image.getHeight(null));
    }
  }

  @Test
  void theImagesAreLoadedOnce() {
    assertSame(AppIcon.images(), AppIcon.images());
  }
}
