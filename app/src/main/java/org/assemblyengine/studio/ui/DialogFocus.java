package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/** Returns keyboard focus to a modeless dialog's owner when it closes. */
public final class DialogFocus {
  private static final WeakHashMap<Window, WindowAdapter> pending = new WeakHashMap<>();

  private DialogFocus() {}

  static @Nullable Component capture(@Nullable Window owner, @Nullable Component fallback) {
    if (owner != null) clear(owner);
    var current = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner != null && (current == null || SwingUtilities.getWindowAncestor(current) != owner))
      current = owner.getMostRecentFocusOwner();
    return current == null ? fallback : current;
  }

  static void restore(@Nullable Window owner, @Nullable Component target) {
    restore(owner, target, current -> current == null || current == target, null);
  }

  public static void restoreExplicitly(Window owner, Component target) {
    restore(owner, target, current -> true, null);
  }

  static void restoreAfterChoice(
      @Nullable Window owner,
      Window popup,
      @Nullable Component previous,
      @Nullable Component anchor) {
    if (owner == null || SwingUtilities.getWindowAncestor(anchor) != owner) return;
    var active = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
    if (active != null && active != owner && active != popup) return;
    // The owner's automatic return can land on the old control. Replace only that return, while
    // the popup is closing, so subsequent navigation keeps focus even if the choice writes later.
    restore(
        owner,
        anchor,
        current -> {
          if (SwingUtilities.getWindowAncestor(anchor) != owner) return false;
          var returning = current == null ? owner.getMostRecentFocusOwner() : current;
          return returning == null || returning == previous || returning == anchor;
        },
        popup);
  }

  private static void restore(
      @Nullable Window owner,
      @Nullable Component target,
      Predicate<@Nullable Component> unclaimed,
      @Nullable Window popup) {
    if (owner != null) clear(owner);
    if (target == null || !target.isDisplayable()) return;
    if (owner == null || owner.isFocused()) {
      requestIfUnclaimed(owner, target, unclaimed);
      return;
    }
    var listener =
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            clear(owner);
            var from = event.getOppositeWindow();
            if (popup == null || from == null || from == popup)
              requestIfUnclaimed(owner, target, unclaimed);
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
      requestIfUnclaimed(owner, target, unclaimed);
    }
  }

  private static void requestIfUnclaimed(
      @Nullable Window owner, Component target, Predicate<@Nullable Component> unclaimed) {
    SwingUtilities.invokeLater(() -> {
      if (!target.isShowing() || !target.isEnabled() || (owner != null && !owner.isFocused()))
        return;
      var current = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      // Focus already back on the target needs no request. Asking again would also override a
      // request made since, such as a pane that takes focus when the dialog's work finishes,
      // which reaches the focus owner only in a later event.
      if (current != target && unclaimed.test(current)) target.requestFocusInWindow();
    });
  }

  private static void clear(Window owner) {
    var listener = pending.remove(owner);
    if (listener == null) return;
    owner.removeWindowFocusListener(listener);
    owner.removeWindowListener(listener);
  }
}
