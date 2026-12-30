package org.assemblyengine.studio.workspace.dock;

import static java.util.Objects.requireNonNull;

import java.awt.Component;
import java.awt.Dimension;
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
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Moves the workspace's dividers from the keyboard.
///
/// Tab and Shift+Tab choose a divider, the arrows along its axis move it by `divider-key-step` and
/// Shift with an arrow by one. Return keeps the sizes and Escape puts back the ones the mode
/// started with. Any other key keeps the sizes and goes on to the window, so the mode never
/// swallows typing. Only a divider the arrows moved and the person kept is recorded, with the share
/// or width the arrows left it at, whatever later steps on other dividers did to its room.
public final class PaneResize implements KeyEventDispatcher {
  /// The client property a host sets on a split pane, holding a `Supplier<Runnable>` that reads
  /// where the divider stands and returns what records it. The mode reads after each step, so a
  /// step is kept as it was made.
  public static final String READ = "studio.readDivider";

  /// The client property a host sets on a split pane to record a divider the pointer has moved, at
  /// its release.
  public static final String SAVE = "studio.saveDivider";

  /// The client property a split pane carries while an arrow has moved it and nothing has confirmed
  /// the move. A host leaves such a divider where it is and waits to record it, and clears the
  /// property when the pointer moves the divider instead.
  public static final String PENDING = "studio.dividerPending";

  /// The window's size and the dividers it shows. A resized window or a hidden column places the
  /// dividers again, so a step made before one no longer counts.
  private record Stage(Dimension window, Set<JSplitPane> showing) {}

  /// What the arrows have done to one divider: the stage they did it in, where it stood before
  /// them, how far they have moved it in all, and what records where they left it.
  private record Step(Stage stage, int from, int moved, Runnable keep) {}

  private final DockHost dock;
  private final PaneLayout.Sizes sizes;
  private final Runnable restore;
  private final List<JSplitPane> splits;
  private final Stage started;
  private final List<Integer> entry;
  private final Map<JSplitPane, Step> steps = new HashMap<>();
  private final Consumer<String> status;
  private final Runnable ended;
  private final Marker marker = new Marker();
  private int current;
  private boolean active;

  private PaneResize(
      DockHost dock, List<JSplitPane> splits, Consumer<String> status, Runnable ended) {
    this.dock = dock;
    this.sizes = dock.sizes();
    this.restore = dock.snapshot();
    this.splits = splits;
    this.status = status;
    this.ended = ended;
    this.started = stage();
    this.entry = splits.stream().map(JSplitPane::getDividerLocation).toList();
  }

  /// Starts the mode on the dividers showing in `dock`, on the one nearest the focus owner.
  ///
  /// @return the running mode, or null when no divider shows, after saying so
  public static @Nullable PaneResize start(DockHost dock, Consumer<String> status, Runnable ended) {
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
        && divider(split) instanceof Component divider
        && divider.isVisible()
        && divider.getWidth() > 0
        && divider.getHeight() > 0) found.add(split);
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) collect(child, found);
  }

  private static @Nullable Component divider(JSplitPane split) {
    return split.getUI() instanceof BasicSplitPaneUI ui ? ui.getDivider() : null;
  }

  /// The divider of a split that `dividers` found, which takes only those that have one.
  private static Component shown(JSplitPane split) {
    return requireNonNull(divider(split), "The split pane has no divider");
  }

  private static Point origin(JSplitPane split) {
    var divider = shown(split);
    var at = new Point(0, 0);
    SwingUtilities.convertPointToScreen(at, divider);
    return at;
  }

  private static int nearest(List<JSplitPane> splits, @Nullable Component owner) {
    if (owner == null || !owner.isShowing()) return 0;
    var center = new Point(owner.getWidth() / 2, owner.getHeight() / 2);
    SwingUtilities.convertPointToScreen(center, owner);
    int best = 0;
    double distance = Double.MAX_VALUE;
    for (int i = 0; i < splits.size(); i++) {
      var divider = shown(splits.get(i));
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
      var stage = stage();
      var step = steps.get(split);
      var kept = step != null && step.stage().equals(stage) ? step : null;
      int before = split.getDividerLocation();
      // Added up step by step, since a step on another divider can bring this one back to its
      // pixel. A drag clears the mark, and the count starts again from there.
      int moved = kept != null && split.getClientProperty(PENDING) != null ? kept.moved() : 0;
      split.putClientProperty(PENDING, true);
      split.setDividerLocation(next);
      split.validate();
      moved += split.getDividerLocation() - before;
      steps.put(split, new Step(stage, kept != null ? kept.from() : before, moved, read(split)));
    }
    marker.place();
  }

  private Stage stage() {
    var root = dock.component();
    return new Stage(root.getSize(), Set.copyOf(dividers(root)));
  }

  private static Runnable read(JSplitPane split) {
    return split.getClientProperty(READ) instanceof Supplier<?> reader
            && reader.get() instanceof Runnable record
        ? record
        : () -> {};
  }

  /// Ends the mode, keeping the sizes or putting back the ones it started with.
  public void finish(boolean keep) {
    if (!active) return;
    active = false;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this);
    marker.remove();
    if (keep) keepSteps();
    else putBack();
    status.accept(keep ? "Pane sizes kept." : "Pane sizes put back.");
    ended.run();
  }

  private void keepSteps() {
    var now = stage();
    boolean recorded = false;
    for (var split : splits) {
      var step = steps.get(split);
      // A drag with the mouse since the step has cleared the mark, and recorded the divider itself.
      if (step != null
          && step.stage().equals(now)
          && step.moved() != 0
          && split.getClientProperty(PENDING) != null) {
        step.keep().run();
        recorded = true;
      }
      split.putClientProperty(PENDING, null);
    }
    // A later step may have changed the room of an earlier one, so the dividers are placed again.
    if (recorded) dock.sizes(dock.sizes());
  }

  private void putBack() {
    var now = stage();
    boolean stepped = steps.values().stream().anyMatch(step -> step.stage().equals(now));
    // Moving one divider back can move another, which a host must not record.
    for (var split : splits) split.putClientProperty(PENDING, true);
    for (int i = 0; i < splits.size(); i++) {
      var split = splits.get(i);
      var step = steps.get(split);
      if (started.equals(now)) split.setDividerLocation(entry.get(i));
      else if (step != null && step.stage().equals(now)) split.setDividerLocation(step.from());
    }
    for (var split : splits) split.putClientProperty(PENDING, null);
    // A drag with the mouse during the mode was saved as it ended, so the sizes go back too. After
    // the dividers, since a host may record a location as it is set.
    if (stepped || !sizes.equals(dock.sizes())) dock.sizes(sizes);
    // What that drag chose is not chosen either.
    restore.run();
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
    private @Nullable JLayeredPane layer;

    Marker() {
      setOpaque(false);
      setFocusable(false);
    }

    void place() {
      var split = current();
      var divider = shown(split);
      var root = SwingUtilities.getRootPane(split);
      if (root == null) return;
      var top = root.getLayeredPane();
      if (layer != top) {
        remove();
        layer = top;
        top.add(this, JLayeredPane.DRAG_LAYER);
      }
      int ring = StudioTheme.px("stroke-focus");
      var bounds = SwingUtilities.convertRectangle(divider.getParent(), divider.getBounds(), top);
      bounds.grow(ring, ring);
      setBounds(bounds);
      top.repaint();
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
