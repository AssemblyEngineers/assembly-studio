package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DiagnosticRenderingTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void errorRangeIsUnderlined(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var empty = new UnavailableLanguageServer();
      var diagnostic =
          new LanguageServer.Diagnostic(
              "use.ae",
              0,
              7,
              11,
              1,
              "AE3003",
              null,
              "unknown_read",
              "bust cannot be lowered: unknown_read.");
      var diagnostics = new java.util.concurrent.atomic.AtomicReference<>(List.of(diagnostic));
      var server =
          (LanguageServer)
              Proxy.newProxyInstance(
                  LanguageServer.class.getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      method.getName().equals("diagnostics")
                          ? diagnostics.get()
                          : method.invoke(empty, args));
      var editor = new AeEditor(Path.of("use.ae"), "shadow bust { mode = 0 on = floor }\n", server);
      try {
        var area = editor.area();
        area.setSize(640, 120);
        area.doLayout();
        editor.refresh();
        assertEquals(1, area.getParserNotices().size());
        assertEquals(7, area.getParserNotices().getFirst().getOffset());
        assertEquals(4, area.getParserNotices().getFirst().getLength());
        assertTrue(area.getParserNotices().getFirst().getToolTipText().contains("unknown_read"));
        var image = new BufferedImage(640, 120, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        area.paint(graphics);
        graphics.dispose();
        try {
          var out = Path.of(System.getProperty("studio.screenshots"));
          Files.createDirectories(out);
          ImageIO.write(
              image,
              "png",
              out.resolve(
                      "diagnostic-range-"
                          + theme.name().toLowerCase(java.util.Locale.ROOT)
                          + ".png")
                  .toFile());
          var bounds = area.modelToView2D(7).getBounds();
          var end = area.modelToView2D(11).getBounds();
          int pixels = 0;
          int color = StudioTheme.color("danger-text").getRGB();
          for (int y = bounds.y + bounds.height - 4; y < bounds.y + bounds.height; y++) {
            for (int x = bounds.x; x < end.x; x++) if (image.getRGB(x, y) == color) pixels++;
          }
          assertTrue(pixels > 8, "Expected visible error underline, found " + pixels + " pixels");
        } catch (java.io.IOException | javax.swing.text.BadLocationException e) {
          throw new RuntimeException(e);
        }
        for (String cause : java.util.Arrays.asList("stale", "absent", "invalid", null)) {
          diagnostics.set(
              List.of(
                  new LanguageServer.Diagnostic(
                      "use.ae", 0, 7, 11, 1, "AE3005", null, cause, "Solve finding.")));
          editor.refresh();
          assertEquals(
              "stale".equals(cause) || "absent".equals(cause) ? 0 : 1,
              area.getParserNotices().size(),
              "AE3005 cause: " + cause);
        }
        diagnostics.set(List.of());
        editor.refresh();
        assertTrue(area.getParserNotices().isEmpty());
        assertEquals("shadow bust { mode = 0 on = floor }\n", area.getText());
      } finally {
        editor.dispose();
      }
    });
  }
}
