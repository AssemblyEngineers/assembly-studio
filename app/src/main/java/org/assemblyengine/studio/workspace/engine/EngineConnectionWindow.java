package org.assemblyengine.studio.workspace.engine;

import java.awt.Component;
import java.util.Objects;
import java.util.function.Supplier;
import javax.swing.JDialog;
import org.jspecify.annotations.Nullable;

/// The site's Engine connection window.
///
/// There is at most one: asking again brings it forward, at the field asked for. It closes, with
/// the checks it runs, when the site closes, and none opens after that. A demo site has no engine
/// to connect, so it never opens one.
public final class EngineConnectionWindow {
  private final Component parent;
  private final boolean demo;
  private final Supplier<LanguageConnectionPanel> content;
  private @Nullable JDialog dialog;
  private boolean closed;

  /// @param parent the component whose window the dialog sits over
  /// @param content makes the window's content for the site, each time one opens
  public EngineConnectionWindow(
      Component parent, boolean demo, Supplier<LanguageConnectionPanel> content) {
    this.parent = parent;
    this.demo = demo;
    this.content = content;
  }

  /// Brings the window forward, or opens it, with focus in `input` when one is named.
  public void open(LanguageConnectionPanel.@Nullable Input input) {
    if (demo || closed) return;
    var open = panel();
    if (open != null) {
      if (input != null) open.focusInput(input);
      // A window's content means there is a window.
      Objects.requireNonNull(dialog).toFront();
      return;
    }
    dialog = content.get().show(parent, "Engine connection");
    if (input != null) panel(dialog).focusInput(input);
  }

  /// The content of the open window, or null when none is open.
  public @Nullable LanguageConnectionPanel panel() {
    return dialog != null && dialog.isDisplayable() ? panel(dialog) : null;
  }

  /// An open window lists the site's stored world snapshots again.
  public void refreshStored() {
    var open = panel();
    if (open != null) open.refreshStored();
  }

  /// Stops what the window runs and closes it. A builder may already have closed it.
  public void close() {
    closed = true;
    if (dialog == null) return;
    panel(dialog).close();
    dialog.dispose();
  }

  private static LanguageConnectionPanel panel(JDialog dialog) {
    return (LanguageConnectionPanel) dialog.getContentPane();
  }
}
