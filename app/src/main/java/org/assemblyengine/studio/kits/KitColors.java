package org.assemblyengine.studio.kits;

/// The one place that chooses the color of each paint in the palette of a kit Studio reads itself.
final class KitColors {
  // The theme has this many shape colors.
  private static final int SHAPE_COLORS = 6;

  private KitColors() {}

  /// The token for the paint at `index` in palette order. The shape colors repeat after the sixth.
  static String token(int index) {
    return "cad-role-" + (index % SHAPE_COLORS + 1);
  }
}
