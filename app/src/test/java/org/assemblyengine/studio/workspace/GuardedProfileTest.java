package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.junit.jupiter.api.Test;

/// A module's profile source that fails or supplies what the chart cannot draw.
class GuardedProfileTest {
  private static final List<ProfileSource.Point> RUN =
      List.of(new ProfileSource.Point(0, 1), new ProfileSource.Point(9, 1));

  @Test
  void whatFailsIsLeftEmptyAndReportedAndTheRestIsDrawn() throws Exception {
    var reports = new ArrayList<String>();
    var listening =
        ExtensionCalls.listen("guarded.profile", notice -> reports.add(notice.details()));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var guarded =
            new GuardedProfile("guarded.profile", "cut", new Broken(), Function.identity());
        assertEquals(1, guarded.lines().size(), "the sound part still draws");
        assertEquals(List.of(), guarded.bands());
        assertEquals(List.of(), guarded.markers());
        assertEquals(Optional.empty(), guarded.element());
        assertEquals(OptionalDouble.empty(), guarded.selectedAt());
        assertDoesNotThrow(() -> guarded.picked(new ProfileSource.Pick(1, Optional.empty())));
      });
    } finally {
      listening.close();
    }
    assertEquals(5, reports.size(), reports.toString());
    assertTrue(reports.get(0).contains("no-such-token"), reports.get(0));
    assertTrue(reports.get(1).contains("have the id p1"), reports.get(1));
    assertTrue(reports.get(3).contains("finite and not negative"), reports.get(3));
    assertTrue(reports.get(4).startsWith("action profile cut"), reports.get(4));
  }

  @Test
  void aLineOfAnUnknownColorIsReportedAndTheBandsAreStillDrawn() throws Exception {
    var reports = new ArrayList<String>();
    var listening = ExtensionCalls.listen("guarded.color", notice -> reports.add(notice.details()));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var guarded =
            new GuardedProfile("guarded.color", "cut", new MiscoloredLine(), Function.identity());
        assertEquals(List.of(), guarded.lines());
        assertEquals(1, guarded.bands().size());
      });
    } finally {
      listening.close();
    }
    assertEquals(1, reports.size(), reports.toString());
    assertTrue(reports.getFirst().contains("no-such-token"), reports.getFirst());
  }

  private static final class MiscoloredLine implements ProfileSource {
    @Override
    public List<Line> lines() {
      return List.of(new Line("Ground", RUN), new Line("Deck", RUN, "no-such-token"));
    }

    @Override
    public List<Band> bands() {
      return List.of(new Band("Ground", RUN, RUN, "earth-fill"));
    }

    @Override
    public Registration listen(Runnable changed) {
      return () -> {};
    }
  }

  private static final class Broken implements ProfileSource {
    @Override
    public List<Line> lines() {
      return List.of(new Line("Ground", RUN));
    }

    @Override
    public List<Band> bands() {
      return List.of(new Band("Ground", RUN, RUN, "no-such-token"));
    }

    @Override
    public List<Marker> markers() {
      var marker = new Marker("p1", 1, 0, 1, "P1", MarkerState.NORMAL);
      return List.of(marker, marker);
    }

    @Override
    public Optional<String> element() {
      return null;
    }

    @Override
    public OptionalDouble selectedAt() {
      return OptionalDouble.of(Double.NaN);
    }

    @Override
    public void picked(Pick pick) {
      throw new IllegalStateException("The module refused");
    }

    @Override
    public Registration listen(Runnable changed) {
      return () -> {};
    }
  }
}
