package org.assemblyengine.studio.view3d;

/// Where the 3D view looks from: a point it orbits, a direction and a distance, in blocks.
///
/// A camera is a value. Every move returns the camera it makes, so the event thread can build the
/// next one and hand it to the render thread whole, with nothing shared to lock. Y is up, and a yaw
/// of zero looks along positive z.
///
/// @param x the x of the point the camera looks at
/// @param y the y of the point the camera looks at
/// @param z the z of the point the camera looks at
/// @param yaw the turn around the vertical axis, in radians
/// @param pitch the angle above the horizon the camera sits at, in radians
/// @param distance how far the camera is from the point it looks at
public record Camera(double x, double y, double z, double yaw, double pitch, double distance) {
  /// The shortest the camera may get to its target.
  static final double MIN_DISTANCE = 2;

  /// The farthest the camera may get from its target.
  static final double MAX_DISTANCE = 4000;

  // Short of straight up and down, where the view's right vector would be undefined.
  private static final double MAX_PITCH = Math.toRadians(88);

  private static final double FIELD_OF_VIEW = Math.toRadians(60);

  // How much farther than touching the bounding sphere a framed box is seen from.
  private static final double FRAMING_MARGIN = 1.15;
  private static final double NEAR = 0.5;
  private static final double FAR = 8000;

  // The near plane of a camera at the minimum distance, which is where a walking camera sits. A
  // corridor one block wide shows its walls from half a block away, so the usual 0.5 would clip
  // them. Every other camera keeps the planes it always had: depth resolution falls with the
  // square of the distance over the near plane, so a nearer plane for an ordinary view would only
  // make it coarser. The far plane stays too, since pulling it in buys no resolution.
  private static final double WALK_NEAR = 0.1;

  /// How far the eye of a walking camera is above the cell it stands on.
  public static final double EYE_HEIGHT = 1.62;

  public Camera {
    pitch = Math.max(-MAX_PITCH, Math.min(MAX_PITCH, pitch));
    distance = Math.max(MIN_DISTANCE, Math.min(MAX_DISTANCE, distance));
  }

  /// How far from the target the view reaches at the target's depth, in blocks.
  double visibleRadius() {
    return distance * Math.tan(FIELD_OF_VIEW / 2);
  }

  /// How many pixels a block is across at `distance` blocks from a camera, in a picture `height`
  /// pixels high.
  public static double blockPixels(double height, double distance) {
    return height / (2 * Math.tan(FIELD_OF_VIEW / 2) * distance);
  }

  /// The camera a view starts with: above and to one side of the built-in scene, looking north with
  /// east on the right.
  public static Camera initial() {
    return new Camera(14, 3, 6, Math.toRadians(145), Math.toRadians(30), 32);
  }

  /// A camera that sees the whole of a box of blocks, from the direction `yaw` and `pitch` give.
  ///
  /// The box is fitted by its bounding sphere, so the view has room all round it whatever the
  /// window's shape, at the cost of some empty margin on a long box.
  ///
  /// @param min the lowest corner of the box, as x, y and z
  /// @param max the highest corner of the box, as x, y and z, whose blocks the box includes
  public static Camera framing(double[] min, double[] max, double yaw, double pitch) {
    double[] middle = new double[3];
    double radius = 0;
    for (int axis = 0; axis < 3; axis++) {
      middle[axis] = (min[axis] + max[axis] + 1) / 2;
      double half = (max[axis] + 1 - min[axis]) / 2;
      radius += half * half;
    }
    radius = Math.sqrt(radius);
    double distance = FRAMING_MARGIN * radius / Math.sin(FIELD_OF_VIEW / 2);
    return new Camera(middle[0], middle[1], middle[2], yaw, pitch, distance);
  }

  /// The radius of the sphere that [#framing] fitted this camera's distance to, which is all a
  /// recorded camera says of its subject.
  double framedRadius() {
    return distance * Math.sin(FIELD_OF_VIEW / 2) / FRAMING_MARGIN;
  }

  /// The radius of the subject a recorded camera shows whole: its framed sphere less the framing
  /// margin. A bounding sphere overshoots its box in most directions, so a view that cuts into the
  /// sphere's outer part usually still shows the subject.
  double subjectRadius() {
    return framedRadius() / FRAMING_MARGIN;
  }

  /// The tangent of half the vertical field of view, which turns a direction's slope into its share
  /// of the view's half height.
  static double halfFieldTangent() {
    return Math.tan(FIELD_OF_VIEW / 2);
  }

  /// The same orientation and target seen from `other` blocks away.
  Camera atDistance(double other) {
    return new Camera(x, y, z, yaw, pitch, other);
  }

