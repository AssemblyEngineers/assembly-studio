package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.theme.StudioTheme;

/// The starting allocation of a workspace window in logical units at 100% scale, measured inside
/// the window insets: the rail, one task pane on the left, the editor and preview pair, an optional
/// pinned pane on the right, and the drawer's starting height. A user's split wins over this while
/// it remains possible; this only proposes the fresh one.
///
/// The thresholds are the layout policy's own and live here, where every host reads them. Sizes
/// come from the design system's tokens.
record WorkspaceFit(int left, int editor, int preview, int right, int drawer) {
  /// At and above this client width a 240 Site dock and a pinned Inspector fit beside both work
  /// surfaces.
  static final int WIDE = 1670;

  /// At and above this width Edit starts with one left dock.
  static final int ROOMY = 1260;

  /// At and above this width a comparison may keep one dock.
  static final int COMPARE_DOCK = 1120;

  /// Below this width only one work surface shows.
  static final int SINGLE_SURFACE = 740;

  /// The share of the client height the drawer starts with.
  static final double DRAWER_SHARE = 0.245;

  /// What the workspace is doing, which decides the allocation.
  enum Mode {
    /// Source beside the preview.
    EDIT,
    /// A comparison in the editor beside the preview.
    REVIEW,
    /// The Plan pane beside a full-height preview, with no editor.
    PLAN
  }

  /// The fresh allocation for a client area.
  ///
  /// @param requested the width of a task pane the builder opened, or 0 for the mode's default
  static WorkspaceFit of(int width, int height, Mode mode, int requested) {
    boolean pair = mode != Mode.PLAN;
    int rail = token("stripe-width"), gap = token("pane-gap");
    int right = pair && width >= WIDE && requested == 0 ? token("dock-properties-width") : 0;
    int left =
        requested > 0
            ? requested
            : mode == Mode.PLAN
                ? token("layout-plan-width")
                : right > 0
                    ? token("layout-site-wide-width")
                    : width >= ROOMY
                        ? token("layout-site-width")
                        : mode == Mode.REVIEW && width >= COMPARE_DOCK
                            ? token("layout-review-dock-width")
                            : 0;
    int dividers = (pair ? 1 : 0) + (left > 0 ? 1 : 0) + (right > 0 ? 1 : 0);
    int center = width - left - right - rail - gap * dividers;
    int desired =
        mode == Mode.REVIEW
            ? (int) Math.round(center * .53)
            : Math.max(
                token(right > 0 ? "layout-editor-wide-width" : "layout-editor-preferred-width"),
                (int) Math.round(center * .46));
    int minPreview =
        mode == Mode.REVIEW || width < ROOMY
            ? token("layout-preview-compact-min-width")
            : token("dock-preview-min-width");
    int editor = pair ? clamp(desired, token("dock-editor-min-width"), center - minPreview) : 0;
    int preview = center - editor;
    return new WorkspaceFit(left, editor, preview, right, drawer(height));
  }

  static WorkspaceFit of(int width, int height) {
    return of(width, height, Mode.EDIT, 0);
  }

  /// The drawer's starting height for a client height.
  static int drawer(int height) {
    return Math.max(token("drawer-min-height"), (int) Math.round(height * DRAWER_SHARE));
  }

  /// The most the drawer may take of a center column `height` high, leaving the main pair its
  /// preview floor. Below the drawer's own minimum the drawer opens over the center instead.
  static int drawerCap(int height) {
    return height - token("pane-gap") - token("layout-preview-min-height");
  }

  /// Whether both primary surfaces fit side by side in `width` with nothing docked beside them.
  static boolean pairFits(int width) {
    return width >= SINGLE_SURFACE;
  }

  private static int clamp(int value, int low, int high) {
    return Math.max(low, Math.min(value, high));
  }

  private static int token(String name) {
    return StudioTheme.px(name);
  }
}
