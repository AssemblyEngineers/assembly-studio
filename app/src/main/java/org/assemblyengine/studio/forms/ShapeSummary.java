package org.assemblyengine.studio.forms;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.List;
import java.util.function.IntSupplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.theme.ShapeStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The outline sample shares the preview's stroke. Numbers and origins get consistent starts.
record ShapeSummary(int nameWidth, int sizeWidth, int startWidth, int members) {
  static ShapeSummary measure(Component host, List<Shape> shapes) {
    var title = host.getFontMetrics(StudioTheme.font("ui-title"));
    var numeric = host.getFontMetrics(StudioTheme.font("numeric"));
    int name = 0, size = 0, start = 0;
    for (Shape shape : shapes) {
      name = Math.max(name, title.stringWidth(shape.name()));
      var summary = ShapeNumbers.parts(shape.value());
      size = Math.max(size, numeric.stringWidth(compact(summary.size())));
      start = Math.max(start, numeric.stringWidth(compact(summary.start())));
    }
    return new ShapeSummary(
        name + StudioTheme.px("icon-md") + StudioTheme.px("space-8"), size, start, shapes.size());
  }

  private static JComponent title(Prose label, int role, String ink) {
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
              g.setColor(StudioTheme.color(ink));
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

  JComponent line(String text, int role, ShapeNumbers.Parts parts, @Nullable JComponent level) {
    return line(text, role, parts, level, null);
  }

  JComponent line(
      String text,
      int role,
      ShapeNumbers.Parts parts,
      @Nullable JComponent level,
      @Nullable IntSupplier width) {
    var label = Prose.of(text, "text-primary");
    label.setName("shape-summary-name");
    label.setToolTipText(Html.literal(text));
    label.setFocusable(false);
    label.setFont(StudioTheme.font("ui-title"));
    var facts =
        level == null
            ? List.of(size(parts), start(parts))
            : List.of(size(parts), start(parts), level);
    facts.getFirst().setName("shape-summary-details");
    return new SummaryLine(
        title(label, role, ShapeStroke.ink(role, members)), label, facts, width, nameWidth);
  }

  private static final class SummaryLine extends StudioPanel {
    private final int gap = StudioTheme.px("space-4");
    private final int originGap = StudioTheme.px("space-8");
    private final int textStart = StudioTheme.px("icon-md") + 2 * gap;
    private final Prose label;
    private final JComponent title;
    private final List<JComponent> facts;
    private final @Nullable IntSupplier widthHint;
    private final int nameWidth;

    SummaryLine(
        JComponent title,
        Prose label,
        List<JComponent> facts,
        @Nullable IntSupplier widthHint,
        int nameWidth) {
      super(null);
      this.label = label;
      this.title = title;
      this.facts = facts;
      this.widthHint = widthHint;
      this.nameWidth = nameWidth;
      setOpaque(false);
      add(title);
      facts.forEach(this::add);
    }

    @Override
    public Dimension getPreferredSize() {
      int hint = widthHint != null ? widthHint.getAsInt() : columnWidth();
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
          label.getFontMetrics(label.getFont()).stringWidth(label.getText())
              + textStart
              + StudioTheme.px("space-2")
              + 1;
      int titleWidth = Math.min(natural, available);
      // The right border of the title takes one pixel back; the hint is the width the text gets.
      label.setWidthHint(Math.max(1, titleWidth - textStart - 1));
      int titleHeight = title.getPreferredSize().height;
      if (place) title.setBounds(0, 0, titleWidth, titleHeight);
      return layoutFacts(available, natural, titleWidth, titleHeight, place);
    }

    private int inlineStart(int natural, int available) {
      int factsWidth = 0;
      for (int i = 0; i < facts.size(); i++) {
        factsWidth += facts.get(i).getPreferredSize().width + gapBefore(i);
      }
      int aligned = Math.max(natural, nameWidth);
      if (aligned + factsWidth <= available) return aligned + gap;
      if (natural + factsWidth <= available) return natural + gap;
      return -1;
    }

    private int gapBefore(int index) {
      // The origin starts with a word, so leave a clear break after the compact dimensions.
      return index == 1 ? originGap : gap;
    }

    private Dimension layoutFacts(
        int available, int natural, int titleWidth, int titleHeight, boolean place) {
      int inline = inlineStart(natural, available);
      boolean sameLine = inline >= 0;
      int x = sameLine ? inline : textStart;
      int y = sameLine ? 0 : titleHeight;
      int height = sameLine ? titleHeight : 0;
      int used = titleWidth;
      int rowFirst = 0;
      for (int i = 0; i < facts.size(); i++) {
        var fact = facts.get(i);
        var size = fact.getPreferredSize();
        int factWidth = Math.min(size.width, Math.max(0, available - textStart));
        if (i > rowFirst) {
          x += gapBefore(i);
          if (x + factWidth > available) {
            if (place) centerFacts(rowFirst, i, y, height);
            y += height;
            x = textStart;
            height = 0;
            rowFirst = i;
          }
        }
        if (place) fact.setBounds(x, y, factWidth, size.height);
        x += factWidth;
        used = Math.max(used, x);
        height = Math.max(height, size.height);
      }
      if (place) centerFacts(rowFirst, facts.size(), y, height);
      return new Dimension(used, y + height);
    }

    private void centerFacts(int first, int end, int y, int height) {
      for (int i = first; i < end; i++) {
        var fact = facts.get(i);
        fact.setLocation(fact.getX(), y + (height - fact.getHeight()) / 2);
      }
    }
  }

  private static String compact(String text) {
    return text.replace(" × ", "×").replace(", ", ",");
  }

  private static JComponent number(String text, int width) {
    var label = Ui.small(compact(text), "text-secondary");
    label.setFont(StudioTheme.font("numeric"));
    // No tooltip: the label is never clipped, so one only repeated it with wider spacing and
    // covered the Min row of the box fields beneath it. Screen readers get the spaced text.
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