  /// Fits this orientation to the actual visible window, not a sphere constrained by its shorter
  /// axis. A tall or wide design can use the room the viewport has on that axis. View width and
  /// height are the usable dimensions relative to full viewport height.
  Camera frame(SliceSource.Extent box, double widthOverHeight, double heightFraction) {
    double halfX = (box.maxX() - (double) box.minX() + 1) / 2;
    double halfY = (box.maxY() - (double) box.minY() + 1) / 2;
    double halfZ = (box.maxZ() - (double) box.minZ() + 1) / 2;
    double scale = FRAMING_MARGIN / Math.tan(FIELD_OF_VIEW / 2);
    double scaleX = scale / widthOverHeight, scaleY = scale / heightFraction;
    double sy = Math.sin(yaw), cy = Math.cos(yaw);
    double sp = Math.sin(pitch), cp = Math.cos(pitch);
    double distance = MIN_DISTANCE;
    for (int corner = 0; corner < 8; corner++) {
      double dx = (corner & 1) == 0 ? -halfX : halfX;
      double dy = (corner & 2) == 0 ? -halfY : halfY;
      double dz = (corner & 4) == 0 ? -halfZ : halfZ;
      double horizontal = dx * sy - dz * cy;
      double depth = -horizontal * cp - dy * sp;
      double right = dx * cy + dz * sy;
      double up = dy * cp - horizontal * sp;
      double requiredDepth =
          Math.max(NEAR, Math.max(Math.abs(right) * scaleX, Math.abs(up) * scaleY));
      distance = Math.max(distance, requiredDepth - depth);
    }
    return new Camera(
        box.minX() + halfX, box.minY() + halfY, box.minZ() + halfZ, yaw, pitch, distance);
  }

  /// Turns around the target. Positive yaw swings the camera toward positive x, and positive pitch
  /// raises it.
  public Camera orbit(double yawChange, double pitchChange) {
    return new Camera(x, y, z, yaw + yawChange, pitch + pitchChange, distance);
  }

  /// Turns about the eye, which stays where it is: a walking camera looks around the way a person
  /// turns on the spot. The target moves to [#MIN_DISTANCE] ahead of the eye, so framing, picking
  /// and an extension's camera read this as the same record. Positive yaw looks toward the right of
  /// the view and positive pitch looks down, which is the sign [#orbit] uses, so one drag turns
  /// either.
  public Camera look(double yawChange, double pitchChange) {
    double[] e = eye();
    return walking(e[0], e[1], e[2], yaw + yawChange, pitch + pitchChange);
  }

  /// A camera with its eye at a point, looking along a heading, at [#MIN_DISTANCE] from its target.
  /// Looking up is a negative pitch, and the pitch clamp applies.
  public static Camera walking(double eyeX, double eyeY, double eyeZ, double yaw, double pitch) {
    double clamped = Math.max(-MAX_PITCH, Math.min(MAX_PITCH, pitch));
    double cp = Math.cos(clamped);
    return new Camera(
        eyeX - MIN_DISTANCE * cp * Math.sin(yaw),
        eyeY - MIN_DISTANCE * Math.sin(clamped),
        eyeZ + MIN_DISTANCE * cp * Math.cos(yaw),
        yaw,
        clamped,
        MIN_DISTANCE);
  }

  /// The distance of the near plane: nearer while walking, and the usual one for every other view.
  /// Whether the pose walks decides it and the camera's distance does not, since an orbit view
  /// zoomed in to [#MIN_DISTANCE] is no corridor walker and keeps the plane it always had.
  static double near(boolean walking) {
    return walking ? WALK_NEAR : NEAR;
  }

  /// The distance of the far plane.
  double far() {
    return FAR;
  }

  /// Slides the target across the view. Dragging the world with the pointer is a slide the other
  /// way, to the left for a drag to the right.
  ///
  /// @param right how far to slide right, as a fraction of the view's height at the target
  /// @param up how far to slide up, as a fraction of the view's height at the target
  public Camera pan(double right, double up) {
    double span = 2 * distance * Math.tan(FIELD_OF_VIEW / 2);
    double[] r = rightVector();
    double[] u = upVector();
    return new Camera(
        x + r[0] * right * span + u[0] * up * span,
        y + r[1] * right * span + u[1] * up * span,
        z + r[2] * right * span + u[2] * up * span,
        yaw,
        pitch,
        distance);
  }

  /// Moves toward the target for a factor above 1 and away for one below.
  public Camera zoom(double factor) {
    return new Camera(x, y, z, yaw, pitch, distance / factor);
  }

  /// Zooms toward a point of the view, which stays under the same spot of the picture: the camera
  /// moves along the ray through that spot, as a map or a modelling tool zooms at the pointer. The
  /// camera ends looking the same way, with its target at the depth of the point, so it never
  /// passes the point or the target and stops [#MIN_DISTANCE] short of either.
  ///
  /// @param ndcX across the view from -1 at the left edge to 1 at the right
  /// @param ndcY up the view from -1 at the bottom edge to 1 at the top
  /// @param aspect the view's width over its height
  /// @param depth how far ahead of the camera, along its view, the point under the spot is: the
  ///   surface found there, so the camera stops short of it rather than going into the ground. A
  ///   value that is not positive and finite takes the point at the target's depth.
  public Camera zoomToward(double factor, double ndcX, double ndcY, double aspect, double depth) {
    double from = depth > 0 && Double.isFinite(depth) ? depth : distance;
    double to = Math.max(MIN_DISTANCE, Math.min(MAX_DISTANCE, from / factor));
    // A point already past a limit stays where it is: the clamp would otherwise move the camera in
    // on a zoom out, toward a point farther than the farthest distance, or out on a zoom in.
    if (factor < 1 ? to <= from : to >= from) return this;
    // The ray's direction is one block deep along the view, so `from - to` of it moves the camera
    // that much closer to the point's depth.
    double[] d = rayThrough(ndcX, ndcY, aspect).direction();
    double[] e = eye();
    double[] f = forwardVector();
    double moved = from - to;
    double[] target = new double[3];
    for (int i = 0; i < 3; i++) target[i] = e[i] + d[i] * moved + f[i] * to;
    return new Camera(target[0], target[1], target[2], yaw, pitch, to);
  }

