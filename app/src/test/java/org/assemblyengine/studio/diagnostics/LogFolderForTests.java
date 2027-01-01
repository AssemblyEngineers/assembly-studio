package org.assemblyengine.studio.diagnostics;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.InstantSource;
import java.util.Comparator;
import org.assemblyengine.logging.LogSettings;
import org.assemblyengine.logging.Logging;
import org.slf4j.event.Level;

/// Studio's log in a folder a test names. Only this package may link the log module, so tests and
/// the programs they run start and read a log through here.
public final class LogFolderForTests {
  private LogFolderForTests() {}

  /// Starts this process's log at INFO, as Studio's own start does. A process can do it once.
  public static void start(Path folder) throws IOException {
    var home = Path.of(System.getProperty("user.home"));
    Logging.start(new LogSettings(folder, "studio", home, Level.INFO, InstantSource.system()));
  }

  /// Everything in the log, oldest file first.
  public static String read(Path folder) {
    try (var files = Files.list(folder)) {
      var text = new StringBuilder();
      var logs =
          files
              .filter(file -> file.toString().endsWith(".log"))
              .sorted(Comparator.comparing(file -> file.toFile().lastModified()))
              .toList();
      for (var log : logs) text.append(Files.readString(log));
      return text.toString();
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
