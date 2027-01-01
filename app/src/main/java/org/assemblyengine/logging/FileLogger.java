// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.jspecify.annotations.Nullable;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;
import org.slf4j.event.Level;
import org.slf4j.event.LoggingEvent;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.spi.LoggingEventAware;

/// The SLF4J logger of one name. It turns message, arguments and exception into text on the thread
/// that logs, since the objects may change afterwards.
final class FileLogger extends LegacyAbstractLogger implements LoggingEventAware {
  private static final long serialVersionUID = 1L;

  FileLogger(String name) {
    this.name = name;
  }

  @Override
  public boolean isTraceEnabled() {
    return Logging.writes(Level.TRACE);
  }

  @Override
  public boolean isDebugEnabled() {
    return Logging.writes(Level.DEBUG);
  }

  @Override
  public boolean isInfoEnabled() {
    return Logging.writes(Level.INFO);
  }

  @Override
  public boolean isWarnEnabled() {
    return Logging.writes(Level.WARN);
  }

  @Override
  public boolean isErrorEnabled() {
    return Logging.writes(Level.ERROR);
  }

  @Override
  protected @Nullable String getFullyQualifiedCallerName() {
    return null;
  }

  @Override
  protected void handleNormalizedLoggingCall(
      Level level,
      @Nullable Marker marker,
      @Nullable String message,
      Object @Nullable [] arguments,
      @Nullable Throwable thrown) {
    write(level, message(message, arguments), thrown);
  }

  /// Logs what `atInfo()` and its siblings collected. Without this method SLF4J would turn the
  /// values into text itself, and print to standard error about one that fails.
  @Override
  public void log(LoggingEvent event) {
    var values = new StringBuilder();
    List<KeyValuePair> pairs = event.getKeyValuePairs();
    if (pairs != null) {
      for (KeyValuePair pair : pairs) {
        values.append(pair.key).append('=').append(shown(() -> text(pair.value))).append(' ');
      }
    }
    // Put in front of the finished message, since braces in a value must not take its arguments.
    Object[] arguments = event.getArgumentArray();
    String text = values + message(event.getMessage(), arguments);
    // An exception may also come as the last argument, as in the calls without a builder.
    Throwable set = event.getThrowable();
    write(
        event.getLevel(),
        text,
        set == null ? MessageFormatter.getThrowableCandidate(arguments) : set);
  }

  private void write(Level level, String text, @Nullable Throwable thrown) {
    String trace = thrown == null ? "" : "\n" + shown(() -> stackTrace(thrown));
    Logging.log(level, getName(), text + trace);
  }

  /// The message with its arguments filled in. They become strings here first, because SLF4J would
  /// print to standard error about one that fails.
  private static String message(@Nullable String message, Object @Nullable [] arguments) {
    if (arguments == null) return String.valueOf(message);
    var texts = new Object[arguments.length];
    Arrays.setAll(texts, at -> shown(() -> text(arguments[at])));
    return String.valueOf(MessageFormatter.basicArrayFormat(message, texts));
  }

  private static String text(@Nullable Object argument) {
    if (argument == null || !argument.getClass().isArray()) return String.valueOf(argument);
    String inBrackets = Arrays.deepToString(new Object[] {argument});
    return inBrackets.substring(1, inBrackets.length() - 1);
  }

  private static String stackTrace(Throwable thrown) {
    var trace = new StringWriter();
    thrown.printStackTrace(new PrintWriter(trace));
    return trace.toString();
  }

  /// The text that an object gives of itself, or what went wrong instead. Logging an object must
  /// not fail the code that does it, whatever the object's own code throws. Only a lack of memory
  /// goes on to the program, since that is not about the object.
  private static String shown(Callable<String> text) {
    var task = new FutureTask<>(text);
    task.run();
    try {
      return task.get();
    } catch (ExecutionException failed) {
      Throwable cause = failed.getCause();
      if (cause instanceof OutOfMemoryError error) throw error;
      return "[no text, because of " + (cause == null ? failed : cause).getClass().getName() + "]";
    } catch (InterruptedException interrupted) {
      // The task is done, so this is the interruption of the thread that logs.
      Thread.currentThread().interrupt();
      return "[no text, because the thread was interrupted]";
    }
  }
}
