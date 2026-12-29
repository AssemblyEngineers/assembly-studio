package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.lang.ref.WeakReference;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// Follows the focus displaced by an Inspector rebuild until its replacement receives focus. Only
/// traversal away from a control the form is removing can extend the handoff.
final class SettingFocusHandoff extends FocusAdapter {
  private final Runnable abandon;
  private final @Nullable Component scope;
  private final MouseAdapter pressListener =
      new MouseAdapter() {
        @Override
        public void mousePressed(MouseEvent event) {
          // A click on the fallback itself does not have to generate a focus event.
          if (event.getComponent() == observed.get()) abandon.run();
        }
      };
  // A pending handoff must not keep a removed component and its form alive.
  private WeakReference<Component> observed = new WeakReference<>(null);
  private WeakReference<Component> displaced = new WeakReference<>(null);
  private WeakReference<Component> requested = new WeakReference<>(null);
  private boolean removing;

  SettingFocusHandoff(@Nullable Component owner, Runnable abandon) {
    this.abandon = abandon;
    scope = scopeOf(owner);
    watch(owner);
  }

  void removing(Container subtree) {
    var owner = observed.get();
    if (owner != null && SwingUtilities.isDescendingFrom(owner, subtree)) removing = true;
  }

  void requesting(Component target) {
    requested = new WeakReference<>(target);
  }

  boolean permitsRestore() {
    var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var owner = observed.get();
    var current = manager.getFocusOwner();
    if (current != null) return current == owner;
    var permanent = manager.getPermanentFocusOwner();
    return permanent == null || permanent == owner || permanent == displaced.get();
  }

  @Override
  public void focusLost(FocusEvent event) {
    var owner = observed.get();
    if (event.getComponent() != owner) return;
    var next = event.getOppositeComponent();
    if (next != null && next == requested.get() && event.getCause() == FocusEvent.Cause.UNKNOWN)
      return;
    if (removing && next == null && event.getCause() == FocusEvent.Cause.CLEAR_GLOBAL_FOCUS_OWNER)
      return;
    if (removing && disposalTraversal(event)) {
      displaced = new WeakReference<>(owner);
      watch(next);
      removing = false;
    } else abandon.run();
  }

  private boolean disposalTraversal(FocusEvent event) {
    var next = event.getOppositeComponent();
    return next != null
        && scopeOf(next) == scope
        && (event.getCause() == FocusEvent.Cause.TRAVERSAL_FORWARD
            || event.getCause() == FocusEvent.Cause.TRAVERSAL_BACKWARD);
  }

  void close() {
    watch(null);
    displaced.clear();
    requested.clear();
  }

  private void watch(@Nullable Component next) {
    var owner = observed.get();
    if (owner != null) {
      owner.removeFocusListener(this);
      owner.removeMouseListener(pressListener);
    }
    observed = new WeakReference<>(next);
    if (next != null) {
      next.addFocusListener(this);
      next.addMouseListener(pressListener);
    }
  }

  private static @Nullable Component scopeOf(@Nullable Component component) {
    if (component == null) return null;
    var window = SwingUtilities.getWindowAncestor(component);
    return window == null ? SwingUtilities.getRootPane(component) : window;
  }
}
