package org.assemblyengine.studio.view3d;

/// How a frame shows a comparison, when the scene has one.
///
/// @param split the share of the width, from the left, that shows Before. The rest shows After.
/// @param faded whether the world the comparison leaves alone is faded, so the changes stand out
record ComparisonLook(double split, boolean faded) {
  static final ComparisonLook AFTER = new ComparisonLook(0, false);
}
