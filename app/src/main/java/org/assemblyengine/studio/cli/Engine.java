package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/// The `ae` executable Studio runs every Engine command with.
///
/// A machine has one, which Studio finds or the user chooses (see [EngineLocator]). Every command
/// runs with [#ENVIRONMENT] in place of Studio's own environment, so the result of a command does
/// not depend on the shell Studio was started from.
///
/// @param executable the real, absolute path of the executable
public record Engine(Path executable) {
  /// The variable of Studio's own environment that can turn off the Engine's log. With it, a
  /// command from Studio logs, or doesn't, as the same command in a terminal does.
  private static final String LOG_SETTING = "AE_LOG";

  /// The environment every Engine process gets, and nothing else. A fixed locale and time zone keep
  /// the Engine's output the same on every machine, and the short path keeps the launcher from
  /// picking up tools the user happens to have installed. The user's setting for the Engine's log
  /// is passed on, since it changes no result.
  public static final Map<String, String> ENVIRONMENT = environment(System.getenv());

  /// The name of the executable an engine folder holds.
  public static final String EXECUTABLE = "ae";

  public Engine {
    Objects.requireNonNull(executable);
    if (!executable.isAbsolute())
      throw new IllegalArgumentException("The engine path must be absolute.");
    executable = executable.normalize();
  }

  /// The engine at `chosen`, which is either a folder holding `ae` or the executable itself.
  ///
  /// The path is resolved to its real location, so an `ae` reached through a link runs from where
  /// its own files are, and a later review of the command sees no link in its path.
  ///
  /// @throws IllegalArgumentException with a sentence for the user when there is no executable
  ///   there
  public static Engine of(Path chosen) {
    if (chosen == null) throw new IllegalArgumentException("Choose an engine folder or ae file.");
    var path = chosen.toAbsolutePath().normalize();
    var file = Files.isDirectory(path) ? path.resolve(EXECUTABLE) : path;
    if (!Files.exists(file))
      throw new IllegalArgumentException(
          Files.isDirectory(path)
              ? "There is no ae file in " + path + "."
              : "There is no file at " + path + ".");
    if (!Files.isRegularFile(file) || !Files.isExecutable(file))
      throw new IllegalArgumentException(file + " is not a program Studio can run.");
    try {
      return new Engine(file.toRealPath());
    } catch (IOException unreadable) {
      throw new IllegalArgumentException("Studio can’t read " + file + ".");
    }
  }

  /// The folder the executable is in, which is what a person calls the engine by.
  public String name() {
    var folder = executable.getParent();
    return folder == null || folder.getFileName() == null
        ? executable.getFileName().toString()
        : folder.getFileName().toString();
  }

  /// The environment the Engine process runs with.
  public Map<String, String> environment() {
    return ENVIRONMENT;
  }

  /// The Engine's environment when Studio itself was started with this one.
  static Map<String, String> environment(Map<String, String> inherited) {
    var result =
        new HashMap<>(Map.of("PATH", "/usr/bin:/bin", "LANG", "C", "LC_ALL", "C", "TZ", "UTC"));
    String log = inherited.get(LOG_SETTING);
    if (log != null) result.put(LOG_SETTING, log);
    return Map.copyOf(result);
  }
}
