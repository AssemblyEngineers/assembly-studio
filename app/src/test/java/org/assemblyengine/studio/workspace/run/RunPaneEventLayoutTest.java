package org.assemblyengine.studio.workspace.run;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Objects;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.TransferHandler;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class RunPaneEventLayoutTest {
  @Test
  void wrapsOnlyNewRowsUntilTheViewportWidthChanges() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var log = new RunLog();
      var pane = new RunPane(log);
      try {
        var run = log.start("Read events", "", null);
        for (int index = 0; index < RunLog.MAX_EVENTS - 1; index++) append(run, index);
        var events = layoutEvents(pane, 680);
        var viewport = (JViewport) events.getParent();
        assertEquals(viewport.getWidth(), events.getFixedCellWidth());
        var wraps = countWraps(events);
        assertTrue(events.getCellBounds(0, 0).height > StudioTheme.px("row-height-compact"));
        assertEquals(999, wraps.take(), "initial rows");
        assertPaintReusesLayouts(events, viewport, wraps);

        append(run, RunLog.MAX_EVENTS - 1);
        pane.flush();
        events.getCellBounds(0, 0);
        assertEquals(1, wraps.take(), "append");

        for (int dropped = 1; dropped <= 2; dropped++) {
          append(run, RunLog.MAX_EVENTS + dropped - 1);
          pane.flush();
          events.getCellBounds(0, 0);
          assertEquals(2, wraps.take(), "new dropped-events notice and appended event");
          assertEquals(RunLog.MAX_EVENTS + 1, events.getModel().getSize());
          assertSame(run.lines().getFirst(), events.getModel().getElementAt(1));
        }

        int before = events.getCellBounds(1, 1).height;
        viewport.setSize(viewport.getWidth() + 180, viewport.getHeight());
        assertTrue(events.getCellBounds(1, 1).height < before);
        assertEquals(1001, wraps.take(), "resize");
        assertPaintReusesLayouts(events, viewport, wraps);

        int widenedHeight = events.getCellBounds(1, 1).height;
        events.setFont(events.getFont().deriveFont(2 * events.getFont().getSize2D()));
        assertTrue(events.getCellBounds(1, 1).height > widenedHeight);
        assertEquals(1001, wraps.take(), "font change");

        StudioTheme.install(Theme.LIGHT);
        StudioTheme.refreshTree(pane);
        events.getCellBounds(0, 0);
        assertEquals(1001, wraps.take(), "theme refresh");
      } finally {
        pane.close();
      }
      return null;
    });
  }

  @Test
  void keepsSelectableRowsAndCopiesTheirUnwrappedText() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var log = new RunLog();
      var pane = new RunPane(log);
      try {
        var run = log.start("Read events", "", null);
        run.event(StreamingRunner.parse("{\"event\":\"started\"}"));
        append(run, 0);
        var events = layoutEvents(pane, 560);
        assertEquals(StudioTheme.px("row-height-compact"), events.getCellBounds(0, 0).height);
        assertTrue(events.getCellBounds(1, 1).height > events.getCellBounds(0, 0).height);
        var scroll = (JScrollPane) events.getParent().getParent();
        assertFalse(scroll.getHorizontalScrollBar().isVisible());

        events.setSelectedIndex(0);
        var binding = events.getInputMap().get(KeyStroke.getKeyStroke("DOWN"));
        events.getActionMap().get(binding).actionPerformed(new ActionEvent(events, 0, "Down"));
        assertSame(run.lines().getLast(), events.getSelectedValue());
        var clipboard = new Clipboard("Run events");
        events.getTransferHandler().exportToClipboard(events, clipboard, TransferHandler.COPY);
        assertEquals(run.lines().getLast().toString(), clipboard.getData(DataFlavor.stringFlavor));
      } finally {
        pane.close();
      }
      return null;
    });
  }

  @Test
  void cachedLayoutsBelongToTheCurrentHistoryAndScale() {
    var retained = new RunLog.Line(null, "Some output");
    var evicted = new RunLog.Line(null, "Earlier output");
    var layouts = new RunEventLayout();
    var original = List.of(evicted, retained);
    var trimmed = List.of(retained);
    layouts.updateHistory(List.of(), original);
    var graphics = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
    try {
      var metrics = graphics.getFontMetrics();
      var earlier = layouts.row(evicted, 80, metrics);
      var current = layouts.row(retained, 80, metrics);
      layouts.updateHistory(original, trimmed);
      assertSame(current, layouts.row(retained, 80, metrics));
      var outsideHistory = layouts.row(evicted, 80, metrics);
      assertNotSame(earlier, outsideHistory);
      assertNotSame(outsideHistory, layouts.row(evicted, 80, metrics));

      graphics.scale(2, 2);
      var scaled = graphics.getFontMetrics();
      assertTrue(scaled.getFontRenderContext().isTransformed());
      var scaledLayout = layouts.row(retained, 80, scaled);
      assertNotSame(current, scaledLayout);
      assertSame(scaledLayout, layouts.row(retained, 80, scaled));

      var otherRun = List.of(new RunLog.Line(null, retained.text()));
      layouts.updateHistory(trimmed, otherRun);
      layouts.updateHistory(otherRun, trimmed);
      assertNotSame(scaledLayout, layouts.row(retained, 80, scaled));
    } finally {
      graphics.dispose();
    }
  }

  private static void append(RunLog.Run run, int index) {
    String text = index == 3 ? "!" : "! " + "output continues across the viewport ".repeat(4);
    run.event(StreamingRunner.parse(text.stripTrailing()));
  }

  private static <T> WrapCounter countWraps(JList<T> events) {
    var wraps = new WrapCounter();
    var renderer = events.getCellRenderer();
    var measurement =
        new JList<T>() {
          @Override
          public FontMetrics getFontMetrics(Font font) {
            return wraps.observe(events.getFontMetrics(font));
          }

          @Override
          public Font getFont() {
            return events.getFont();
          }

          @Override
          public int getFixedCellWidth() {
            return events.getFixedCellWidth();
          }
        };
    events.setCellRenderer((list, value, index, selected, focused) -> {
      wraps.rendererCalls++;
      return renderer.getListCellRendererComponent(measurement, value, index, selected, focused);
    });
    return wraps;
  }

  private static void assertPaintReusesLayouts(
      JList<?> events, JViewport viewport, WrapCounter wraps) {
    var image =
        new BufferedImage(viewport.getWidth(), viewport.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    int before = wraps.rendererCalls;
    try {
      graphics.setClip(0, 0, image.getWidth(), image.getHeight());
      events.paint(graphics);
    } finally {
      graphics.dispose();
    }
    assertTrue(wraps.rendererCalls > before, "paint renders visible rows");
    assertEquals(0, wraps.take(), "paint reuses their wrap offsets");
  }

  private static JList<?> layoutEvents(RunPane pane, int width) {
    pane.flush();
    pane.setSize(width, 250);
    layout(pane);
    layout(pane);
    return Objects.requireNonNull(findEvents(pane));
  }

  private static void layout(Container pane) {
    pane.doLayout();
    for (var child : pane.getComponents()) {
      if (child.isVisible() && child instanceof Container container) layout(container);
    }
  }

  private static JList<?> findEvents(Container pane) {
    for (var child : pane.getComponents()) {
      if (child instanceof JList<?> list && "runEvents".equals(list.getName())) return list;
      if (child instanceof Container nested) {
        var found = findEvents(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static final class WrapCounter {
    private FontMetrics source;
    private FontMetrics observed;
    private int starts;
    private int rendererCalls;

    FontMetrics observe(FontMetrics metrics) {
      if (metrics != source) {
        source = metrics;
        observed =
            new FontMetrics(metrics.getFont()) {
              @Override
              public int charWidth(int point) {
                // Each test row starts with a marker or a one-digit dropped count. Neither is
                // repeated within its text, so a full wrap calculation measures it once.
                if (point == '!' || Character.isDigit(point)) starts++;
                return metrics.charWidth(point);
              }

              @Override
              public int charWidth(char ch) {
                return metrics.charWidth(ch);
              }

              @Override
              public int getAscent() {
                return metrics.getAscent();
              }

              @Override
              public int getHeight() {
                return metrics.getHeight();
              }
            };
      }
      return observed;
    }

    int take() {
      int result = starts;
      starts = 0;
      return result;
    }
  }
}
