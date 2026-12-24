package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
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
  private DividerGlide glide;
  private Runnable glideEnd = () -> {};
  private boolean layingOut;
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
    glide = new DividerGlide(this);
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

  /// Lays the split out with its divider at `distance` when both panes show, and with the gap
  /// closed when only one does. Call it on each layout of the split's owner, after changing which
  /// panes show.
  ///
  /// When a pane has just appeared or disappeared and motion is on, the divider glides there
  /// instead, as [DividerGlide] describes, and later layouts continue the glide until it lands on
  /// exactly what this method would have placed at once.
  public void place(int distance) {
    if (!isVisible()) {
      glide.forget();
      return;
    }
    boolean first = shows(getLeftComponent());
    boolean second = shows(getRightComponent());
    if (glide.prepare(first, second, distance)) {
      // The gap stays open while the panes move, and closes with the last step.
      if (getDividerSize() != rest()) setDividerSize(rest());
      doLayout();
      return;
    }
    boolean both = first && second;
    int gap = both ? rest() : 0;
    if (getDividerSize() != gap) setDividerSize(gap);
    if (both && getDividerLocation() != distance) setDividerLocation(distance);
    doLayout();
    // After its first paint, BasicSplitPaneUI can apply the resize weight before the requested
    // location. Correct only that case, once its new axis length has been recorded.
    if (both && getWidth() > 0 && getHeight() > 0 && getUI().getDividerLocation(this) != distance) {
      setDividerLocation(distance);
      doLayout();
    }
    glide.settle(first, second);
  }

  private static boolean shows(Component pane) {
    return pane != null && pane.isVisible();
  }

  /// Keeps a picture of `pane` for a glide to slide out, when the caller is about to hide it
  /// together with content inside it. Call it before hiding anything inside the pane.
  public void holdPicture(Component pane) {
    if (pane.isVisible() && (pane == getLeftComponent() || pane == getRightComponent()))
      glide.hold(pane == getLeftComponent());
  }

  /// Runs `listener` when a glide takes its last step. The split is its own validate root, so the
  /// glide's steps lay out the split and nothing above it. An owner that sized anything by the
  /// split's width during the glide lays out once more here, against the width it settled at.
  public void whenGlideEnds(Runnable listener) {
    glideEnd = listener;
  }

  void glideEnded() {
    glideEnd.run();
  }

  /// Whether the divider is gliding after a pane appeared or disappeared.
  public boolean gliding() {
    return glide.gliding();
  }

  /// Whether a glide still has the divider short of where it is going. [#gliding] stays true after
  /// the last step until the split is placed again, which nothing does for a split with no owner to
  /// tell.
  public boolean moving() {
    return glide.moving();
  }

  /// How much larger the second pane is now than it will be once a glide ends, so a split inside it
  /// can keep its own panes where they settle. Zero at rest.
  public int secondLag() {
    return glide.secondLag();
  }

  /// Replaces the glide's clock and its test for being on screen, for tests.
  void glideWith(int millis, BooleanSupplier live, LongSupplier clock) {
    glide = new DividerGlide(this, millis, live, clock);
  }

  /// Takes one step of a glide against its clock, for tests.
  void stepGlide() {
    glide.step();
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
    if (glide != null) glide.paint(graphics);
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

  /// Whether the split is placing its own panes. A divider location it writes then is where a limit
  /// holds the divider, and not a move.
  public boolean layingOut() {
    return layingOut;
  }

  @Override
  public void doLayout() {
    boolean nested = layingOut;
    layingOut = true;
    try {
      // The superclass constructor can lay out before the glide exists.
      if (glide != null && glide.gliding()) glide.layout();
      else super.doLayout();
      if (getUI() instanceof LineUI ui) ui.widen();
    } finally {
      layingOut = nested;
    }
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

    // A release goes through here too, so the reach is added nowhere else.
    @Override
    protected void dragDividerTo(int location) {
      // A drag stops the component at the first pane's minimum, which is where the hairline stops.
      int least = getMinimumDividerLocation(splitPane);
      super.dragDividerTo(location <= least ? least : location + reach);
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
