package org.assemblyengine.studio.actions;

import java.util.List;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/// What a window offers the menus and the palette: running an action and naming its command.
///
/// A window implements this so [MenuBars] can build its menus without knowing what the window does
/// with each action id.
public interface ActionContext {
  /// Runs the action with this id, which is a key of [Actions].
  void run(String id);

  /// The `ae` command line an action would run in this window, or null when the action runs no
  /// command.
  @Nullable String commandLine(String id);

  /// Shows a line in the status bar, or clears it when null.
  void status(String text);

  /// Clears the status bar's line only while it still shows this text, so a caller can take back a
  /// notice that stopped being true without erasing a newer one. A context with no status bar of
  /// its own has nothing to clear.
  default void clearStatus(String text) {}

  /// Why this action is unavailable in the current window, or null when it is available.
  default @Nullable String unavailableReason(String id) {
    return null;
  }

  /// Whether this window is editing a world and its selected assembly.
  default boolean worldWorkspace() {
    return false;
  }

  default String actionName(StudioAction action) {
    return action.name();
  }

  /// Names the action in Find action when the shared button label needs its target spelled out.
  default String paletteActionName(StudioAction action) {
    return actionName(action);
  }

  @FunctionalInterface
  interface CommandTargets {
    CommandTargets LIVE = id -> null;

    /// The captured target for a scoped action, or null for an action that resolves when invoked.
    @Nullable DisplayedTarget target(String actionId);

    default @Nullable String unavailableReason(String actionId) {
      var target = target(actionId);
      return target == null ? null : target.unavailableReason();
    }
  }

  /// While a present capture is current, a fresh capture for the same action binds the same target.
  /// An absent capture has no dispatchable target, even when a menu can reuse its item.
  record DisplayedTarget(BooleanSupplier current, String changedReason) {
    private static final BooleanSupplier ABSENT = () -> false;

    public static DisplayedTarget absent(String changedReason) {
      return new DisplayedTarget(ABSENT, changedReason);
    }

    boolean isAbsent() {
      return current == ABSENT;
    }

    boolean sameBinding(@Nullable DisplayedTarget other) {
      if (other == null) return false;
      if (isAbsent()) return other.isAbsent();
      return !other.isAbsent() && current.getAsBoolean();
    }

    @Nullable String unavailableReason() {
      return current.getAsBoolean() ? null : changedReason;
    }
  }

  /// Captures the targets a displayed menu or Find action choice must still refer to at dispatch.
  /// Menus keep this across dismissal, so the snapshot uses lightweight identities.
  default CommandTargets captureCommandTargets() {
    return CommandTargets.LIVE;
  }

  default boolean isActionSelected(String id) {
    return false;
  }

  /// Whether the close-tab shortcut must stay with the tab, even during a file operation.
  default boolean hasOpenTab() {
    return false;
  }

  /// The window to use when the active window does not belong to this context.
  default java.awt.@Nullable Window actionWindow() {
    return null;
  }

  /// Whether a focused text control is temporarily locked by a workspace operation.
  default boolean isTextEditLocked(java.awt.Component focused) {
    return false;
  }

  /// Whether Undo and Redo act on the site's last design edit at this focus.
  default boolean designUndoAt(java.awt.@Nullable Component focused) {
    return false;
  }

  /// The history of its own that `focused` works on without being text, as a kit's grid works on
  /// its text, or null. Undo and Redo there act on it and never on the site's design.
  default @Nullable OwnHistory ownHistoryAt(java.awt.@Nullable Component focused) {
    return null;
  }

  interface OwnHistory {
    /// Why Undo, or Redo, has no step to take now, or null when it has one.
    @Nullable String unavailableReason(boolean redo);

    void step(boolean redo);
  }

  /// Names the next focused history step, if any, for the Edit menu.
  default String historyActionName(boolean redo, java.awt.Component focused) {
    return redo ? "Redo" : "Undo";
  }

  /// Ordered actions for the current site's toolbar, independent of the selected plan row.
  default List<String> toolbarCommands() {
    return List.of();
  }

  /// Why a command that would be the toolbar's next step is waiting, or null when it is not. The
  /// toolbar keeps such a command in place, disabled, with this as its reason: a step that left and
  /// came back each time the engine restarts would make the toolbar flicker, and at times leave it
  /// empty.
  default @Nullable String toolbarWaitReason(String id) {
    return null;
  }

  default boolean primaryCommand(String id) {
    return !id.equals("plan.render") && toolbarCommands().contains(id);
  }

  default void runToolbarCommand(String id) {
    run(id);
  }

  /// Calls the listener whenever something other than the user's own command may have changed what
  /// is available, such as a pane maximized from its header. A menu bar reads availability when a
  /// menu opens, so it listens here to keep the keys of its items alive in between.
  ///
  /// @return what stops the listening
  default Runnable onAvailabilityChanged(Runnable listener) {
    return () -> {};
  }

  /// The actions this window adds on top of [Actions]. A window that has a layer answers `run` and
  /// `unavailableReason` for its ids too. A context with no window of its own has an empty, closed
  /// layer.
  default SiteActions siteActions() {
    return SiteActions.NONE;
  }

  /// Whether this window runs on demo fixtures, which adds the Demo menu.
  default boolean demo() {
    return false;
  }

  /// The ids of the actions that show a pane. The View menu puts them in its own fixed order. A
  /// window with a pane registry answers from it.
  default List<String> viewPaneActions() {
    return List.of(
        "view.site",
        "view.inspector",
        "view.review",
        "view.plan",
        "view.agent",
        "view.annotations",
        "view.3d");
  }
}
