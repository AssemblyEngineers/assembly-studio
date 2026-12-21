package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rtextarea.GutterIconInfo;
import org.junit.jupiter.api.Test;

class TakenGutterTest {
  private static final Path FILE = Path.of("site.ae");
  private static final String SOURCE = "floor {\n}\ngate {\n}\n";

  @Test
  void anElementThatLostCellsGetsAGutterMarkOnItsFirstLine() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var elements = new AtomicReference<List<Element>>(List.of());
      var editor = new AeEditor(FILE, SOURCE, serverWithElements(elements));
      try {
        editor.area().setSize(640, 120);
        editor.area().doLayout();
        editor.refresh();
        assertEquals(0, marksOn(editor, 0).length);

        elements.set(
            List.of(
                new Element(
                    "floor",
                    "cells",
                    "kernel",
                    FILE.toString(),
                    0,
                    1,
                    null,
                    0,
                    1,
                    List.of(new Taken("gate", 3))),
                new Element("gate", "cells", "kernel", FILE.toString(), 2, 3, null)));
        editor.refresh();
        var marks = marksOn(editor, 0);
        assertEquals(1, marks.length);
        assertTrue(marks[0].getToolTip().contains("Lost 3 cells to gate"));
        assertEquals(0, marksOn(editor, 2).length);

        elements.set(List.of());
        editor.refresh();
        assertEquals(0, marksOn(editor, 0).length);
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void theMarksLaneKeepsTheEditorColorAfterTheLookAndFeelRefreshesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      var editor = new AeEditor(FILE, SOURCE, new UnavailableLanguageServer());
      try {
        var scroll = editor.component();
        scroll.setSize(320, 120);
        layOut(scroll);
        // A theme install refreshes open components later, which may be after the editor styled
        // its gutter. The lane then took the panel color and showed as a second band.
        SwingUtilities.updateComponentTreeUI(scroll);
        layOut(scroll);
        var image = new BufferedImage(320, 120, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
          scroll.paint(graphics);
        } finally {
          graphics.dispose();
        }
        assertEquals(StudioTheme.color("surface-editor").getRGB(), image.getRGB(4, 100));
      } finally {
        editor.dispose();
      }
    });
  }

  private static void layOut(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layOut(nested);
  }

  private static GutterIconInfo[] marksOn(AeEditor editor, int line) {
    try {
      int y = editor.area().yForLine(line);
      return editor.component().getGutter().getTrackingIcons(new Point(0, y + 1));
    } catch (BadLocationException e) {
      throw new IllegalStateException(e);
    }
  }

  private static LanguageServer serverWithElements(AtomicReference<List<Element>> elements) {
    var empty = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("elements") ? elements.get() : method.invoke(empty, args));
  }
}
