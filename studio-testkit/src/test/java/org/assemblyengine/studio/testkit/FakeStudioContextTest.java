package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;

class FakeStudioContextTest {
  @Test
  void aFormatPublicationRetiresThePreviousHandleEvenForTheSameObject() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var format = new Format("stone");
      var older = context.kitFormat(format);
      var current = context.kitFormat(format);
      older.close();
      older.close();
      assertSame(format, context.kitFormat().orElseThrow());
      assertEquals(List.of("kit format"), context.outstandingRegistrations());

      var replacement = new Format("brick");
      var live = context.kitFormat(replacement);
      current.close();
      assertSame(replacement, context.kitFormat().orElseThrow());
      live.close();
      assertTrue(context.kitFormat().isEmpty());
      context.kitFormat(format);
      context.close();
      assertTrue(context.kitFormat().isEmpty());
      assertTrue(context.outstandingRegistrations().isEmpty());
      return null;
    });
  }

  @Test
  void closingOlderPictureHandlesLeavesTheLatestProviderInPlace() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var source = new Pictures("stone");
      var older = context.pictures(source);
      var current = context.pictures(source);
      older.close();
      assertTrue(context.pictures("opening", "stone"));
      assertEquals(List.of("pictures"), context.outstandingRegistrations());

      context.pictures(new Pictures("brick"));
      current.close();
      assertFalse(context.pictures("opening", "stone"));
      assertTrue(context.pictures("opening", "brick"));
      context.close();
      assertFalse(context.pictures("opening", "brick"));
      assertTrue(context.outstandingRegistrations().isEmpty());
      return null;
    });
  }

  private record Format(String extension) implements Contributions.KitFormat {
    @Override
    public Contributions.Kit read(String text) {
      throw new AssertionError("The fake only records the format");
    }

    @Override
    public String write(String original, Contributions.Kit kit) {
      throw new AssertionError("The fake only records the format");
    }
  }

  private record Pictures(String setting) implements Contributions.ElementPictures {
    @Override
    public boolean pictures(String kind, String member) {
      return setting.equals(member);
    }

    @Override
    public Optional<Contributions.Picture> picture(String element) {
      return Optional.empty();
    }
  }

  @Test
  void recordsAndReleasesEveryResourceKind() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var handles = new ArrayList<Registration>();
      handles.add(context.pane(new Contributions.Pane("pane", "Pane", "right", JPanel::new)));
      handles.add(context.toolbar(new Contributions.ToolbarGroup("toolbar", "Toolbar", List.of())));
      handles.add(
          context.inspector(new Contributions.InspectorSection("section", "Section", JPanel::new)));
      handles.add(
          context.action(
              new Contributions.Action(
                  "action",
                  "Action",
                  "Inspect the selection.",
                  Optional.of("inspect"),
                  Optional.empty(),
                  Optional::empty,
                  () -> {})));
      handles.add(
          context.tool(
              new Viewport.Tool(
                  "tool",
                  "Tool",
                  "Edit the selected shape.",
                  "area",
                  "worker",
                  "action",
                  java.util.Optional::empty,
                  true)));
      handles.add(
          context.shapeTool(
              new Contributions.ShapeTool(
                  "pad", "Pad", "Draw a pad.", "area", java.util.Set.of("earthwork"), "pads")));
      handles.add(context.overlay("overlay", () -> new Viewport.Overlay(List.of())));
      handles.add(context.selection().listen(ignored -> {}));
      handles.add(context.camera().listen(ignored -> {}));
      handles.add(context.findings().listen("earthwork", ignored -> {}));
      handles.add(context.siteFiles().listenDesignChanges(() -> {}));
      handles.add(context.tokens().listen(() -> {}));
      handles.add(context.background().submit(() -> "result", ignored -> {}, ignored -> {}));
      var job = context.jobs().start(new Jobs.Request("solver", Map.of()));
      handles.add(job);
      handles.add(job.follow(ignored -> {}));
      assertEquals(
          List.of("pad"), context.shapeTools().stream().map(Contributions.ShapeTool::id).toList());
      assertEquals(15, context.outstandingRegistrations().size());
      for (var handle : handles.reversed()) {
        handle.close();
        handle.close();
      }
      assertEquals(List.of(), context.shapeTools());
      assertEquals(List.of(), context.outstandingRegistrations());
      context.close();
      assertThrows(IllegalStateException.class, context::selection);
      return null;
    });
  }

  @Test
  void closingContextReleasesAllAndNotifiesThemesBeforeClose() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var events = new ArrayList<String>();
      context.tokens().listen(() -> events.add("theme"));
      context.useTheme("light");
      assertEquals(List.of("theme"), events);
      context.jobs().start(new Jobs.Request("job", Map.of())).follow(ignored -> {});
      context.close();
      context.close();
      assertEquals(List.of(), context.outstandingRegistrations());
      return null;
    });
  }

  @Test
  void fakeControlsCommitValuesAndCompleteViewPicks() {
    var context = new FakeStudioContext();
    Edt.call(() -> {
      var number = context.controls().number("Height", 4, "blocks");
      var commits = new ArrayList<Long>();
      number.onCommit(commits::add);
      var input = (javax.swing.JTextField) number.component();
      input.setText("7");
      input.postActionEvent();
      assertEquals(7L, number.value());
      assertEquals(List.of(7L), commits);
      number.setRange(0, 10);
      assertEquals("0 to 10", number.rangeText());

      var references = context.controls().referenceList("Landforms to fit");
      var expected = new Controls.Reference("hill", "landform", "landform in site.ae", false);
      references.setPickFilter(reference -> reference.kind().equals("landform"));
      references.setPickPrompt("Pick a landform.");
      references.setPicking(true);
      assertTrue(context.pendingPicks().getFirst().accepts().test(expected));
      assertTrue(context.pickElement(expected));
      assertEquals(List.of(expected), references.value());
      assertTrue(context.pendingPicks().isEmpty());
      context.close();
      assertThrows(IllegalStateException.class, context::controls);
      return null;
    });
  }

  @Test
  void backgroundRunsOffEdtAndReturnsOnEdt() {
    var context = new FakeStudioContext();
    var delivered = new AtomicBoolean();
    Edt.call(() -> {
      context
          .background()
          .submit(
              () -> {
                assertFalse(SwingUtilities.isEventDispatchThread());
                return "result";
              },
              result -> {
                assertTrue(SwingUtilities.isEventDispatchThread());
                assertEquals("result", result);
                delivered.set(true);
              },
              error -> {
                throw new AssertionError(error);
              });
      return null;
    });
    assertFalse(delivered.get());
    context.runBackgroundTasks();
    assertTrue(delivered.get());
    assertEquals(List.of(), context.outstandingRegistrations());
    Edt.call(() -> {
      context.close();
      return null;
    });
  }

  @Test
  void cancelledBackgroundDoesNotRunAndFailureStaysFailure() {
    var context = new FakeStudioContext();
    var failure = new IllegalArgumentException("work failed");
    var failures = new ArrayList<Throwable>();
    Edt.call(() -> {
      context
          .background()
          .submit(
              () -> {
                throw new AssertionError("cancelled work ran");
              },
              ignored -> {},
              failures::add)
          .close();
      context
          .background()
          .submit(
              () -> {
                throw failure;
              },
              ignored -> {
                throw new AssertionError("failure became success");
              },
              failures::add);
      return null;
    });
    context.runBackgroundTasks();
    assertEquals(List.of(failure), failures);
    assertEquals(List.of(), context.outstandingRegistrations());
    Edt.call(() -> {
      context.close();
      return null;
    });
  }

  @Test
  void boundedDesignReadsRefuseAnOversizedRecordedBufferInsteadOfUsingDisk() throws Exception {
    var context = new FakeStudioContext("dark", Map.of("site.ae", "x"));
    var files = Edt.call(context::siteFiles);
    Edt.call(() -> {
      context.setDesignBuffer("site.ae", "🚧");
      assertThrows(IllegalStateException.class, () -> files.readDesignText("site.ae", 2));
      assertThrows(IllegalStateException.class, () -> files.readDesignText("site.ae"));
      return null;
    });
    assertEquals("🚧", files.readDesignText("site.ae", 2));
    assertEquals("🚧", files.readDesignText("site.ae"));
    assertThrows(IOException.class, () -> files.readDesignText("site.ae", 1));
    assertThrows(IllegalArgumentException.class, () -> files.readDesignText("site.ae", -1));
    Edt.call(() -> {
      context.setDesignBuffer("site.ae", null);
      return null;
    });
    assertEquals("x", files.readDesignText("site.ae", 1));
    assertEquals("x", files.readDesignText("site.ae"));
  }

  @Test
  void recordsAvailabilityRefreshRequestsOnEdt() {
    var context = new FakeStudioContext();
    assertThrows(IllegalStateException.class, context::refreshActionAvailability);
    Edt.call(() -> {
      context.refreshActionAvailability();
      assertEquals(1, context.actionAvailabilityRefreshes());
      context.close();
      assertThrows(IllegalStateException.class, context::refreshActionAvailability);
      return null;
    });
  }
}
