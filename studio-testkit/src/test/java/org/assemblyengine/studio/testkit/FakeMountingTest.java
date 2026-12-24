package org.assemblyengine.studio.testkit;

import static org.assemblyengine.studio.testkit.DrawnContributions.line;
import static org.assemblyengine.studio.testkit.DrawnContributions.overlay;
import static org.assemblyengine.studio.testkit.DrawnContributions.run;
import static org.assemblyengine.studio.testkit.DrawnContributions.selected;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;

/// When the fake takes a module to be mounted, and what it refuses of its contributions.
class FakeMountingTest {
  private static final String TOOLBAR = "A module can contribute only one toolbar group";

  private static void onEdt(Consumer<FakeStudioContext> test) {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      test.accept(context);
      context.close();
      return null;
    });
  }

  private static Contributions.Action action(String id, String shortcut) {
    return new Contributions.Action(
        id,
        "Solve",
        "Solve.",
        Optional.of("solve"),
        Optional.ofNullable(shortcut),
        Optional::empty,
        () -> {});
  }

  private static Contributions.Action action(String id) {
    return action(id, null);
  }

  private static Viewport.Tool tool(String id, String actionId) {
    return new Viewport.Tool(
        id, "Tool", "Draw.", "area", "worker", actionId, Optional::empty, true);
  }

  private static Contributions.ShapeTool shapeTool(String id) {
    return new Contributions.ShapeTool(id, "Pad", "Draw.", "area", Set.of("earthwork"), "a");
  }

  private static Contributions.Pane pane(String id) {
    return new Contributions.Pane(id, "Pane", "right", JPanel::new);
  }

  private static Contributions.ToolbarGroup toolbar(String id) {
    return new Contributions.ToolbarGroup(id, "Group", List.of());
  }

  @Test
  void aSourceRegisteredInStartIsReadOnceStartHasReturned() {
    var context = new FakeStudioContext();
    var source = new DrawnContributions.Source();
    // The module registers first and has its data only later in the same start.
    Edt.call(() -> {
      context.profile("section", source);
      context.pane(pane("pane"));
      source.lines = List.of(run("Soffit", 0, 4));
      return null;
    });
    Edt.call(() -> {
      assertTrue(source.reads.contains("lines"), "mounted without being asked");
      assertEquals("Soffit", context.readProfile("section").lines().getFirst().label());
      context.close();
      return null;
    });
  }

  @Test
  void aSourceRegisteredAfterTheModuleIsMountedIsReadAtOnce() {
    var context = new FakeStudioContext();
    Edt.call(() -> context.pane(pane("pane")));
    var source = line("Deck");
    Edt.call(() -> {
      context.profile("section", source);
      assertTrue(source.reads.contains("lines"));
      context.close();
      return null;
    });
  }

  @Test
  void askingOrDrivingInTheSameCallMountsTheModuleFirst() {
    onEdt(context -> {
      var source = line("Deck");
      context.profile("section", source);
      var readBeforeListeners = new ArrayList<Boolean>();
      context.selection().listen(value -> readBeforeListeners.add(source.reads.contains("lines")));
      context.select(selected("bridge"));
      assertEquals(List.of(true), readBeforeListeners);
      var later = line("Grade");
      context.profile("later", later);
      assertTrue(later.reads.contains("lines"));
    });
  }

  @Test
  void theLifecycleCheckMountsTheModuleBetweenStartAndClose() {
    var clashing =
        new StudioModule() {
          @Override
          public void start(StudioContext context) {
            context.action(action("draw"));
            context.tool(tool("pad", "draw"));
          }

          @Override
          public void close() {}
        };
    var error =
        assertThrows(
            IllegalStateException.class, () -> StudioModuleChecks.assertClosesCleanly(clashing));
    assertEquals("duplicate action id: draw", error.getMessage());
  }

  @Test
  void aViewportToolsActionCannotBeAnActionOrAShapeTool() {
    onEdt(context -> {
      context.action(action("draw"));
      context.shapeTool(shapeTool("pad"));
      context.tool(tool("first", "draw"));
      var error = assertThrows(IllegalStateException.class, context::actions);
      assertEquals("duplicate action id: draw", error.getMessage());
    });
    onEdt(context -> {
      context.tool(tool("first", "pad"));
      context.shapeTool(shapeTool("pad"));
      assertThrows(IllegalStateException.class, () -> context.actionUnavailableReason("pad"));
    });
    var context = new FakeStudioContext();
    Edt.call(() -> {
      context.action(action("draw"));
      return context.tool(tool("first", "pads.draw"));
    });
    Edt.call(() -> {
      // Mounted now, so each is refused where Studio would refuse it, and takes no id.
      for (var clash :
          List.<org.junit.jupiter.api.function.Executable>of(
              () -> context.tool(tool("second", "draw")),
              () -> context.action(action("pads.draw")),
              () -> context.shapeTool(shapeTool("pads.draw"))))
        assertThrows(IllegalStateException.class, clash);
      context.tool(tool("second", "other"));
      context.close();
      return null;
    });
  }

  @Test
  void twoViewportToolsCannotShareAnActionAndAPaneMayBeNamedLikeOne() {
    onEdt(context -> {
      var first = context.tool(tool("first", "draw"));
      var error =
          assertThrows(IllegalStateException.class, () -> context.tool(tool("second", "draw")));
      assertEquals("duplicate action id: draw", error.getMessage());
      context.pane(pane("draw"));
      assertEquals(List.of(), context.actions());
      first.close();
      context.tool(tool("second", "draw"));
    });
  }

  @Test
  void theKindsOfContributionShareOneSetOfIds() {
    onEdt(context -> {
      var held = context.pane(pane("taken"));
      for (var again :
          List.<org.junit.jupiter.api.function.Executable>of(
              () -> context.pane(pane("taken")),
              () -> context.toolbar(toolbar("taken")),
              () ->
                  context.inspector(
                      new Contributions.InspectorSection("taken", "Section", JPanel::new)),
              () -> context.action(action("taken")),
              () -> context.shapeTool(shapeTool("taken")),
              () -> context.tool(tool("taken", "draw")),
              () -> context.overlay("taken", () -> overlay()),
              () -> context.profile("taken", line("Deck")))) {
        var error = assertThrows(IllegalArgumentException.class, again);
        assertEquals("Duplicate module contribution ID: taken", error.getMessage());
      }
      held.close();
      context.overlay("taken", () -> overlay()).close();
      context.profile("taken", line("Deck")).close();
      context.tool(tool("taken", "draw")).close();
      context.action(action("taken"));
    });
  }

  @Test
  void everyContributionIdHasItsFormChecked() {
    onEdt(context -> {
      for (var bad :
          List.<org.junit.jupiter.api.function.Executable>of(
              () -> context.pane(pane("Bad")),
              () -> context.toolbar(toolbar("Bad")),
              () ->
                  context.inspector(
                      new Contributions.InspectorSection("Bad", "Section", JPanel::new)),
              () -> context.action(action("Bad")),
              () -> context.shapeTool(shapeTool("Bad")),
              () -> context.tool(tool("Bad", "draw")),
              () -> context.tool(tool("fine", "Bad")),
              () -> context.overlay("Bad", () -> overlay()),
              () -> context.profile("Bad", line("Deck")))) {
        var error = assertThrows(IllegalArgumentException.class, bad);
        assertEquals("Contribution IDs use lower-case dotted words: Bad", error.getMessage());
      }
      assertEquals(List.of(), context.outstandingRegistrations());
      // A refused tool keeps neither of its ids.
      context.tool(tool("fine", "draw"));
    });
  }

  @Test
  void aModuleHasOneToolbarGroup() {
    onEdt(context -> {
      var held = context.toolbar(toolbar("tools"));
      var error =
          assertThrows(IllegalArgumentException.class, () -> context.toolbar(toolbar("more")));
      assertEquals(TOOLBAR, error.getMessage());
      held.close();
      context.toolbar(toolbar("more"));
    });
  }

  @Test
  void aShortcutTheJdkCannotReadOrTwoActionsShareIsRefused() {
    onEdt(context -> {
      var bad =
          assertThrows(
              IllegalStateException.class, () -> context.action(action("solve", "ctrl nothing")));
      assertEquals("bad keystroke ctrl nothing for solve", bad.getMessage());
      var held = context.action(action("solve", "primary shift S"));
      assertClash(context, "meta shift S", "macOS");
      assertClash(context, "ctrl shift S", "non-macOS");
      assertClash(context, "shift primary S", "macOS");
      // Neither a refused action nor a different key keeps anything from another.
      context.action(action("check", "primary alt S"));
      held.close();
      context.action(action("again", "meta shift S"));
      context.action(action("other", "ctrl shift S"));
    });
  }

  private static void assertClash(FakeStudioContext context, String shortcut, String system) {
    var error =
        assertThrows(IllegalStateException.class, () -> context.action(action("check", shortcut)));
    assertEquals(
        "duplicate " + system + " keystroke for check and solve", error.getMessage(), shortcut);
  }

  @Test
  void aSourceThatCannotBeSubscribedIsNotKept() {
    onEdt(context -> {
      var broken = new AssertionError("no feed");
      var source =
          new ProfileSource() {
            @Override
            public List<Line> lines() {
              return List.of();
            }

            @Override
            public Registration listen(Runnable changed) {
              throw broken;
            }
          };
      assertSame(
          broken, assertThrows(AssertionError.class, () -> context.profile("section", source)));
      assertEquals(List.of(), context.profileIds());
      assertEquals(List.of(), context.outstandingRegistrations());
      context.profile("section", line("Deck"));
    });
  }
}
