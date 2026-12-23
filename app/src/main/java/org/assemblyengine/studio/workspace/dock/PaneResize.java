package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.StudioTheme;

/// Moves the workspace's dividers from the keyboard.
///
/// Tab and Shift+Tab choose a divider, the arrows along its axis move it by `divider-key-step` and
/// Shift with an arrow by one. Return keeps the sizes and Escape puts back the ones the mode
/// started with. Any other key keeps the sizes and goes on to the window, so the mode never
/// swallows typing. Only a divider the arrows moved and the person kept is recorded.
public final class PaneResize implements KeyEventDispatcher {
  /// The client property a host sets on a split pane to record a divider moved by hand, which a
  /// mouse release would otherwise trigger.
  public static final String SAVE = "studio.saveDivider";

  /// The client property a split pane carries while an arrow has moved it and nothing has confirmed
  /// the move, so a host that records dividers as they move waits for [#SAVE].
  static final String PENDING = "studio.dividerPending";

  /// Where a divider stood, and how long its split was along the way it moves. A split that has
  /// changed length since, with the window or with a column beside it, has placed its divider
  /// again, and the old location went with the old length.
  private record Place(int extent, int location) {
    static Place of(JSplitPane split) {
      int extent =
          split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
              ? split.getWidth()
              : split.getHeight();
      return new Place(extent, split.getDividerLocation());
    }
  }

  private final DockHost dock;
  private final PaneLayout.Sizes sizes;
  private final List<JSplitPane> splits;
  private final List<Place> entry;
  private final Map<JSplitPane, Place> steps = new HashMap<>();
  private final Consumer<String> status;
  private final Runnable ended;
  private final Marker marker = new Marker();
  private int current;
  private boolean active;

  private PaneResize(
      DockHost dock, List<JSplitPane> splits, Consumer<String> status, Runnable ended) {
    this.dock = dock;
    this.sizes = dock.sizes();
    this.splits = splits;
    this.status = status;
    this.ended = ended;
    this.entry = splits.stream().map(Place::of).toList();
  }

  /// Starts the mode on the dividers showing in `dock`, on the one nearest the focus owner.
  ///
  /// @return the running mode, or null when no divider shows, after saying so
  public static PaneResize start(DockHost dock, Consumer<String> status, Runnable ended) {
    var splits = dividers(dock.component());
    if (splits.isEmpty()) {
      status.accept("No pane dividers are showing.");
      return null;
    }
    var mode = new PaneResize(dock, splits, status, ended);
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    mode.current = nearest(splits, owner);
    mode.active = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(mode);
    mode.show();
    return mode;
  }

  /// The dividers in the order a reader meets them: left to right, then top to bottom.
  public static List<JSplitPane> dividers(JComponent root) {
    var found = new ArrayList<JSplitPane>();
    collect(root, found);
    found.sort(
        Comparator.comparingInt((JSplitPane split) -> origin(split).x)
            .thenComparingInt(split -> origin(split).y));
    return found;
  }

