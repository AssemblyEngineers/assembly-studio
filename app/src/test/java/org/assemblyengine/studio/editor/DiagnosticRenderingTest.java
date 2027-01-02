package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DiagnosticRenderingTest {
  private static final Path FILE = Path.of("use.ae");
  private static final String SOURCE = "shadow bust { mode = 0 on = floor }\n";
  private static final int RANGE_START = 7;
  private static final int RANGE_END = 11;
  private static final int WIDTH = 640;
  private static final int HEIGHT = 120;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void errorRangeIsUnderlined(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var diagnostics =
          new AtomicReference<>(
              List.of(
                  diagnostic("AE3003", "unknown_read", "bust cannot be lowered: unknown_read.")));
      var editor = new AeEditor(FILE, SOURCE, serverWithDiagnostics(diagnostics));
      try {
        var area = editor.area();
        area.setSize(WIDTH, HEIGHT);
        area.doLayout();
        editor.refresh();
        assertErrorNotice(area);
        assertUnderline(area, theme);
        assertSolveFindingNotices(editor, diagnostics);
        diagnostics.set(List.of());
        editor.refresh();
        assertTrue(area.getParserNotices().isEmpty());
        assertEquals(SOURCE, area.getText());
      } finally {
        editor.dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void relatedMarksAreLighterAndDisappearWithThePrimary(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var range = new LanguageServer.Diagnostic.SourceRange(0, RANGE_START, RANGE_END);
      var link = new FindingPlace(FILE, range, "Also named bust", SOURCE);
      var evidence = new LanguageServer.Diagnostic.Evidence(0, "First name", List.of(link), "bust");
      var primary =
          new LanguageServer.Diagnostic(
              "first.ae",
              0,
              0,
              4,
              1,
              "AE2005",
              null,
              null,
              "Repeated name",
              null,
              "",
              "",
              null,
              true,
              null,
              null,
              null,
              evidence);
      var diagnostics = new AtomicReference<>(List.of(primary));
      var editor = new AeEditor(FILE, SOURCE, serverWithDiagnostics(diagnostics));
      try {
        editor.refresh();
        var notice = editor.area().getParserNotices().getFirst();
        assertEquals(RANGE_START, notice.getOffset());
        assertEquals(4, notice.getLength());
        assertEquals(StudioTheme.color("text-secondary"), notice.getColor());
        assertTrue(notice.getToolTipText().contains("Also named bust"));
        diagnostics.set(List.of());
        editor.refresh();
        assertTrue(editor.area().getParserNotices().isEmpty());
      } finally {
        editor.dispose();
      }
    });
  }

  private static LanguageServer.Diagnostic diagnostic(String code, String cause, String message) {
    return new LanguageServer.Diagnostic(
        FILE.toString(), 0, RANGE_START, RANGE_END, 1, code, null, cause, message);
  }

  private static LanguageServer serverWithDiagnostics(
      AtomicReference<List<LanguageServer.Diagnostic>> diagnostics) {
    var empty = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("diagnostics")
                    ? diagnostics.get()
                    : method.invoke(empty, args));
  }

  private static void assertErrorNotice(RSyntaxTextArea area) {
    var notices = area.getParserNotices();
    assertEquals(1, notices.size());
    var notice = notices.getFirst();
    assertEquals(RANGE_START, notice.getOffset());
    assertEquals(RANGE_END - RANGE_START, notice.getLength());
    assertTrue(notice.getToolTipText().contains("unknown_read"));
  }

  private static void assertUnderline(RSyntaxTextArea area, Theme theme) {
    var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      area.paint(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var out = Path.of(System.getProperty("studio.screenshots"));
      Files.createDirectories(out);
      ImageIO.write(
          image,
          "png",
          out.resolve("diagnostic-range-" + theme.name().toLowerCase(Locale.ROOT) + ".png")
              .toFile());
      Rectangle start = area.modelToView2D(RANGE_START).getBounds();
      Rectangle end = area.modelToView2D(RANGE_END).getBounds();
      int bottom = start.y + start.height;
      int pixels = 0;
      int color = StudioTheme.color("danger-text").getRGB();
      for (int y = bottom - 4; y < bottom; y++) {
        for (int x = start.x; x < end.x; x++) {
          if (image.getRGB(x, y) == color) pixels++;
        }
      }
      assertTrue(pixels > 8, "Expected visible error underline, found " + pixels + " pixels");
    } catch (IOException | BadLocationException failure) {
      throw new AssertionError("Could not inspect the diagnostic underline", failure);
    }
  }

  private static void assertSolveFindingNotices(
      AeEditor editor, AtomicReference<List<LanguageServer.Diagnostic>> diagnostics) {
    for (String cause : Arrays.asList("stale", "absent", "invalid", null)) {
      diagnostics.set(List.of(diagnostic("AE3005", cause, "Solve finding.")));
      editor.refresh();
      assertEquals(
          "stale".equals(cause) || "absent".equals(cause) ? 0 : 1,
          editor.area().getParserNotices().size(),
          "AE3005 cause: " + cause);
    }
  }
}
