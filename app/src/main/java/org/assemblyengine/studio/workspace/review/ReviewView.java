package org.assemblyengine.studio.workspace.review;

/// What the 3D view shows while a proposal is under review.
enum ReviewView {
  /// The cells that changed, over the design as it is now.
  CHANGES("Changes"),
  /// The design cells as the checkpoint has them.
  BEFORE("Before"),
  /// The design cells as they are now.
  AFTER("After");

  private final String label;

  ReviewView(String label) {
    this.label = label;
  }

  /// The word on the button that chooses the view, in sentence case.
  String label() {
    return label;
  }
}
