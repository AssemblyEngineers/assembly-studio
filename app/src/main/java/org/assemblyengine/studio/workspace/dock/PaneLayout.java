package org.assemblyengine.studio.workspace.dock;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import com.formdev.flatlaf.util.UIScale;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The three stable columns and the preview which shares the centre with the editor.
public record PaneLayout(
    List<PaneSpec> left,
    List<PaneSpec> center,
    List<PaneSpec> bottom,
    List<PaneSpec> right,
    @Nullable PaneSpec preview) {
  /// The preview takes the larger share so it remains useful beside a wide Inspector. The share is
  /// independent of selection so selecting a shape does not move the divider.
  static double previewShare(boolean selectedShape) {
    return 0.6;
  }

  public static boolean stacked(int width, int right, boolean selectedShape) {
    return width > 0 && width < stackWidth(right, selectedShape);
  }

  /// Whether the task pane folds away so the editor and preview keep the space. Below the roomy
  /// breakpoint Edit starts with both work surfaces and the rail, and a task pane opens on request.
  public static boolean compact(int width, int left, int right, boolean selectedShape) {
    return width > 0
        && width
            < Math.max(compactWidth(left, right, selectedShape), UIScale.scale(WorkspaceFit.ROOMY));
  }

  /// The narrowest a task pane in the left slot stays readable: Inspector's fields need more than
  /// the Site tree. Switching the slot keeps its width unless the pane coming in needs more, and
  /// the slot then shows at this width without the builder having chosen it.
  public static int taskMinimum(String id) {
    return id.equals("inspector") ? DockOverlay.px("dock-properties-min-width") : 0;
  }

  /// The task pane's width before the builder resizes it: the Site's default, narrower at the wide
  /// breakpoint where a pinned Inspector shares the row.
  public static int defaultNavigationWidth(int width) {
    return DockOverlay.px(
        width >= UIScale.scale(WorkspaceFit.WIDE) ? "layout-site-wide-width" : "layout-site-width");
  }

  /// The editor's share of a fresh split `extent` wide in a window `width` wide, both in scaled
  /// pixels: the preferred source width, or 40% of the pair when that is more, keeping the preview
  /// its minimum. A saved user fraction replaces this.
  static double freshEditorShare(int extent, int width) {
    if (extent <= 0) return 1 - previewShare(false);
    int pair = UIScale.unscale(extent);
    int window = UIScale.unscale(width);
    int preferred =
        px(
            window >= WorkspaceFit.WIDE
                ? "layout-editor-wide-width"
                : "layout-editor-preferred-width");
    // A roomy window with a task pane open can leave a pair too narrow for both the preferred
    // editor and the roomy preview. The editor keeps its width and the preview takes the compact
    // floor, so a box line never scrolls sideways to give the preview room.
    int roomyPreview = px("dock-preview-min-width");
    boolean compact = window < WorkspaceFit.ROOMY || pair - roomyPreview < preferred;
    int minPreview = compact ? px("layout-preview-compact-min-width") : roomyPreview;
    int editor =
        Math.max(
            px("dock-editor-min-width"),
            Math.min(Math.max(preferred, (int) Math.round(pair * .40)), pair - minPreview));
    double share = editor / (double) pair;
    return share > 0 && share < 1 ? share : 1 - previewShare(false);
  }

  /// The desk's center width includes the divider and excludes the rail and open docks.
  public static boolean deskPairFits(int centerWidth) {
    return deskPairExtent(centerWidth)
        >= px("dock-editor-min-width") + px("layout-preview-compact-min-width");
  }

  /// Fits the editor in a side-by-side desk center. A fresh source split prefers a wider preview in
  /// a roomy window when there is space. The compact floor limits all splits, and fitting a saved
  /// share leaves that share available when space returns.
  public static int deskEditorWidth(
      int centerWidth, int windowWidth, double savedShare, boolean comparing) {
    int extent = deskPairExtent(centerWidth);
    double share = savedShare;
    if (Double.isNaN(share)) share = comparing ? 0.53 : freshEditorShare(extent, windowWidth);
    int minimum = px("dock-editor-min-width");
    // The first layout can still place the pair before the desk has a size.
    int maximum = Math.max(minimum, extent - px("layout-preview-compact-min-width"));
    return Math.clamp((int) Math.round(extent * share), minimum, maximum);
  }

  private static int deskPairExtent(int centerWidth) {
    return centerWidth - px("pane-line");
  }

  static int stackWidth(int right, boolean selectedShape) {
    return frameWidth(right) + minimumCentre(selectedShape);
  }

  public static int compactWidth(int left, int right, boolean selectedShape) {
    return stackWidth(right, selectedShape) + left + DockOverlay.px("space-8");
  }

  private static int frameWidth(int right) {
    return right + DockOverlay.px("stripe-width") + 2 * DockOverlay.px("space-8");
  }

  private static int minimumCentre(boolean selectedShape) {
    return DockOverlay.px("dock-editor-min-width") + minimumPreview(selectedShape);
  }

  /// Selection never changes this, so selecting an element cannot stack the pair or move a divider.
  public static int minimumPreview(boolean selectedShape) {
    return DockOverlay.px("dock-preview-idle-min-width");
  }

  /// Keeps a side-by-side share within both minimum widths, `available` being the pair's width in
  /// scaled pixels. A NaN share (none chosen yet) stays NaN. The result is for this width only and
  /// never replaces the saved share.
  static double editorShare(double share, int available, boolean stacked, boolean selectedShape) {
    if (stacked) return share;
    return withinMinimums(
        share, available, DockOverlay.px("dock-editor-min-width"), minimumPreview(selectedShape));
  }

  /// Keeps a share of `available` pixels at or above `editor` pixels for the first pane and
  /// `preview` pixels for the second.
  static double withinMinimums(double share, int available, double editor, double preview) {
    if (available <= 0 || Double.isNaN(share)) return share;
    // With no room for both minimums, putting either pane first would squeeze the other to nothing
    // as the pair narrows, so both give way in proportion to their minimums.
    if (available < editor + preview) return editor / (editor + preview);
    return Math.min(1 - preview / available, Math.max(share, editor / available));
  }

  /// The share of the center column's height the bottom region starts with.
  public static final double BOTTOM_SHARE = 0.3;

  /// One of the sizes a person gives the regions.
  public enum Size {
    LEFT,
    RIGHT,
    EDITOR,
    BOTTOM
  }

  /// The sizes a person gives the regions: the side columns' widths in pixels, and the editor's and
  /// the bottom region's shares of the center column.
  public record Sizes(int left, int right, double editor, double bottom) {
    public static Sizes defaults() {
      return new Sizes(
          DockOverlay.px("layout-site-width"),
          DockOverlay.px("dock-properties-width"),
          Double.NaN,
          BOTTOM_SHARE);
    }

    public Sizes {
      if (left <= 0
          || left > 10000
          || right <= 0
          || right > 10000
          || !Double.isNaN(editor) && !(editor > 0 && editor < 1)
          || !(bottom > 0 && bottom < 1)) throw new IllegalArgumentException("Invalid pane sizes");
    }

    /// These sizes, with each size named in `chosen` taken from `choices`.
    Sizes with(Set<Size> chosen, Sizes choices) {
      return new Sizes(
          chosen.contains(Size.LEFT) ? choices.left : left,
          chosen.contains(Size.RIGHT) ? choices.right : right,
          chosen.contains(Size.EDITOR) ? choices.editor : editor,
          chosen.contains(Size.BOTTOM) ? choices.bottom : bottom);
    }
  }

  public PaneLayout {
    left = List.copyOf(left);
    center = List.copyOf(center);
    bottom = List.copyOf(bottom);
    right = List.copyOf(right);
  }

  /// Reads the layout from the registry.
  ///
  /// @throws IllegalStateException when the left, center or bottom region has no pane
  static PaneLayout of(PaneRegistry registry) {
    var layout =
        new PaneLayout(
            registry.inRegion(PaneRegion.LEFT),
            registry.inRegion(PaneRegion.CENTER).stream()
                .filter(p -> !p.id().equals("view3d"))
                .toList(),
            registry.inRegion(PaneRegion.BOTTOM),
            registry.inRegion(PaneRegion.RIGHT),
            registry.find("view3d"));
    // The right holds only a pin or an extension's pane, so it may be empty; the hosts need the
    // others.
    for (var region : PaneRegion.values()) {
      if (region != PaneRegion.RIGHT && layout.in(region).isEmpty()) {
        throw new IllegalStateException("No pane is registered in the " + region + " region.");
      }
    }
    return layout;
  }

  /// The panes of one region.
  List<PaneSpec> in(PaneRegion region) {
    return switch (region) {
      case LEFT -> left;
      case CENTER -> center;
      case BOTTOM -> bottom;
      case RIGHT -> right;
    };
  }
}
