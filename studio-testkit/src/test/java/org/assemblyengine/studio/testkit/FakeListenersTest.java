package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;

class FakeListenersTest {
  @Test
  void reentrantSelectionChangesSkipClosedSubscriptionsAndKeepDuplicateCallbacksIndependent() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var selection = context.selection();
        var events = new ArrayList<String>();
        var closeDuringDelivery = new AtomicReference<Registration>();
        var snapshot = new Workspace.Selected(List.of());
        selection.listen(value -> {
          events.add("first");
          var later = closeDuringDelivery.getAndSet(null);
          if (later != null) {
            later.close();
            selection.listen(ignored -> events.add("added"));
            context.select(value);
          }
        });
        Consumer<Workspace.Selected> record = ignored -> events.add("shared");
        var remaining = selection.listen(record);
        selection.listen(ignored -> events.add("between"));
        closeDuringDelivery.set(selection.listen(record));

        context.select(snapshot);
        assertEquals(
            List.of("first", "first", "shared", "between", "added", "shared", "between"), events);
        remaining.close();
        events.clear();
        context.select(snapshot);
        assertEquals(List.of("first", "between", "added"), events);
      }
      return null;
    });
  }

  @Test
  void closingAToolDuringFinishSuppressesItsRemainingListeners() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var tool =
            context.tool(
                new Viewport.Tool(
                    "tool",
                    "Tool",
                    "Edit a shape.",
                    "area",
                    "worker",
                    "action",
                    Optional::empty,
                    true));
        tool.listenFinished(ignored -> tool.close());
        tool.listenFinished(ignored -> fail("Closed tool listener ran"));
        var selection = new Workspace.Selected(List.of());

        context.finishTool(
            "tool", new Viewport.Finished(List.of(), selection, selection, Optional.empty()));
        assertEquals(List.of(), context.outstandingRegistrations());
      }
      return null;
    });
  }
}
