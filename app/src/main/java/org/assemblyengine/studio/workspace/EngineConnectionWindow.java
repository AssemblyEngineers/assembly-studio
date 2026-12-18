package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.util.function.Supplier;
import javax.swing.JDialog;

/// The site's Engine connection window.
///
/// There is at most one: asking again brings it forward, at the field asked for. It closes, with
/// the checks it runs, when the site closes, and none opens after that. A demo site has no engine
/// to connect, so it never opens one.
final class EngineConnectionWindow {
  private final Component parent;
  private final boolean demo;
  private final Supplier<LanguageConnectionPanel> content;
  private JDialog dialog;
  private boolean closed;

  /// @param parent the component whose window the dialog sits over
  /// @param content makes the window's content for the site, each time one opens
  EngineConnectionWindow(
      Component parent, boolean demo, Supplier<LanguageConnectionPanel> content) {
    this.parent = parent;
    this.demo = demo;
    this.content = content;
  }

  /// Brings the window forward, or opens it, with focus in `input` when one is named.
  void open(LanguageConnectionPanel.Input input) {
    if (demo || closed) return;
    var open = panel();
    if (open != null) {
      if (input != null) open.focusInput(input);
      dialog.toFront();
      return;
    }
    dialog = content.get().show(parent, "Engine connection");
    if (input != null) panel(dialog).focusInput(input);
  }

  /// The content of the open window, or null when none is open.
  LanguageConnectionPanel panel() {
    return dialog != null && dialog.isDisplayable() ? panel(dialog) : null;
  }

  /// An open window lists the site's stored world snapshots again.
  void refreshStored() {
    var open = panel();
    if (open != null) open.refreshStored();
  }

  /// Stops what the window runs and closes it. A builder may already have closed it.
  void close() {
    closed = true;
    if (dialog == null) return;
    panel(dialog).close();
    dialog.dispose();
  }

  private static LanguageConnectionPanel panel(JDialog dialog) {
    return (LanguageConnectionPanel) dialog.getContentPane();
  }
}
