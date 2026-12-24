package org.assemblyengine.studio.testkit;

import static org.assemblyengine.studio.testkit.DrawnContributions.selected;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.junit.jupiter.api.Test;

class FakeActionTest {
  private static final String UNCHECKED =
      "Studio couldn’t check whether this extension action is available.";

  private static void onEdt(Consumer<FakeStudioContext> test) {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      test.accept(context);
      context.close();
      return null;
    });
  }

  private static Contributions.Action action(
      String id, Supplier<Optional<String>> reason, Runnable run) {
    return new Contributions.Action(
        id, "Solve", "Solve the selection.", Optional.of("solve"), Optional.empty(), reason, run);
  }

  private static Contributions.Action action(String id, Runnable run) {
    return action(id, Optional::empty, run);
  }

  private static Contributions.ShapeTool shapeTool(String id) {
    return new Contributions.ShapeTool(id, "Pad", "Draw a pad.", "area", Set.of("earthwork"), "a");
  }

  @Test
  void actionsAreListedInRegistrationOrderUntilTheyClose() {
    onEdt(context -> {
      var first = context.action(action("solve", () -> {}));
      context.shapeTool(shapeTool("pad"));
      context.action(action("solve.details", () -> {}));
      context.action(action("check", () -> {}));
      assertEquals(
          List.of("solve", "solve.details", "check"),
          context.actions().stream().map(Contributions.Action::id).toList());
      assertEquals("Solve", context.actions().getFirst().title());
      first.close();
      assertEquals(
          List.of("solve.details", "check"),
          context.actions().stream().map(Contributions.Action::id).toList());
      var gone = assertThrows(IllegalArgumentException.class, () -> context.runAction("solve"));
      assertEquals("No contributed action: solve", gone.getMessage());
      context.action(action("solve", () -> {}));
      assertEquals(Optional.empty(), context.runAction("solve"));
    });
  }

  @Test
  void anActionWithAReasonDoesNotRunAndIsAskedAgainEachTime() {
    onEdt(context -> {
      var ran = new ArrayList<String>();
      context.action(
          action(
              "solve",
              () -> {
                var elements = context.selection().current().elements();
                return elements.size() == 1
                    ? Optional.empty()
                    : Optional.of("Select an earthwork first");
              },
              () -> ran.add(context.selection().current().elements().getFirst().id())));
      var reason = Optional.of("Select an earthwork first");
      assertEquals(reason, context.actionUnavailableReason("solve"));
      assertEquals(reason, context.runAction("solve"));
      assertEquals(List.of(), ran);
      context.select(selected("grade"));
      assertEquals(Optional.empty(), context.actionUnavailableReason("solve"));
      assertEquals(Optional.empty(), context.runAction("solve"));
      assertEquals(List.of("grade"), ran);
      context.select(selected());
      assertEquals(reason, context.runAction("solve"));
      assertEquals(List.of("grade"), ran);
      assertEquals(List.of(), context.actionFailures());
    });
  }

  @Test
  void whatAnActionThrowsIsKeptAsAReportAndThrownToTheTest() {
    onEdt(context -> {
      var broken = new IllegalStateException("No worker");
      var wrong = new AssertionError("Wrong element");
      context.action(
          action(
              "solve",
              () -> {
                throw broken;
              }));
      context.action(
          action(
              "check",
              () -> {
                throw wrong;
              }));
      assertSame(
          broken, assertThrows(IllegalStateException.class, () -> context.runAction("solve")));
      assertSame(wrong, assertThrows(AssertionError.class, () -> context.runAction("check")));
      assertEquals(List.of(broken, wrong), context.actionFailures());
      var fatal = new InternalError("Virtual machine");
      context.action(
          action(
              "crash",
              () -> {
                throw fatal;
              }));
      assertSame(fatal, assertThrows(InternalError.class, () -> context.runAction("crash")));
      assertEquals(2, context.actionFailures().size());
    });
  }

  @Test
  void aSupplierThatCannotAnswerLeavesTheActionUnavailable() {
    onEdt(context -> {
      var broken = new IllegalStateException("No selection");
      var ran = new AtomicInteger();
      context.action(
          action(
              "throws",
              () -> {
                throw broken;
              },
              ran::incrementAndGet));
      context.action(action("nothing", () -> null, ran::incrementAndGet));
      assertEquals(Optional.of(UNCHECKED), context.actionUnavailableReason("throws"));
      assertEquals(Optional.of(UNCHECKED), context.runAction("nothing"));
      assertEquals(0, ran.get());
      assertEquals(2, context.actionFailures().size());
      assertSame(broken, context.actionFailures().getFirst());
    });
  }

  @Test
  void anActionThatClosesItselfWhileAskedDoesNotRun() {
    onEdt(context -> {
      var ran = new AtomicInteger();
      var handle = new ArrayList<Registration>();
      handle.add(
          context.action(
              action(
                  "solve",
                  () -> {
                    handle.getFirst().close();
                    return Optional.empty();
                  },
                  ran::incrementAndGet)));
      assertEquals(Optional.of("This action is no longer available."), context.runAction("solve"));
      assertEquals(0, ran.get());
    });
  }

  @Test
  void aRefusedSolveIsNotTheModulesFailure() {
    onEdt(context -> {
      context.action(action("solve", () -> context.jobs().solveOutOfDate()));
      var caught = new ArrayList<String>();
      context.action(
          action(
              "careful",
              () -> {
                try {
                  context.jobs().solveOutOfDate();
                } catch (IllegalStateException refused) {
                  caught.add(refused.getMessage());
                }
              }));
      context.refuseOutOfDateSolve("Nothing is out of date.");
      assertEquals(Optional.empty(), context.runAction("solve"));
      assertEquals(Optional.empty(), context.runAction("careful"));
      assertEquals(List.of("Nothing is out of date."), caught);
      assertEquals(List.of(), context.actionFailures());
      context.refuseOutOfDateSolve(null);
      context.runAction("solve");
      assertEquals(1, context.outOfDateSolves());
    });
  }

  @Test
  void refusesWhatStudioRefusesToRegister() {
    onEdt(context -> {
      for (var id : List.of("", "Solve", "solve.", "1solve", "solve_it")) {
        var error =
            assertThrows(
                IllegalArgumentException.class, () -> context.action(action(id, () -> {})));
        assertEquals("Contribution IDs use lower-case dotted words: " + id, error.getMessage());
        assertThrows(IllegalArgumentException.class, () -> context.shapeTool(shapeTool(id)));
      }
      context.action(action("solve.2-again", () -> {}));
      context.shapeTool(shapeTool("pad"));
      for (var taken : List.of("solve.2-again", "pad")) {
        var again =
            assertThrows(
                IllegalArgumentException.class, () -> context.action(action(taken, () -> {})));
        assertEquals("Duplicate module contribution ID: " + taken, again.getMessage());
        assertThrows(IllegalArgumentException.class, () -> context.shapeTool(shapeTool(taken)));
      }
      Supplier<Optional<String>> available = Optional::empty;
      Runnable run = () -> {};
      var none = Optional.<String>empty();
      for (var missing :
          List.of(
              new Contributions.Action("a", null, "D", none, none, available, run),
              new Contributions.Action("a", "T", null, none, none, available, run),
              new Contributions.Action("a", "T", "D", null, none, available, run),
              new Contributions.Action("a", "T", "D", none, null, available, run),
              new Contributions.Action("a", "T", "D", none, none, null, run),
              new Contributions.Action("a", "T", "D", none, none, available, null)))
        assertThrows(NullPointerException.class, () -> context.action(missing));
      assertEquals(2, context.outstandingRegistrations().size());
    });
  }

  @Test
  void actionsAreRegisteredAskedAndRunOnTheEventThread() {
    var context = new FakeStudioContext();
    Edt.call(() -> context.action(action("solve", () -> {})));
    assertThrows(IllegalStateException.class, () -> context.action(action("other", () -> {})));
    assertThrows(IllegalStateException.class, () -> context.actionUnavailableReason("solve"));
    assertThrows(IllegalStateException.class, () -> context.runAction("solve"));
    Edt.call(() -> {
      context.close();
      return null;
    });
  }

  @Test
  void anErrorFromAReasonIsReportedAndLeavesTheActionUnavailable() {
    onEdt(context -> {
      var wrong = new AssertionError("Wrong element");
      context.action(
          action(
              "solve",
              () -> {
                throw wrong;
              },
              () -> {}));
      assertEquals(Optional.of(UNCHECKED), context.runAction("solve"));
      assertEquals(List.of(wrong), context.actionFailures());
    });
  }
}
