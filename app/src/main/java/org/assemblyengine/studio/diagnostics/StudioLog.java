package org.assemblyengine.studio.diagnostics;

import java.nio.file.Path;
import java.time.InstantSource;
import org.assemblyengine.logging.LogFolder;
import org.assemblyengine.logging.LogSettings;
import org.assemblyengine.logging.Logging;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// Studio's log files, in the folder where the operating system expects them.
///
/// The Mac app's launcher keeps what the process prints in the same folder, under other names.
public final class StudioLog {
  private StudioLog() {}

  /// Starts the log, and puts every exception that nothing catches in it. `main` calls this before
  /// anything else, so that a failed start leaves a trace.
  public static void start() {
    LogFolder.of("Assembly Studio").ifPresent(StudioLog::startIn);
    Thread.setDefaultUncaughtExceptionHandler(StudioLog::reportUncaught);
    LoggerFactory.getLogger(StudioLog.class)
        .info(
            "Studio started with Java {} on {} {} {}",
            Runtime.version(),
            System.getProperty("os.name"),
            System.getProperty("os.version"),
            System.getProperty("os.arch"));
  }

  private static void startIn(Path folder) {
    var home = Path.of(System.getProperty("user.home"));
    Logging.start(new LogSettings(folder, "studio", home, Level.INFO, InstantSource.system()));
  }

  /// Prints what Java prints without a handler, since the handler replaces it, and logs the same.
  private static void reportUncaught(Thread thread, Throwable failure) {
    System.err.print("Exception in thread \"" + thread.getName() + "\" ");
    failure.printStackTrace();
    LoggerFactory.getLogger(StudioLog.class).error("Nothing caught this exception", failure);
  }
}
