package org.assemblyengine.studio.view3d;

/// How the 3D view's camera moves: the one setting a navigation style is, read and set through
/// [ViewPose], so that it can be offered to extensions later without another place to look.
///
/// This is not a [ViewMode]. Modes are saved by name in site preferences, and picking, the Top and
/// Side hand-off and see-through all key on the 3D mode, which walking stays inside.
enum NavigationStyle {
  /// The camera orbits a target. Drag pans, and scroll zooms.
  ORBIT,

  /// The camera turns about its eye, which moves only by flying or scrolling. Drag looks.
  WALK
}
