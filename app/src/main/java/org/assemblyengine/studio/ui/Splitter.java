package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.JComponent;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.StudioTheme;

/// A hairline between two panes, which the pointer can take from a few pixels either side.
///
/// The divider's size, which layout counts, is the hairline alone. The divider component is wider
/// and lies over the panes' edges, so the line can be thin and still be easy to grab.
///
/// The panes get a small minimum size, since a tool window's own minimum is its toolbar's full
/// width and would pin the divider in place.
public final class Splitter extends JSplitPane {
  // Read by updateUI, which the superclass constructor calls before this class is initialized.
  private boolean region;
  private boolean card;
  public static final String DEFAULT_LOCATION = "studio.resetSplit";
  private static final Dimension MINIMUM = new Dimension(160, 90);

  /// Splits two components with continuous layout.
  ///
  /// @param orientation [JSplitPane#HORIZONTAL_SPLIT] or [JSplitPane#VERTICAL_SPLIT]
  /// @param weight the share of extra space the first component gets when the split is resized,
  ///   from 0 to 1
  public Splitter(int orientation, JComponent a, JComponent b, double weight) {
    super(orientation, true, a, b);
    a.setMinimumSize(MINIMUM);
    b.setMinimumSize(MINIMUM);
    setResizeWeight(weight);
    setBorder(null);
  }

  /// Splits two panes of one region with a hairline.
  ///
  /// The panes of a region belong together, so only a line parts them. The gap of base surface is
  /// kept for the space between regions.
  public static Splitter region(int orientation, JComponent a, JComponent b, double weight) {
    var split = new Splitter(orientation, a, b, weight);
    split.region = true;
    split.updateUI();
    return split;
  }

  /// The width of the divider at rest: a hairline inside a region, the gap between regions.
  public int rest() {
    return StudioTheme.px(region ? "pane-line" : "pane-gap");
  }

  /// Draws the split as one rounded card on the base surface, for the outermost split of a region.
  public Splitter card() {
    card = true;
    return this;
  }

  /// A card is the painting origin of its panes, so one that repaints alone cannot draw its square
  /// corner over the card's.
  @Override
  protected boolean isPaintingOrigin() {
    return card;
  }

  @Override
  public void paint(Graphics graphics) {
    super.paint(graphics);
    if (card) PaneCard.paintCorners(this, graphics);
  }

  @Override
  public void updateUI() {
    // FlatLaf's divider is replaced on every theme switch, so ours is put back each time.
    setUI(new LineUI());
    setDividerSize(rest());
    setBorder(null);
    // The gap between the panes shows the window's base surface.
    StudioTheme.bg(this, "surface-base");
    revalidate();
  }

  /// The divider lies over the panes, so a pane that repaints alone would wipe the line.
  @Override
  public boolean isOptimizedDrawingEnabled() {
    return false;
  }

  @Override
  public void doLayout() {
    super.doLayout();
    if (getUI() instanceof LineUI ui) ui.widen();
  }

  private static final class LineUI extends BasicSplitPaneUI {
    // How far the divider component reaches past its hairline on the first pane's side.
    private int reach;

    @Override
    public BasicSplitPaneDivider createDefaultDivider() {
      return new LineDivider(this);
    }

    /// Where the hairline is. Swing asks the divider component, which starts earlier.
    ///
    /// Layout asks this as well, between placing the bare hairline and [#widen], and stores the
    /// answer. Counting the reach then would move the panes a little further on every layout.
    @Override
    public int getDividerLocation(JSplitPane split) {
      int thickness =
          split.getOrientation() == HORIZONTAL_SPLIT ? divider.getWidth() : divider.getHeight();
      return super.getDividerLocation(split) + (thickness > split.getDividerSize() ? reach : 0);
    }

    @Override
    protected void dragDividerTo(int location) {
      super.dragDividerTo(location + reach);
    }

    @Override
    protected void finishDraggingTo(int location) {
      super.finishDraggingTo(location + reach);
    }

    private void widen() {
      // Layout has just placed the bare hairline, so the reach of the last widening is spent.
      reach = 0;
      int line = splitPane.getDividerSize();
      if (line <= 0) return;
      int extra = Math.max(0, StudioTheme.px("pane-grab") - line) / 2;
      var bounds = divider.getBounds();
      if (splitPane.getOrientation() == HORIZONTAL_SPLIT) {
        extra = Math.min(extra, bounds.x);
        bounds.x -= extra;
        bounds.width += 2 * extra;
      } else {
        extra = Math.min(extra, bounds.y);
        bounds.y -= extra;
        bounds.height += 2 * extra;
      }
      if (splitPane.getComponentZOrder(divider) > 0) splitPane.setComponentZOrder(divider, 0);
      divider.setBounds(bounds);
      reach = extra;
    }
  }

  /// Draws the hairline, stronger under the pointer and in the accent while it is dragged.
  private static final class LineDivider extends BasicSplitPaneDivider {
    private final LineUI line;
    private boolean hovered;
    private boolean dragged;

    LineDivider(LineUI ui) {
      super(ui);
      line = ui;
      addMouseListener(
          new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
              if (event.getClickCount() == 2
                  && SwingUtilities.isLeftMouseButton(event)
                  && splitPane.getClientProperty(DEFAULT_LOCATION) instanceof Runnable reset)
                reset.run();
            }

            @Override
            public void mouseEntered(MouseEvent event) {
              show(true, dragged);
            }

            @Override
            public void mouseExited(MouseEvent event) {
              show(false, dragged);
            }

            @Override
            public void mousePressed(MouseEvent event) {
              show(hovered, SwingUtilities.isLeftMouseButton(event));
            }

            @Override
            public void mouseReleased(MouseEvent event) {
              show(hovered, false);
            }
          });
      setBorder(null);
    }

    private void show(boolean hover, boolean drag) {
      if (hovered == hover && dragged == drag) return;
      hovered = hover;
      dragged = drag;
      repaint();
    }

    @Override
    public void paint(Graphics graphics) {
      if (splitPane.getDividerSize() <= 0) return;
      boolean active = hovered || dragged;
      int gap = splitPane.getDividerSize();
      // A gap wider than a hairline is the divider at rest. Only a hairline gap draws a line then.
      if (!active && gap > StudioTheme.px("stroke-hairline")) return;
      graphics.setColor(
          StudioTheme.color(dragged ? "accent" : hovered ? "border-control" : "border-subtle"));
      int width = active ? StudioTheme.px("stroke-focus") : gap;
      int start = line.reach + Math.max(0, gap - width) / 2;
      if (orientation == HORIZONTAL_SPLIT) graphics.fillRect(start, 0, width, getHeight());
      else graphics.fillRect(0, start, getWidth(), width);
    }
  }

  /// The component that takes the divider's pointer, for tests.
  Component grip() {
    return ((BasicSplitPaneUI) getUI()).getDivider();
  }
}
