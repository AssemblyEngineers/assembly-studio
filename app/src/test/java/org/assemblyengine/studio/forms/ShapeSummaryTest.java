package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ShapeSummaryTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void dimensionsAndOriginHaveSpaceAndRetainTheirAccessibleTextWhenWrapped(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var box = new MemberValue.BoxValue(new Span(new Point(4, -64, 4), new Point(10, -56, 10)));
      var summary = new ShapeSummary(0, 0, 0, 1);
      var width = new AtomicInteger();
      var row = summary.line("Area 1", 1, ShapeNumbers.parts(box), null, width::get);
      var title = (JComponent) row.getComponent(0);
      var size = (JLabel) row.getComponent(1);
      var origin = (JLabel) row.getComponent(2);
      int gap = StudioTheme.px("space-8");

      int inlineWidth = row.getPreferredSize().width;
      layoutAt(row, width, inlineWidth);
      assertTrue(size.getY() < title.getHeight());
      assertEquals(gap, origin.getX() - (size.getX() + size.getWidth()));

      // One pixel less moves the facts under the title without closing the gap.
      layoutAt(row, width, inlineWidth - 1);
      assertTrue(size.getY() >= title.getHeight());
      assertEquals(size.getY(), origin.getY());
      assertEquals(gap, origin.getX() - (size.getX() + size.getWidth()));

      int indent = size.getX();
      layoutAt(row, width, indent + Math.max(size.getWidth(), origin.getWidth()));
      assertEquals(indent, origin.getX());
      assertTrue(origin.getY() >= size.getY() + size.getHeight());
      assertEquals(row.getHeight(), origin.getY() + origin.getHeight());
      assertEquals("7 × 9 × 7", size.getAccessibleContext().getAccessibleName());
      assertEquals("from 4, -64, 4", origin.getAccessibleContext().getAccessibleName());
      // The numbers are never clipped, so a tooltip would only repeat them over the fields below.
      assertNull(size.getToolTipText());
      assertNull(origin.getToolTipText());
    });
  }

  private static void layoutAt(JComponent row, AtomicInteger widthHint, int width) {
    widthHint.set(width);
    row.setSize(width, row.getPreferredSize().height);
    row.doLayout();
  }
}
