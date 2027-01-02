package org.assemblyengine.studio.diagnostics;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.InstantSource;
import org.assemblyengine.logging.LogFolder;
import org.assemblyengine.logging.LogSettings;
import org.assemblyengine.logging.Logging;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// Studio's log files, in the folder where the operating system expects them.
///
/// The Mac app's launcher sends what the process prints to another file in the same folder, where
/// nothing is masked. So once the log has started, a Studio that the launcher started prints into
/// the log instead. Started in any other way, Studio prints where the person who started it
/// expects.
public final class StudioLog {
  private static final String LAUNCHER_LOG_PID = "STUDIO_LAUNCH_LOG_PID";

  private static volatile boolean printsIntoLog;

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
    // A log that can't be written says so nowhere, so the cause of a failure must stay printed.
    if (launcherKeepsOutput() && Files.isWritable(folder)) printIntoLog(folder);
  }

  /// Prints a line instead of logging it, for the two cases where the log is the wrong place: the
  /// answer to a person who typed the command, and an exit that can't wait for the log.
  public static void print(@Nullable String line) {
    System.err.println(line);
  }

  private static boolean launcherKeepsOutput() {
    var pid = Long.toString(ProcessHandle.current().pid());
    return pid.equals(System.getenv(LAUNCHER_LOG_PID));
  }

  /// Everything Java code prints goes through these two streams, including libraries and what the
  /// JDK logs for itself. Java's console handler keeps the stream it finds first, so this comes
  /// before any other use of them.
  private static void printIntoLog(Path folder) {
    System.err.println(
        "The log has started. What Studio prints from here on is in the newest studio-*.log in "
            + folder.getFileName()
            + ".");
    System.setOut(new PrintedLines(LoggerFactory.getLogger("stdout")));
    System.setErr(new PrintedLines(LoggerFactory.getLogger("stderr")));
    printsIntoLog = true;
  }

  /// Logs the exception, and prints what Java prints without a handler, since the handler replaces
  /// it. Printing into the log as well would only repeat it there.
  private static void reportUncaught(Thread thread, Throwable failure) {
    if (!printsIntoLog) {
      System.err.print("Exception in thread \"" + thread.getName() + "\" ");
      failure.printStackTrace();
    }
    // Extension, agent and Engine code can throw here, and their messages stay out of the log.
    LoggerFactory.getLogger(StudioLog.class)
        .error("Nothing caught this exception", TraceOnly.of(failure));
  }
}
