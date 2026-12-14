package org.assemblyengine.studio.api;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

/// Context-owned background execution. Work runs off the EDT; exactly one success or failure
/// callback returns to the EDT unless the task or context has closed. Close requests interruption,
/// releases callbacks and suppresses late results. Work must cooperate with interruption and must
/// not touch Swing. Failures must remain failures, never synthetic successful results.
public interface Background {
  <T> Registration submit(Callable<T> work, Consumer<T> success, Consumer<Throwable> failure);
}
