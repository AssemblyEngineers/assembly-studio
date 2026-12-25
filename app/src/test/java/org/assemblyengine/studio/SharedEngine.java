package org.assemblyengine.studio;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// Sends the `ae serve` sessions of a test class to a warm engine that many tests share, when the
/// run names some in `studio.engineHosts`. A session then starts without starting a JVM.
///
/// The test runtime's `java` looks for a link named after the process that started it. The link
/// leads to the socket of one shared engine. Without a link the runtime starts a process as usual.
public final class SharedEngine implements BeforeAllCallback, AfterAllCallback {
  /// The class watches, stops or replaces the engine's own process, so it needs a real one.
  @Documented
  @Target(ElementType.TYPE)
  @Retention(RetentionPolicy.RUNTIME)
  public @interface OwnProcess {}

  /// The class compiles a captured region of a real world, which takes gigabytes. Its sessions go
  /// to the last engine the run names, so that they cannot slow the many small ones.
  @Documented
  @Inherited
  @Target(ElementType.TYPE)
  @Retention(RetentionPolicy.RUNTIME)
  public @interface LargeTerrain {}

  private static final long PID = ProcessHandle.current().pid();

  @Override
  public void beforeAll(ExtensionContext context) throws Exception {
    var sockets = sockets();
    if (sockets.isEmpty() || nested(context)) return;
    var link = link(sockets);
    // A process with the same number can have left its link behind.
    Files.deleteIfExists(link);
    var test = context.getRequiredTestClass();
    if (!test.isAnnotationPresent(OwnProcess.class))
      Files.createSymbolicLink(
          link, Path.of(socket(sockets, test.isAnnotationPresent(LargeTerrain.class))));
  }

  private static String socket(List<String> sockets, boolean largeTerrain) {
    if (largeTerrain || sockets.size() == 1) return sockets.getLast();
    return sockets.get((int) (worker() % (sockets.size() - 1)));
  }

  @Override
  public void afterAll(ExtensionContext context) throws Exception {
    var sockets = sockets();
    if (!sockets.isEmpty() && !nested(context)) Files.deleteIfExists(link(sockets));
  }

  /// Whether this run sends sessions to engines that tests share.
  static boolean inUse() {
    return !sockets().isEmpty();
  }

  private static List<String> sockets() {
    var given = System.getProperty("studio.engineHosts", "");
    return given.isBlank() ? List.of() : List.of(given.split(","));
  }

  /// Where the runtime's `java` looks, beside the sockets.
  private static Path link(List<String> sockets) {
    return Path.of(sockets.getFirst()).resolveSibling(Long.toString(PID));
  }

  private static long worker() {
    return Long.getLong("org.gradle.test.worker", PID);
  }

  private static boolean nested(ExtensionContext context) {
    return context.getRequiredTestClass().isMemberClass();
  }
}
