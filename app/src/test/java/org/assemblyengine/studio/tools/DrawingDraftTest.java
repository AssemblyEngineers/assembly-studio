package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.ToolClient;
import org.junit.jupiter.api.Test;

/// Box geometry needs no engine connection or event thread.
class DrawingDraftTest {
  private final DrawingDraft draft =
      new DrawingDraft(() -> new DrawingDraft.Kind(new ToolClient.Box(), null, false));

  @Test
  void aTwoClickBoxGetsABandAroundTheGroundAndBackRestoresTheFirstCorner() {
    var first = new Point(1, 10, 1);
    draft.append(first);
    var top = draft.band(new Point(5, 12, 5));
    assertEquals(new Point(5, 20, 5), top);
    assertEquals(new Point(1, 6, 1), draft.points().getFirst());
    draft.append(top);
    assertTrue(draft.heightStep());

    assertInstanceOf(DrawingDraft.DraftChange.Placed.class, draft.removeLast());
    assertEquals(List.of(first), draft.points());
  }

  @Test
  void aBandStopsAtTheSitesBottomAndTop() {
    draft.siteBounds(new Span(new Point(0, 8, 0), new Point(10, 15, 10)));
    draft.append(new Point(1, 10, 1));
    assertEquals(new Point(5, 15, 5), draft.band(new Point(5, 12, 5)));
    assertEquals(8, draft.points().getFirst().y());
  }

  @Test
  void aRefusedHeightStaysTheFinishErrorUntilAValidHeightReplacesIt() {
    draft.siteBounds(new Span(new Point(0, -64, 0), new Point(10, 20, 10)));
    draft.append(new Point(1, 0, 1));
    draft.append(new Point(5, 8, 5));
    var refused = draft.setHeight(40, true);
    assertEquals(
        new DrawingDraft.DraftChange.Refused("Choose a height from Y -64 to 20.", false), refused);
    draft.error("Choose a height from Y -64 to 20.");
    assertEquals("Choose a height from Y -64 to 20.", draft.finishError());
    assertEquals(
        new DrawingDraft.DraftChange.Refused("Choose a height from Y -64 to 20.", true),
        draft.setHeight(40, true));

    assertEquals(new DrawingDraft.DraftChange.Moved(false), draft.setHeight(12, true));
    assertNull(draft.finishError());
    assertTrue(draft.heightFixed());
  }

  @Test
  void aTypedFirstCornerStaysTheBottomThroughItsSizeAndTypedHeight() {
    typed(new Point(66, 54, 50));
    draft.append(draft.band(draft.sizedCorner(13, 71)));
    draft.setHeight(80, true);
    assertEquals(List.of(new Point(66, 54, 50), new Point(78, 80, 120)), draft.gesturePoints());

    draft.resize(draft.sizedCorner(3, 3));
    assertEquals(List.of(new Point(66, 54, 50), new Point(68, 80, 52)), draft.gesturePoints());

    // Moving the bottom itself is asking for the change.
    draft.nudgeBoxEdge(true, -1);
    assertEquals(53, draft.points().getFirst().y());
  }

  @Test
  void aPickedSecondCornerLeavesTheTypedBottomWhereverTheGroundIs() {
    var first = new Point(1, 54, 1);
    for (long ground : new long[] {40, 60}) {
      draft.clear();
      typed(first);
      var top = draft.band(new Point(5, ground, 5));
      assertEquals(new Point(5, Math.max(54, ground) + 8, 5), top);
      assertEquals(first, draft.points().getFirst());
    }
  }

  @Test
  void aTypedSecondCornerLeavesThePickedFirstCornerAsItWas() {
    draft.append(new Point(1, 10, 1));
    draft.append(new Point(5, 30, 5));
    assertEquals(List.of(new Point(1, 10, 1), new Point(5, 30, 5)), draft.gesturePoints());
  }

  @Test
  void theCornerThatReplacesTheFirstOneDecidesWhereTheBottomIs() {
    typed(new Point(1, 54, 1));
    draft.removeLast();
    draft.append(new Point(1, 10, 1));
    draft.band(new Point(5, 12, 5));
    assertEquals(6, draft.points().getFirst().y());

    draft.removeLast();
    typed(new Point(1, 54, 1));
    draft.band(new Point(5, 12, 5));
    assertEquals(54, draft.points().getFirst().y());
  }

  @Test
  void removingTheSecondCornerKeepsTheTypedOne() {
    var first = new Point(1, 54, 1);
    typed(first);
    draft.append(draft.band(new Point(5, 60, 5)));
    draft.removeLast();
    assertEquals(List.of(first), draft.points());
    draft.append(draft.band(new Point(5, 30, 5)));
    assertEquals(first, draft.points().getFirst());
  }

  @Test
  void aTypedCornerBelowTheSiteIsRefused() {
    draft.siteBounds(new Span(new Point(0, 0, 0), new Point(10, 100, 10)));
    assertEquals(
        new DrawingDraft.DraftChange.Refused("Choose a height from Y 0 to 100.", false),
        draft.append(new Point(1, -5, 1)));
    assertTrue(draft.points().isEmpty());
  }

  /// A first corner from the coordinate field.
  private void typed(Point point) {
    draft.append(point);
    draft.firstCornerTyped();
  }
}
