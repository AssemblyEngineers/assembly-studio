package org.assemblyengine.studio.cli;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.studio.lifecycle.MacApp;
import org.jspecify.annotations.Nullable;

/// Finds the engine on this machine without being told where it is.
///
/// Four places are tried in order, and the first that holds an `ae` Studio can run wins: the engine
/// the user chose, the engine the downloaded Mac app comes with, then each folder directly inside
/// Studio's `runtimes` folder whose name does not start with a dot, the most recently changed
/// first, then each folder on the `PATH`. A link to a folder is a folder in each place. Nothing is
/// hashed or compared: a file that runs is the engine.
public final class EngineLocator {
  private EngineLocator() {}

  /// The engine, if one is found.
  ///
  /// @param remembered the chosen path, a legacy folder or the executable, or null
  /// @param bundled the folder of the engine the app comes with, or null
  /// @param runtimes the folder whose subfolders may hold an engine, or null
  /// @param path the value of `PATH`, or null
  static Optional<Engine> locate(
      @Nullable Path remembered,
      @Nullable Path bundled,
      @Nullable Path runtimes,
      @Nullable String path) {
    for (var candidate : candidates(remembered, bundled, runtimes, path)) {
      try {
        return Optional.of(Engine.of(candidate));
      } catch (IllegalArgumentException notThere) {
        // The next place may have one.
      }
    }
    return Optional.empty();
  }

  /// The engine, looked for everywhere but in the app itself.
  public static Optional<Engine> locate(
      @Nullable Path remembered, @Nullable Path runtimes, @Nullable String path) {
    return locate(remembered, null, runtimes, path);
  }

  /// The engine, looked for in the app this Studio runs from and with this process's own `PATH`.
  public static Optional<Engine> locate(@Nullable Path remembered, @Nullable Path runtimes) {
    var bundled = MacApp.current().map(MacApp::engine).orElse(null);
    return locate(remembered, bundled, runtimes, System.getenv("PATH"));
  }

  private static List<Path> candidates(
      @Nullable Path remembered,
      @Nullable Path bundled,
      @Nullable Path runtimes,
      @Nullable String path) {
    var found = new ArrayList<Path>();
    if (remembered != null && remembered.isAbsolute()) found.add(remembered);
    if (bundled != null) found.add(bundled);
    found.addAll(installed(runtimes));
    if (path != null) {
      for (var entry : path.split(File.pathSeparator)) {
        if (entry.isBlank()) continue;
        try {
          var folder = Path.of(entry);
          // A relative entry would depend on where Studio happened to start.
          if (folder.isAbsolute()) found.add(folder.resolve(Engine.EXECUTABLE));
        } catch (RuntimeException invalid) {
          // An entry that is not a path holds no engine.
        }
      }
    }
    return found;
  }

  private static List<Path> installed(@Nullable Path runtimes) {
    if (runtimes == null || !Files.isDirectory(runtimes)) return List.of();
    try (Stream<Path> children = Files.list(runtimes)) {
      return children
          // A hidden folder is not an engine yet: installEngine stages one there and renames it.
          .filter(child -> !child.getFileName().toString().startsWith("."))
          // A link to a folder counts, as a link does for a chosen engine and on the PATH: a
          // build kept elsewhere is linked here by name. Skipping links would guard nothing,
          // since whoever can make a link in this folder can make a folder in it.
          .filter(Files::isDirectory)
          .filter(child -> Files.isExecutable(child.resolve(Engine.EXECUTABLE)))
          .sorted(
              Comparator.comparing(EngineLocator::modified)
                  .reversed()
                  .thenComparing(child -> child.getFileName().toString()))
          .toList();
    } catch (IOException | RuntimeException unreadable) {
      return List.of();
    }
  }

  private static FileTime modified(Path folder) {
    try {
      return Files.getLastModifiedTime(folder);
    } catch (IOException gone) {
      return FileTime.fromMillis(0);
    }
  }
}
