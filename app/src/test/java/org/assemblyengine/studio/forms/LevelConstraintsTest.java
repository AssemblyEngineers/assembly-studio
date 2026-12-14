package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.junit.jupiter.api.Test;

class LevelConstraintsTest {
  private static final ShapeId ADDRESS = new ShapeId("pads", 0, "level");
  private static final Span BOUNDS = new Span(new Point(0, -10, 0), new Point(2, 10, 2));

  @Test
  void parsingKeepsExactSpellingAndIgnoresIncompleteInput() {
    assertEquals(
        new MemberValue.NumberValue("2/6"), LevelConstraints.parseInput(MemberType.NUMBER, "2/6"));
    assertEquals(
        new MemberValue.IntegerValue(-4), LevelConstraints.parseInput(MemberType.INTEGER, "-4"));
    assertNull(LevelConstraints.parseInput(MemberType.NUMBER, "1/0"));
    assertNull(LevelConstraints.parseInput(MemberType.INTEGER, "-"));
  }

  @Test
  void siteRefusalPrecedesProviderAndStagingSkipsProvider() {
    var drawing =
        new Drawing(new ShapeDrawing.LevelCheck(true, new Contributions.LevelRange(-2, 2)));
    var outside =
        LevelConstraints.check(new MemberValue.IntegerValue(11), BOUNDS, ADDRESS, drawing, false);
    assertEquals("Y 11 is outside the site, -10 to 10.", outside.refusal());
    assertEquals(0, drawing.calls);
    assertNull(
        LevelConstraints.check(new MemberValue.IntegerValue(3), BOUNDS, ADDRESS, drawing, true)
            .refusal());
    assertEquals(0, drawing.calls);
    assertTrue(
        LevelConstraints.check(new MemberValue.NumberValue("5/2"), BOUNDS, ADDRESS, drawing, false)
            .refusal()
            .contains("5/2"));
    assertEquals(1, drawing.calls);
  }

  @Test
  void unavailableProviderIsReportedAsUncheckedOnlyWhenPresent() {
    var missing = new Drawing(new ShapeDrawing.LevelCheck(false, null));
    var unknown = new Drawing(new ShapeDrawing.LevelCheck(true, null));
    var value = new MemberValue.IntegerValue(0);
    assertFalse(LevelConstraints.check(value, BOUNDS, ADDRESS, missing, false).unchecked());
    assertTrue(LevelConstraints.check(value, BOUNDS, ADDRESS, unknown, false).unchecked());
    assertFalse(LevelConstraints.check(value, BOUNDS, null, unknown, false).unchecked());
  }

  @Test
  void rangeIntersectsBoundsAndReachability() {
    var presentation = MemberPresentation.fallback("level");
    assertEquals(
        new LevelConstraints.Range(-2, 2),
        LevelConstraints.range(
            BOUNDS,
            presentation,
            new ShapeDrawing.LevelCheck(true, new Contributions.LevelRange(-2, 2))));
    assertNull(
        LevelConstraints.range(
            BOUNDS,
            presentation,
            new ShapeDrawing.LevelCheck(true, new Contributions.LevelRange(20, 30))));
    assertNull(LevelConstraints.range(null, presentation, null));
  }

  private static final class Drawing implements ShapeDrawing {
    private final LevelCheck result;
    private int calls;

    Drawing(LevelCheck result) {
      this.result = result;
    }

    @Override
    public LevelCheck reachableLevels(LevelId id) {
      calls++;
      return result;
    }

    @Override
    public void redraw(ShapeId id) {}

    @Override
    public void add(String member) {}

    @Override
    public String pickReason(ShapeId id) {
      return null;
    }

    @Override
    public String addReason(String member) {
      return null;
    }

    @Override
    public void pickLevel(LevelId id) {}

    @Override
    public String pickLevelReason(LevelId id) {
      return null;
    }

    @Override
    public void changeHeight(ShapeId id) {}

    @Override
    public String changeHeightReason(ShapeId id) {
      return null;
    }

    @Override
    public void addPoint(ShapeId id) {}

    @Override
    public String addPointReason(ShapeId id) {
      return null;
    }
  }
}
