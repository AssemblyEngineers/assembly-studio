package org.assemblyengine.studio.workspace;

import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;

/// The profile panel, which a window has while something supplies the site a profile. A site with
/// none shows no empty pane and no button for one.
final class ProfilePane {
  private final PaneRegistry panes;
  private final BooleanSupplier supplied;
  private final Runnable changed;
  private final ToolWindow window = new ToolWindow(WorkspacePanes.PROFILE, "Profile", "elevation");
  private boolean closed;

  /// @param chart the preview's profile chart for the panel
  /// @param supplied whether anything supplies the site a profile
  /// @param changed runs after a source arrives, goes or changes, since that can change which
  ///   commands can run
  ProfilePane(PaneRegistry panes, JComponent chart, BooleanSupplier supplied, Runnable changed) {
    this.panes = panes;
    this.supplied = supplied;
    this.changed = changed;
    window.body().add(chart);
    register();
  }

  JComponent component() {
    return window;
  }

  /// Takes in that a source arrived, went or changed.
  void sync() {
    if (closed) return;
    register();
    changed.run();
  }

  private void register() {
    boolean present = panes.find(WorkspacePanes.PROFILE) != null;
    if (supplied.getAsBoolean() == present) return;
    if (present) panes.remove(WorkspacePanes.PROFILE);
    else panes.register(WorkspacePanes.profile(window));
  }

  /// Leaves the pane as it is while the window closes, so that the layout saved then still has it.
  void close() {
    closed = true;
  }
}
