package org.assemblyengine.studio.forms;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.List;
import java.util.function.IntSupplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.theme.ShapeStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The outline sample shares the preview's stroke. Numbers and origins get consistent starts.
record ShapeSummary(int nameWidth, int sizeWidth, int startWidth) {
  static ShapeSummary measure(Component host, List<Shape> shapes) {
    var title = host.getFontMetrics(StudioTheme.font("ui-title"));
    var numeric = host.getFontMetrics(StudioTheme.font("numeric"));
    int name = 0, size = 0, start = 0;
    for (Shape shape : shapes) {
      name = Math.max(name, title.stringWidth(shape.name()));
      var summary = ShapeNumbers.parts((MemberValue) shape.value());
      size = Math.max(size, numeric.stringWidth(compact(summary.size())));
      start = Math.max(start, numeric.stringWidth(compact(summary.start())));
    }
    return new ShapeSummary(
        name + StudioTheme.px("icon-md") + StudioTheme.px("space-8"), size, start);
  }

  private JComponent title(Prose label, int role) {
    var stroke = ShapeStroke.forRole(role, true);
    int swatch = StudioTheme.px("icon-md");
    var sample =
        new JComponent() {
          @Override
          public Dimension getPreferredSize() {
            return new Dimension(swatch, swatch);
          }

          @Override
          protected void paintComponent(Graphics source) {
            var g = (Graphics2D) source.create();
            try {
              g.setColor(StudioTheme.color("cad-role-" + role));
              g.setStroke(stroke);
              g.drawLine(0, getHeight() / 2, getWidth() - 1, getHeight() / 2);
            } finally {
              g.dispose();
            }
          }
        };
    var title = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    title.setOpaque(false);
    // The pixel on the right is the wrap margin the name's width hint already takes off: the text
    // is measured in whole pixels but laid out in fractions, so a name that only just fits is
    // given the room to wrap, never to run flush against the edge.
    title.setBorder(Ui.pad(0, StudioTheme.px("space-4"), 0, 1));
    title.add(sample, BorderLayout.WEST);
    title.add(label, BorderLayout.CENTER);
    title.setName("shape-summary-title");
    return title;
  }

  JComponent size(ShapeNumbers.Parts parts) {
    return number(parts.size(), sizeWidth);
  }

  JComponent start(ShapeNumbers.Parts parts) {
    return number(parts.start(), startWidth);
  }

  JComponent line(String text, int role, ShapeNumbers.Parts parts, JComponent level) {
    return line(text, role, parts, level, null);
  }

  JComponent line(
      String text, int role, ShapeNumbers.Parts parts, JComponent level, IntSupplier width) {
    var label = Prose.of(text, "text-primary");
    label.setName("shape-summary-name");
    label.setToolTipText(Html.literal(text));
    label.setFocusable(false);
    label.setFont(StudioTheme.font("ui-title"));
    var title = title(label, role);
    var facts =
        level == null
            ? new JComponent[] {size(parts), start(parts)}
            : new JComponent[] {size(parts), start(parts), level};
    facts[0].setName("shape-summary-details");
    return new StudioPanel(null) {
      final int gap = StudioTheme.px("space-4");
      final int textStart = StudioTheme.px("icon-md") + 2 * gap;

      {
        setOpaque(false);
        add(title);
        for (var fact : facts) add(fact);
      }

      @Override
      public Dimension getPreferredSize() {
        int hint = width != null ? width.getAsInt() : columnWidth();
        return arrange(hint > 0 ? hint : Integer.MAX_VALUE, false);
      }

      @Override
      public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
      }

      @Override
      public Dimension getMinimumSize() {
        return new Dimension(0, getPreferredSize().height);
      }

      @Override
      public void doLayout() {
        arrange(getWidth(), true);
        title.doLayout();
      }

      private int columnWidth() {
        int inset = 0;
        for (var ancestor = getParent(); ancestor != null; ancestor = ancestor.getParent()) {
          var padding = ancestor.getInsets();
          inset += padding.left + padding.right;
          if (ancestor instanceof GroupColumns columns)
            return Math.max(1, columns.columnWidth() - inset);
          if (ancestor instanceof MemberForm && ancestor.getWidth() > 0)
            return Math.max(1, ancestor.getWidth() - inset);
        }
        return 0;
      }

      private Dimension arrange(int available, boolean place) {
        int natural =
            label.getFontMetrics(label.getFont()).stringWidth(text)
                + textStart
                + StudioTheme.px("space-2")
                + 1;
        int titleWidth = Math.min(natural, available);
        // The right border of the title takes one pixel back; the hint is the width the text gets.
        label.setWidthHint(Math.max(1, titleWidth - textStart - 1));
        int titleHeight = title.getPreferredSize().height;
        int factsWidth = 0;
        for (var fact : facts) factsWidth += fact.getPreferredSize().width + gap;
        int aligned = Math.max(natural, nameWidth);
        boolean sameLine = aligned + factsWidth <= available;
        if (!sameLine && natural + factsWidth <= available) {
          aligned = natural;
          sameLine = true;
        }
        if (place) title.setBounds(0, 0, titleWidth, titleHeight);
        int x = sameLine ? aligned + gap : textStart;
        int y = sameLine ? 0 : titleHeight;
        int height = sameLine ? titleHeight : 0;
        int used = titleWidth;
        int rowFirst = 0;
        for (int i = 0; i < facts.length; i++) {
          var fact = facts[i];
          var size = fact.getPreferredSize();
          int factWidth = Math.min(size.width, Math.max(0, available - textStart));
          if (i > rowFirst && x + factWidth > available) {
            if (place) centerFacts(rowFirst, i, y, height);
            y += height;
            x = textStart;
            height = 0;
            rowFirst = i;
          }
          if (place) fact.setBounds(x, y, factWidth, size.height);
          used = Math.max(used, x + factWidth);
          x += factWidth + gap;
          height = Math.max(height, size.height);
        }
        if (place) centerFacts(rowFirst, facts.length, y, height);
        return new Dimension(used, y + height);
      }

      private void centerFacts(int first, int end, int y, int height) {
        for (int i = first; i < end; i++) {
          var fact = facts[i];
          fact.setLocation(fact.getX(), y + (height - fact.getHeight()) / 2);
        }
      }
    };
  }

  private static String compact(String text) {
    return text.replace(" × ", "×").replace(", ", ",");
  }

  private static JComponent number(String text, int width) {
    var label = Ui.small(compact(text), "text-secondary");
    label.setFont(StudioTheme.font("numeric"));
    label.setToolTipText(text);
    label.getAccessibleContext().setAccessibleName(text);
    return width(label, Math.max(width, label.getPreferredSize().width));
  }

  private static JComponent width(JComponent c, int width) {
    var dim = new Dimension(width, c.getPreferredSize().height);
    c.setPreferredSize(dim);
    c.setMaximumSize(dim);
    c.setMinimumSize(dim);
    return c;
  }
}
