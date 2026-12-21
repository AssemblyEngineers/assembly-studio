package org.assemblyengine.studio.view3d;

import java.awt.Color;
import java.awt.Container;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Area;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JComponent;
import javax.swing.JLayer;
import javax.swing.JScrollPane;
import javax.swing.plaf.LayerUI;
import org.assemblyengine.studio.theme.StudioTheme;

/// Keeps the floating tool palette's rounded edge when a short canvas cuts it, and says that more
/// tools lie below.
///
/// The palette paints its own rounded card at its full height, so a canvas too short for it cut the
/// card square and halved the last tool's label, which read as a broken palette rather than one
/// that scrolls. Cut, the window onto the tools keeps `radius-pane` corners and an edge in
/// `border-subtle`, and while tools remain below, the bottom fades into `surface-raised` over a
/// `space-24` strip. A palette that fits is painted as it is.
///
/// A [JScrollPane] palette's window is its viewport, and its scroll bar stays beside the window.
final class PaletteEdge extends LayerUI<JComponent> {
  /// Wraps `tools` so that this edge paints over it, and repaints it as it scrolls.
  static JLayer<JComponent> around(JComponent tools) {
    var layer = new JLayer<>(tools, new PaletteEdge());
    layer.setOpaque(false);
    if (tools instanceof JScrollPane scroll)
      scroll.getViewport().addChangeListener(event -> layer.repaint());
    return layer;
  }

  /// The height to give `tools` within `room`: all of it when the tools fit, and otherwise a height
  /// that ends a `space-24` fade below the last tool row it shows whole. Under the fade then lies a
  /// peek of the next row and never the middle of a label. Rows are the children of a scroll pane's
  /// view. A palette with no rows, or too short for one, takes the whole room.
  static int rowHeight(JComponent tools, int room) {
    int wanted = tools.getPreferredSize().height;
    if (room >= wanted || !(tools instanceof JScrollPane scroll)) return room;
    var view = scroll.getViewport().getView();
    if (view == null) return room;
    var size = view.getPreferredSize();
    // The rows' places come from the view's own layout, at the height it asks for.
    view.setSize(size);
    view.doLayout();
    int chrome = wanted - size.height;
    int shown = room - chrome - StudioTheme.px("space-24");
    int bottom = 0;
    for (var row : ((Container) view).getComponents()) {
      int rowBottom = row.getY() + row.getHeight();
      if (row.isVisible() && rowBottom <= shown) bottom = Math.max(bottom, rowBottom);
    }
    return bottom <= 0 ? room : bottom + StudioTheme.px("space-24") + chrome;
  }

  /// Whether the canvas gave `tools` less height than it asks for.
  static boolean cut(JComponent tools) {
    return tools.isVisible()
        && tools.getHeight() > 0
        && tools.getHeight() < tools.getPreferredSize().height;
  }

  /// Whether tools lie below the part of `tools` that shows.
  static boolean moreBelow(JComponent tools) {
    if (!cut(tools)) return false;
    if (!(tools instanceof JScrollPane scroll) || scroll.getViewport().getView() == null)
      return true;
    var viewport = scroll.getViewport();
    var shown = viewport.getViewRect();
    return shown.y + shown.height < viewport.getView().getHeight();
  }

  @Override
  public void paint(Graphics graphics, JComponent component) {
    var tools = (JComponent) ((JLayer<?>) component).getView();
    if (tools == null || !cut(tools)) {
      super.paint(graphics, component);
      return;
    }
    var window = window(tools);
    float arc = StudioTheme.px("radius-pane") * 2f;
    var card =
        new RoundRectangle2D.Float(
            window.x, window.y, window.width - 1, window.height - 1, arc, arc);
    var g = (Graphics2D) graphics.create();
    try {
      var shown = new Area(card);
      if (tools instanceof JScrollPane scroll && scroll.getVerticalScrollBar().isVisible())
        shown.add(new Area(barBounds(scroll)));
      g.clip(shown);
      super.paint(g, component);
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      if (moreBelow(tools)) paintFade(g, card, window);
      // The outline also covers the clip's unsmoothed corner pixels.
      g.setClip(graphics.getClip());
      g.setColor(StudioTheme.color("border-subtle"));
      g.draw(card);
    } finally {
      g.dispose();
    }
  }

  private static void paintFade(Graphics2D g, RoundRectangle2D card, Rectangle window) {
    var raised = StudioTheme.color("surface-raised");
    // The fade runs toward the card's own fill made clear, since a generic clear color would blend
    // through gray.
    var clear = withAlpha(raised, 0);
    int fade = Math.min(StudioTheme.px("space-24"), window.height / 2);
    int bottom = window.y + window.height;
    var strip = new Area(card);
    strip.intersect(new Area(new Rectangle(window.x, bottom - fade, window.width, fade)));
    // The fade is solid over its last quarter, so a half-shown label reads as covered, not cut.
    g.setPaint(new GradientPaint(0, bottom - fade, clear, 0, bottom - fade / 4f, raised));
    g.fill(strip);
  }

  private static Color withAlpha(Color base, int alpha) {
    return new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha);
  }

  private static Rectangle barBounds(JScrollPane scroll) {
    var bar = scroll.getVerticalScrollBar().getBounds();
    bar.translate(scroll.getX(), scroll.getY());
    return bar;
  }

  /// The part of the layer that shows tools, in the layer's coordinates.
  private static Rectangle window(JComponent tools) {
    var bounds = tools.getBounds();
    if (tools instanceof JScrollPane scroll) {
      var viewport = scroll.getViewport().getBounds();
      viewport.translate(bounds.x, bounds.y);
      return viewport;
    }
    return bounds;
  }
}
