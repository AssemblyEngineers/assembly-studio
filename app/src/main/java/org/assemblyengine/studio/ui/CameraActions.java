package org.assemblyengine.studio.ui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.RenderCameraMoves;
import org.assemblyengine.studio.artifacts.RenderCameraMoves.Pan;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;

/// The action ids that move the camera of a saved render, and the edit each one makes.
///
/// Reset is not an edit: it goes back to the default image and runs nothing, so it has an id here
/// but no move.
public final class CameraActions {
  /// The id of the action that returns to the default image.
  public static final String RESET = "render.reset-camera";

  /// One edit of the camera, for the look the view is drawn from and the size of a pan or raise
  /// step.
  @FunctionalInterface
  interface Edit {
    Camera apply(Camera camera, String look, int step);
  }

  private static final Map<String, Edit> EDITS = new LinkedHashMap<>();

  /// The toolbar's buttons, in order, with the label of each. They repeat the names the action
  /// registry gives, which a test keeps in step because this package cannot read the registry.
  static final Map<String, String> BUTTONS = new LinkedHashMap<>();

  static {
    BUTTONS.put("render.orbit-left", "Orbit left");
    BUTTONS.put("render.orbit-right", "Orbit right");
    BUTTONS.put("render.tilt-up", "Tilt up");
    BUTTONS.put("render.tilt-down", "Tilt down");
    BUTTONS.put("render.move-closer", "Move closer");
    BUTTONS.put("render.move-farther", "Move farther");
    BUTTONS.put(RESET, "Reset camera");
  }

  static {
    int turn = RenderCameraMoves.ORBIT_STEP;
    int lean = RenderCameraMoves.TILT_STEP;
    EDITS.put("render.orbit-left", (c, v, s) -> RenderCameraMoves.orbit(c, -turn));
    EDITS.put("render.orbit-right", (c, v, s) -> RenderCameraMoves.orbit(c, turn));
    EDITS.put("render.tilt-up", (c, look, s) -> RenderCameraMoves.tilt(c, lean, look));
    EDITS.put("render.tilt-down", (c, look, s) -> RenderCameraMoves.tilt(c, -lean, look));
    EDITS.put("render.move-closer", (c, v, s) -> RenderCameraMoves.closer(c));
    EDITS.put("render.move-farther", (c, v, s) -> RenderCameraMoves.farther(c));
    EDITS.put("render.pan-left", (c, v, s) -> RenderCameraMoves.pan(c, v, s, Pan.LEFT));
    EDITS.put("render.pan-right", (c, v, s) -> RenderCameraMoves.pan(c, v, s, Pan.RIGHT));
    EDITS.put("render.pan-forward", (c, v, s) -> RenderCameraMoves.pan(c, v, s, Pan.FORWARD));
    EDITS.put("render.pan-back", (c, v, s) -> RenderCameraMoves.pan(c, v, s, Pan.BACK));
    EDITS.put("render.raise-target", (c, v, s) -> RenderCameraMoves.raise(c, s));
    EDITS.put("render.lower-target", (c, v, s) -> RenderCameraMoves.raise(c, -s));
  }

  private CameraActions() {}

  /// Every id, in menu order, with reset last.
  public static List<String> ids() {
    var ids = new java.util.ArrayList<>(EDITS.keySet());
    ids.add(RESET);
    return List.copyOf(ids);
  }

  static Edit edit(String id) {
    var edit = EDITS.get(id);
    if (edit == null) throw new IllegalArgumentException(id);
    return edit;
  }

  static boolean isMove(String id) {
    return EDITS.containsKey(id);
  }
}
