package org.assemblyengine.studio.workspace;

import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.workspace.dock.WorkspaceLayout;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// Whether the Inspector keeps its element or follows the selection.
///
/// Pinning the Inspector keeps its element, and unpinning returns it to the selection. While the
/// builder has pinned it, wherever the window's width has put it, Follow lets the pane stay open
/// and follow the caret. It lives in `workspace` rather than `dock`, which does not bind commands.
final class InspectorPin {
  private final WorkspaceLayout layout;
  private final ElementInspector inspector;
  private final BooleanSupplier closed;
  private final Runnable availabilityChanged;

  /// @param closed whether the site has closed, after which Follow is refused
  /// @param availabilityChanged tells the window's commands that what they offer may have changed
  InspectorPin(
      WorkspaceLayout layout,
      ElementInspector inspector,
      BooleanSupplier closed,
      Runnable availabilityChanged) {
    this.layout = layout;
    this.inspector = inspector;
    this.closed = closed;
    this.availabilityChanged = availabilityChanged;
  }

  void bind(CommandBindings commands) {
    commands.bind("view.pin-inspector", () -> layout.pinInspector(!layout.pinOn()));
    commands.bind("view.inspector-follow", this::toggleFollow, this::followUnavailable);
  }

  /// The builder pinned or unpinned the Inspector.
  void chosen(boolean pinned) {
    if (pinned) inspector.hold();
    else inspector.follow();
    availabilityChanged.run();
  }

  /// Whether the builder pinned the Inspector, wherever the window's width has put it.
  boolean pinChosen() {
    return Boolean.TRUE.equals(layout.pinChoice());
  }

  private @Nullable String followUnavailable() {
    if (closed.getAsBoolean()) return "This site is closed.";
    return pinChosen() ? null : "Pin the Inspector first.";
  }

  private void toggleFollow() {
    if (followUnavailable() != null) return;
    if (inspector.following()) inspector.hold();
    else inspector.follow();
    availabilityChanged.run();
  }
}
