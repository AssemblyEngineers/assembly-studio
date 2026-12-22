package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeListener;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;

/// Escape in the drawer returns focus to the work surface, the editor or the preview, that last had
/// the keys.
///
/// A control in the drawer can handle Escape first, for example to clear its filter. Otherwise
/// focus returns to the last editor or preview pane, with the editor as a fallback, and the drawer
/// stays open. It follows focus from when it is installed until it is closed.
final class WorkFocus {
  private static final List<String> WORK = List.of("editor", "view3d");

  private final PaneRegistry panes;
  private final DockHost dock;
  private final Consumer<Component> focused;
  private final PropertyChangeListener listener = event -> focused(event.getNewValue());
  private String lastWork = "editor";
  private boolean closed;

  /// @param focused also told each component that takes focus in Studio
  WorkFocus(PaneRegistry panes, DockHost dock, Consumer<Component> focused) {
    this.panes = panes;
    this.dock = dock;
    this.focused = focused;
  }

  /// Starts following focus, and binds Escape in each drawer pane registered now.
  void install() {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addPropertyChangeListener("permanentFocusOwner", listener);
    for (var spec : panes.drawerEntries()) bindEscape(spec.component());
  }

  /// Binds Escape in a drawer pane, for one that is registered after [#install].
  void bindEscape(JComponent pane) {
    pane.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "studio.returnToWork");
    pane.getActionMap()
        .put(
            "studio.returnToWork",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                if (!closed) dock.focusPane(dock.isOpen(lastWork) ? lastWork : "editor");
              }
            });
  }

  private void focused(Object focus) {
    if (!(focus instanceof Component owner)) return;
    focused.accept(owner);
    for (var id : WORK) {
      var spec = panes.find(id);
      if (spec != null && SwingUtilities.isDescendingFrom(owner, spec.component())) lastWork = id;
    }
  }

  /// Stops following focus. Escape in the drawer does nothing after this.
  void close() {
    closed = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removePropertyChangeListener("permanentFocusOwner", listener);
  }
}
