package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.BoxField;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class ExtensionControlsTest {
  private static final Controls.Coordinate MIN = new Controls.Coordinate(4, -64, 4);
  private static final Controls.Coordinate MAX = new Controls.Coordinate(10, -56, 10);
  private static final Controls.Reference HILL =
      new Controls.Reference("hill", "landform", "", false);

  @Test
  void validatesBothCornersBeforeChangingAcceptedValuesOrDrafts() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var controls = controls();
      var box = controls.box("Area", MIN, MAX);
      var axis = ((BoxField) box.component()).minimum().axis(0);
      axis.input().setText("3 + 2");
      axis.setInvalidMessage("Review this corner.");
      for (var inverted :
          List.of(
              new Controls.Coordinate(3, -56, 10),
              new Controls.Coordinate(10, -65, 10),
              new Controls.Coordinate(10, -56, 3))) {
        assertThrows(IllegalArgumentException.class, () -> controls.box("Area", MIN, inverted));
        assertThrows(IllegalArgumentException.class, () -> box.setValues(MIN, inverted));
      }
      assertThrows(NullPointerException.class, () -> controls.box("Area", null, MAX));
      assertThrows(NullPointerException.class, () -> controls.box("Area", MIN, null));
      assertThrows(NullPointerException.class, () -> box.setValues(null, MAX));
      assertThrows(NullPointerException.class, () -> box.setValues(MAX, null));
      assertBox(box, MIN, MAX, "7 × 9 × 7");
      assertEquals("3 + 2", axis.input().getText());
      assertEquals("Review this corner.", axis.invalidMessage());
      box.setValues(
          new Controls.Coordinate(Long.MIN_VALUE, 0, 0),
          new Controls.Coordinate(Long.MAX_VALUE, 0, 0));
      assertEquals("18446744073709551616 × 1 × 1", box.sizeText());
    });
  }

  @Test
  void ignoredAndDelayedProposalsUseTheLastAcceptedCorners() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var box = controls().box("Area", MIN, MAX);
      var kit = (BoxField) box.component();
      var submissions = new ArrayList<List<Controls.Coordinate>>();
      box.onCommit((low, high) -> submissions.add(List.of(low, high)));
      submit(kit.minimum().axis(0), "5");
      var otherAxis = kit.minimum().axis(2);
      otherAxis.input().setText("6");
      assertBox(box, MIN, MAX, "7 × 9 × 7");
      var raised = new Controls.Coordinate(10, -55, 10);
      box.onCommit((low, high) -> {
        assertBox(box, MIN, MAX, "7 × 9 × 7");
        submissions.add(List.of(low, high));
        box.setPending(true);
      });
      submit(kit.maximum().axis(1), "-55");
      assertEquals(
          List.of(List.of(new Controls.Coordinate(5, -64, 4), MAX), List.of(MIN, raised)),
          submissions);
      assertEquals("5", kit.minimum().axis(0).input().getText());
      assertEquals("-55", kit.maximum().axis(1).input().getText());
      otherAxis.input().postActionEvent();
      assertEquals(2, submissions.size());
      assertEquals("6", otherAxis.input().getText());
      assertBox(box, MIN, MAX, "7 × 9 × 7");
      box.setValues(MIN, raised);
      box.setPending(false);
      assertBox(box, MIN, raised, "7 × 10 × 7");
      assertEquals("4", kit.minimum().axis(0).input().getText());
    });
  }

  @Test
  void crossedCornersAndOwnerRefusalLeaveTheDraftAvailableForCorrection() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var box = controls().box("Area", MIN, MAX);
      var axis = ((BoxField) box.component()).maximum().axis(1);
      var proposal = new AtomicReference<Controls.Coordinate>();
      box.onCommit((low, high) -> {
        proposal.set(high);
        box.setInvalidMessage("The area overlaps another area.");
      });
      submit(axis, "-65");
      assertNull(proposal.get());
      assertTrue(axis.invalidMessage().contains("Max Y"));
      assertEquals("-65", axis.input().getText());
      submit(axis, "-58");
      assertEquals(new Controls.Coordinate(10, -58, 10), proposal.get());
      assertBox(box, MIN, MAX, "7 × 9 × 7");
      assertEquals("-58", axis.input().getText());

      box.onCommit((low, high) -> {
        box.setValues(low, high);
        assertBox(box, MIN, high, "7 × 8 × 7");
      });
      submit(axis, "-57");
      assertBox(box, MIN, new Controls.Coordinate(10, -57, 10), "7 × 8 × 7");
      assertNull(axis.invalidMessage());
    });
  }

  @ParameterizedTest
  @EnumSource(PickInterruption.class)
  void cancelledViewRequestsCannotAffectALaterSession(PickInterruption interruption)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var requests = new ArrayList<Controls.PickRequest>();
      var controls =
          controls(request -> {
            requests.add(request);
            return () -> {
              requests.remove(request);
              request.cancelled().run();
            };
          });
      var field = controls.referenceList("Landforms to fit");
      var states = new ArrayList<Boolean>();
      var commits = new ArrayList<List<Controls.Reference>>();
      field.onPick(states::add);
      field.onCommit(commits::add);
      field.setPicking(true);
      var stale = requests.getFirst();
      field.setPicking(true);
      assertEquals(List.of(stale), requests);
      interruption.apply(field, true);
      assertFalse(field.pickBanner().isVisible());
      assertTrue(requests.isEmpty());
      assertFalse(stale.accepts().test(HILL));
      field.acceptPicked(HILL);
      field.setPicking(true);
      assertTrue(requests.isEmpty());

      interruption.apply(field, false);
      field.setPicking(true);
      var current = requests.getFirst();
      stale.picked().accept(HILL);
      stale.cancelled().run();
      assertTrue(commits.isEmpty());
      assertTrue(field.pickBanner().isVisible());
      assertTrue(current.accepts().test(HILL));
      current.picked().accept(HILL);
      assertEquals(List.of(List.of(HILL)), commits);
      assertEquals(List.of(true, false, true, false), states);
      assertTrue(requests.isEmpty());
    });
  }

  private enum PickInterruption {
    PENDING,
    DISABLED,
    VIEW_UNAVAILABLE;

    void apply(Controls.ReferenceList field, boolean blocked) {
      String reason = blocked ? "Picking is unavailable." : null;
      switch (this) {
        case PENDING -> field.setPending(blocked);
        case DISABLED -> field.setDisabledReason(reason);
        case VIEW_UNAVAILABLE -> field.setPickDisabledReason(reason);
      }
    }
  }

  @Test
  void aPickCompletedDuringRegistrationEndsAfterItsCommit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var events = new ArrayList<String>();
      var controls =
          controls(request -> {
            request.picked().accept(HILL);
            return () -> {
              events.add("Close");
              request.cancelled().run();
            };
          });
      var field = controls.referenceList("Landforms to fit");
      field.onPick(active -> events.add(active ? "Start" : "End"));
      field.onCommit(references -> {
        assertEquals(List.of(HILL), references);
        events.add("Commit");
        field.setPending(true);
      });
      field.setPicking(true);
      assertEquals(List.of("Start", "Commit", "End", "Close"), events);
      assertFalse(field.pickBanner().isVisible());
    });
  }

  private static ExtensionControls controls() {
    return controls(request -> () -> {});
  }

  private static ExtensionControls controls(Function<Controls.PickRequest, Registration> picker) {
    StudioTheme.install(Theme.DARK);
    return new ExtensionControls(() -> {}, () -> true, "example", picker);
  }

  private static void assertBox(
      Controls.BoxField field, Controls.Coordinate low, Controls.Coordinate high, String size) {
    assertEquals(low, field.minimum());
    assertEquals(high, field.maximum());
    assertEquals(size, field.sizeText());
  }

  private static void submit(NumberField axis, String text) {
    axis.input().setText(text);
    axis.input().postActionEvent();
  }
}
