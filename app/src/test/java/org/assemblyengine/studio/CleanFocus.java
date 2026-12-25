package org.assemblyengine.studio;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// Starts each test class with nothing focused. Java keeps one focus owner for the whole process,
/// and test windows are never shown, so a control from an earlier class would otherwise keep the
/// keyboard and change what the next class sees.
public final class CleanFocus implements BeforeAllCallback {
  @Override
  public void beforeAll(ExtensionContext context) throws Exception {
    if (SwingUtilities.isEventDispatchThread()) clear();
    else SwingUtilities.invokeAndWait(CleanFocus::clear);
  }

  private static void clear() {
    var none = new NoFocus();
    KeyboardFocusManager.setCurrentKeyboardFocusManager(none);
    none.forget(null);
    KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
  }

  private static final class NoFocus extends DefaultKeyboardFocusManager {
    void forget(Component nobody) {
      setGlobalFocusOwner(nobody);
      setGlobalPermanentFocusOwner(nobody);
    }
  }
}
