package org.assemblyengine.studio.actions;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext.CommandTargets;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.jspecify.annotations.Nullable;

/// A searchable view of the action registry for commands without a menu or dedicated shortcut.
///
/// It is a [QuickPicker], the popup Go to file shares: no title bar, the best match first (recent
/// actions, then the quality of the match), with shortcuts at right and context on the second line.
public final class CommandPalette {
  /// How many recently run actions the palette ranks first.
  private static final int RECENT_ACTIONS = 5;

  private static final QuickPicker.Recents RECENTS = new QuickPicker.Recents(RECENT_ACTIONS);
  private static final Map<Window, JDialog> dialogs = new HashMap<>();
  private static final Object FOCUS_ORIGIN = new Object();

  private static String historySuffix(ActionContext context) {
    return context.worldWorkspace() ? " (assembly design)" : " (site design)";
  }

  private CommandPalette() {}

  /// The palette returns focus to the control it covered when a choice closes it.
  public static @Nullable Component focusBeforePalette(@Nullable Component focus) {
    if (focus == null) return null;
    var picker = SwingUtilities.getAncestorOfClass(QuickPicker.class, focus);
    return picker instanceof QuickPicker<?> palette
            && palette.getClientProperty(FOCUS_ORIGIN) instanceof Component origin
        ? origin
        : focus;
  }

