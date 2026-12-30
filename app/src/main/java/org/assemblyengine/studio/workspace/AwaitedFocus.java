package org.assemblyengine.studio.workspace;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// The keyboard an open asked for, owed to a grid that is still being read. A press anywhere but in
/// the kit's own pane means the builder has moved on, and the keyboard stays where they put it.
final class AwaitedFocus implements AWTEventListener, AutoCloseable {
  // The pane's content, or null until there is a pane.
  private @Nullable Component pane;
  private boolean owed = true;

  AwaitedFocus() {
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(this, AWTEvent.MOUSE_EVENT_MASK | AWTEvent.KEY_EVENT_MASK);
  }

  void awaitIn(Component content) {
    pane = content;
  }

  boolean isFor(Component content) {
    return pane == content;
  }

  boolean owed() {
    return owed;
  }

  @Override
  public void eventDispatched(AWTEvent event) {
    int id = event.getID();
    if (id != MouseEvent.MOUSE_PRESSED && id != KeyEvent.KEY_PRESSED) return;
    if (pane != null
        && event.getSource() instanceof Component source
        && SwingUtilities.isDescendingFrom(source, pane)) return;
    close();
  }

  @Override
  public void close() {
    owed = false;
    Toolkit.getDefaultToolkit().removeAWTEventListener(this);
  }
}
