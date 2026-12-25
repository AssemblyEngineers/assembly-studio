package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.beans.PropertyChangeListener;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import javax.swing.text.JTextComponent;

/// Waits run on the test thread. Swing state and publication listeners stay on the event thread.
public final class SwingTestSignals {
  private SwingTestSignals() {}

  public static <T> T onEdt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    try {
      return task.get();
    } catch (ExecutionException failure) {
      throw observedFailure(failure);
    }
  }

  private static Exception observedFailure(ExecutionException failure) {
    return switch (failure.getCause()) {
      case Error error -> throw error;
      case Exception exception -> exception;
      default -> new IllegalStateException(failure.getCause());
    };
  }

  public static void awaitText(
      JTextComponent text, Predicate<String> matches, Runnable action, String expected)
      throws Exception {
    var published = new CountDownLatch(1);
    var document = onEdt(text::getDocument);
    // Check after subscribing so publication before or during the action cannot be missed.
    Runnable check =
        () -> {
          if (matches.test(text.getText())) published.countDown();
        };
    var listener =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent event) {
            check.run();
          }

          public void removeUpdate(DocumentEvent event) {
            check.run();
          }

          public void changedUpdate(DocumentEvent event) {
            check.run();
          }
        };
    try {
      SwingUtilities.invokeAndWait(() -> {
        document.addDocumentListener(listener);
        action.run();
        check.run();
      });
      if (!published.await(5, TimeUnit.SECONDS)) {
        throw new AssertionError(
            onEdt(() ->
                "Timed out waiting for "
                    + expected
                    + " in "
                    + text.getName()
                    + ". Found: "
                    + text.getText()));
      }
    } finally {
      // The document event can fire partway through the publishing UI callback.
      SwingUtilities.invokeAndWait(() -> document.removeDocumentListener(listener));
    }
  }

  public static void awaitListSize(ListModel<?> model, int expected) throws Exception {
    var published = new CountDownLatch(1);
    Runnable check =
        () -> {
          if (model.getSize() == expected) published.countDown();
        };
    var listener =
        new ListDataListener() {
          public void intervalAdded(ListDataEvent event) {
            check.run();
          }

          public void intervalRemoved(ListDataEvent event) {
            check.run();
          }

          public void contentsChanged(ListDataEvent event) {
            check.run();
          }
        };
    try {
      SwingUtilities.invokeAndWait(() -> {
        model.addListDataListener(listener);
        check.run();
      });
      if (!published.await(5, TimeUnit.SECONDS)) {
        int actual = onEdt(model::getSize);
        throw new AssertionError("Expected " + expected + " list entries, found " + actual);
      }
    } finally {
      SwingUtilities.invokeAndWait(() -> model.removeListDataListener(listener));
    }
  }

  public static void awaitEnabled(AbstractButton control) throws Exception {
    var enabled = new CountDownLatch(1);
    PropertyChangeListener listener =
        event -> {
          if (control.isEnabled()) enabled.countDown();
        };
    SwingUtilities.invokeAndWait(() -> {
      control.addPropertyChangeListener("enabled", listener);
      if (control.isEnabled()) enabled.countDown();
    });
    try {
      assertTrue(
          enabled.await(5, TimeUnit.SECONDS), () -> "Timed out enabling " + control.getName());
    } finally {
      SwingUtilities.invokeAndWait(() -> control.removePropertyChangeListener("enabled", listener));
    }
  }

  // Use this for compound states that have no single model or property notification.
  public static void awaitState(BooleanSupplier matches, String expected) throws Exception {
    // Only ends a test that hangs. A busy machine can take many seconds over a working one.
    awaitState(matches, expected, 30);
  }

  public static void awaitState(BooleanSupplier matches, String expected, int timeoutSeconds)
      throws Exception {
    var reached = new CompletableFuture<Void>();
    // A poll the timer already queued can run after the state was reached and before the timer
    // stops. Conditions that act once they hold, by clicking or opening a menu, must not act again.
    Runnable check =
        () -> {
          if (reached.isDone()) return;
          try {
            if (matches.getAsBoolean()) reached.complete(null);
          } catch (RuntimeException | Error failure) {
            reached.completeExceptionally(failure);
          }
        };
    var timer =
        onEdt(() -> {
          var poll = new Timer(10, event -> check.run());
          check.run();
          if (!reached.isDone()) poll.start();
          return poll;
        });
    try {
      reached.get(timeoutSeconds, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      throw new AssertionError("Timed out waiting for " + expected, timeout);
    } catch (ExecutionException failure) {
      throw observedFailure(failure);
    } finally {
      SwingUtilities.invokeAndWait(timer::stop);
    }
  }
}
