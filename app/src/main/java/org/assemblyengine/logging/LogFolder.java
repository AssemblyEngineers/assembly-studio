// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/// Finds the folder where the operating system expects a program's log files.
public final class LogFolder {
  private LogFolder() {}

  /// The log folder of a product for the current user, such as `~/Library/Logs/Assembly Engine` on
  /// a Mac. Empty when the system names no home folder: a relative path would put the files into
  /// whatever folder the program was started in, which can be a project. Also empty without a
  /// [#home()].
  ///
  /// @param product the product's name as people read it, such as `Assembly Engine`
  public static Optional<Path> of(String product) {
    return home()
        .flatMap(home -> of(product, System.getProperty("os.name", ""), home, System.getenv()));
  }

  /// The current user's home folder. Empty when its name cannot be a path, as with an accented
  /// letter on Linux in a process without a locale. Such a name must not end a program that only
  /// wants to log.
  public static Optional<Path> home() {
    return path(System.getProperty("user.home", ""));
  }

  /// The log folder on a system with this name, home folder and environment.
  static Optional<Path> of(String product, String system, Path home, Map<String, String> env) {
    String name = system.toLowerCase(Locale.ROOT);
    Path folder;
    if (name.startsWith("mac")) {
      folder = home.resolve("Library", "Logs", product);
    } else if (name.startsWith("windows")) {
      folder =
          absolute(env, "LOCALAPPDATA")
              .orElse(home.resolve("AppData", "Local"))
              .resolve(product, "Logs");
    } else {
      folder =
          absolute(env, "XDG_STATE_HOME")
              .orElse(home.resolve(".local", "state"))
              .resolve(product.toLowerCase(Locale.ROOT).replace(' ', '-'), "logs");
    }
    return Optional.of(folder).filter(Path::isAbsolute);
  }

  private static Optional<Path> absolute(Map<String, String> env, String variable) {
    return Optional.ofNullable(env.get(variable)).flatMap(LogFolder::path).filter(Path::isAbsolute);
  }

  /// The path with this name, or empty when the system cannot express the name as a path.
  private static Optional<Path> path(String name) {
    try {
      return Optional.of(Path.of(name));
    } catch (InvalidPathException _) {
      return Optional.empty();
    }
  }
}
