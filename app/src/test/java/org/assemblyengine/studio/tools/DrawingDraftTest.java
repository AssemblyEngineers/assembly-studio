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
}
