package org.assemblyengine.studio.tools;

import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// Decides whether a point, height or box fits the site. Without a known extent every answer is
/// "fits", because a refusal Studio cannot explain is worse than the engine's own.
///
/// @param bounds the site's extent, or null while it is unknown
record SiteLimits(@Nullable Span bounds) {
  static final SiteLimits UNKNOWN = new SiteLimits(null);

  /// @return why the height is out of range, or null when it fits
  @Nullable String heightError(long y) {
    if (bounds == null || (y >= bounds.min().y() && y <= bounds.max().y())) return null;
    return "Choose a height from Y " + bounds.min().y() + " to " + bounds.max().y() + ".";
  }

  /// @return why the corners miss the site entirely, or null when they touch it
  @Nullable String footprintError(Point a, Point b) {
    if (bounds != null
        && (Math.max(a.x(), b.x()) < bounds.min().x()
            || Math.min(a.x(), b.x()) > bounds.max().x()
            || Math.max(a.z(), b.z()) < bounds.min().z()
            || Math.min(a.z(), b.z()) > bounds.max().z()))
      return "The box is outside the site. Pick a corner inside the site.";
    return null;
  }

  @Nullable String boxError(Point a, Point b) {
    String reason = footprintError(a, b);
    if (reason == null) reason = heightError(a.y());
    if (reason == null) reason = heightError(b.y());
    return reason != null ? reason : a.y() == b.y() ? "Choose a top above the bottom." : null;
  }

  /// A typed point is checked on every axis, except Y when a footprint takes its height from the
  /// level or the design instead.
  @Nullable String typedPointError(Point point, boolean checksY) {
    if (bounds == null) return null;
    var min = bounds.min();
    var max = bounds.max();
    String reason = outside("X", point.x(), min.x(), max.x());
    if (reason == null && checksY) reason = outside("Y", point.y(), min.y(), max.y());
    if (reason == null) reason = outside("Z", point.z(), min.z(), max.z());
    return reason;
  }

  @Nullable String typedHeightError(long y) {
    return bounds == null ? null : outside("Y", y, bounds.min().y(), bounds.max().y());
  }

  ToolSession.@Nullable Heights wholeHeight() {
    return bounds == null ? null : new ToolSession.Heights(bounds.min().y(), bounds.max().y());
  }

  private static @Nullable String outside(String axis, long value, long min, long max) {
    return value >= min && value <= max
        ? null
        : axis + " " + value + " is outside the site, " + min + " to " + max + ".";
  }
}
