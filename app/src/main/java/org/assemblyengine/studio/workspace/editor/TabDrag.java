package org.assemblyengine.studio.workspace.editor;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.util.Optional;
import javax.swing.JViewport;
import javax.swing.Timer;
import org.assemblyengine.studio.theme.StudioTheme;

/// One drag of a tab: where it would land, the mark that shows it, and the scrolling that brings
/// farther tabs into reach.
///
/// A drag opens when the pointer has moved far enough that the press is no longer a click, and ends
/// exactly once, by [#end] or by Escape. Until it ends it holds a key dispatcher and a timer.
final class TabDrag {
  /// The dragged tab's index now, and the index it would take.
  record Move(int from, int to) {}

  private static final int SCROLL_STEP = StudioTheme.px("space-12");
  private static final int SCROLL_DELAY_MS = 30;

  private final FileTabs strip;
  private final Component title;
  private final Runnable escaped;
  private final Timer scroller = new Timer(SCROLL_DELAY_MS, event -> scrollTowardPointer());
  private final KeyEventDispatcher escape = this::cancelOnEscape;
  private Point pointer;
  private int scrollDirection;

  /// @param title the tab being dragged, which keeps its identity while other tabs come and go
  /// @param pointer where the pointer is, in the strip's coordinates
  /// @param escaped runs once if Escape ends the drag, after the drag has released its resources
  TabDrag(FileTabs strip, Component title, Point pointer, Runnable escaped) {
    this.strip = strip;
    this.title = title;
    this.escaped = escaped;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(escape);
    moveTo(pointer);
  }

  void moveTo(Point point) {
    pointer = point;
    scrollDirection = edgeDirection(point.x);
    if (scrollDirection == 0) scroller.stop();
    else if (!scroller.isRunning()) scroller.start();
    strip.repaint();
  }

  /// What dropping the tab now would do, or empty when it would stay in place or has closed.
  Optional<Move> move() {
    int from = strip.indexOfTabComponent(title);
    if (from < 0) return Optional.empty();
    int slot = strip.slotAt(pointer.x);
    if (slot == from || slot == from + 1) return Optional.empty();
    return Optional.of(new Move(from, slot > from ? slot - 1 : slot));
  }

  /// The bar between two tabs that marks the drop position, in the strip's coordinates.
  Optional<Rectangle> indicator() {
    var viewport = strip.tabViewport();
    if (move().isEmpty() || viewport == null) return Optional.empty();
    int width = UIScale.scale(StudioTheme.px("stroke-focus"));
    int left = viewport.getX();
    int right = left + viewport.getWidth();
    int x =
        Math.max(
            left, Math.min(right - width, strip.slotEdge(strip.slotAt(pointer.x)) - width / 2));
    return Optional.of(new Rectangle(x, viewport.getY(), width, viewport.getHeight()));
  }

  /// Releases the key dispatcher and the timer. Safe to call twice.
  void end() {
    scroller.stop();
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(escape);
    strip.repaint();
  }

  private boolean cancelOnEscape(KeyEvent event) {
    if (event.getID() != KeyEvent.KEY_PRESSED || event.getKeyCode() != KeyEvent.VK_ESCAPE) {
      return false;
    }
    end();
    escaped.run();
    event.consume();
    return true;
  }

  private int edgeDirection(int x) {
    JViewport viewport = strip.tabViewport();
    if (viewport == null) return 0;
    int edge = UIScale.scale(StudioTheme.px("control-height"));
    if (x < viewport.getX() + edge) return -1;
    if (x > viewport.getX() + viewport.getWidth() - edge) return 1;
    return 0;
  }

  private void scrollTowardPointer() {
    JViewport viewport = strip.tabViewport();
    if (viewport == null) return;
    int room = viewport.getViewSize().width - viewport.getExtentSize().width;
    int x = viewport.getViewPosition().x + scrollDirection * UIScale.scale(SCROLL_STEP);
    viewport.setViewPosition(new Point(Math.max(0, Math.min(room, x)), 0));
    strip.repaint();
  }
}
