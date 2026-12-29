package org.assemblyengine.studio.testkit;

import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.Callable;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

final class Edt {
  private Edt() {}

  static <T extends @Nullable Object> T call(Callable<T> work) {
    if (SwingUtilities.isEventDispatchThread()) return invoke(work);
    var result = new java.util.concurrent.atomic.AtomicReference<T>();
    try {
      SwingUtilities.invokeAndWait(() -> result.set(invoke(work)));
      return result.get();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted waiting for Swing", error);
    } catch (InvocationTargetException error) {
      var cause = error.getCause();
      if (cause instanceof RuntimeException runtime) throw runtime;
      if (cause instanceof Error failure) throw failure;
      throw new IllegalStateException(cause);
    }
  }

  private static <T> T invoke(Callable<T> work) {
    try {
      return work.call();
    } catch (RuntimeException | Error error) {
      throw error;
    } catch (Exception error) {
      throw new IllegalStateException(error);
    }
  }
}
