package org.assemblyengine.studio.view3d;

/// How a frame shows a comparison, when the scene has one.
///
/// @param split the share of the width, from the left, that shows Before. The rest shows After.
/// @param highlighted whether the changes stand out: marked, with the world they leave alone faded.
///   Without it each side looks as the world itself would.
record ComparisonLook(double split, boolean highlighted) {
  static final ComparisonLook AFTER = new ComparisonLook(0, false);
}
