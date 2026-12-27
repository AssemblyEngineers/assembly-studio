package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.NotDirectoryException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.event.MouseInputListener;
import javax.swing.plaf.basic.BasicComboPopup;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;

class FakeStudioContextTest {
  @Test
  void aCommandAModuleAsksForIsRecordedWithTheReasonTheTestSets() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      context.runHostAction("kit.new");
      context.runHostAction("kit.add-role");
      assertEquals(List.of("kit.new", "kit.add-role"), context.hostActionRuns());

      assertTrue(context.hostActionUnavailableReason("kit.add-role").isEmpty());
      context.hostActionReason("kit.add-role", "Open a kit first.");
      assertEquals(
          "Open a kit first.", context.hostActionUnavailableReason("kit.add-role").orElseThrow());
      context.hostActionReason("kit.add-role", null);
      assertTrue(context.hostActionUnavailableReason("kit.add-role").isEmpty());
      context.close();
      return null;
    });
  }

  @Test
  void aCommandOnANamedKitIsRecordedWithTheKitAndTheReasonTheTestSetsForIt() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      context.runHostAction("kit.open", "kits/stone.aekit");
      context.runHostAction("kit.new-section", "library:kits/plain.aekit");
      context.runHostAction("kit.open");
      assertEquals(
          List.of(
              new FakeStudioContext.KitAction("kit.open", "kits/stone.aekit"),
              new FakeStudioContext.KitAction("kit.new-section", "library:kits/plain.aekit")),
          context.kitActionRuns());
      assertEquals(List.of("kit.open"), context.hostActionRuns());

      context.kitActionReason("kit.new-section", "library:kits/plain.aekit", "It is locked.");
      assertEquals(
          "It is locked.",
          context
              .hostActionUnavailableReason("kit.new-section", "library:kits/plain.aekit")
              .orElseThrow());
      assertTrue(
          context.hostActionUnavailableReason("kit.new-section", "kits/stone.aekit").isEmpty());
      context.kitActionReason("kit.new-section", "library:kits/plain.aekit", null);
      assertTrue(
          context
              .hostActionUnavailableReason("kit.new-section", "library:kits/plain.aekit")
              .isEmpty());
      assertThrows(
          IllegalArgumentException.class,
          () -> context.runHostAction("kit.new", "kits/stone.aekit"));
      assertThrows(
          IllegalArgumentException.class,
          () -> context.hostActionUnavailableReason("kit.add-role", "kits/stone.aekit"));
      context.close();
      return null;
    });
  }

  @Test
  void theDataFileOfTheOneSelectedElementIsGivenAndItsListenersHearItChange() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var selection = context.selection();
      var heard = new ArrayList<Optional<String>>();
      selection.listen(value -> heard.add(selection.dataFile("north", "kit")));
      context.setDataFile("north", "kit", "kits/stone.aekit");
      assertEquals(List.of(), heard, "an element that isn't selected changes nothing");
      assertEquals(Optional.empty(), selection.dataFile("north", "kit"));

      var north = new Workspace.Element("north", Optional.of("site.ae"));
      context.select(new Workspace.Selected(List.of(north)));
      context.setDataFile("north", "kit", "kits/brick.aekit");
      context.setDataFile("north", "kit", "kits/brick.aekit");
      context.setDataFile("north", "kit", null);
      assertEquals(
          List.of(
              Optional.of("kits/stone.aekit"), Optional.of("kits/brick.aekit"), Optional.empty()),
          heard);

      context.setDataFile("north", "kit", "kits/brick.aekit");
      var south = new Workspace.Element("south", Optional.of("site.ae"));
      context.select(new Workspace.Selected(List.of(north, south)));
      assertEquals(Optional.empty(), selection.dataFile("north", "kit"));
      context.close();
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
  void seeThroughRequestsAreRecordedWhileTheyAreOpen() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var first = context.camera().seeThrough("tunnel");
      context.camera().seeThrough("tunnel");
      context.camera().seeThrough("adit");
      assertEquals(List.of("tunnel", "tunnel", "adit"), context.seeThroughRequests());
      first.close();
      first.close();
      assertEquals(List.of("tunnel", "adit"), context.seeThroughRequests());
      assertEquals(2, context.outstandingRegistrations().size());
      context.close();
      return null;
    });
  }

  @Test
  void aNameWithNoTokenFailsAsTheContractSays() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var tokens = context.tokens();
      var error = assertThrows(IllegalArgumentException.class, () -> tokens.color("nope"));
      assertEquals("no color token nope", error.getMessage());
      assertThrows(NullPointerException.class, () -> tokens.type("nope"));
      assertThrows(NullPointerException.class, () -> tokens.size("nope"));
      context.close();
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
      number.onCommit(value -> {
        assertEquals(4L, number.value());
        commits.add(value);
        number.setValue(value);
      });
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
  void compositeNumericFieldsKeepAcceptedValuesUntilPublished() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var controls = context.controls();
        var low = new Controls.Coordinate(4, -64, 4);
        var high = new Controls.Coordinate(10, -56, 10);
        var box = controls.box("Area", low, high);
        var corner = (JPanel) box.component().getComponent(1);
        var axis = (JTextField) corner.getComponent(1);
        var proposed = new ArrayList<Controls.Coordinate>();
        box.onCommit((min, max) -> proposed.add(max));
        submit(axis, "-65");
        assertTrue(proposed.isEmpty());
        submit(axis, "-57");
        var next = new Controls.Coordinate(10, -57, 10);
        assertEquals(List.of(next), proposed);
        assertEquals(high, box.maximum());
        assertEquals("7 × 9 × 7", box.sizeText());
        assertThrows(IllegalArgumentException.class, () -> box.setValues(high, low));
        assertThrows(NullPointerException.class, () -> box.setValues(high, null));
        assertEquals("-57", axis.getText());
        assertEquals(low, box.minimum());
        box.setValues(
            new Controls.Coordinate(0, Long.MIN_VALUE, 0),
            new Controls.Coordinate(0, Long.MAX_VALUE, 0));
        assertEquals("1 × 18446744073709551616 × 1", box.sizeText());
        assertCoordinateDraft(controls.coordinate("Origin", 4, 0, 7));
      }
      return null;
    });
  }

  private static void assertCoordinateDraft(Controls.CoordinateField coordinate) {
    var proposed = new ArrayList<Long>();
    coordinate.onCommit((index, value) -> {
      assertEquals(0, index);
      proposed.add(value);
    });
    var x = (JTextField) coordinate.axis(0).component();
    x.setText("6");
    coordinate.setPending(true);
    x.postActionEvent();
    coordinate.setDisabledReason("Editing is unavailable.");
    coordinate.setPending(false);
    x.postActionEvent();
    assertTrue(proposed.isEmpty());
    assertEquals("6", x.getText());
    coordinate.setDisabledReason(null);
    x.postActionEvent();
    assertEquals(List.of(6L), proposed);
    assertEquals(new Controls.Coordinate(4, 0, 7), coordinate.value());
    coordinate.axis(0).setValue(6);
    assertEquals(new Controls.Coordinate(6, 0, 7), coordinate.value());
  }

  @Test
  void stalePickCallbacksCannotCompleteOrCancelTheNextPick() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var refs = context.controls().referenceList("Landforms to fit");
        var hill = new Controls.Reference("hill", "landform", "", false);
        var events = new ArrayList<Boolean>();
        refs.onPick(events::add);
        refs.setPicking(true);
        var old = context.pendingPicks().getFirst();
        refs.setPickDisabledReason("The view is unavailable.");
        assertFalse(refs.pickBanner().isVisible());
        assertTrue(context.pendingPicks().isEmpty());
        assertFalse(old.accepts().test(hill));
        refs.acceptPicked(hill);
        assertTrue(refs.value().isEmpty());
        refs.setPicking(true);
        assertTrue(context.pendingPicks().isEmpty());
        refs.setPickDisabledReason(null);
        refs.setPicking(true);
        old.picked().accept(hill);
        old.cancelled().run();
        assertTrue(refs.value().isEmpty());
        assertTrue(refs.pickBanner().isVisible());
        assertTrue(context.pickElement(hill));
        assertEquals(List.of(hill), refs.value());
        assertEquals(List.of(true, false, true, false), events);
      }
      return null;
    });
  }

  @Test
  void aSecondReferenceListReplacesTheActiveViewportPick() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var first = context.controls().referenceList("Existing landforms");
        var second = context.controls().referenceList("Proposed landforms");
        var hill = new Controls.Reference("hill", "landform", "", false);
        var path = new Controls.Reference("path", "path", "", false);
        var firstStates = new ArrayList<Boolean>();
        var secondStates = new ArrayList<Boolean>();
        first.onPick(firstStates::add);
        second.onPick(secondStates::add);
        second.onCommit(references -> {
          assertTrue(context.pendingPicks().isEmpty());
          assertTrue(context.outstandingRegistrations().isEmpty());
        });

        first.setPicking(true);
        second.setPicking(true);
        assertTrue(context.pickElement(hill));
        assertTrue(first.value().isEmpty());
        assertEquals(List.of(hill), second.value());
        assertEquals(List.of(true, false), firstStates);
        assertEquals(List.of(true, false), secondStates);

        first.setPicking(true);
        second.setPickFilter(hill::equals);
        second.setPicking(true);
        var pending = context.pendingPicks();
        assertEquals(1, pending.size());
        assertEquals(List.of("view pick"), context.outstandingRegistrations());
        assertFalse(context.pickElement(path));
        assertEquals(pending, context.pendingPicks());
        assertFalse(first.pickBanner().isVisible());
        assertTrue(second.pickBanner().isVisible());

        second.setPicking(false);
        second.setPicking(false);
        assertFalse(second.pickBanner().isVisible());
        assertEquals(List.of(true, false, true, false), secondStates);
        assertTrue(context.pendingPicks().isEmpty());
        assertTrue(context.outstandingRegistrations().isEmpty());
      }
      return null;
    });
  }

  @Test
  void cancellationCanStartANewerPickBeforeTheReplacementReturns() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var first = context.controls().referenceList("Existing landforms");
        var second = context.controls().referenceList("Proposed landforms");
        var hill = new Controls.Reference("hill", "landform", "", false);
        var firstStates = new ArrayList<Boolean>();
        var secondStates = new ArrayList<Boolean>();
        first.onPick(active -> {
          firstStates.add(active);
          if (!active && firstStates.size() == 2) {
            assertTrue(context.pendingPicks().isEmpty());
            assertTrue(context.outstandingRegistrations().isEmpty());
            first.setPicking(true);
          }
        });
        second.onPick(secondStates::add);
        first.setPicking(true);
        var original = context.pendingPicks().getFirst();

        second.setPicking(true);
        assertEquals(List.of(true, false, true), firstStates);
        assertEquals(List.of(true, false), secondStates);
        assertTrue(first.pickBanner().isVisible());
        assertFalse(second.pickBanner().isVisible());
        assertEquals(1, context.pendingPicks().size());
        assertEquals(List.of("view pick"), context.outstandingRegistrations());
        assertFalse(original.accepts().test(hill));
        assertTrue(context.pickElement(hill));
        assertEquals(List.of(hill), first.value());
        assertTrue(second.value().isEmpty());

        second.setPicking(true);
        context.cancelPicks();
        assertEquals(List.of(true, false, true, false), secondStates);
        assertTrue(context.pendingPicks().isEmpty());
        assertTrue(context.outstandingRegistrations().isEmpty());
      }
      return null;
    });
  }

  @Test
  void pendingMenusDisabledSegmentsAndHiddenResetsRejectTheirActions() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var controls = context.controls();
        var options =
            List.of(
                new Controls.Option<>("none", "None", "Leave it bare."),
                new Controls.Option<>("grass", "Grass", "Plant grass."));
        var menu = controls.menu("Planting", options, "none");
        var segment = controls.segmented("Planting", options, "none");
        var choices = new ArrayList<String>();
        menu.onCommit(choices::add);
        segment.onCommit(choices::add);
        var combo = (JComboBox<?>) menu.component().getComponent(0);
        menu.setPending(true);
        combo.setSelectedIndex(1);
        menu.setDisabledReason("Editing is unavailable.");
        menu.setPending(false);
        combo.setSelectedIndex(1);
        assertEquals("none", menu.value());
        menu.setMixed(true);
        assertNull(menu.value());
        menu.setMixed(false);
        assertEquals("none", menu.value());
        assertTrue(choices.isEmpty());
        menu.setDisabledReason(null);
        combo.setSelectedIndex(1);
        segment.setDisabledReason("Editing is unavailable.");
        var second = (JToggleButton) segment.component().getComponent(1);
        second.getActionListeners()[0].actionPerformed(new ActionEvent(second, 0, ""));
        assertEquals("none", segment.value());
        assertEquals(List.of("grass"), choices);
        assertReset(controls);
      }
      return null;
    });
  }

  @Test
  void aClosedMenuPopupCannotDeliverAnOldMouseRelease() {
    Edt.call(() -> {
      try (var context = new FakeStudioContext()) {
        var menu =
            context
                .controls()
                .menu(
                    "Planting",
                    List.of(
                        new Controls.Option<>("none", "None", "Leave it bare."),
                        new Controls.Option<>("grass", "Grass", "Plant grass.")),
                    "none");
        var commits = new ArrayList<String>();
        menu.onCommit(commits::add);
        var combo = (JComboBox<?>) menu.component().getComponent(0);
        var popup =
            assertInstanceOf(BasicComboPopup.class, combo.getUI().getAccessibleChild(combo, 0));
        popup.setInvoker(combo);
        popup.setVisible(true);
        var list = popup.getList();
        list.setSelectedIndex(1);
        pressPopupChoice(list);
        menu.setPending(true);
        assertFalse(popup.isVisible());
        menu.setPending(false);
        var release =
            new MouseEvent(
                list, MouseEvent.MOUSE_RELEASED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON1);
        for (var listener : list.getMouseListeners()) listener.mouseReleased(release);
        popup.setVisible(true);
        try {
          for (var listener : list.getMouseListeners()) listener.mouseReleased(release);
          assertTrue(popup.isVisible());
          assertEquals("none", menu.value());
          assertTrue(commits.isEmpty());

          pressPopupChoice(list);
          for (var listener : list.getMouseListeners()) listener.mouseReleased(release);
          assertEquals(List.of("grass"), commits);
          assertFalse(popup.isVisible());
        } finally {
          popup.setVisible(false);
        }
      }
      return null;
    });
  }

  private static void pressPopupChoice(JList<?> list) {
    var press =
        new MouseEvent(
            list,
            MouseEvent.MOUSE_PRESSED,
            0,
            MouseEvent.BUTTON1_DOWN_MASK,
            0,
            0,
            1,
            false,
            MouseEvent.BUTTON1);
    // Selection is already set. Only the popup's callback is needed without a screen toolkit.
    for (var listener : list.getMouseListeners()) {
      if (!(listener instanceof MouseInputListener)) listener.mousePressed(press);
    }
  }

  private static void assertReset(Controls controls) {
    var resets = new AtomicInteger();
    var source = controls.valueSource(new JPanel(), Controls.Source.SITE, resets::incrementAndGet);
    var reset = (JButton) source.component().getComponent(2);
    reset.getActionListeners()[0].actionPerformed(new ActionEvent(reset, 0, ""));
    source.setSource(Controls.Source.HERE);
    source.setResetEnabled(false);
    reset.getActionListeners()[0].actionPerformed(new ActionEvent(reset, 0, ""));
    assertEquals(0, resets.get());
    source.setResetEnabled(true);
    reset.doClick(0);
    assertEquals(1, resets.get());
  }

  private static void submit(JTextField input, String text) {
    input.setText(text);
    input.postActionEvent();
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

  @Test
  void askingToSolveEverythingOutOfDateIsCountedAndHoldsNothingOpen() throws Exception {
    var context = new FakeStudioContext();
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, context.outOfDateSolves());
      context.jobs().solveOutOfDate();
      context.jobs().solveOutOfDate();
      assertEquals(2, context.outOfDateSolves());
      assertEquals(List.of(), context.outstandingRegistrations());
      context.close();
      assertThrows(IllegalStateException.class, context::jobs);
    });
  }

  @Test
  void listingAFileFailsAsInStudio() throws Exception {
    var context =
        new FakeStudioContext("dark", Map.of("ae.lock", "", "roads/a.ae", "", "site.ae", ""));
    context.setBinaryFile("data/road.solved", new byte[1]);
    var files = Edt.call(context::siteFiles);

    assertEquals(List.of("ae.lock", "roads/a.ae", "site.ae"), files.list("."));
    assertEquals(files.list("."), files.list(""));
    assertEquals(List.of("roads/a.ae"), files.list("roads"));
    assertThrows(NotDirectoryException.class, () -> files.list("ae.lock"));
    assertThrows(NotDirectoryException.class, () -> files.list("data/road.solved"));
    Edt.call(() -> {
      context.close();
      return null;
    });
  }
}
