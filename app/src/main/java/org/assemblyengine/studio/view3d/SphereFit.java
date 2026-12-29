package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import org.jspecify.annotations.Nullable;

/// Fits a sphere around an orbit camera's target into part of the pane. A sphere off the line of
/// sight shows wider than one on it, so a fit that slides the target sideways measures the sphere's
/// outline where it lands instead of at the lens's center.
///
/// Offsets are in pixels from the pane's center, with the pane's own vertical field of view on both
/// axes, as the draw uses square pixels.
final class SphereFit {
  // Halvings of the distance and the slide. Each search starts within a factor of a few hundred
  // of its answer, so this many leave it well under a pixel.
  private static final int STEPS = 48;

  // The farthest fit tried, in sphere radii. A pane that cannot show the sphere from there has no
  // useful room for it.
  private static final double FARTHEST = 400;

  // The widest slide tried, as the angle between the line of sight and the sphere's center.
  private static final double WIDEST_SLIDE = Math.PI / 4;

  private final double centerX;
  private final double centerY;
  private final double focal;

  SphereFit(int width, int height) {
    centerX = width / 2.0;
    centerY = height / 2.0;
    focal = centerY / Camera.halfFieldTangent();
  }

  /// Whether a sphere of `radius` on the line of sight at `depth` shows whole inside `room`.
  boolean shows(double depth, double radius, Rectangle room) {
    return fits(0, depth, radius, room);
  }

  /// The nearest camera with `framed`'s orientation, and no nearer than `framed`, that shows a
  /// sphere of `radius` around its target whole inside `room`, or null when no distance does. With
  /// `slide` the target moves sideways so the sphere's outline is centered across the room, as
  /// beside a floating palette; without it the target stays on the lens.
  @Nullable Camera fitInto(Camera framed, double radius, Rectangle room, boolean slide) {
    if (room.isEmpty() || !fitsCentered(radius * FARTHEST, radius, room, slide)) return null;
    double near = radius;
    double far = radius * FARTHEST;
    for (int step = 0; step < STEPS; step++) {
      double middle = (near + far) / 2;
      if (fitsCentered(middle, radius, room, slide)) far = middle;
      else near = middle;
    }
    // A refit only steps back from the camera its author chose, never past it toward the subject.
    far = Math.max(far, framed.distance());
    double across = slide ? centeredAcross(far, radius, room) : 0;
    // Sliding the target right moves the sphere left on screen, by the slide's share of the view
    // height at the target.
    double viewHeight = 2 * far * Camera.halfFieldTangent();
    return framed.atDistance(far).pan(-across / viewHeight, 0);
  }

  private boolean fitsCentered(double depth, double radius, Rectangle room, boolean slide) {
    return fits(slide ? centeredAcross(depth, radius, room) : 0, depth, radius, room);
  }

  private boolean fits(double across, double depth, double radius, Rectangle room) {
    double[] wide = outline(across, depth, radius);
    double[] tall = outline(0, depth, radius);
    return centerX + wide[0] >= room.x
        && centerX + wide[1] <= room.getMaxX()
        && centerY + tall[0] >= room.y
        && centerY + tall[1] <= room.getMaxY();
  }

  /// How far to the side of the line of sight the sphere's center sits when its outline is centered
  /// across `room`. The outline's middle moves steadily with the slide, so halving finds it.
  private double centeredAcross(double depth, double radius, Rectangle room) {
    double wanted = room.getCenterX() - centerX;
    double low = -WIDEST_SLIDE;
    double high = WIDEST_SLIDE;
    for (int step = 0; step < STEPS; step++) {
      double angle = (low + high) / 2;
      double[] wide = outline(depth * Math.tan(angle), depth, radius);
      if ((wide[0] + wide[1]) / 2 < wanted) low = angle;
      else high = angle;
    }
    return depth * Math.tan((low + high) / 2);
  }

  /// The lowest and highest screen offsets of a sphere whose center sits `across` to one side of
  /// the line of sight and `depth` along it. The outline's edges are the tangents from the eye,
  /// which a sphere off the line of sight spreads apart unevenly.
  private double[] outline(double across, double depth, double radius) {
    double reach = Math.asin(Math.min(1, radius / Math.hypot(across, depth)));
    double angle = Math.atan2(across, depth);
    return new double[] {edge(angle - reach), edge(angle + reach)};
  }

  private double edge(double angle) {
    // A tangent at or past the side of the eye never lands on the screen.
    if (angle <= -Math.PI / 2) return Double.NEGATIVE_INFINITY;
    if (angle >= Math.PI / 2) return Double.POSITIVE_INFINITY;
    return focal * Math.tan(angle);
  }
}
