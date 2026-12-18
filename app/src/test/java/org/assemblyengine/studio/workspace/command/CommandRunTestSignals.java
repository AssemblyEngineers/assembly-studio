package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class CommandRunTestSignals {
  private CommandRunTestSignals() {}

  public static void awaitCompletion(LocalCommandRuns.Entry entry) throws InterruptedException {
    var completed = new CountDownLatch(1);
    Runnable observe =
        () -> {
          if (!entry.running()) completed.countDown();
        };
    entry.subscribe(observe);
    try {
      // The run may have published its result before the test subscribes.
      observe.run();
      assertTrue(
          completed.await(10, TimeUnit.SECONDS),
          () -> "Command never published its result: " + entry.invocation.preview());
    } finally {
      entry.unsubscribe(observe);
    }
  }

  public static void awaitHistoryChange(
      LocalCommandRuns owner, BooleanSupplier matches, Runnable action, String expected)
      throws InterruptedException {
    var changed = new CountDownLatch(1);
    Runnable observe =
        () -> {
          if (matches.getAsBoolean()) changed.countDown();
        };
    owner.subscribeHistory(observe);
    try {
      action.run();
      assertTrue(
          changed.await(5, TimeUnit.SECONDS), () -> "Command history did not publish " + expected);
    } finally {
      owner.unsubscribeHistory(observe);
    }
  }
}