  /// Shows the action palette and restores focus to the component that had it when the palette
  /// closes.
  public static void show(Component parent, ActionContext context) {
    parent = overFocusedDialog(parent);
    Window owner =
        parent instanceof Window window ? window : SwingUtilities.getWindowAncestor(parent);
    var existing = dialogs.get(owner);
    if (existing != null && existing.isDisplayable()) {
      existing.toFront();
      return;
    }
    if (existing != null) dialogs.remove(owner, existing);

    var picker = createPicker(context);
    var dialog = picker.show(parent);
    dialogs.put(owner, dialog);
    dialog.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            dialog.removeWindowListener(this);
            dialogs.remove(owner, dialog);
          }
        });
  }

  /// A palette opened from a dialog of the window, such as Draw a box, opens over that dialog, so
  /// it is not hidden behind it and closing it returns focus there instead of to the window.
  private static Component overFocusedDialog(Component parent) {
    var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    Window window =
        parent instanceof Window self
            ? self
            : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
    if (focused != null
        && window != null
        && SwingUtilities.getWindowAncestor(focused) instanceof JDialog dialog
        && dialog.getOwner() == window
        && dialog.getContentPane() instanceof DialogScaffold) return focused;
    return parent;
  }

  /// The picker over the actions of a window, not yet in a window of its own.
  static QuickPicker<StudioAction> createPicker(ActionContext context) {
    return createPicker(context, RECENTS);
  }

  /// The same picker ranking against a given set of recent actions.
  static QuickPicker<StudioAction> createPicker(
      ActionContext context, QuickPicker.Recents recents) {
    return createPicker(context, recents, MenuBars.focusedComponent());
  }

  /// The origin is captured before the picker takes focus. Action routing and dock navigation both
  /// use that control while focus is in the picker.
  static QuickPicker<StudioAction> createPicker(
      ActionContext context, QuickPicker.Recents recents, @Nullable Component origin) {
    var paths = new HashMap<>(MenuBars.actionPaths(context));
    var targets = context.captureCommandTargets();
    Function<StudioAction, @Nullable String> reason =
        action -> unavailableReason(context, action.id(), origin, targets);
    var picker =
        new QuickPicker<>(
            "commandPalette",
            "Find action",
            () -> actions(context),
            action -> actionTitle(context, action, origin),
            action -> searchAliases(context, action, paths.getOrDefault(action.id(), "")),
            StudioAction::id,
            action -> cell(context, action, paths.get(action.id()), origin, reason.apply(action)),
            recents,
            blank -> "No actions match your search.",
            action -> run(context, action, origin, reason.apply(action)));
    picker.putClientProperty(FOCUS_ORIGIN, origin);
    picker.groupRecentMatches();
    picker.unavailableLast(action -> reason.apply(action) != null);
    picker.results().setName("commandPaletteActions");
    picker.whileShowing(() -> {
      var registry =
          refreshOnSiteActionChanges(
              context,
              () -> {
                paths.clear();
                paths.putAll(MenuBars.actionPaths(context));
                picker.refresh();
              });
      var availability = context.onAvailabilityChanged(picker::refresh);
      return () -> {
        availability.run();
        registry.run();
      };
    });
    return picker;
  }

  /// The ids of the actions run lately, newest first.
  static List<String> recent() {
    return RECENTS.keys();
  }

  private static List<StudioAction> actions(ActionContext context) {
    // Layer actions are always listed: the palette is their guaranteed keyboard path.
    // One row per action: an id a site also registers is listed once.
    var registered = new LinkedHashMap<String, StudioAction>();
    for (var action : Actions.all()) registered.put(action.id(), action);
    for (var action : context.siteActions().actions()) registered.putIfAbsent(action.id(), action);
    // An action with no use in this kind of site has no row, as it has no menu item or key.
    registered.keySet().removeIf(id -> Availability.hidden(context, id) != null);
    return new ArrayList<>(registered.values());
  }

  private static String actionTitle(
      ActionContext context, StudioAction action, @Nullable Component origin) {
    if (isPermissionChoice(action.id())) {
      return switch (action.id()) {
        case "agent.allow" -> "Go to permission request to allow a command";
        case "agent.allow-always" -> "Go to permission request to always allow it this session";
        default -> "Go to permission request to reject a command";
      };
    }
    if (action.id().equals("solve.show-in-view")) return action.name() + ": solve stop";
    return origin != null && isFocusedHistory(action.id())
        ? context.historyActionName(action.id().equals("edit.redo"), origin)
        : context.paletteActionName(action);
  }

  private static String searchAliases(ActionContext context, StudioAction action, String path) {
    var aliases =
        context.actionName(action) + " " + action.name() + " " + action.searchAlias() + " " + path;
    // The scope shown on a site history row is searchable without changing the rank of its name.
    return isSiteHistory(action.id())
        ? aliases + " " + context.paletteActionName(action) + historySuffix(context)
        : aliases;
  }

  private static ListRows.Cell cell(
      ActionContext context,
      StudioAction action,
      @Nullable String path,
      @Nullable Component origin,
      @Nullable String reason) {
    var shortcut =
        String.join(" / ", Actions.shortcuts(action).stream().map(StudioAction::keyText).toList());
    var title = actionTitle(context, action, origin);
    // A source step can have the site's history name even when the two histories point to
    // different edits. Keep the action ids reachable independently and identify the site action.
    if (isSiteHistory(action.id())) title += historySuffix(context);
    var explanation = reason == null ? actionDetail(context, action.id(), origin) : reason;
    String supporting =
        path == null ? explanation : explanation == null ? path : path + " · " + explanation;
    return new ListRows.Cell(title, shortcut, null, reason, supporting, supporting);
  }

  private static @Nullable String actionDetail(
      ActionContext context, String id, @Nullable Component origin) {
    if (isSiteHistory(id))
      return context.worldWorkspace()
          ? "Uses this assembly’s design history from any pane."
          : "Uses this site’s design history from any pane.";
    if (isFocusedHistory(id)) {
      if (origin == null) return "Uses the open editor’s history.";
      return MenuBars.contextualDesignEdit(id, context, origin) != null
          ? (context.worldWorkspace()
              ? "Uses this assembly’s design history here."
              : "Uses this site’s design history here.")
          : "Uses the history of the editor or text field that had focus.";
    }
    return isPermissionChoice(id) ? "Choose what the agent can run." : null;
  }

  private static boolean isFocusedHistory(String id) {
    return id.equals("edit.undo") || id.equals("edit.redo");
  }

  private static boolean isSiteHistory(String id) {
    return id.equals("edit.undo-workspace-edit") || id.equals("edit.redo-workspace-edit");
  }

  private static @Nullable String unavailableReason(
      ActionContext context, String id, @Nullable Component origin, CommandTargets targets) {
    // A row listed before its action left the site still answers when chosen.
    var hidden = Availability.hidden(context, id);
    if (hidden != null) return hidden.reason();
    var reason =
        MenuBars.actionReasonAtFocus(
            context, id, origin, origin != null && MenuBars.isFocusedTextAction(id));
    if (reason != null) return reason;
    var stale = targets.unavailableReason(id);
    return stale == null ? null : stale + " Reopen Find action.";
  }

  private static boolean isPermissionChoice(String id) {
    return id.equals("agent.allow") || id.equals("agent.allow-always") || id.equals("agent.reject");
  }

  /// Runs the chosen action, or says why it cannot run and leaves the palette open.
  private static boolean run(
      ActionContext context,
      StudioAction action,
      @Nullable Component origin,
      @Nullable String reason) {
    if (reason != null) {
      MenuBars.reportRefusal(context, action.id(), reason);
      return false;
    }
    if (isPermissionChoice(action.id())) {
      // Run after the popup closes so the card, not the search field, can take focus.
      SwingUtilities.invokeLater(() -> context.run("view.agent"));
      return true;
    }
    // The context owns execution and review. Server and world-changing commands reach it here so
    // it can open its command preview before any external operation begins.
    if (origin != null && MenuBars.isFocusedTextAction(action.id()))
      MenuBars.dispatchMenu(context, action.id(), origin);
    else context.run(action.id());
    return true;
  }

  private static Runnable refreshOnSiteActionChanges(ActionContext context, Runnable refresh) {
    var subscribing = new boolean[] {true};
    var active = new boolean[] {true};
    var remove =
        context
            .siteActions()
            .subscribe(
                new SiteActions.Listener() {
                  public void added(StudioAction action) {
                    changed();
                  }

                  public void removed(StudioAction action) {
                    changed();
                  }

                  private void changed() {
                    if (subscribing[0]) return;
                    SwingUtilities.invokeLater(() -> {
                      // A change queued before the palette closed is dropped.
                      if (active[0]) refresh.run();
                    });
                  }
                });
    subscribing[0] = false;
    return () -> {
      active[0] = false;
      remove.run();
    };
  }
}
