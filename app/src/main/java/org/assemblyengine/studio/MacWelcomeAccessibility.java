package org.assemblyengine.studio;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.invoke.MethodType.methodType;

import com.formdev.flatlaf.util.SystemInfo;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;

/// Swing cannot name the title-bar buttons because AppKit owns them, not the Java component tree.
final class MacWelcomeAccessibility {
  static final String WELCOME_TITLE = "Assembly Studio";

  private MacWelcomeAccessibility() {}

  static void nameButtons() {
    if (!SystemInfo.isMacOS) return;
    try {
      AppKit.enqueue();
    } catch (Throwable failure) {
      StudioDiagnostics.record("Could not name native welcome controls: " + failure);
    }
  }

  @SuppressWarnings("restricted") // The application grants native access for the AppKit bridge.
  private static final class AppKit {
    private static final Arena PROCESS = Arena.global();
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup SYSTEM = LINKER.defaultLookup();
    private static final SymbolLookup OBJC =
        SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", PROCESS);
    private static final MemorySegment SEND = OBJC.find("objc_msgSend").orElseThrow();
    private static final MethodHandle GET =
        LINKER.downcallHandle(SEND, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle GET_OBJECT =
        LINKER.downcallHandle(SEND, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle GET_INDEX =
        LINKER.downcallHandle(SEND, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG));
    private static final MethodHandle GET_COUNT =
        LINKER.downcallHandle(SEND, FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS));
    private static final MethodHandle SET =
        LINKER.downcallHandle(SEND, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle SELECTOR =
        LINKER.downcallHandle(
            OBJC.find("sel_registerName").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS));
    private static final MethodHandle CLASS =
        LINKER.downcallHandle(
            OBJC.find("objc_getClass").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS));
    private static final MethodHandle DISPATCH =
        LINKER.downcallHandle(
            SYSTEM.find("dispatch_async_f").orElseThrow(),
            FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS));
    // dispatch_get_main_queue() is an inline function that returns the address of this queue.
    private static final MemorySegment MAIN = SYSTEM.find("_dispatch_main_q").orElseThrow();
    private static final MemorySegment NAME_BUTTONS = mainThreadCallback();

    static void enqueue() throws Throwable {
      DISPATCH.invokeExact(MAIN, MemorySegment.NULL, NAME_BUTTONS);
    }

    private static MemorySegment mainThreadCallback() {
      try {
        var callback =
            MethodHandles.lookup()
                .findStatic(
                    AppKit.class, "nameOnMainThread", methodType(void.class, MemorySegment.class));
        return LINKER.upcallStub(callback, FunctionDescriptor.ofVoid(ADDRESS), PROCESS);
      } catch (ReflectiveOperationException failure) {
        throw new ExceptionInInitializerError(failure);
      }
    }

    private static void nameOnMainThread(MemorySegment unused) {
      try (var scratch = Arena.ofConfined()) {
        var applicationClass =
            (MemorySegment) CLASS.invokeExact(scratch.allocateFrom("NSApplication"));
        var application = get(applicationClass, "sharedApplication", scratch);
        var windows = get(application, "windows", scratch);
        var index = selector("objectAtIndex:", scratch);
        var count = (long) GET_COUNT.invokeExact(windows, selector("count", scratch));
        for (long i = 0; i < count; i++) {
          var window = (MemorySegment) GET_INDEX.invokeExact(windows, index, i);
          var title = get(get(window, "title", scratch), "UTF8String", scratch);
          if (title.address() == 0
              || !WELCOME_TITLE.equals(title.reinterpret(Long.MAX_VALUE).getString(0))) continue;
          name(window, 0, "Close window", scratch);
          name(window, 1, "Minimize window", scratch);
          name(window, 2, "Zoom window", scratch);
        }
      } catch (Throwable failure) {
        StudioDiagnostics.record("Could not name native welcome controls: " + failure);
      }
    }

    private static void name(MemorySegment window, long kind, String name, Arena scratch)
        throws Throwable {
      // The first three NSWindowButton values are close, miniaturize and zoom.
      var button =
          (MemorySegment)
              GET_INDEX.invokeExact(window, selector("standardWindowButton:", scratch), kind);
      if (button.address() == 0) return;
      var stringClass = (MemorySegment) CLASS.invokeExact(scratch.allocateFrom("NSString"));
      var title =
          (MemorySegment)
              GET_OBJECT.invokeExact(
                  stringClass,
                  selector("stringWithUTF8String:", scratch),
                  scratch.allocateFrom(name));
      SET.invokeExact(button, selector("setAccessibilityTitle:", scratch), title);
      SET.invokeExact(button, selector("setAccessibilityLabel:", scratch), title);
    }

    private static MemorySegment selector(String name, Arena scratch) throws Throwable {
      return (MemorySegment) SELECTOR.invokeExact(scratch.allocateFrom(name));
    }

    private static MemorySegment get(MemorySegment object, String name, Arena scratch)
        throws Throwable {
      return (MemorySegment) GET.invokeExact(object, selector(name, scratch));
    }
  }
}
