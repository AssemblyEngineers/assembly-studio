package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import org.assemblyengine.studio.view3d.SliceSource.Extent;

/// Projects inclusive cell extents into the part of the pane unobstructed by controls. The area
/// uses full viewport coordinates, so the lens stays centered even when one side is covered.
///
/// @param walking whether the pose walks, which picks the near plane the frustum is built from, as
///   the draw does
record SceneProjection(Camera camera, int width, int height, Rectangle area, boolean walking) {
  /// A projection of an orbit camera, as framing fits one.
  SceneProjection(Camera camera, int width, int height, Rectangle area) {
    this(camera, width, height, area, false);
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

    double left = Double.MAX_VALUE, right = -Double.MAX_VALUE;
    double top = Double.MAX_VALUE, bottom = -Double.MAX_VALUE;
    int behind = 0;
    for (int corner = 0; corner < 8; corner++) {
      var point = project(box, corner, matrix);
      if (point.depth() <= 0) {
        behind++;
        continue;
      }
      left = Math.min(left, point.x());
      right = Math.max(right, point.x());
      top = Math.min(top, point.y());
      bottom = Math.max(bottom, point.y());
    }
    // An extent crossing the camera plane has the builder in or at it.
    if (behind > 0) return behind == 8 ? Sight.OUT : Sight.IN;
    var projected = new Rectangle2D.Double(left, top, right - left, bottom - top);
    if (!projected.intersects(area)) return Sight.OUT;
    return projected.width < minimumMark && projected.height < minimumMark
        ? Sight.TOO_SMALL
        : Sight.IN;
  }

  /// A box already inside the frame is left alone unless the builder asked to see it closer.
  Camera frameClipped(Extent box, int padding, boolean evenInside) {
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
    return framing.zoom(Math.min(1.0, Math.max(1.0, usable) / height));
  }

  boolean fits(Extent box, int padding) {
    return hasRoom() && contains(box, paddedArea(padding));
  }

  /// A centered fit has to clear the controls on both sides of the projection's center.
  Camera frameCentered(Extent box, int padding) {
    if (!hasRoom()) return null;
    var padded = paddedArea(padding);
    double x = width / 2.0, y = height / 2.0;
    double roomX = Math.min(x - padded.x, padded.getMaxX() - x);
    double roomY = Math.min(y - padded.y, padded.getMaxY() - y);
    // A divider can lay out a sliver that happens to include the optical center. Leave at least
    // as much room for the subject as for the padding before committing a new distance.
    double minimum = Math.max(0, padding);
    return roomX <= minimum || roomY <= minimum ? null : camera.frame(box, roomX / y, roomY / y);
  }

  private boolean hasRoom() {
    return width > 0 && height > 0 && !area.isEmpty();
  }

  private Rectangle paddedArea(int padding) {
    var padded = new Rectangle(area);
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
