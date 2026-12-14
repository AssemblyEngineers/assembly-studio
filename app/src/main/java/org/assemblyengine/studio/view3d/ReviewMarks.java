package org.assemblyengine.studio.view3d;

import java.util.List;
import org.assemblyengine.studio.serve.Span;

/// The places a review's changes by address mark on its two views: where the changed shapes were,
/// outlined dashed on the view of the checkpoint, and where they are, outlined solid on the view of
/// the proposal, both in the accent color. Both views frame the same places, so neither is zoomed
/// on something the other does not show.
///
/// @param before the boxes to mark on the checkpoint's view
/// @param after the boxes to mark on the proposal's view
public record ReviewMarks(List<Span> before, List<Span> after) {
  /// No marks: the views frame the cells that changed, or stay where they are.
  public static final ReviewMarks NONE = new ReviewMarks(List.of(), List.of());

  public ReviewMarks {
    before = List.copyOf(before);
    after = List.copyOf(after);
  }

  boolean isEmpty() {
    return before.isEmpty() && after.isEmpty();
  }
}
