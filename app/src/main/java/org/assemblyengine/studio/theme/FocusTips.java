package org.assemblyengine.studio.theme;

import java.awt.AWTEvent;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.MenuSelectionManager;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.Timer;
import javax.swing.ToolTipManager;

/// Swing supplies hover tips. Keyboard traversal needs the same text without moving the pointer.
final class FocusTips {
  private static boolean installed;
  private Popup popup;
  private JComponent owner;
  // Whether a key was pressed since the last mouse press or the last time any window gained focus.
  // One flag serves every window: keys go to the window that has focus, and activating another
  // clears it, so a key it records was pressed in the window focus is now changing in.
  private boolean afterKey;
  private final Timer delay =
      new Timer(ToolTipManager.sharedInstance().getInitialDelay(), e -> show());
  private final Timer dismiss =
      new Timer(ToolTipManager.sharedInstance().getDismissDelay(), e -> hide());

  FocusTips() {
    delay.setRepeats(false);
    dismiss.setRepeats(false);
  }

  static void install() {
    if (installed || GraphicsEnvironment.isHeadless()) return;
    installed = true;
    var tips = new FocusTips();
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            tips::event,
            AWTEvent.FOCUS_EVENT_MASK
                | AWTEvent.KEY_EVENT_MASK
                | AWTEvent.MOUSE_EVENT_MASK
                | AWTEvent.WINDOW_FOCUS_EVENT_MASK);
  }

  /// What the listener [#install] adds is told of every event.
  void event(AWTEvent event) {
    // Read by id, not by class: a window event needs a window, which a test with no display can't
    // make, and no other event this listener is given has the id.
    if (event.getID() == WindowEvent.WINDOW_GAINED_FOCUS) afterKey = false;
    else if (event instanceof FocusEvent focus) {
      hide();
      if (byKeyboard(focus, afterKey) && focus.getComponent() instanceof JComponent component)
        schedule(component);
    } else if (event instanceof MouseEvent mouse && mouse.getID() == MouseEvent.MOUSE_PRESSED) {
      afterKey = false;
      hide();
    } else if (event instanceof KeyEvent key && key.getID() == KeyEvent.KEY_PRESSED) {
      afterKey = true;
      hide();
      switch (key.getKeyCode()) {
        case KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT -> {
          if (key.getComponent() instanceof JComponent component) schedule(component);
        }
      }
    }
  }

  /// Whether the builder moved focus with the keyboard: by Tab and the other traversal keys, or by
  /// another key in the same window, as a pane shortcut does. Journey 13: a form that closed gave
  /// focus back to the control that had it, and a window that opened focused its first control, and
  /// each showed that control's tip in a window with no title, which flashed up in window lists
  /// after Create plan and Render.
  ///
  /// @param afterKey whether a key was pressed since the last mouse press or the last time a window
  ///   gained focus
  static boolean byKeyboard(FocusEvent focus, boolean afterKey) {
    if (focus.getID() != FocusEvent.FOCUS_GAINED) return false;
    return switch (focus.getCause()) {
      case TRAVERSAL, TRAVERSAL_UP, TRAVERSAL_DOWN, TRAVERSAL_FORWARD, TRAVERSAL_BACKWARD -> true;
      case UNKNOWN -> afterKey;
      default -> false;
    };
  }

  /// The control whose tip is waiting to show, or null, for tests.
  JComponent scheduled() {
    return delay.isRunning() ? owner : null;
  }

  private void schedule(JComponent component) {
    owner = component;
    delay.restart();
  }

  private void show() {
    if (owner == null
        || !owner.isShowing()
        || !owner.isFocusOwner()
        || MenuSelectionManager.defaultManager().getSelectedPath().length != 0) return;
    var text =
        owner instanceof JTabbedPane tabs && tabs.getSelectedIndex() >= 0
            ? tabs.getToolTipTextAt(tabs.getSelectedIndex())
            : owner.getToolTipText();
    if (text == null || text.isBlank()) return;
    var tip = owner.createToolTip();
    tip.setTipText(text);
    var point = owner.getLocationOnScreen();
    java.awt.Rectangle anchor = owner.getVisibleRect();
    if (owner instanceof JTabbedPane tabs && tabs.getSelectedIndex() >= 0)
      anchor = tabs.getBoundsAt(tabs.getSelectedIndex());
    else if (owner instanceof javax.swing.JList<?> list && list.getSelectedIndex() >= 0)
      anchor = list.getCellBounds(list.getSelectedIndex(), list.getSelectedIndex());
    var screen = owner.getGraphicsConfiguration().getBounds();
    int x =
        Math.max(
            screen.x,
            Math.min(point.x + anchor.x, screen.x + screen.width - tip.getPreferredSize().width));
    int y = point.y + anchor.y + anchor.height;
    if (y + tip.getPreferredSize().height > screen.y + screen.height)
      y = point.y + anchor.y - tip.getPreferredSize().height;
    popup = PopupFactory.getSharedInstance().getPopup(owner, tip, x, y);
    popup.show();
    dismiss.restart();
  }

  private void hide() {
    delay.stop();
    dismiss.stop();
    if (popup != null) popup.hide();
    popup = null;
    owner = null;
  }
}
