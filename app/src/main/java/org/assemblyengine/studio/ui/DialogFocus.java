package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.WeakHashMap;
import javax.swing.SwingUtilities;

/** Restores the owner's prior focus after a modeless dialog closes. */
public final class DialogFocus {
  private static final WeakHashMap<Window, WindowAdapter> pending = new WeakHashMap<>();

  private DialogFocus() {}

  static Component capture(Window owner, Component fallback) {
    if (owner != null) clear(owner);
    var current = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner != null && (current == null || SwingUtilities.getWindowAncestor(current) != owner))
      current = owner.getMostRecentFocusOwner();
    return current == null ? fallback : current;
  }

  static void restore(Window owner, Component target) {
    restore(owner, target, false);
  }

  public static void restoreExplicitly(Window owner, Component target) {
    restore(owner, target, true);
  }

  private static void restore(Window owner, Component target, boolean explicit) {
    if (owner != null) clear(owner);
    if (target == null || !target.isDisplayable()) return;
    if (owner == null || owner.isFocused()) {
      requestIfUnclaimed(owner, target, explicit);
      return;
    }
    var listener =
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            clear(owner);
            requestIfUnclaimed(owner, target, explicit);
          }

          @Override
          public void windowClosed(WindowEvent event) {
            clear(owner);
          }
        };
    pending.put(owner, listener);
    owner.addWindowFocusListener(listener);
    owner.addWindowListener(listener);
    if (owner.isFocused()) {
      clear(owner);
      requestIfUnclaimed(owner, target, explicit);
    }
  }

  private static void requestIfUnclaimed(Window owner, Component target, boolean explicit) {
    SwingUtilities.invokeLater(() -> {
      if (!target.isShowing() || !target.isEnabled() || (owner != null && !owner.isFocused()))
        return;
      var current = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      if (explicit || current == null || current == target) target.requestFocusInWindow();
    });
  }

  private static void clear(Window owner) {
    var listener = pending.remove(owner);
    if (listener == null) return;
    owner.removeWindowFocusListener(listener);
    owner.removeWindowListener(listener);
  }
}
