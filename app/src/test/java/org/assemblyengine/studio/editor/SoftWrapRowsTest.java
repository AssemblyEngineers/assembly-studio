package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Soft wrap keeps the caret, highlights and line titles on the text they belong to, never starts a
/// row with the punctuation that closes the value before it or the "=" that binds it, and starts
/// every continuation row at its line's indent, where its text is painted.
class SoftWrapRowsTest {
  private static final String SOURCE =
      """
      earthwork grade {
        areas = [
        pads = [{ box = { min = [6, -64, 6] max = [7, -56, 7] } level = -60 }, { box = { min = [10, -64, 11] max = [11, -56, 11] } level = -54 }]
        points = [[4, 0, 4], [8, 0, 4], [7, 0, 8], [12, 0, 9], [13, 0, 12], [9, 0, 14], [4, 0, 11]]
      }
      """;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void wrappedRowsSitWhereTheirTextIsPainted(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        var plain = area(theme, false);
        var wrapped = area(theme, true);
        for (int line = 0; line < 2; line++) {
          int start = wrapped.getLineStartOffset(line);
          int end = wrapped.getLineEndOffset(line) - 1;
          assertEquals(
              plain.modelToView2D(start).getBounds(),
              wrapped.modelToView2D(start).getBounds(),
              "line " + (line + 1) + " starts where the unwrapped editor puts it");
          // The line's title is drawn after its last character, on that character's row.
          assertEquals(
              plain.modelToView2D(end).getBounds(), wrapped.modelToView2D(end).getBounds());
        }
        int pads = wrapped.getLineStartOffset(2);
        int padsEnd = wrapped.getLineEndOffset(2) - 1;
        for (int offset = pads; offset < padsEnd; offset++) {
          var box = wrapped.modelToView2D(offset).getBounds();
          int hit = wrapped.viewToModel2D(new Point(box.x + box.width / 2, box.y + box.height / 2));
          assertEquals(offset, hit, "a click lands on the character drawn there");
        }
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void rowsNeverStartWithClosingPunctuation(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        var wrapped = area(theme, true);
        for (int line : new int[] {2, 3}) {
          var rows = rows(wrapped, line);
          assertTrue(rows.size() > 1, "the line wraps: " + rows);
          for (var row : rows) {
            assertFalse(row.isBlank(), rows.toString());
            char first = row.charAt(0);
            assertFalse(",;)]}=".indexOf(first) >= 0, "a row starts with " + first + ": " + rows);
          }
          assertEquals(SOURCE.lines().toList().get(line), String.join("", rows), "no text is lost");
        }
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void continuationRowsStartAtTheIndentOfTheirLine(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        var wrapped = area(theme, true);
        var image =
            new BufferedImage(wrapped.getWidth(), wrapped.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        wrapped.paint(graphics);
        graphics.dispose();
        int background = wrapped.getBackground().getRGB();
        int space = wrapped.getFontMetrics(wrapped.getFont()).charWidth(' ');
        for (int line : new int[] {2, 3}) {
          int start = wrapped.getLineStartOffset(line);
          // Both lines are indented two spaces.
          int indent = wrapped.modelToView2D(start).getBounds().x + 2 * space;
          assertEquals(indent, wrapped.modelToView2D(start + 2).getBounds().x);
          var starts = rowStarts(wrapped, line);
          assertTrue(starts.size() > 1, "the line wraps");
          for (int row : starts.subList(1, starts.size())) {
            var at = wrapped.modelToView2D(row).getBounds();
            assertEquals(indent, at.x, "a continuation row starts at its line's indent");
            int ink = -1;
            for (int x = 0; x < image.getWidth() && ink < 0; x++)
              for (int y = at.y; y < at.y + at.height && ink < 0; y++)
                if (image.getRGB(x, y) != background) ink = x;
            assertTrue(
                ink >= indent - 1 && ink < indent + space,
                "the row's text is painted at the indent " + indent + ", not at " + ink);
            var hit = wrapped.viewToModel2D(new Point(at.x + 1, at.y + at.height / 2));
            assertEquals(row, hit, "a click at the indent lands on the row's first character");
          }
        }
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  private static InlineSourceArea area(Theme theme, boolean wrap) {
    StudioTheme.install(theme);
    var area = new InlineSourceArea(SOURCE);
    AeEditor.style(area);
    area.setSyntaxEditingStyle(AeTokenMaker.STYLE);
    var scroll = new RTextScrollPane(area);
    area.setLineWrap(wrap);
    scroll.setSize(420, 400);
    scroll.doLayout();
    scroll.getViewport().doLayout();
    area.setSize(area.getPreferredSize());
    return area;
  }

  private static List<String> rows(InlineSourceArea area, int line) throws Exception {
    int start = area.getLineStartOffset(line);
    int end = area.getLineEndOffset(line) - 1;
    var text = area.getText();
    var rows = new ArrayList<String>();
    var row = new StringBuilder();
    int y = (int) area.modelToView2D(start).getY();
    for (int offset = start; offset < end; offset++) {
      int next = (int) area.modelToView2D(offset).getY();
      if (next != y) {
        rows.add(row.toString());
        row.setLength(0);
        y = next;
      }
      row.append(text.charAt(offset));
    }
    rows.add(row.toString());
    return rows;
  }

  private static List<Integer> rowStarts(InlineSourceArea area, int line) throws Exception {
    int start = area.getLineStartOffset(line);
    int end = area.getLineEndOffset(line) - 1;
    var starts = new ArrayList<Integer>(List.of(start));
    int y = (int) area.modelToView2D(start).getY();
    for (int offset = start + 1; offset < end; offset++) {
      int next = (int) area.modelToView2D(offset).getY();
      if (next != y) starts.add(offset);
      y = next;
    }
    return starts;
  }
}
