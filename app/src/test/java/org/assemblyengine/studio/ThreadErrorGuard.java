package org.assemblyengine.studio;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// Fails the test that was running when a thread of the code under test died of an [Error].
///
/// A background thread that runs out of memory only prints its stack trace, so the build used to
/// pass with `OutOfMemoryError` in its output. The guard takes over the default uncaught exception
/// handler, keeps what it is told of an error, passes it on to the handler that was there, and
/// fails the test it arrived in, or the one after it for a thread that was slow to die. It is
/// registered for every test by `junit-platform.properties`.
public final class ThreadErrorGuard
    implements BeforeAllCallback, AfterEachCallback, AfterAllCallback {
  private static final List<String> SEEN = new ArrayList<>();
  private static final List<String> FORGIVEN = new ArrayList<>();
  private static boolean installed;

  @Override
  public void beforeAll(ExtensionContext context) {
    install();
  }

  private static synchronized void install() {
    if (installed) return;
    installed = true;
    var previous = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
      if (failure instanceof Error) {
        synchronized (ThreadErrorGuard.class) {
          var text = String.valueOf(failure.getMessage());
          // A forgiven error is a test's own doing, so it is not printed either: its trace in
          // the build's output would look like the failure the guard exists to catch.
          if (FORGIVEN.stream().anyMatch(text::contains)) return;
          SEEN.add(thread.getName() + ": " + failure);
        }
      }
      if (previous != null) previous.uncaughtException(thread, failure);
      else failure.printStackTrace();
    });
  }

  /// Lets a test make a thread die of an error whose message holds `token`, which the guard then
  /// does not count. For a test of the failure path itself.
  public static synchronized void forgive(String token) {
    install();
    FORGIVEN.add(token);
  }

  @Override
  public void afterEach(ExtensionContext context) {
    check();
  }

  @Override
  public void afterAll(ExtensionContext context) {
    check();
  }

  private static synchronized void check() {
    if (SEEN.isEmpty()) return;
    var told = String.join("; ", SEEN);
    SEEN.clear();
    throw new AssertionError("A thread died of an error: " + told);
  }
}
