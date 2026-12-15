package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FakeBackgroundTest {
  @Test
  void drainsTheBatchInOrderAndDefersWorkQueuedByACallback() {
    var context = new FakeStudioContext();
    var caller = Thread.currentThread();
    var events = new ArrayList<String>();
    var broken = new AssertionError("work error");
    var unavailable = new IOException("work exception");
    var cancelled = new AtomicReference<Registration>();
    Edt.call(() -> {
      var background = context.background();
      background.submit(
          () -> {
            assertSame(caller, Thread.currentThread());
            throw broken;
          },
          value -> fail("Work succeeded"),
          failure -> {
            assertTrue(SwingUtilities.isEventDispatchThread());
            assertSame(broken, failure);
            events.add("error");
            cancelled.get().close();
            background.submit(
                () -> "nested", events::add, failureInNested -> fail(failureInNested));
          });
      cancelled.set(
          background.submit(
              () -> fail("Cancelled work ran"),
              value -> fail("Cancelled work succeeded"),
              f -> fail(f)));
      background.submit(
          () -> {
            throw unavailable;
          },
          value -> fail("Work succeeded"),
          failure -> {
            assertTrue(SwingUtilities.isEventDispatchThread());
            assertSame(unavailable, failure);
            events.add("exception");
          });
      background.submit(() -> "success", events::add, failure -> fail(failure));
      return null;
    });

    context.runBackgroundTasks();
    assertEquals(List.of("error", "exception", "success"), events);
    assertEquals(List.of("background task"), context.outstandingRegistrations());
    context.runBackgroundTasks();
    assertEquals(List.of("error", "exception", "success", "nested"), events);
    assertEquals(List.of(), context.outstandingRegistrations());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void closingDuringWorkSuppressesDeliveryWithoutInterruptingTheCaller(boolean closeContext) {
    var context = new FakeStudioContext();
    var task = new AtomicReference<Registration>();
    var caller = Thread.currentThread();
    task.set(
        Edt.call(() ->
            context
                .background()
                .submit(
                    () -> {
                      assertSame(caller, Thread.currentThread());
                      Edt.call(() -> {
                        if (closeContext) context.close();
                        else task.get().close();
                        return null;
                      });
                      if (closeContext) throw new AssertionError("late work failure");
                      return "late result";
                    },
                    result -> fail("Closed work delivered a result"),
                    failure -> fail("Closed work delivered a failure", failure))));

    context.runBackgroundTasks();
    assertFalse(Thread.currentThread().isInterrupted());
    assertEquals(List.of(), context.outstandingRegistrations());
  }

  @Test
  void rejectsNullInputsBeforeRegisteringOrQueuingWork() {
    var context = new FakeStudioContext();
    Edt.call(() -> {
      var background = context.background();
      assertThrows(
          NullPointerException.class, () -> background.submit(null, value -> {}, failure -> {}));
      assertThrows(
          NullPointerException.class,
          () ->
              background.submit(
                  () -> fail("Work with a null success callback ran"), null, f -> {}));
      assertThrows(
          NullPointerException.class,
          () ->
              background.submit(
                  () -> fail("Work with a null failure callback ran"), v -> {}, null));
      return null;
    });
    assertEquals(List.of(), context.outstandingRegistrations());
    context.runBackgroundTasks();
  }

  @Test
  void finishesBatchAndRetiresTasksWhenTheFailureCallbackThrows() {
    var context = new FakeStudioContext();
    var callbackFailure = new AssertionError("failure callback");
    var results = new ArrayList<String>();
    Edt.call(() -> {
      context
          .background()
          .submit(
              () -> {
                throw new IOException("work");
              },
              value -> fail("Work succeeded"),
              failure -> {
                throw callbackFailure;
              });
      context.background().submit(() -> "later", results::add, failure -> fail(failure));
      return null;
    });

    assertSame(callbackFailure, assertThrows(AssertionError.class, context::runBackgroundTasks));
    assertEquals(List.of("later"), results);
    assertEquals(List.of(), context.outstandingRegistrations());
  }
}
