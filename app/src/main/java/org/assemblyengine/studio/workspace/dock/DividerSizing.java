package org.assemblyengine.studio.workspace.dock;

/// Sizing shared by the split-pane and native docking hosts. Extents exclude the divider itself.
final class DividerSizing {
  private DividerSizing() {}

  /// NaN marks a fresh split. The fitted share is temporary, so a constrained window can widen
  /// again and recover the saved share.
  static double fitEditor(
      double saved, int extent, int windowWidth, boolean stacked, boolean shapeSelected) {
    double preferred =
        Double.isNaN(saved) ? PaneLayout.freshEditorShare(extent, windowWidth) : saved;
    return PaneLayout.editorShare(preferred, extent, stacked, shapeSelected);
  }

  static double leadingShare(int location, int extent, double saved) {
    return extent <= 0 ? saved : remember(location / (double) extent, saved);
  }

  static double trailingShare(int location, int extent, double saved) {
    return extent <= 0 ? saved : remember(1 - location / (double) extent, saved);
  }

  /// A collapsed or unfinished split cannot replace a builder's last usable proportion.
  private static double remember(double proposed, double saved) {
    return proposed > 0 && proposed < 1 ? proposed : saved;
  }
}
