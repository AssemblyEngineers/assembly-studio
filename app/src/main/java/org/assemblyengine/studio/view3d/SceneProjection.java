package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.Objects;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Projects inclusive cell extents into the part of the pane unobstructed by controls. The area
/// uses full viewport coordinates, so the lens stays centered even when one side is covered.
///
/// A tool palette floating over the area's leading edge covers the scene without taking it from the
/// projection, so the GL viewport keeps the whole pane. Framing fits and centers its subject in the
/// part right of `clearLeft` instead, by sliding the camera's target sideways: the lens stays on
/// the pane's center and the subject sits off it, clear of the palette.
///
/// @param walking whether the pose walks, which picks the near plane the frustum is built from, as
///   the draw does
/// @param clearLeft the x, in pane coordinates, from which the area is clear of floating tools, or
///   any value at or left of `area.x` when nothing floats over it
record SceneProjection(
    Camera camera, int width, int height, Rectangle area, boolean walking, int clearLeft) {
  // Each try that leaves a shifted subject past the clear area moves the camera this much farther.
  private static final double SHIFT_ZOOM_STEP = 0.95;

  // Tries before the last shifted fit is kept as it is. The first fit almost always holds, since
  // only corners nearer than the target slide farther than the target does.
  private static final int SHIFT_ATTEMPTS = 12;

  // The farthest a recorded camera backs away, as a multiple of its own distance, and the
  // halvings that find the distance between. Forty halvings of that range land well under a block.
  private static final double RECORDED_FARTHEST = 50;
  private static final int RECORDED_STEPS = 40;

  SceneProjection(Camera camera, int width, int height, Rectangle area, boolean walking) {
    this(camera, width, height, area, walking, Integer.MIN_VALUE);
  }

  /// A projection of an orbit camera, as framing fits one.
  SceneProjection(Camera camera, int width, int height, Rectangle area) {
    this(camera, width, height, area, false);
  }

  /// The same projection through another camera.
  SceneProjection withCamera(Camera other) {
    return new SceneProjection(other, width, height, area, walking, clearLeft);
  }

  /// The part of the area no floating tool covers: the area itself when nothing floats over it.
  Rectangle clearArea() {
    if (clearLeft <= area.x) return area;
    int right = area.x + area.width;
    int left = Math.min(clearLeft, right);
    return new Rectangle(left, area.y, right - left, area.height);
  }

  private boolean obscured() {
    return clearLeft > area.x;
  }

  static Ray rayAt(Camera camera, int width, int height, int x, int y) {
    // Pixel centres make the middle of a one pixel wide view the middle of the view.
    double ndcX = 2 * (x + 0.5) / width - 1;
    double ndcY = 1 - 2 * (y + 0.5) / height;
    return camera.rayThrough(ndcX, ndcY, (double) width / height);
  }

  enum Sight {
    UNKNOWN,
    IN,
    OUT,
    TOO_SMALL;

    boolean outOfView() {
      return this == OUT || this == TOO_SMALL;
    }
  }

  Sight sight(Extent box, int minimumMark) {
    if (!hasRoom()) return Sight.UNKNOWN;
    var matrix = camera.viewProjection((double) width / height, walking);
    if (!new Frustum(matrix)
        .sees(
            box.minX(),
            box.minY(),
            box.minZ(),
            box.maxX() + 1.0,
            box.maxY() + 1.0,
            box.maxZ() + 1.0)) return Sight.OUT;

    int behind = 0;
    for (int corner = 0; corner < 8; corner++)
      if (project(box, corner, matrix).depth() <= 0) behind++;
    // An extent crossing the camera plane has the builder in or at it.
    if (behind > 0) return behind == 8 ? Sight.OUT : Sight.IN;
    // No corner is at or behind the camera plane here.
    var projected = Objects.requireNonNull(screenBounds(box));
    if (!projected.intersects(area)) return Sight.OUT;
    return projected.width < minimumMark && projected.height < minimumMark
        ? Sight.TOO_SMALL
        : Sight.IN;
  }

  /// The pane rectangle the box's corners project to, or null when a corner is at or behind the
  /// camera plane, where it has no place on screen.
  Rectangle2D.@Nullable Double screenBounds(Extent box) {
    var matrix = camera.viewProjection((double) width / height, walking);
    double left = Double.MAX_VALUE, right = -Double.MAX_VALUE;
    double top = Double.MAX_VALUE, bottom = -Double.MAX_VALUE;
    for (int corner = 0; corner < 8; corner++) {
      var point = project(box, corner, matrix);
      if (point.depth() <= 0) return null;
      left = Math.min(left, point.x());
      right = Math.max(right, point.x());
      top = Math.min(top, point.y());
      bottom = Math.max(bottom, point.y());
    }
    return new Rectangle2D.Double(left, top, right - left, bottom - top);
  }

  /// A box already inside the frame is left alone unless the builder asked to see it closer.
  @Nullable Camera frameClipped(Extent box, int padding, boolean evenInside) {
    if (!hasRoom()) return null;
    var padded = paddedArea(padding);
    if (!evenInside && contains(box, padded)) return null;
    var framing =
        Camera.framing(
            new double[] {box.minX(), box.minY(), box.minZ()},
            new double[] {box.maxX(), box.maxY(), box.maxZ()},
            camera.yaw(),
            camera.pitch());
    double symmetricHeight = Math.min(height - 2.0 * padded.y, 2.0 * padded.getMaxY() - height);
    double usable = Math.min(padded.width, Math.min(padded.height, symmetricHeight));
    var fitted = framing.zoom(Math.min(1.0, Math.max(1.0, usable) / height));
    return obscured() ? shiftedInto(fitted, box, padded) : fitted;
  }

  boolean fits(Extent box, int padding) {
    return hasRoom() && contains(box, paddedArea(padding));
  }

  /// A centered fit has to clear the controls on both sides of the projection's center. Beside a
  /// floating palette it fits the clear area's width and is then slid to that area's middle.
  @Nullable Camera frameCentered(Extent box, int padding) {
    if (!hasRoom()) return null;
    var padded = paddedArea(padding);
    double x = width / 2.0, y = height / 2.0;
    double roomX = obscured() ? padded.width / 2.0 : Math.min(x - padded.x, padded.getMaxX() - x);
    double roomY = Math.min(y - padded.y, padded.getMaxY() - y);
    // A divider can lay out a sliver that happens to include the optical center. Leave at least
    // as much room for the subject as for the padding before committing a new distance.
    double minimum = Math.max(0, padding);
    if (roomX <= minimum || roomY <= minimum) return null;
    var fitted = camera.frame(box, roomX / y, roomY / y);
    return obscured() ? shiftedInto(fitted, box, padded) : fitted;
  }

  /// Fits a recorded camera's subject into the scene area, keeping its orientation. `subject` is
  /// the box it shows, or null where none is known: then the sphere that `framed` was made to show
  /// by [Camera#framing] stands in for it. Returns null where the recorded camera stands as it was
  /// made: with its subject already inside the padded clear area, or with no room.
  @Nullable Camera frameRecorded(Camera framed, @Nullable Extent subject, int padding) {
    if (!hasRoom()) return null;
    var box = subject == null ? null : withinSphere(subject, framed);
    if (box == null) return frameRecordedSphere(framed, padding);
    var padded = paddedArea(padding);
    // A subject that already shows whole keeps the camera its author chose.
    if (withCamera(framed).contains(box, padded)) return null;
    // Beside a floating palette the target slides so the subject's middle sits in the clear area.
    double slide = obscured() ? -(padded.getCenterX() - width / 2.0) / height : 0;
    if (withCamera(framed.pan(slide, 0)).contains(box, padded)) return framed.pan(slide, 0);
    double near = framed.distance();
    double far = near * RECORDED_FARTHEST;
    if (!withCamera(framed.atDistance(far).pan(slide, 0)).contains(box, padded)) return null;
    // Back away only as far as the corners need, so a larger pane never shows the subject smaller.
    for (int step = 0; step < RECORDED_STEPS; step++) {
      double middle = (near + far) / 2;
      if (withCamera(framed.atDistance(middle).pan(slide, 0)).contains(box, padded)) far = middle;
      else near = middle;
    }
    return framed.atDistance(far).pan(slide, 0);
  }

  /// The part of `subject` inside the cube around the sphere `framed` was made to show, or null
  /// when they miss. An authored element far from the recorded view cannot widen the fit.
  private static @Nullable Extent withinSphere(Extent subject, Camera framed) {
    double radius = framed.framedRadius();
    var clipped =
        new Extent(
            Math.max(subject.minX(), (int) Math.floor(framed.x() - radius)),
            Math.max(subject.minY(), (int) Math.floor(framed.y() - radius)),
            Math.max(subject.minZ(), (int) Math.floor(framed.z() - radius)),
            Math.min(subject.maxX(), (int) Math.ceil(framed.x() + radius)),
            Math.min(subject.maxY(), (int) Math.ceil(framed.y() + radius)),
            Math.min(subject.maxZ(), (int) Math.ceil(framed.z() + radius)));
    boolean empty =
        clipped.minX() > clipped.maxX()
            || clipped.minY() > clipped.maxY()
            || clipped.minZ() > clipped.maxZ();
    return empty ? null : clipped;
  }

  /// Fits the whole sphere a recorded camera was framed to, margin included, when its subject, the
  /// sphere less that margin, does not show whole in the clear area.
  private @Nullable Camera frameRecordedSphere(Camera framed, int padding) {
    var sphere = new SphereFit(width, height);
    if (sphere.shows(framed.distance(), framed.subjectRadius(), clearArea())) return null;
    return sphere.fitInto(framed, framed.framedRadius(), paddedArea(padding), obscured());
  }

  /// Slides a fit centered on the lens so the box's middle sits at the middle of `padded`, and
  /// moves the camera back until every corner lands inside it. A corner nearer than the target
  /// slides farther than the target does, so the fit made for the lens's center can overhang a
  /// little.
  private Camera shiftedInto(Camera fitted, Extent box, Rectangle padded) {
    // Sliding the target left moves the picture right, by the slide's share of the view's height.
    double slide = -(padded.getCenterX() - width / 2.0) / height;
    var shifted = fitted.pan(slide, 0);
    for (int attempt = 0;
        attempt < SHIFT_ATTEMPTS && !withCamera(shifted).contains(box, padded);
        attempt++) {
      fitted = fitted.zoom(SHIFT_ZOOM_STEP);
      shifted = fitted.pan(slide, 0);
    }
    return shifted;
  }

  private boolean hasRoom() {
    return width > 0 && height > 0 && !area.isEmpty();
  }

  /// The clear area less `padding` on every side, which a framed box has to land inside.
  private Rectangle paddedArea(int padding) {
    var padded = new Rectangle(clearArea());
    padded.grow(-padding, -padding);
    return padded;
  }

  private boolean contains(Extent box, Rectangle padded) {
    var matrix = camera.viewProjection((double) width / height, walking);
    for (int corner = 0; corner < 8; corner++) {
      var point = project(box, corner, matrix);
      if (point.depth() <= 0
          || Math.abs(point.clipZ()) > point.depth()
          || !padded.contains(point.x(), point.y())) return false;
    }
    return true;
  }

  private ProjectedPoint project(Extent box, int corner, float[] matrix) {
    double x = (corner & 1) == 0 ? box.minX() : box.maxX() + 1.0;
    double y = (corner & 2) == 0 ? box.minY() : box.maxY() + 1.0;
    double z = (corner & 4) == 0 ? box.minZ() : box.maxZ() + 1.0;
    double depth = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    double clipZ = matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14];
    double px = (1 + (matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / depth);
    double py = (1 - (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / depth);
    return new ProjectedPoint(px * width / 2, py * height / 2, depth, clipZ);
  }

  private record ProjectedPoint(double x, double y, double depth, double clipZ) {}
}
