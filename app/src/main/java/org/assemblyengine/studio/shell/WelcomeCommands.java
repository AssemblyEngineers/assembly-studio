package org.assemblyengine.studio.shell;

import javax.swing.JButton;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.ui.Buttons;
import org.jspecify.annotations.Nullable;

/// Ties a Welcome button to an action in the registry: it runs the action, and while the action is
/// unavailable it is blocked, not disabled, so it stays focusable and carries the reason in its
/// tooltip and accessible description.
final class WelcomeCommands {
  private WelcomeCommands() {}

  static JButton bind(ActionContext actions, JButton button, String id, String name) {
    button.setName(name);
    button.putClientProperty("studio.actionId", id);
    var label = button.getText();
    button
        .getAccessibleContext()
        .setAccessibleName(label.endsWith("…") ? label.substring(0, label.length() - 1) : label);
    sync(actions, button, id);
    button.addActionListener(event -> MenuBars.dispatch(actions, id));
    return button;
  }

  /// Follows the action's availability, which changes while an engine is found or chosen. It asks
  /// [Availability], as dispatch does, so a button never promises what a click would refuse.
  static void sync(ActionContext actions, JButton button, String id) {
    var reason = reason(actions, id);
    // Blocked, not disabled: a keyboard user can reach the button and hear the reason.
    Buttons.block(button, reason);
  }

  static @Nullable String reason(ActionContext actions, String id) {
    return Availability.of(actions, id).reason();
  }
}
