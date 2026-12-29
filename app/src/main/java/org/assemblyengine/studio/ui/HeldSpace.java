package org.assemblyengine.studio.ui;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.lang.ref.WeakReference;
import javax.swing.JRootPane;
import javax.swing.RootPaneContainer;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// The window owns a held Space after the original button loses focus and disarms. The observer
/// holds only a weak reference so an abandoned tree can be collected.
final class HeldSpace implements AWTEventListener, HierarchyListener {
  private final WeakReference<JRootPane> root;

  private HeldSpace(JRootPane root) {
    this.root = new WeakReference<>(root);
  }

  static @Nullable JRootPane rootOf(Component component) {
    if (component == null) return null;
    var window =
        component instanceof Window top ? top : SwingUtilities.getWindowAncestor(component);
    return window instanceof RootPaneContainer container
        ? container.getRootPane()
        : SwingUtilities.getRootPane(component);
  }

  static boolean awaitingRelease(@Nullable JRootPane root) {
    return root != null && root.getClientProperty(HeldSpace.class) != null;
  }

  static void followFocus(@Nullable JRootPane root, @Nullable Component opposite) {
    if (root == null || awaitingRelease(root)) return;
    var window = SwingUtilities.getWindowAncestor(root);
    if (window != null
        && (!root.isShowing()
            || window != KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow()))
      return;
    // Removal can leave the opposite owner unknown even though the window keeps focus.
    if (opposite == null ? window == null : rootOf(opposite) != root) return;
    var held = new HeldSpace(root);
    root.putClientProperty(HeldSpace.class, held);
    root.addHierarchyListener(held);
    // Observe release before dispatch to the new focus owner, which may consume the key.
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            held,
            AWTEvent.KEY_EVENT_MASK
                | AWTEvent.FOCUS_EVENT_MASK
                | AWTEvent.WINDOW_EVENT_MASK
                | AWTEvent.WINDOW_FOCUS_EVENT_MASK);
  }

  @Override
  public void eventDispatched(AWTEvent event) {
    var pane = root.get();
    if (pane == null || endsHold(pane, event)) stop(pane);
  }

  private static boolean endsHold(JRootPane pane, AWTEvent event) {
    return switch (event) {
      case KeyEvent key ->
          (key.getID() == KeyEvent.KEY_RELEASED && key.getKeyCode() == KeyEvent.VK_SPACE)
              || rootOf(key.getComponent()) != pane;
      case FocusEvent focus ->
          focus.getID() == FocusEvent.FOCUS_GAINED && rootOf(focus.getComponent()) != pane;
      case WindowEvent window ->
          window.getWindow() == SwingUtilities.getWindowAncestor(pane)
              && switch (window.getID()) {
                case WindowEvent.WINDOW_LOST_FOCUS,
                    WindowEvent.WINDOW_DEACTIVATED,
                    WindowEvent.WINDOW_CLOSED ->
                    true;
                default -> false;
              };
      default -> false;
    };
  }

  @Override
  public void hierarchyChanged(HierarchyEvent event) {
    var pane = root.get();
    if (pane == null
        || !pane.isShowing()
        || (event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0) stop(pane);
  }

  private void stop(@Nullable JRootPane pane) {
    Toolkit.getDefaultToolkit().removeAWTEventListener(this);
    if (pane == null) return;
    pane.removeHierarchyListener(this);
    if (pane.getClientProperty(HeldSpace.class) == this)
      pane.putClientProperty(HeldSpace.class, null);
  }
}
