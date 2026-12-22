package org.assemblyengine.studio.view3d;

import java.util.List;
import org.assemblyengine.studio.serve.Span;

/// The places a review's changes by address mark on its two sides: where the changed shapes were,
/// outlined dashed on Before, and where they are, outlined solid on After, both in the accent
/// color.
///
/// @param before the boxes to mark on the checkpoint's side
/// @param after the boxes to mark on the proposal's side
public record ReviewMarks(List<Span> before, List<Span> after) {
  /// No marks: the view frames the cells that changed, or stays where it is.
  public static final ReviewMarks NONE = new ReviewMarks(List.of(), List.of());

  public ReviewMarks {
    before = List.copyOf(before);
    after = List.copyOf(after);
  }

  boolean isEmpty() {
    return before.isEmpty() && after.isEmpty();
  }
}
