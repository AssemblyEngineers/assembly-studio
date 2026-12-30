package org.assemblyengine.studio.workspace.setup;

import java.util.Locale;
import java.util.function.BiFunction;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.jspecify.annotations.Nullable;

/// A small floor near the center of the site, above the highest loaded terrain under it.
public final class ExampleDesign {
  private static final int RADIUS = 2;

  private ExampleDesign() {}

  /// Samples at most 25 columns. The surface belongs to the view and is read on the event thread.
  public static String text(
      SnapshotExtent.@Nullable SiteBounds bounds,
      BiFunction<Long, Long, @Nullable Integer> surface) {
    var x = bounds == null ? new Span(0, 4) : Span.centered(bounds.min().x(), bounds.max().x());
    var z = bounds == null ? new Span(0, 4) : Span.centered(bounds.min().z(), bounds.max().z());
    long y = bounds == null ? 0 : floorHeight(bounds, x, z, surface);
    return String.format(
        Locale.ROOT,
        """
        # An example to start from. Change it, or delete this file when you have your own.
        cells example_floor {
          box = { min = [%d, %d, %d] max = [%d, %d, %d] }
          block = "minecraft:stone"
        }
        """,
        x.first(),
        y,
        z.first(),
        x.last(),
        y,
        z.last());
  }

  private static long floorHeight(
      SnapshotExtent.SiteBounds bounds,
      Span x,
      Span z,
      BiFunction<Long, Long, @Nullable Integer> surface) {
    Integer ground = null;
    // The offsets are bounded by the floor's size even when its last column is Long.MAX_VALUE.
    for (int dx = 0; dx <= x.last() - x.first(); dx++) {
      for (int dz = 0; dz <= z.last() - z.first(); dz++) {
        var top = surface.apply(x.first() + dx, z.first() + dz);
        if (top != null && (ground == null || top > ground)) ground = top;
      }
    }
    if (ground == null) return bounds.min().y();
    return Math.clamp(ground + 1L, bounds.min().y(), bounds.max().y());
  }

  private record Span(long first, long last) {
    static Span centered(long min, long max) {
      // Halve before adding, with the remainder carried only when both ends are odd.
      long center = Math.floorDiv(min, 2) + Math.floorDiv(max, 2) + (min & max & 1L);
      long first = Math.max(min, Math.max(center, Long.MIN_VALUE + RADIUS) - RADIUS);
      long last = Math.min(max, Math.min(first, Long.MAX_VALUE - 2 * RADIUS) + 2 * RADIUS);
      return new Span(first, last);
    }
  }
}
