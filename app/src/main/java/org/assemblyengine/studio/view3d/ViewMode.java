package org.assemblyengine.studio.view3d;

import java.util.List;
import org.assemblyengine.studio.actions.Actions;

/// What the preview pane shows. Keep the enum names stable for saved site preferences.
public enum ViewMode {
  /// The scene drawn on the GPU, as the camera sees it.
  SCENE("scene.mode-3d", "axes", "Orbit and fly around the site."),

  /// The design's cells at one layer, looking down.
  PLAN("scene.mode-plan", "layer-plan", "Look down on one layer of the design."),

  /// The design's cells at one section, looking north.
  ELEVATION("scene.mode-elevation", "elevation", "Look north through one section of the design."),

  /// A section chart supplied by an extension or the recorded demo.
  PROFILE("scene.mode-profile", "elevation", "Read heights along a section."),

  /// A stored image from the selected historical plan.
  RENDER("scene.mode-render", "render", "See the selected plan’s rendered images.");

  static final List<ViewMode> PREVIEW_MODES = List.of(SCENE, PLAN, ELEVATION, RENDER, PROFILE);

  private final String actionId;

  private final String icon;
  private final String description;

  ViewMode(String actionId, String icon, String description) {
    this.actionId = actionId;
    this.icon = icon;
    this.description = description;
  }

  String actionId() {
    return actionId;
  }

  String icon() {
    return icon;
  }

  String description() {
    return description;
  }

  /// The name the interface shows.
  public String label() {
    return Actions.get(actionId).name();
  }
}
