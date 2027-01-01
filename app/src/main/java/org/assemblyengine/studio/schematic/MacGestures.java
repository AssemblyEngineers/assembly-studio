package org.assemblyengine.studio.schematic;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.DoubleConsumer;
import javax.swing.JComponent;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// The macOS trackpad pinch, which Swing has no public event for. The 3D view uses it too.
///
/// The JDK's own `com.apple.eawt.event` gesture classes deliver it. Studio reaches them by
/// reflection, so it builds on any platform, and the launcher exports the package to it with
/// `--add-exports java.desktop/com.apple.eawt.event=ALL-UNNAMED`.
public final class MacGestures {
  private static final String PACKAGE = "com.apple.eawt.event.";

  private MacGestures() {}

  /// Calls the listener with each pinch's magnification, a small signed fraction such as 0.04 for
  /// spreading the fingers.
  ///
  /// Does nothing on other platforms. If the launcher did not export the gesture package, the pinch
  /// is unavailable: the log says so and the component is left without it, since the menu shortcut
  /// key and scroll still zoom in the schematic and the 3D view.
  public static void onMagnify(JComponent component, DoubleConsumer listener) {
    if (!System.getProperty("os.name", "").startsWith("Mac")) {
      return;
    }

    try {
      var gestureListener = magnificationListener(listener);
      Class.forName(PACKAGE + "GestureUtilities")
          .getMethod(
              "addGestureListenerTo", JComponent.class, Class.forName(PACKAGE + "GestureListener"))
          .invoke(null, component, gestureListener);
    } catch (ReflectiveOperationException | IllegalAccessError e) {
      LoggerFactory.getLogger(MacGestures.class)
          .warn(
              "Studio: trackpad pinch is unavailable ({}); zoom with ⌘ and scroll.", e.toString());
    }
  }

  // The JDK's listener interface cannot be named at compile time, so a proxy implements it and
  // forwards each magnify call.
  private static Object magnificationListener(DoubleConsumer listener)
      throws ReflectiveOperationException {
    var listenerType = Class.forName(PACKAGE + "MagnificationListener");
    var eventType = Class.forName(PACKAGE + "MagnificationEvent");
    Method magnification = eventType.getMethod("getMagnification");
    return Proxy.newProxyInstance(
        MacGestures.class.getClassLoader(),
        new Class<?>[] {listenerType},
        (self, method, args) -> {
          if (method.getName().equals("magnify")) {
            listener.accept((Double) magnification.invoke(args[0]));
            return null;
          }
          return objectMethod(self, method, args);
        });
  }

  // The proxy answers the Object methods itself; any other listener method is ignored.
  private static @Nullable Object objectMethod(Object self, Method method, Object[] args) {
    return switch (method.getName()) {
      case "hashCode" -> System.identityHashCode(self);
      case "equals" -> self == args[0];
      case "toString" -> "Studio pinch listener";
      default -> null;
    };
  }
}
