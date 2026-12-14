package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.lwjgl.opengl.GL11C;

@EnabledOnOs(OS.MAC)
class FrameBufferConcurrencyTest {
  @Test
  @Timeout(60)
  void simultaneousPreviewsKeepTheirOwnColorsWhileContextsReopen() throws Exception {
    var gate = new CyclicBarrier(3);
    try (var renderers = Executors.newFixedThreadPool(gate.getParties())) {
      var red = renderers.submit(() -> draw(gate, 0));
      var green = renderers.submit(() -> draw(gate, 1));
      var blue = renderers.submit(() -> draw(gate, 2));
      red.get(30, TimeUnit.SECONDS);
      green.get(30, TimeUnit.SECONDS);
      blue.get(30, TimeUnit.SECONDS);
    }
  }

  private static Void draw(CyclicBarrier gate, int channel) throws Exception {
    int cycles = gate.getParties() * 3;
    for (int pass = 0; pass < cycles; pass++) {
      try (var context = GlContext.create()) {
        var surface = new FrameBuffer();
        try {
          for (int frame = 0; frame < 4; frame++) {
            surface.resize(321 + frame * 2, 251 + pass % 5);
            surface.bind();
            glClearColor(channel == 0 ? 1 : 0, channel == 1 ? 1 : 0, channel == 2 ? 1 : 0, 1);
            glClear(GL_COLOR_BUFFER_BIT);
            if (frame == 0 && pass == 0) gate.await(10, TimeUnit.SECONDS);
            surface.issue(false, System.nanoTime());
            // Each preview takes a turn checking the pixels. The others close with reads pending.
            if (frame < 3 || pass % gate.getParties() != channel) continue;
            GL11C.glFinish();
            var image =
                new BufferedImage(surface.width(), surface.height(), BufferedImage.TYPE_INT_RGB);
            var ready = surface.newest();
            assertNotNull(ready, context::description);
            surface.copy(ready, image);
            int expected =
                java.util.List.of(Color.RED, Color.GREEN, Color.BLUE).get(channel).getRGB();
            assertEquals(expected, image.getRGB(0, 0), context::description);
            assertEquals(
                expected,
                image.getRGB(surface.width() - 1, surface.height() - 1),
                context::description);
          }
        } finally {
          surface.release();
        }
      }
    }
    return null;
  }
}
