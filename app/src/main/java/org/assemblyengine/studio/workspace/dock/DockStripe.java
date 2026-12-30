package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The rail at the window's left edge: a button for each task pane, then the drawer's tabs at its
/// foot.
///
/// Both hosts share it. The Site button reveals the Site even though its keyboard action toggles
/// the entire sidebar.
final class DockStripe extends StudioPanel {
  /// The action behind the site tree's button, which the hosts keep selected while it shows.
  static final String SHOW_SITE = "view.site";

  // Kit panes can share the rail without having a View action. Selection belongs to the
  // button itself, and only task buttons compete for the same space.
  private final List<JButton> taskButtons = new ArrayList<>();
  private final ActionContext actions;
  private final Map<String, JButton> buttons = new HashMap<>();

  DockStripe(PaneRegistry registry, ActionContext actions, DockHost host) {
    this.actions = actions;
    setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    StudioTheme.bg(this, "surface-base");
    var inset = StudioTheme.px("space-6");
    setBorder(Ui.pad(inset, inset, inset, inset));
    setPreferredSize(new Dimension(StudioTheme.px("stripe-width"), 0));

    var entries = registry.stripeEntries();
    var drawer = registry.drawerEntries();
    setVisible(!entries.isEmpty() || !drawer.isEmpty());
    for (var entry : entries) add(entry, host);
    // The drawer's tabs sit at the foot, apart from the task panes, since they open under the work
    // instead of changing the task.
    add(Box.createVerticalGlue());
    for (var entry : drawer) add(entry, host);
  }

  private void add(PaneSpec entry, DockHost host) {
    var button = button(entry, host);
    if (entry.viewAction() != null) buttons.put(entry.viewAction(), button);
    if (entry.region() == PaneRegion.LEFT) taskButtons.add(button);
    button.setAlignmentX(Component.CENTER_ALIGNMENT);
    add(button);
    add(Box.createVerticalStrut(StudioTheme.px("space-8")));
  }

  /// Marks the button for an action as showing its tool window, or not. An action with no button is
  /// ignored.
  void setSelected(String actionId, boolean selected) {
    var button = buttons.get(actionId);
    if (button != null) selectButton(button, selected);
  }

  private void selectButton(JButton button, boolean selected) {
    if (selected) {
      for (var other : taskButtons) {
        if (other != button) other.setSelected(false);
      }
    }
    button.setSelected(selected);
  }

  boolean focus(@Nullable String actionId) {
    var button = buttons.get(actionId);
    return button != null && button.requestFocusInWindow();
  }

  private JButton button(PaneSpec entry, DockHost host) {
    String actionId = entry.viewAction();
    var button =
        Buttons.quiet(
            Icons.get(entry.icon(), StudioTheme.px("icon-lg"), "text-secondary"), entry.title());
    button.putClientProperty("studio.actionId", actionId);
    String reason = actionId == null ? null : actions.unavailableReason(actionId);
    button.setEnabled(reason == null);
    if (reason != null) button.setToolTipText(entry.title() + ": " + reason);
    button.addActionListener(e -> {
      // Pressing the icon of what is already in front hides it, whatever has the keys.
      if (host.railPressed(entry)) {
        if (entry.region() == PaneRegion.LEFT) button.setSelected(false);
        return;
      }
      if (actionId == null || SHOW_SITE.equals(actionId)) host.focusPane(entry.id());
      else dispatch(actionId, button);
      if (button.isEnabled() && entry.region() == PaneRegion.LEFT) selectButton(button, true);
    });
    return button;
  }

  private void dispatch(String actionId, JButton button) {
    MenuBars.dispatch(actions, actionId);
    String reason = actions.unavailableReason(actionId);
    button.setEnabled(reason == null);
    button.setToolTipText(
        reason == null
            ? button.getAccessibleContext().getAccessibleName()
            : button.getAccessibleContext().getAccessibleName() + ": " + reason);
  }
}
