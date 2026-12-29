package org.assemblyengine.studio.forms;

import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.jspecify.annotations.Nullable;

/// Combines site bounds and provider checks without changing or rounding the entered value.
final class LevelConstraints {
  private LevelConstraints() {}

  record Result(@Nullable String refusal, boolean unchecked) {}

  record Range(long low, long high) {}

  /// Incomplete input has no level to validate until the user can commit it.
  static @Nullable MemberValue parseInput(MemberType type, String text) {
    try {
      return type == MemberType.INTEGER
          ? new MemberValue.IntegerValue(Long.parseLong(text))
          : new MemberValue.NumberValue(text);
    } catch (IllegalArgumentException incomplete) {
      return null;
    }
  }

  static Result check(
      MemberValue value,
      @Nullable Span bounds,
      ShapeId address,
      @Nullable ShapeDrawing drawing,
      boolean staging) {
    var outside = ShapeNumbers.outsideY(value, bounds);
    if (outside != null || address == null || drawing == null || staging)
      return new Result(outside, false);
    var check =
        drawing.reachableLevels(new LevelId(address.member(), address.row(), address.field()));
    return new Result(
        LevelValidation.refusal(value, check.reach()),
        check.hasProvider()
            && (check.reach() == null || check.reach() instanceof Contributions.UncheckedLevel));
  }

  static @Nullable String outsideRange(
      long level, @Nullable Span bounds, ShapeDrawing.LevelCheck check) {
    var outside = ShapeNumbers.outsideY(new MemberValue.IntegerValue(level), bounds);
    return outside != null || check == null
        ? outside
        : LevelValidation.refusal(level, check.reach());
  }

  /// An absent or empty intersection cannot be represented as a NumberField range.
  static @Nullable Range range(
      @Nullable Span bounds, MemberPresentation presentation, ShapeDrawing.LevelCheck check) {
    long low = Long.MIN_VALUE;
    long high = Long.MAX_VALUE;
    boolean hasLow = false;
    boolean hasHigh = false;
    if (bounds != null) {
      low = bounds.min().y();
      high = bounds.max().y();
      hasLow = true;
      hasHigh = true;
    }
    if (presentation.minimum().orElse(null) instanceof MemberValue.IntegerValue min) {
      low = Math.max(low, min.value());
      hasLow = true;
    }
    if (presentation.maximum().orElse(null) instanceof MemberValue.IntegerValue max) {
      high = Math.min(high, max.value());
      hasHigh = true;
    }
    if (check != null && check.reach() instanceof Contributions.LevelRange range) {
      low = Math.max(low, range.lowest());
      high = Math.min(high, range.highest());
      hasLow = true;
      hasHigh = true;
    }
    return hasLow && hasHigh && low <= high ? new Range(low, high) : null;
  }
}
