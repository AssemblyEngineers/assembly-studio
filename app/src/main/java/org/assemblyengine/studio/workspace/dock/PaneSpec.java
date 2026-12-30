package org.assemblyengine.studio.workspace.dock;

import java.util.Objects;
import javax.swing.JComponent;
import org.assemblyengine.studio.actions.Actions;
import org.jspecify.annotations.Nullable;

/// A pane as the registry holds it: what a host needs to place it, label it and offer it in a menu.
///
/// @param id stable across runs, so a saved layout can name the pane
/// @param title the pane's name in tabs, the stripe and the View menu, in sentence case
/// @param icon the name of the icon for its tab and stripe button
/// @param region where the default layout puts it
/// @param order its place among the panes of its region, lowest first
/// @param closable whether the user may close the pane from its tab
/// @param floatable whether the user may drag the pane out into its own window
/// @param viewAction the id of the action that shows the pane, or null when no action does
/// @param component the pane itself, built once per workspace
public record PaneSpec(
    String id,
    String title,
    String icon,
    PaneRegion region,
    int order,
    boolean closable,
    boolean floatable,
    @Nullable String viewAction,
    JComponent component) {
  public static final String TITLE_PROPERTY = "studio.paneTitle";
  static final String ICON_PROPERTY = "studio.paneIcon";

  @Override
  public String title() {
    var current = component.getClientProperty(TITLE_PROPERTY);
    return current instanceof String name ? name : title;
  }

  public String tabTooltip() {
    var action = viewAction != null && Actions.has(viewAction) ? Actions.get(viewAction) : null;
    var description =
        switch (id) {
          case "inspector" -> "Inspect the selected element or site settings.";
          case "agent" -> "Work with an agent on this site.";
          case "review" -> "Decide which changes to keep.";
          case "plan" -> "See what the plan would change and what was applied.";
          case "annotations" -> "View and edit annotations on this site.";
          case WorkspacePanes.PROFILE -> "Read heights along a section.";
          default -> title();
        };
    return action == null || action.keyText().isBlank()
        ? description
        : description + " (" + action.keyText() + ")";
  }

  public String tabIcon() {
    var current = component.getClientProperty(ICON_PROPERTY);
    return current instanceof String name ? name : icon;
  }

  public PaneSpec {
    Objects.requireNonNull(id);
    Objects.requireNonNull(title);
    Objects.requireNonNull(icon);
    Objects.requireNonNull(region);
    Objects.requireNonNull(component);
    if (id.isBlank()) throw new IllegalArgumentException("A pane needs an id.");
  }
}
