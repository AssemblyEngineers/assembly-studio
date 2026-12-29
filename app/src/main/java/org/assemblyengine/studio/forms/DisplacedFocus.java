package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// Decides whether a rebuilt form may take back the focus its rebuild displaced.
///
/// Removing the focused control makes the window move focus on to its first control, the toolbar's
/// site button, before the replacement exists. That move is the platform's, not the builder's, so
/// it must not end the handoff. A focus change the builder makes in the meantime, a click or a key
/// elsewhere, still wins.
final class DisplacedFocus implements BooleanSupplier {
  private final @Nullable Component previous;
  private final @Nullable SettingFocusHandoff handoff;
  private boolean abandoned;

  private DisplacedFocus(@Nullable Component previous, Container removed) {
    this.previous = previous;
    if (previous != null && SwingUtilities.isDescendingFrom(previous, removed)) {
      handoff = new SettingFocusHandoff(previous, () -> abandoned = true);
      handoff.removing(removed);
    } else handoff = null;
  }

  /// Starts following focus held by `previous` before `removed` is taken out of the window.
  static DisplacedFocus before(@Nullable Component previous, Container removed) {
    return new DisplacedFocus(previous, removed);
  }

  @Override
  public boolean getAsBoolean() {
    if (handoff != null) return !abandoned && handoff.permitsRestore();
    var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var current = manager.getFocusOwner();
    // Removing the predecessor can temporarily clear focus. A new owner ends the handoff.
    if (current == null) current = manager.getPermanentFocusOwner();
    return current == null || current == previous;
  }

  /// Stops listening once the replacement has had its chance to take focus.
  void close() {
    if (handoff != null) handoff.close();
  }
}
