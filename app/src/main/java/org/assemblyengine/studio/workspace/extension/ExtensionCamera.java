package org.assemblyengine.studio.workspace.extension;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.AttributedCamera;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;

/// Adapts the workspace's current preview camera for all contexts of the same site, on the EDT.
public final class ExtensionCamera implements AttributedCamera, AutoCloseable {
  private final View3dPane view;
  private final List<Consumer<Workspace.CameraPlace>> listeners = new ArrayList<>();

  public ExtensionCamera(View3dPane view) {
    this.view = view;
    view.onCameraChange(this::changed);
  }

  @Override
  public Workspace.CameraPlace current() {
    return place(view.camera());
  }

  @Override
  public Registration listen(Consumer<Workspace.CameraPlace> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  @Override
  public void requestMove(Workspace.CameraPlace requested) {
    view.moveTo(cameraFor(requested));
  }

  @Override
  public Registration seeThrough(String element, String extension) {
    return view.requestSeeThrough(element, extension);
  }

  @Override
  public void close() {
    // The preview owns its camera callback for the life of the site. Drop the module listeners.
    listeners.clear();
  }

  private void changed(Camera next) {
    if (listeners.isEmpty()) return;
    var place = place(next);
    for (var listener : List.copyOf(listeners)) listener.accept(place);
  }

  private static Camera cameraFor(Workspace.CameraPlace requested) {
    Workspace.Point eye = requested.eye();
    Workspace.Point target = requested.target();
    if (!finite(eye) || !finite(target))
      throw new IllegalArgumentException("Camera coordinates must be finite");
    double dx = eye.x() - target.x();
    double dy = eye.y() - target.y();
    double dz = eye.z() - target.z();
    double distance = Math.hypot(Math.hypot(dx, dz), dy);
    if (!Double.isFinite(distance) || distance == 0)
      throw new IllegalArgumentException("Camera eye and target must be distinct finite positions");
    return new Camera(
        target.x(),
        target.y(),
        target.z(),
        Math.atan2(dx, -dz),
        Math.asin(dy / distance),
        distance);
  }

  private static Workspace.CameraPlace place(Camera camera) {
    double[] eye = camera.eye();
    return new Workspace.CameraPlace(
        new Workspace.Point(eye[0], eye[1], eye[2]),
        new Workspace.Point(camera.x(), camera.y(), camera.z()));
  }

  private static boolean finite(Workspace.Point point) {
    return Double.isFinite(point.x()) && Double.isFinite(point.y()) && Double.isFinite(point.z());
  }
}