  /// Moves camera and target together: along the view for `forward`, across it for `right`, and
  /// along the world's vertical axis for `up`. Each is in blocks.
  public Camera fly(double forward, double right, double up) {
    double[] f = forwardVector();
    double[] r = rightVector();
    return new Camera(
        x + f[0] * forward + r[0] * right,
        y + f[1] * forward + r[1] * right + up,
        z + f[2] * forward + r[2] * right,
        yaw,
        pitch,
        distance);
  }

  /// Looks at a point, from the same direction and distance.
  public Camera lookingAt(double newX, double newY, double newZ) {
    return new Camera(newX, newY, newZ, yaw, pitch, distance);
  }

  /// How far one fly key press moves: a tenth of the distance to the target, so a close view moves
  /// in small steps and a far one in large ones.
  public double flyStep() {
    return Math.max(1, distance / 10);
  }

  /// The camera's own position.
  public double[] eye() {
    double cp = Math.cos(pitch);
    return new double[] {
      x + distance * cp * Math.sin(yaw),
      y + distance * Math.sin(pitch),
      z - distance * cp * Math.cos(yaw)
    };
  }

  /// The unit vector the camera looks along.
  public double[] forwardVector() {
    double cp = Math.cos(pitch);
    return new double[] {-cp * Math.sin(yaw), -Math.sin(pitch), cp * Math.cos(yaw)};
  }

  /// The unit vector pointing right in the view, always level.
  public double[] rightVector() {
    return new double[] {-Math.cos(yaw), 0, -Math.sin(yaw)};
  }

  // Up in the view: the right vector crossed with the forward one.
  private double[] upVector() {
    double[] r = rightVector();
    double[] f = forwardVector();
    return new double[] {
      r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0]
    };
  }

  /// The ray from the camera through a point of its view, for picking.
  ///
  /// @param ndcX across the view from -1 at the left edge to 1 at the right
  /// @param ndcY up the view from -1 at the bottom edge to 1 at the top
  /// @param aspect the view's width over its height
  public Ray rayThrough(double ndcX, double ndcY, double aspect) {
    double half = Math.tan(FIELD_OF_VIEW / 2);
    double[] f = forwardVector();
    double[] r = rightVector();
    double[] u = upVector();
    double[] d = new double[3];
    for (int i = 0; i < 3; i++) d[i] = f[i] + r[i] * ndcX * half * aspect + u[i] * ndcY * half;
    return new Ray(eye(), d);
  }

  /// The ray through the middle of the view, which ends at the camera's target.
  public Ray targetRay() {
    return new Ray(eye(), forwardVector());
  }

  /// The projection times the view, as a column-major matrix for a viewport of this aspect ratio.
  /// Every reader of the planes (the draw, the frustum, picking) takes the same `walking` from the
  /// pose, so they agree on what the near plane cuts.
  public float[] viewProjection(double aspect, boolean walking) {
    double[] eye = eye();
    double[] f = forwardVector();
    double[] s = rightVector();
    double[] u = upVector();
    double[] view = new double[16];
    view[0] = s[0];
    view[4] = s[1];
    view[8] = s[2];
    view[1] = u[0];
    view[5] = u[1];
    view[9] = u[2];
    view[2] = -f[0];
    view[6] = -f[1];
    view[10] = -f[2];
    view[12] = -(s[0] * eye[0] + s[1] * eye[1] + s[2] * eye[2]);
    view[13] = -(u[0] * eye[0] + u[1] * eye[1] + u[2] * eye[2]);
    view[14] = f[0] * eye[0] + f[1] * eye[1] + f[2] * eye[2];
    view[15] = 1;

    double t = 1 / Math.tan(FIELD_OF_VIEW / 2);
    double[] projection = new double[16];
    projection[0] = t / aspect;
    projection[5] = t;
    double near = near(walking);
    double far = far();
    projection[10] = (far + near) / (near - far);
    projection[11] = -1;
    projection[14] = 2 * far * near / (near - far);

    float[] product = new float[16];
    for (int column = 0; column < 4; column++) {
      for (int row = 0; row < 4; row++) {
        double sum = 0;
        for (int k = 0; k < 4; k++) sum += projection[k * 4 + row] * view[column * 4 + k];
        product[column * 4 + row] = (float) sum;
      }
    }
    return product;
  }
}
