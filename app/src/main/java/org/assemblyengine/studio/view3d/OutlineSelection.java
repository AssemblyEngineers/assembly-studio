package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.SliceSource.Plane;
import org.jspecify.annotations.Nullable;

/// Selection geometry in declaration/row order. An inactive row leaves the whole declaration
/// selected. Its paths own slice navigation only when the selection consists of footprints.
record OutlineSelection(@Nullable Extent bounds, List<OutlinePath> footprints) {
  boolean horizontal() {
    return !footprints.isEmpty();
  }

  @Nullable Extent slice(Plane plane, int at) {
    var measured = new OutlineBounds();
    for (var path : footprints) {
      if (plane == Plane.LAYER) measured.include(path.horizontalExtent(at));
      else path.slice(plane, at, measured);
    }
    return measured.extent();
  }

  int nearestSection(int at) {
    int best = at;
    long distance = Long.MAX_VALUE;
    for (var path : footprints) {
      if (path.sceneExtent() == null) continue;
      // A path with a scene extent has points, so it has a nearest section.
      int candidate = Objects.requireNonNull(path.nearest(Plane.SECTION, at));
      long delta = Math.abs((long) candidate - at);
      if (delta < distance || (delta == distance && candidate < best)) {
        best = candidate;
        distance = delta;
      }
    }
    return best;
  }
}
