package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.junit.jupiter.api.Test;

/// Show source change with soft wrap on: a change from the start of one wrapped row to the end of
/// the next is as wide as the editor, yet its rows fit, so when only its first row shows it is
/// offered and shown whole (round ten blind comparison, workflow 8).
class SourceChangeMarksTest {
  @Test
  void aChangeAcrossWrappedRowsPastTheBottomIsShownWhole() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        // One long word, so its rows break at characters and run to the editor's right edge.
        var text = "note\n".repeat(30) + "a".repeat(600) + "\n" + "note\n".repeat(30);
        var area = new RSyntaxTextArea(text);
        area.setLineWrap(true);
        var scroll = new RTextScrollPane(area);
        var marks = new SourceChangeMarks[1];
        marks[0] = new SourceChangeMarks(scroll, () -> marks[0].reveal(), () -> {});
        var focused = new java.awt.Component[1];
        marks[0].focusRequest(component -> focused[0] = component);
        marks[0].setSize(320, 120);
        for (int pass = 0; pass < 3; pass++) {
          marks[0].doLayout();
          scroll.getViewport().doLayout();
        }
        var viewport = scroll.getViewport();
        int width = viewport.getExtentSize().width;
        // The change starts a row of the long line and ends that row's next one.
        int long0 = text.indexOf('a');
        int start = long0 + 1;
        while (rect(area, start).y == rect(area, long0).y) start++;
        int end = start + 1;
        while (rect(area, end).y == rect(area, start).y) end++;
        while (rect(area, end + 1).y == rect(area, end).y) end++;
        var first = rect(area, start);
        var last = rect(area, end);
        assertTrue(last.y > first.y, "the change wraps onto the next row");
        assertTrue(
            last.getMaxX() - first.x + StudioTheme.px("space-16") > width,
            "the change is as wide as the editor: " + first + last + " in " + width);

        marks[0].mark(List.of(new TextPatch.Change(start, start, text.substring(start, end))));
        viewport.setViewPosition(new Point(0, first.y + first.height - viewport.getHeight()));
        var visible = viewport.getViewRect();
        assertTrue(visible.contains(first), "only the first row shows: " + first + visible);
        assertFalse(visible.contains(last));
        assertNull(marks[0].revealUnavailableReason(), "Show source change is offered");

        marks[0].reveal();
        assertEquals(start, area.getCaretPosition(), "the caret goes to the change");
        assertSame(area, focused[0], "focus goes to the editor");
        visible = viewport.getViewRect();
        assertTrue(visible.contains(first.union(last)), "the change is shown whole: " + visible);
        assertEquals(
            "No source change is outside the editor view.", marks[0].revealUnavailableReason());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  private static Rectangle rect(RSyntaxTextArea area, int offset) throws Exception {
    return area.modelToView2D(offset).getBounds();
  }
}
