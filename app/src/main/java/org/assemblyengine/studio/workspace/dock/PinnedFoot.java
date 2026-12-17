package org.assemblyengine.studio.workspace.dock;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.LayoutManager;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// A card whose foot stays in view while the card is taller than the space it shows in.
///
/// The body is laid out as in any column, then the foot, then what comes after it. When the place
/// the foot has in that order is under the end of what is visible, the foot is drawn at the end of
/// the visible part instead, over the body, which scrolls under it. A request's choices are such a
/// foot: a long request would otherwise leave Deny below the bar at the foot of the pane.
///
/// The card cannot hear its viewport move, so whoever owns the viewport calls [#place] when it
/// does.
public final class PinnedFoot extends StudioPanel {
  private final JComponent body;
  private final JComponent foot;
  private final JComponent rest;
  private final int inset;
  private boolean pinned;

  /// @param rest what follows the foot, or null
  /// @param fill the token of the card's background, which the foot also paints: it covers the body
  public PinnedFoot(
      JComponent body, JComponent choices, JComponent rest, int gap, int inset, String fill) {
    super(null);
    this.body = body;
    this.rest = rest;
    this.inset = inset;
    foot =
        new StudioPanel(new BorderLayout()) {
          @Override
          protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (!pinned) return;
            // A line over the foot only while there is text under it.
            graphics.setColor(StudioTheme.color("border-control"));
            graphics.fillRect(0, 0, getWidth(), StudioTheme.px("stroke-hairline"));
          }
        };
    foot.setName("agentPermissionFoot");
    foot.setBorder(Ui.pad(gap, inset, rest == null ? inset : gap, inset));
    foot.add(choices);
    StudioTheme.bg(foot, fill);
    foot.setOpaque(true);
    StudioTheme.bg(this, fill);
    setLayout(new Pin());
    // The foot is first, so it is drawn last and takes the pointer where it covers the body.
    add(foot);
    add(body);
    if (rest != null) add(rest);
  }

  /// Whether the foot is out of its place in the column, over the body.
  public boolean pinned() {
    return pinned;
  }

  /// Puts the foot where it belongs for what is visible now.
  ///
  /// @return whether it moved
  public boolean place() {
    int before = foot.getY();
    boolean was = pinned;
    doLayout();
    if (foot.getY() == before && was == pinned) return false;
    repaint();
    return true;
  }

  // The foot overlaps the body while it is pinned, so the body cannot be painted on its own.
  @Override
  public boolean isOptimizedDrawingEnabled() {
    return !pinned;
  }

  private final class Pin implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      int height = inset + body.getPreferredSize().height + foot.getPreferredSize().height;
      if (rest != null) height += rest.getPreferredSize().height + inset;
      int width = Math.max(body.getPreferredSize().width, foot.getPreferredSize().width);
      if (rest != null) width = Math.max(width, rest.getPreferredSize().width);
      return new Dimension(width + 2 * inset, height);
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return new Dimension(2 * inset, preferredLayoutSize(parent).height);
    }

    @Override
    public void layoutContainer(Container parent) {
      int width = getWidth();
      int inner = Math.max(0, width - 2 * inset);
      int bodyHeight = body.getPreferredSize().height;
      body.setBounds(inset, inset, inner, bodyHeight);
      int footHeight = foot.getPreferredSize().height;
      int place = inset + bodyHeight;
      int y = place;
      var seen = getVisibleRect();
      // With none of the card in view there is nowhere to hold the foot, and it keeps its place.
      if (!seen.isEmpty()) y = Math.min(place, Math.max(0, seen.y + seen.height - footHeight));
      pinned = y < place;
      foot.setBounds(0, y, width, footHeight);
      if (rest != null)
        rest.setBounds(inset, place + footHeight, inner, rest.getPreferredSize().height);
    }
  }
}
