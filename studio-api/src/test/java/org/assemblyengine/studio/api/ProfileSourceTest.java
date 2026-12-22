package org.assemblyengine.studio.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class ProfileSourceTest {
  private static final List<ProfileSource.Point> FLAT =
      List.of(new ProfileSource.Point(0, 4), new ProfileSource.Point(10, 4));

  @Test
  void aSourceWrittenBeforeBandsAndMarkersHasNone() {
    ProfileSource source =
        new ProfileSource() {
          @Override
          public List<Line> lines() {
            return List.of();
          }

          @Override
          public Registration listen(Runnable changed) {
            return () -> {};
          }
        };
    assertEquals(List.of(), source.bands());
    assertEquals(List.of(), source.markers());
    assertEquals(Optional.empty(), source.element());
    assertEquals(OptionalDouble.empty(), source.selectedAt());
    assertDoesNotThrow(() -> source.picked(new ProfileSource.Pick(3, Optional.empty())));
  }

  @Test
  void aBandCopiesItsRunsAndRejectsMalformedOnes() {
    var upper = new ArrayList<>(FLAT);
    var band = new ProfileSource.Band("Ground", upper, FLAT, "earth-fill");
    upper.clear();
    assertEquals(FLAT, band.upper());
    assertThrows(UnsupportedOperationException.class, band.lower()::clear);

    var one = List.of(new ProfileSource.Point(0, 4));
    var backwards = List.of(new ProfileSource.Point(4, 4), new ProfileSource.Point(3, 4));
    assertThrows(IllegalArgumentException.class, () -> band(" ", FLAT, FLAT));
    assertThrows(IllegalArgumentException.class, () -> band(null, FLAT, FLAT));
    assertThrows(IllegalArgumentException.class, () -> band("Short", one, FLAT));
    assertThrows(IllegalArgumentException.class, () -> band("Short", FLAT, one));
    assertThrows(IllegalArgumentException.class, () -> band("Back", backwards, FLAT));
    assertThrows(IllegalArgumentException.class, () -> band("Back", FLAT, backwards));
    assertThrows(
        NullPointerException.class, () -> band("Hole", Arrays.asList(FLAT.getFirst(), null), FLAT));
    assertThrows(
        NullPointerException.class, () -> new ProfileSource.Band("Ground", FLAT, FLAT, null));
  }

  @Test
  void aMarkerRejectsWhatTheChartCannotDraw() {
    assertEquals(Optional.empty(), marker("p1", 4, 2, 8, "P1").cells());
    // A mark with no height, such as a point on the deck, is still a mark.
    assertDoesNotThrow(() -> marker("p1", 0, 3, 3, "P1"));
    assertThrows(IllegalArgumentException.class, () -> marker(" ", 4, 2, 8, "P1"));
    assertThrows(IllegalArgumentException.class, () -> marker("p1", 4, 2, 8, " "));
    assertThrows(IllegalArgumentException.class, () -> marker("p1", 4, 2, 8, "P1\nP2"));
    assertThrows(IllegalArgumentException.class, () -> marker("p1", -1, 2, 8, "P1"));
    assertThrows(IllegalArgumentException.class, () -> marker("p1", Double.NaN, 2, 8, "P1"));
    assertThrows(IllegalArgumentException.class, () -> marker("p1", 4, 8, 2, "P1"));
    assertThrows(
        IllegalArgumentException.class, () -> marker("p1", 4, Double.NEGATIVE_INFINITY, 8, "P1"));
    assertThrows(
        IllegalArgumentException.class, () -> marker("p1", 4, 2, Double.POSITIVE_INFINITY, "P1"));
    assertThrows(NullPointerException.class, () -> marker(null, 4, 2, 8, "P1"));
    assertThrows(
        NullPointerException.class, () -> new ProfileSource.Marker("p1", 4, 2, 8, "P1", null));
  }

  @Test
  void aMarkersCellsHaveTheirLowestCornerFirst() {
    var low = new Jobs.Cell(1, 2, 3);
    var high = new Jobs.Cell(4, 5, 6);
    assertDoesNotThrow(() -> marked(new Jobs.Box(low, high)));
    assertDoesNotThrow(() -> marked(new Jobs.Box(low, low)));
    for (var box :
        List.of(
            new Jobs.Box(new Jobs.Cell(5, 2, 3), high),
            new Jobs.Box(new Jobs.Cell(1, 6, 3), high),
            new Jobs.Box(new Jobs.Cell(1, 2, 7), high))) {
      assertThrows(IllegalArgumentException.class, () -> marked(box));
    }
    assertThrows(NullPointerException.class, () -> marked(new Jobs.Box(null, high)));
    assertThrows(NullPointerException.class, () -> marked(new Jobs.Box(low, null)));
  }

  private static ProfileSource.Band band(
      String label, List<ProfileSource.Point> upper, List<ProfileSource.Point> lower) {
    return new ProfileSource.Band(label, upper, lower, "");
  }

  private static ProfileSource.Marker marker(
      String id, double distance, double low, double high, String label) {
    return new ProfileSource.Marker(
        id, distance, low, high, label, ProfileSource.MarkerState.NORMAL);
  }

  private static ProfileSource.Marker marked(Jobs.Box box) {
    return new ProfileSource.Marker(
        "p1", 4, 2, 8, "P1", ProfileSource.MarkerState.NORMAL, Optional.of(box));
  }
}
