package org.assemblyengine.studio.actions;

import java.util.List;

/// What the mouse and the trackpad do in the preview, written once.
///
/// The pointer has no action ids, so nothing in the registry says that Option and a drag orbit the
/// 3D view. The hint in the view and the Help dialog both read this list, and `CameraMouseTest`
/// drives every 3D row through the real mouse handler, so the words cannot drift from the mapping.
public final class ViewControls {
  private ViewControls() {}

  /// What a control does to a view.
  public enum Effect {
    PAN,
    PAN_SIDEWAYS,
    ORBIT,
    ZOOM,
    SELECT,
    MENU
  }

  /// One row: where it works, what the hand does and what the view does.
  ///
  /// @param views the preview modes it works in, as the mode tabs name them
  /// @param control what the hand does, such as "Option-drag"
  /// @param result what the view does, short enough for a table cell
  public record Control(String views, String control, Effect effect, String result) {}

  /// The views the 3D camera's controls work in. Review's Before and After share the mapping.
  public static final String SCENE = "3D and Review";

  /// The 3D view while its camera walks, with the eye fixed and the view turning about it.
  public static final String WALKING = "3D, walking";

  /// The views that look straight down or north through one cut.
  public static final String SLICE = "Top and Side";

  /// Every pointer control of the preview on this system.
  public static List<Control> all() {
    return all(StudioAction.MAC);
  }

  /// Every pointer control of the preview, with a Mac's or another system's key names.
  public static List<Control> all(boolean mac) {
    String option = mac ? "Option" : "Alt";
    String command = mac ? "Command" : "Ctrl";
    var rows = new java.util.ArrayList<Control>();
    rows.add(new Control(SCENE, "Drag", Effect.PAN, "Pans the view"));
    // The middle button orbits too. A mouse that has one also has a right button, so the row
    // stays short enough to read in the dialog.
    rows.add(
        new Control(SCENE, "Right-drag or " + option + "-drag", Effect.ORBIT, "Orbits the camera"));
    // Scroll zooms here, as in most 3D and map tools, where the drawings' scroll pans. A
    // builder who scrolled to zoom flew the camera into the ground. Scroll with the menu
    // shortcut key, which zoomed before, zooms too, and is not listed: one way to zoom is
    // enough to read.
    rows.add(new Control(SCENE, "Scroll", Effect.ZOOM, "Zooms at the pointer"));
    rows.add(new Control(SCENE, option + "-scroll", Effect.PAN, "Pans up or down"));
    rows.add(new Control(SCENE, "Shift-scroll", Effect.PAN_SIDEWAYS, "Pans left or right"));
    // Swing delivers a pinch only on macOS, so no other system is told to try one.
    if (mac) rows.add(new Control(SCENE, "Pinch", Effect.ZOOM, "Zooms"));
    rows.add(new Control(SCENE, "Right-click", Effect.MENU, "Opens the menu for the view"));
    // Review compares two drawings and selects nothing, so a click is the 3D view's alone.
    rows.add(new Control("3D", "Click", Effect.SELECT, "Selects the element of a cell"));
    // The same handler runs while walking. Navigation reads its pan and orbit as looks and its
    // zoom as a step along the view, which `WalkNavigationTest` holds.
    rows.add(new Control(WALKING, "Drag", Effect.PAN, "Looks around from the eye"));
    rows.add(
        new Control(
            WALKING,
            "Right-drag or " + option + "-drag",
            Effect.ORBIT,
            "Looks around from the eye"));
    rows.add(new Control(WALKING, "Scroll", Effect.ZOOM, "Moves forward or back"));
    rows.add(new Control(WALKING, "Shift-scroll", Effect.PAN_SIDEWAYS, "Looks left or right"));
    rows.add(new Control(WALKING, option + "-scroll", Effect.PAN, "Looks up or down"));
    rows.add(new Control(WALKING, "Click", Effect.SELECT, "Selects the element of a cell"));
    rows.add(new Control(SLICE, "Drag", Effect.PAN, "Pans the drawing"));
    rows.add(new Control(SLICE, "Scroll", Effect.PAN, "Pans up or down"));
    rows.add(new Control(SLICE, "Shift-scroll", Effect.PAN_SIDEWAYS, "Pans left or right"));
    rows.add(new Control(SLICE, command + "-scroll", Effect.ZOOM, "Zooms at the pointer"));
    if (mac) rows.add(new Control(SLICE, "Pinch", Effect.ZOOM, "Zooms at the pointer"));
    rows.add(new Control(SLICE, "Click", Effect.SELECT, "Selects the element of a cell"));
    rows.add(new Control(SLICE, "Right-click", Effect.MENU, "Opens the menu for a cell"));
    return List.copyOf(rows);
  }

  /// The line the 3D view shows until the camera has been turned or zoomed: the three moves a new
  /// builder needs, of which only the first is found by trying.
  public static String sceneHint() {
    return sceneHint(StudioAction.MAC);
  }

  /// The line the 3D view shows while the camera walks.
  public static String walkHint() {
    return walkHint(StudioAction.MAC);
  }

  /// The walking hint with a Mac's or another system's key names. Each sentence but the last is a
  /// control and what it does, in the shape of [#sceneHint(boolean)].
  public static String walkHint(boolean mac) {
    String option = mac ? "Option" : "Alt";
    return "Drag to look. Scroll to move. Shift-scroll to look sideways. "
        + option
        + "-scroll to look up or down. Escape to stop walking.";
  }

  /// The hint with a Mac's or another system's key names.
  public static String sceneHint(boolean mac) {
    return mac
        ? "Drag to pan. Right-drag or Option-drag to orbit. Scroll or pinch to zoom."
        : "Drag to pan. Right-drag or Alt-drag to orbit. Scroll to zoom.";
  }
}
