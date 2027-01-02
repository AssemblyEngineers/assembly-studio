package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.util.SystemInfo;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.jspecify.annotations.Nullable;

/// Keeps a sheet in front of the window it blocks on macOS.
///
/// The first click Studio gets after it starts makes macOS raise the window under it, even one that
/// a sheet blocks, and Java doesn't put the sheet back in front. The question Studio opens with
/// then waits unseen behind a window that takes no input, and still gets the keys. Java reports no
/// event for the click. macOS keeps the order itself once the sheet is a native child of its owner,
/// which Java offers only through its own window classes. Where those are out of reach, sheets work
/// as Java leaves them.
///
/// macOS also moves a native child along with its owner. A sheet that the person has dragged must
/// stay where they put it, so the drag unties it. The press that starts the drag was a click Studio
/// got, so no first click is left to raise the owner.
final class MacSheetOrder {
  private static final int ABOVE = 1;
  private static final String NATIVE_WINDOW = "sun.lwawt.macosx.CFRetainedResource";
  private static final AtomicBoolean REPORTED = new AtomicBoolean();

  private MacSheetOrder() {}

  /// Ties `sheet` to `owner` whenever both are on the screen, until `sheet` closes or is dragged.
  ///
  /// @param dragged whether the person has dragged the sheet
  static void keepInFront(Window owner, Dialog sheet, BooleanSupplier dragged) {
    if (!SystemInfo.isMacOS) return;
    var frame = frameOf(owner);
    // A minimized window gives up its native children, so they are tied again when it returns.
    var returned =
        new WindowAdapter() {
          @Override
          public void windowDeiconified(WindowEvent event) {
            if (!dragged.getAsBoolean()) attach(owner, sheet);
          }
        };
    if (frame != null) frame.addWindowListener(returned);
    sheet.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowOpened(WindowEvent event) {
            if (frame == null || (frame.getExtendedState() & Frame.ICONIFIED) == 0)
              attach(owner, sheet);
          }

          @Override
          public void windowClosed(WindowEvent event) {
            if (frame != null) frame.removeWindowListener(returned);
          }
        });
  }

  /// Unties `sheet` from its owner, so that it stays where it is when the owner moves.
  static void letGo(Dialog sheet) {
    var owner = sheet.getOwner();
    if (!SystemInfo.isMacOS || owner == null) return;
    if (!owner.isShowing() || !sheet.isShowing()) return;
    call("removeChildWindow", owner, sheet);
  }

  private static @Nullable Frame frameOf(Window window) {
    for (Window at = window; at != null; at = at.getOwner())
      if (at instanceof Frame frame) return frame;
    return null;
  }

  private static void attach(Window owner, Window sheet) {
    if (!owner.isShowing() || !sheet.isShowing()) return;
    call("addChildWindow", owner, sheet, ABOVE);
  }

  /// Calls one of the native window methods that take a parent, a child and maybe an order.
  private static void call(String name, Window owner, Window sheet, Object... order) {
    try {
      var types = new ArrayList<Class<?>>(List.of(long.class, long.class));
      if (order.length > 0) types.add(int.class);
      var method =
          Class.forName("sun.lwawt.macosx.CWrapper$NSWindow")
              .getDeclaredMethod(name, types.toArray(Class<?>[]::new));
      method.setAccessible(true);
      var parent = nativeWindow(owner);
      var child = nativeWindow(sheet);
      if (parent == null || child == null) return;
      withPointer(
          parent,
          above ->
              withPointer(
                  child,
                  below -> {
                    try {
                      var arguments = new ArrayList<Object>(List.of(above, below));
                      arguments.addAll(List.of(order));
                      method.invoke(null, arguments.toArray());
                    } catch (IllegalAccessException | InvocationTargetException failure) {
                      report();
                    }
                  }));
    } catch (ReflectiveOperationException | RuntimeException failure) {
      report();
    }
  }

  private static @Nullable Object nativeWindow(Window window) throws ReflectiveOperationException {
    var accessor =
        Class.forName("sun.awt.AWTAccessor").getMethod("getComponentAccessor").invoke(null);
    var peer =
        Class.forName("sun.awt.AWTAccessor$ComponentAccessor")
            .getMethod("getPeer", Component.class)
            .invoke(accessor, window);
    return peer == null
        ? null
        : Class.forName("sun.lwawt.LWWindowPeer").getMethod("getPlatformWindow").invoke(peer);
  }

  /// Runs `use` with the window's native pointer, which Java holds valid for that time only.
  private static void withPointer(Object window, LongConsumer use) {
    try {
      var action = Class.forName(NATIVE_WINDOW + "$CFNativeAction");
      var run =
          Proxy.newProxyInstance(
              MacSheetOrder.class.getClassLoader(),
              new Class<?>[] {action},
              (proxy, method, arguments) -> {
                use.accept((long) arguments[0]);
                return null;
              });
      Class.forName(NATIVE_WINDOW).getMethod("execute", action).invoke(window, run);
    } catch (ReflectiveOperationException failure) {
      report();
    }
  }

  private static void report() {
    if (REPORTED.compareAndSet(false, true))
      StudioDiagnostics.warn("Studio can’t keep a dialog in front of its window.");
  }
}
