package org.assemblyengine.studio.shapes;

import static org.assemblyengine.studio.shapes.AddressFixtures.areas;
import static org.assemblyengine.studio.shapes.AddressFixtures.height;
import static org.assemblyengine.studio.shapes.AddressFixtures.reply;
import static org.assemblyengine.studio.shapes.AddressFixtures.span;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;

/// Review says what changed by element and address, in the names the Inspector uses.
class AddressChangesTest {
  @Test
  void aBoxThatKeptItsSizeMoved() {
    var changes =
        AddressChanges.compare(
            Map.of("grade", reply("grade", areas(span(4, 10)))),
            Map.of("grade", reply("grade", areas(span(5, 11)))),
            name -> true);
    assertEquals(1, changes.size());
    var change = changes.getFirst();
    assertEquals("Area 1 moved 1 block east (min 4 → 5, max 10 → 11)", change.sentence());
    assertEquals("grade", change.element());
    assertEquals(new ElementShapes.ShapeId("areas", 0, "box"), change.part());
    assertEquals(Optional.of(span(4, 10)), change.before());
    assertEquals(Optional.of(span(5, 11)), change.after());
  }

  @Test
  void aBoxThatChangedSizeWasResizedAndOneThatMovedTwoWaysSaysBoth() {
    var resized =
        AddressChanges.compare(
            Map.of("grade", reply("grade", areas(span(4, 10)))),
            Map.of("grade", reply("grade", areas(span(3, 10)))),
            name -> true);
    assertEquals("Area 1 resized (min 4 → 3)", resized.getFirst().sentence());
    var both =
        AddressChanges.compare(
            Map.of("grade", reply("grade", areas(span(4, 10)))),
            Map.of(
                "grade",
                reply(
                    "grade",
                    areas(new Span(new Point(2, -60, 4), new Point(8, -52, 10))),
                    height(1))),
            name -> true);
    assertEquals(
        "Area 1 moved 2 blocks west and 4 blocks up"
            + " (min 4, -64, 4 → 2, -60, 4, max 10, -56, 10 → 8, -52, 10)",
        both.getFirst().sentence());
  }

  @Test
  void aScalarSaysWhatItWasAndIs() {
    var changes =
        AddressChanges.compare(
            Map.of("berm", reply("berm", height(1))),
            Map.of("berm", reply("berm", height(2))),
            name -> true);
    assertEquals(List.of("berm: Height 1 → 2"), changes.stream().map(c -> c.sentence()).toList());
    assertEquals("Height", changes.getFirst().address());
    assertEquals(new ElementShapes.ShapeId("height", -1, null), changes.getFirst().part());
  }

  @Test
  void rowsAndElementsThatAppearOrGoSaySo() {
    var changes =
        AddressChanges.compare(
            Map.of(
                "grade", reply("grade", areas(span(4, 10), span(12, 14))),
                "gone", reply("gone", height(1))),
            Map.of(
                "grade", reply("grade", areas(span(4, 10))),
                "new", reply("new", height(1))),
            name -> true);
    assertEquals(
        List.of("gone removed", "Area 2 removed", "new added"),
        changes.stream().map(c -> c.sentence()).toList());
  }

  @Test
  void nothingChangedIsNoChange() {
    assertTrue(
        AddressChanges.compare(
                Map.of("grade", reply("grade", areas(span(4, 10)), height(1))),
                Map.of("grade", reply("grade", areas(span(4, 10)), height(1))),
                name -> true)
            .isEmpty());
  }
}
