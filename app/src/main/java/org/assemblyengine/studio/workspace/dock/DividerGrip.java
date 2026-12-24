package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Supplier;
import javax.swing.JSplitPane;
import javax.swing.plaf.basic.BasicSplitPaneUI;

/// Follows the pointer's hold on a host's dividers, from a press to its release, so that nothing
/// places a divider under the pointer.
final class DividerGrip {
  private final Runnable letGo;
  private Component held;
  private Runnable waiting = () -> {};

  /// @param letGo runs each time a held divider is let go
  DividerGrip(Runnable letGo) {
    this.letGo = letGo;
  }

  /// What a host does with a drag of one divider.
  ///
  /// @param press runs as the divider is taken, and returns what undoes the drag, for a divider
  ///   brought back to where it was taken
  /// @param moved runs for each drag event that has the divider elsewhere
  /// @param left runs at the release of a divider the pointer moved
  record Drag(Supplier<Runnable> press, Runnable moved, Runnable left) {
    static final Drag NONE = new Drag(() -> () -> {}, () -> {}, () -> {});
  }

  /// Watches the divider of `split`, and each new one that a theme switch or a move gives it.
  void watch(JSplitPane split, Drag drag) {
    listen(split, drag);
    split.addPropertyChangeListener("UI", event -> listen(split, drag));
  }

  boolean held() {
    return held != null;
  }

  boolean holds(JSplitPane split) {
    return held != null && held.getParent() == split;
  }

  /// Runs `action` now, or once the held divider is let go. One action waits at a time.
  void whenFree(Runnable action) {
    if (held == null) action.run();
    else waiting = action;
  }

  private void release() {
    held = null;
    letGo.run();
    var next = waiting;
    waiting = () -> {};
    next.run();
  }

  private void listen(JSplitPane split, Drag drag) {
    if (!(split.getUI() instanceof BasicSplitPaneUI ui) || ui.getDivider() == null) return;
    // The UI's own listeners come first, so the divider has moved when these hear of a drag.
    var pointer =
        new MouseAdapter() {
          private int pressedAt;
          private boolean dragged;
          private Runnable undo;
          private boolean taken;

          @Override
          public void mousePressed(MouseEvent event) {
            pressedAt = split.getDividerLocation();
            dragged = false;
            taken = false;
            undo = drag.press().get();
            held = event.getComponent();
          }

          @Override
          public void mouseDragged(MouseEvent event) {
            dragged = true;
            if (split.getDividerLocation() != pressedAt) {
              taken = true;
              drag.moved().run();
            } else if (taken) undo.run();
          }

          // Where a limited divider stands is not a choice. A window resize under a click moves it
          // too, so the pointer has to have moved it.
          @Override
          public void mouseReleased(MouseEvent event) {
            if (dragged && split.getDividerLocation() != pressedAt) drag.left().run();
            else if (taken) undo.run();
            release();
          }
        };
    var divider = ui.getDivider();
    divider.addMouseListener(pointer);
    divider.addMouseMotionListener(pointer);
    // AWT drops the release of a divider removed under the pointer, so its removal lets go too. A
    // new split removes one, and so does a theme switch or a move of the split, which both give the
    // split a new divider.
    divider.addHierarchyListener(event -> {
      if (held == divider && !divider.isDisplayable()) release();
    });
  }
}
