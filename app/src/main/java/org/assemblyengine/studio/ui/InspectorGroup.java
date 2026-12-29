package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// One group of Inspector settings on a soft rounded fill, with an optional header row.
///
/// The fill, not a line, says which rows belong together, so rows inside a group keep no outline or
/// divider of their own. High contrast outlines the group, since its fills sit too close to the
/// pane to tell apart.
public final class InspectorGroup extends StudioPanel {
  /// Marks a row that draws its own horizontal inset, such as a shape row whose hover and focus
  /// states fill the group's width, or a body whose rows are already inset. Other rows are inset to
  /// the group's text edge.
  public static final String FLUSH = "inspectorGroup.flush";

  /// A group whose first row is its header. The header may be null for a group of plain rows.
  public InspectorGroup(@Nullable JComponent header, Component body) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    int edge = StudioTheme.px("space-6");
    setBorder(Ui.pad(edge, StudioTheme.px("space-2"), edge, StudioTheme.px("space-2")));
    if (header != null) add(inset(header), BorderLayout.NORTH);
    add(inset(body), BorderLayout.CENTER);
  }

  /// The width a plain row has inside a group `groupWidth` wide, for text whose height follows its
  /// width and is asked for before the group is laid out.
  public static int contentWidth(int groupWidth) {
    return Math.max(0, groupWidth - 2 * (StudioTheme.px("space-2") + textInset()));
  }

  /// The inset that puts plain text on the same edge as the labels of a shape row.
  public static int textInset() {
    return StudioTheme.px("space-6");
  }

  /// Puts a plain row on the group's text edge. A [#FLUSH] row is returned as it is.
  ///
  /// The inset joins the row's own border rather than wrapping the row in a holder. A row whose
  /// height follows its width, such as a wrapped choice, revalidates while it is laid out, and a
  /// holder between it and its column kept the column's cached height from seeing that.
  public static Component inset(Component row) {
    if (!needsInset(row)) return row;
    var component = (JComponent) row;
    var pad = Ui.pad(0, textInset(), 0, textInset());
    var own = component.getBorder();
    component.setBorder(own == null ? pad : BorderFactory.createCompoundBorder(pad, own));
    component.putClientProperty(FLUSH, Boolean.TRUE);
    return component;
  }

  /// Whether [#inset] would pad the row. Spacers and rows that draw their own inset are left.
  static boolean needsInset(Component row) {
    return row instanceof JComponent component
        && !(row instanceof InspectorGroup)
        && !(row instanceof Box.Filler)
        && component.getClientProperty(FLUSH) == null;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  @Override
  protected void paintComponent(Graphics g) {
    paintRounded(
        g,
        this,
        StudioTheme.color("inspector-group"),
        StudioTheme.color("inspector-group-edge"),
        StudioTheme.px("stroke-hairline"));
  }

  /// Fills `target`'s bounds with rounded corners and draws an edge of `stroke` pixels inside them.
  /// A null color skips that part, so a row can show only a hover edge or only a selected fill.
  public static void paintRounded(
      Graphics source, JComponent target, @Nullable Color fill, @Nullable Color edge, int stroke) {
    var g = (Graphics2D) source.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
      float arc = 2f * StudioTheme.px("radius-group");
      float w = target.getWidth();
      float h = target.getHeight();
      if (fill != null) {
        g.setColor(fill);
        g.fill(new RoundRectangle2D.Float(0, 0, w, h, arc, arc));
      }
      if (edge != null && stroke > 0) {
        // An even-odd ring keeps the stroke inside the bounds at any width.
        var ring = new Path2D.Float(Path2D.WIND_EVEN_ODD);
        ring.append(new RoundRectangle2D.Float(0, 0, w, h, arc, arc), false);
        float inner = Math.max(0, arc - 2 * stroke);
        ring.append(
            new RoundRectangle2D.Float(
                stroke, stroke, w - 2 * stroke, h - 2 * stroke, inner, inner),
            false);
        g.setColor(edge);
        g.fill(ring);
      }
    } finally {
      g.dispose();
    }
  }
}
