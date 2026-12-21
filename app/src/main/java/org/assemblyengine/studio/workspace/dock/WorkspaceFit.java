package org.assemblyengine.studio.workspace.dock;

import static org.assemblyengine.studio.theme.StudioTheme.px;

/// Breakpoints shared by the workspace hosts and vertical fitting rules for the desk's drawer.
public final class WorkspaceFit {
  /// At and above this client width a 240 Site dock and a pinned Inspector fit beside both work
  /// surfaces.
  static final int WIDE = 1670;

  /// At and above this width Edit starts with one left dock.
  public static final int ROOMY = 1260;

  /// The share of the client height the drawer starts with.
  private static final double DRAWER_SHARE = 0.245;

  private WorkspaceFit() {}

  /// The drawer's starting height for a client height.
  public static int drawer(int height) {
    return Math.max(px("drawer-min-height"), (int) Math.round(height * DRAWER_SHARE));
  }

  /// The most the drawer may take of a center column `height` high, leaving the main pair its
  /// preview floor. Below the drawer's own minimum the drawer opens over the center instead.
  public static int drawerCap(int height) {
    return height - px("pane-line") - px("layout-preview-min-height");
  }
}