  // Visible rather than showing, so a workspace with no window can be resized in a test.
  private static void collect(Component component, List<JSplitPane> found) {
    if (!component.isVisible()) return;
    if (component instanceof JSplitPane split
        && split.getLeftComponent() != null
        && split.getRightComponent() != null
        && split.getLeftComponent().isVisible()
        && split.getRightComponent().isVisible()
        && divider(split) != null
        && divider(split).isVisible()
        && divider(split).getWidth() > 0
        && divider(split).getHeight() > 0) found.add(split);
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) collect(child, found);
  }

  private static Component divider(JSplitPane split) {
    return split.getUI() instanceof BasicSplitPaneUI ui ? ui.getDivider() : null;
  }

  private static Point origin(JSplitPane split) {
    var divider = divider(split);
    var at = new Point(0, 0);
    SwingUtilities.convertPointToScreen(at, divider);
    return at;
  }

  private static int nearest(List<JSplitPane> splits, Component owner) {
    if (owner == null || !owner.isShowing()) return 0;
    var center = new Point(owner.getWidth() / 2, owner.getHeight() / 2);
    SwingUtilities.convertPointToScreen(center, owner);
    int best = 0;
    double distance = Double.MAX_VALUE;
    for (int i = 0; i < splits.size(); i++) {
      var divider = divider(splits.get(i));
      var at = origin(splits.get(i));
      var bounds = new Rectangle(at, divider.getSize());
      double dx = Math.max(0, Math.max(bounds.x - center.x, center.x - bounds.getMaxX()));
      double dy = Math.max(0, Math.max(bounds.y - center.y, center.y - bounds.getMaxY()));
      double d = dx * dx + dy * dy;
      if (d < distance) {
        distance = d;
        best = i;
      }
    }
    return best;
  }

  /// The divider being moved.
  public JSplitPane current() {
    return splits.get(current);
  }

  public boolean active() {
    return active;
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    if (!active) return false;
    int code = event.getKeyCode();
    boolean ours =
        switch (code) {
          case KeyEvent.VK_TAB,
              KeyEvent.VK_LEFT,
              KeyEvent.VK_RIGHT,
              KeyEvent.VK_UP,
              KeyEvent.VK_DOWN,
              KeyEvent.VK_ENTER,
              KeyEvent.VK_ESCAPE ->
              true;
          default -> false;
        };
    if (event.getID() == KeyEvent.KEY_TYPED)
      return event.getKeyChar() == '\t'
          || event.getKeyChar() == '\n'
          || event.getKeyChar() == KeyEvent.VK_ESCAPE;
    if (!ours) {
      // A modifier alone is part of the next chord, not a reason to stop.
      if (event.getID() == KeyEvent.KEY_PRESSED
          && code != KeyEvent.VK_SHIFT
          && code != KeyEvent.VK_CONTROL
          && code != KeyEvent.VK_ALT
          && code != KeyEvent.VK_META) finish(true);
      return false;
    }
    if (event.getID() != KeyEvent.KEY_PRESSED) return true;
    boolean fine = event.isShiftDown();
    switch (code) {
      case KeyEvent.VK_TAB -> {
        current = Math.floorMod(current + (fine ? -1 : 1), splits.size());
        show();
      }
      case KeyEvent.VK_LEFT, KeyEvent.VK_UP -> move(code, fine ? -1 : -step());
      case KeyEvent.VK_RIGHT, KeyEvent.VK_DOWN -> move(code, fine ? 1 : step());
      case KeyEvent.VK_ENTER -> finish(true);
      case KeyEvent.VK_ESCAPE -> finish(false);
      default -> {}
    }
    return true;
  }

  private static int step() {
    return StudioTheme.px("divider-key-step");
  }

  private void move(int code, int by) {
    var split = current();
    boolean horizontal = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
    boolean along =
        horizontal
            ? code == KeyEvent.VK_LEFT || code == KeyEvent.VK_RIGHT
            : code == KeyEvent.VK_UP || code == KeyEvent.VK_DOWN;
    if (!along) {
      status.accept(
          horizontal ? "This divider moves left and right." : "This divider moves up and down.");
      return;
    }
    var ui = (BasicSplitPaneUI) split.getUI();
    int min = Math.max(0, ui.getMinimumDividerLocation(split));
    int max = ui.getMaximumDividerLocation(split);
    int next = Math.clamp(split.getDividerLocation() + by, min, Math.max(min, max));
    if (next != split.getDividerLocation()) {
      var now = Place.of(split);
      var step = steps.get(split);
      if (step == null || step.extent() != now.extent()) steps.put(split, now);
      split.putClientProperty(PENDING, true);
      split.setDividerLocation(next);
    }
    split.validate();
    marker.place();
  }

  /// Ends the mode, keeping the sizes or putting back the ones it started with.
  public void finish(boolean keep) {
    if (!active) return;
    active = false;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this);
    marker.remove();
    for (int i = 0; i < splits.size(); i++) {
      var split = splits.get(i);
      var now = Place.of(split);
      var step = steps.get(split);
      boolean stepped = step != null && step.extent() == now.extent();
      if (!keep) {
        if (entry.get(i).extent() == now.extent())
          split.setDividerLocation(entry.get(i).location());
        else if (stepped) split.setDividerLocation(step.location());
      } else if (stepped
          && now.location() != step.location()
          && split.getClientProperty(SAVE) instanceof Runnable save) {
        save.run();
      }
      split.putClientProperty(PENDING, null);
    }
    // A drag with the mouse during the mode was saved as it ended, so the sizes go back too. After
    // the dividers, since a host may record a location as it is set.
    if (!keep && !sizes.equals(dock.sizes())) dock.sizes(sizes);
    status.accept(keep ? "Pane sizes kept." : "Pane sizes put back.");
    ended.run();
  }

  private void show() {
    var split = current();
    marker.place();
    status.accept(
        "Resizing panes, divider "
            + (current + 1)
            + " of "
            + splits.size()
            + ". Tab moves to the next divider, the arrows move it, Return keeps the sizes and"
            + " Escape puts them back.");
    split
        .getAccessibleContext()
        .firePropertyChange(
            javax.accessibility.AccessibleContext.ACCESSIBLE_STATE_PROPERTY,
            null,
            javax.accessibility.AccessibleState.FOCUSED);
  }

  /// The ring around the chosen divider, drawn in the window's top layer so no pane covers it.
  private final class Marker extends JComponent {
    private JLayeredPane layer;

    Marker() {
      setOpaque(false);
      setFocusable(false);
    }

    void place() {
      var split = current();
      var divider = divider(split);
      var root = SwingUtilities.getRootPane(split);
      if (root == null) return;
      if (layer != root.getLayeredPane()) {
        remove();
        layer = root.getLayeredPane();
        layer.add(this, JLayeredPane.DRAG_LAYER);
      }
      int ring = StudioTheme.px("stroke-focus");
      var bounds = SwingUtilities.convertRectangle(divider.getParent(), divider.getBounds(), layer);
      bounds.grow(ring, ring);
      setBounds(bounds);
      layer.repaint();
    }

    void remove() {
      if (layer == null) return;
      var bounds = getBounds();
      layer.remove(this);
      layer.repaint(bounds);
      layer = null;
    }

    @Override
    protected void paintComponent(Graphics g) {
      int ring = StudioTheme.px("stroke-focus");
      g.setColor(StudioTheme.color("focus-ring"));
      for (int i = 0; i < ring; i++)
        g.drawRect(i, i, getWidth() - 1 - 2 * i, getHeight() - 1 - 2 * i);
    }
  }
}
