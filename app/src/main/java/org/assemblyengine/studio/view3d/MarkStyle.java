package org.assemblyengine.studio.view3d;

import java.util.List;
import org.assemblyengine.studio.theme.StudioTheme;

/// The colors the design layer's marks and the highlight are drawn in, from the design system's
/// tokens, so they follow the theme and the world's own colors stay with its textures.
///
/// A mark says why a cell is in the design: written, in place, held out, cleared or in conflict.
/// The 3D shader leaves a written or in-place cell looking like its block. It pulls the others
/// toward their colors, and hatches the held out and cleared ones so they are told apart by pattern
/// as well as by hue. Top and Side color every mark.
final class MarkStyle {
  private MarkStyle() {}

  /// The token of each color from 1, in the order of [VertexLayout]'s marks, then the highlight,
  /// then the finding severities as the finding list colors them, the annotation colors, the dark
  /// of the floor under a tile, the ground grid's block and chunk lines and the lifted canvas
  /// behind the scene.
  static final List<String> TOKENS =
      List.of(
          "cad-plan-write",
          "cad-plan-adopt",
          "cad-plan-held",
          "cad-plan-clear",
          "cad-conflict",
          "cad-selection",
          "danger-text",
          "warning-text",
          "accent-text",
          "text-muted",
          "text-primary",
          "brand-ink",
          "cad-ground-grid",
          "cad-ground-grid-chunk",
          "cad-canvas-glow");

  /// The swatch of the plan's written cells, which is the design's written mark.
  static final int WRITE = 1;

  /// The swatch of the plan's cleared cells, which is the design's cleared mark.
  static final int CLEAR = 4;

  /// The swatches of a review's changed cells: added cells are drawn as written ones are, removed
  /// ones in the error color and changed ones in the warning color, which are the swatches of those
  /// severities.
  static final int ADDED = WRITE;

  static final int REMOVED = 7;
  static final int CHANGED = 8;

  static final int ANNOTATION = 9;
  static final int ANNOTATION_DONE = 10;
  static final int ANNOTATION_OUTLINE = 11;

  /// The swatch of the selection color, which is the highlight's own mark.
  static final int SELECTION = HighlightMesh.SELECTED;

  /// The swatch of the floor under a tile: the dark that a cave's mouth shows, in every theme.
  static final int FLOOR = 12;

  /// The color of the ground grid's block lines. The chunk lines' color follows it. Neither is a
  /// swatch a mesh names: the grid reads them from the same list so they follow the theme too.
  static final int GRID = 13;

  /// The color the canvas lifts to behind the middle of the scene. See [Backdrop].
  static final int GLOW = 15;

  /// The swatch of a finding marker by severity: error, warning, info and unspecified.
  static int severitySwatch(String severity) {
    return switch (severity) {
      case "error" -> 7;
      case "warning" -> 8;
      case "info" -> 9;
      default -> 10;
    };
  }

  /// The color of each token in the installed theme, as `0xRRGGBB`. Call on the event thread.
  static List<Integer> fromTheme() {
    return TOKENS.stream().map(token -> StudioTheme.color(token).getRGB() & 0xffffff).toList();
  }
}
