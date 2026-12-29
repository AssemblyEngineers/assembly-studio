package org.assemblyengine.studio.view3d;

import java.awt.Shape;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// What one view last painted of the overlays, in that view's coordinates, so a click answers for
/// what is drawn under it. Overlays are drawn over the blocks with no depth test, so a pickable
/// behind solid blocks is still on screen and still answers.
///
/// Nothing is kept while no overlay shown has a pickable.
final class OverlayTargets {
  /// A pickable as one layer drew it.
  ///
  /// @param item the module's pickable
  /// @param layer the name of the layer that drew it
  /// @param guard runs the module's callback inside the boundary for calls into it
  /// @param live whether the layer is still registered and switched on
  record Pick(
      Viewport.Pickable item, String layer, Consumer<Runnable> guard, BooleanSupplier live) {
    void run() {
      if (live.getAsBoolean()) guard.accept(item.picked());
    }

    // Items are told apart by which object they are. The record's own equality would hash every
    // part and call the module's callback, outside the boundary for calls into it.
    @Override
    public boolean equals(Object other) {
      return other instanceof Pick pick && pick.item == item && pick.live == live;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(item);
    }
  }

  // A stroke is a line with a width. Anything else is filled, and `opaque` says whether it hides
  // what was painted before it.
  private record Target(Shape shape, float width, boolean opaque, @Nullable Pick pick) {
    boolean covers(double x, double y) {
      return shape instanceof Line2D line
          ? line.ptSegDist(x, y) <= width / 2
          : shape.contains(x, y);
    }

    boolean near(double x, double y, double reach) {
      return distance(x, y) <= reach;
    }

    // Zero on the mark. A fill smaller than a grip's hit box answers across that box.
    double distance(double x, double y) {
      if (shape instanceof Line2D line) return Math.max(0, line.ptSegDist(x, y) - width / 2);
      if (shape.contains(x, y)) return 0;
      var bounds = shape.getBounds2D();
      double least = StudioTheme.px("cad-handle-hit");
      double across = Math.max(least, bounds.getWidth());
      double down = Math.max(least, bounds.getHeight());
      if (across == bounds.getWidth() && down == bounds.getHeight()) return Double.MAX_VALUE;
      var reach =
          new Rectangle2D.Double(
              bounds.getCenterX() - across / 2, bounds.getCenterY() - down / 2, across, down);
      return reach.contains(x, y) ? 0 : Double.MAX_VALUE;
    }
  }

  private final List<Target> targets = new ArrayList<>();
  private boolean recording;
  private @Nullable Pick owner;

  void reset(boolean record) {
    targets.clear();
    recording = record;
    owner = null;
  }

  /// Names the pickable that the marks painted next belong to, or null for none.
  void owner(@Nullable Pick pick) {
    owner = pick;
  }

  /// Records an opaque stroke. The caller does not change the line afterwards.
  void stroke(Line2D.Double line, float width) {
    if (recording) targets.add(new Target(line, width, true, owner));
  }

  /// Records a filled shape. The caller does not change the shape afterwards.
  void area(Shape shape, boolean opaque) {
    if (recording) targets.add(new Target(shape, 0, opaque, owner));
  }

  boolean recording() {
    return recording;
  }

  /// The pickable at a point, or null. What is drawn on top there decides: its own pickable
  /// answers, and an opaque mark of another kind hides what is under it. A translucent column hides
  /// nothing. Over empty view, the nearest pickable within a grip's reach answers.
  @Nullable Pick at(double x, double y) {
    for (int i = targets.size() - 1; i >= 0; i--) {
      var target = targets.get(i);
      if (!target.covers(x, y)) continue;
      if (target.pick() != null) return target.pick();
      if (target.opaque()) return null;
    }
    double reach = StudioTheme.px("cad-handle-hit") / 2.0;
    Pick nearest = null;
    for (int i = targets.size() - 1; i >= 0; i--) {
      var target = targets.get(i);
      if (target.pick() == null || !target.near(x, y, reach)) continue;
      double distance = target.distance(x, y);
      if (nearest == null || distance < reach) {
        nearest = target.pick();
        reach = distance;
      }
    }
    return nearest;
  }

  /// Every pickable with a mark in the view, in drawing order.
  List<Pick> picks() {
    var picks = new LinkedHashSet<Pick>();
    for (var target : targets) if (target.pick() != null) picks.add(target.pick());
    return List.copyOf(picks);
  }
}
