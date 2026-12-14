package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.ToolClient.Axis;
import org.assemblyengine.studio.serve.ToolClient.HandlePoint;
import org.assemblyengine.studio.serve.ToolClient.HandleSpec;
import org.junit.jupiter.api.Test;

class ToolConstraintsTest {
  @Test
  void fixedAxesKeepTheirExactCurrentValueWithoutSnappingOrClamping() {
    var current =
        new HandlePoint(
            "corner",
            0,
            new Point(13, 27, -39),
            Optional.of(new Span(new Point(0, 0, 0), new Point(20, 20, 20))));
    assertEquals(
        new Point(20, 27, -39),
        ToolConstraints.constrain(
            new HandleSpec("corner", List.of(Axis.X), 10), current, new Point(100, 100, 100)));
  }

  @Test
  void halfSnapsRoundTowardPositiveInfinityOnBothSidesOfZero() {
    var spec = new HandleSpec("corner", List.of(Axis.X, Axis.Y, Axis.Z), 500);
    var current = new HandlePoint("corner", 0, new Point(0, 0, 0), Optional.empty());
    assertEquals(
        new Point(500, 0, -500),
        ToolConstraints.constrain(spec, current, new Point(250, -250, -750)));
    assertEquals(
        new Point(-500, 0, 1000),
        ToolConstraints.constrain(spec, current, new Point(-251, -249, 751)));
  }

  @Test
  void oddSnapUsesIntegerPrecisionAndClampsAfterRoundingToAnOffGridBound() {
    var spec = new HandleSpec("corner", List.of(Axis.X, Axis.Y, Axis.Z), 3);
    var current =
        new HandlePoint(
            "corner",
            0,
            new Point(0, 0, 0),
            Optional.of(new Span(new Point(-4, -4, -4), new Point(4, 4, 4))));
    assertEquals(
        new Point(0, -3, 4), ToolConstraints.constrain(spec, current, new Point(-1, -2, 5)));
    assertEquals(
        new Point(-4, 3, 0), ToolConstraints.constrain(spec, current, new Point(-5, 4, 1)));
  }

  @Test
  void largeCoordinatesDoNotLoseIntegerPrecisionOrWrapDuringRounding() {
    var current = new HandlePoint("corner", 0, new Point(0, 0, 0), Optional.empty());
    var axes = List.of(Axis.X, Axis.Y, Axis.Z);
    assertEquals(
        new Point(9_007_199_254_741_000L, -9_007_199_254_741_000L, 0),
        ToolConstraints.constrain(
            new HandleSpec("corner", axes, 1000),
            current,
            new Point(9_007_199_254_740_999L, -9_007_199_254_740_999L, 0)));
    assertEquals(
        new Point(Long.MAX_VALUE, Long.MIN_VALUE, 0),
        ToolConstraints.constrain(
            new HandleSpec("corner", axes, 10),
            current,
            new Point(Long.MAX_VALUE, Long.MIN_VALUE, 0)));
  }
}
