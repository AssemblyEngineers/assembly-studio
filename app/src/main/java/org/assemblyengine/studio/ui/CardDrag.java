package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Cursor;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Objects;
import java.util.function.BiPredicate;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.jspecify.annotations.Nullable;

/// Moves an undecorated card window when the person drags its heading or bare surface. Such a
/// window has no native title bar, so without this it could not be moved out of the way of what it
/// covers.
///
/// The window moved is the one that holds the pressed component when the press starts, so a handle
/// never moves a window it has since left.
final class CardDrag extends MouseAdapter {
  private final BiPredicate<Component, Point> grips;
  private final Runnable firstMove;
  private @Nullable Window window;
  private @Nullable Point pressed;
  private @Nullable Point origin;
  private boolean moved;

  /// @param grips whether a press at a point, in the space of the component that took it, starts a
  ///   drag
  /// @param firstMove runs once, just before a drag moves the window for the first time
  CardDrag(BiPredicate<Component, Point> grips, Runnable firstMove) {
    this.grips = grips;
    this.firstMove = firstMove;
  }

  /// Whether a drag has moved the window.
  boolean moved() {
    return moved;
  }

  /// Lets a drag on `component` move its window.
  void handle(JComponent component) {
    component.addMouseListener(this);
    component.addMouseMotionListener(this);
    // A drag on the title moves the window, so it must not also paint a text selection there.
    if (component instanceof JTextComponent text) {
      text.setHighlighter(null);
      text.setCursor(Cursor.getDefaultCursor());
    }
  }

  @Override
  public void mousePressed(MouseEvent event) {
    window = null;
    if (!SwingUtilities.isLeftMouseButton(event)) return;
    if (!grips.test(event.getComponent(), event.getPoint())) return;
    window = SwingUtilities.getWindowAncestor(event.getComponent());
    if (window == null) return;
    pressed = event.getLocationOnScreen();
    origin = window.getLocation();
  }

  @Override
  public void mouseDragged(MouseEvent event) {
    if (window == null) return;
    if (!moved) {
      moved = true;
      firstMove.run();
    }
    // mousePressed records both whenever it finds a window.
    var from = Objects.requireNonNull(origin);
    var start = Objects.requireNonNull(pressed);
    var at = event.getLocationOnScreen();
    window.setLocation(from.x + at.x - start.x, from.y + at.y - start.y);
  }

  @Override
  public void mouseReleased(MouseEvent event) {
    window = null;
  }
}
