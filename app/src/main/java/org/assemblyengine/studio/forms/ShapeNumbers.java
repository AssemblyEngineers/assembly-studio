package org.assemblyengine.studio.forms;

import java.math.BigInteger;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

final class ShapeNumbers {
  private ShapeNumbers() {}

  record Parts(String size, String start) {}

  static String summary(MemberValue value) {
    var parts = parts(value);
    return parts.start().isEmpty() ? parts.size() : parts.size() + "  " + parts.start();
  }

  static Parts parts(MemberValue value) {
    return parts(value, false);
  }

  static Parts parts(MemberValue value, boolean footprint) {
    if (footprint && value instanceof MemberValue.BoxValue box) {
      var lo = box.span().min();
      var hi = box.span().max();
      return new Parts(
          length(lo.x(), hi.x()) + "×" + length(lo.z(), hi.z()), "from " + lo.x() + "," + lo.z());
    }
    if (value instanceof MemberValue.BoxValue box)
      return new Parts(size(box.span()), "from " + position(box.span().min()));
    var points = ((MemberValue.PositionsValue) value).points();
    if (points.isEmpty()) return new Parts("0 points", "");
    var first = points.getFirst();
    return new Parts(
        points.size() + (points.size() == 1 ? " point" : " points"),
        "from " + (footprint ? first.x() + ", " + first.z() : position(first)));
  }

  private static String position(Point p) {
    return p.x() + ", " + p.y() + ", " + p.z();
  }

  private static String size(Span span) {
    Point lo = span.min(), hi = span.max();
    return length(lo.x(), hi.x()) + " × " + length(lo.y(), hi.y()) + " × " + length(lo.z(), hi.z());
  }

  private static String length(long lo, long hi) {
    try {
      return Long.toString(Math.incrementExact(Math.subtractExact(hi, lo)));
    } catch (ArithmeticException overflow) {
      return BigInteger.valueOf(hi).subtract(BigInteger.valueOf(lo)).add(BigInteger.ONE).toString();
    }
  }

  static @Nullable String outsideY(MemberValue value, @Nullable Span bounds) {
    if (bounds == null) return null;
    if (value instanceof MemberValue.IntegerValue number)
      return outsideAxis(1, number.value(), bounds);
    if (value instanceof MemberValue.NumberValue number) {
      var exact = ExactNumber.parse(number.spelling());
      long lo = bounds.min().y();
      long hi = bounds.max().y();
      if (exact.compareTo(ExactNumber.parse(Long.toString(lo))) < 0
          || exact.compareTo(ExactNumber.parse(Long.toString(hi))) > 0)
        return outsideMessage(1, number.spelling(), lo, hi);
    }
    return null;
  }

  private static @Nullable String outsideAxis(int axis, long value, Span bounds) {
    long lo = axis(bounds.min(), axis);
    long hi = axis(bounds.max(), axis);
    return value < lo || value > hi ? outsideMessage(axis, Long.toString(value), lo, hi) : null;
  }

  private static String outsideMessage(int axis, String value, long lo, long hi) {
    return "XYZ".charAt(axis) + " " + value + " is outside the site, " + lo + " to " + hi + ".";
  }

  private static long axis(Point point, int axis) {
    return axis == 0 ? point.x() : axis == 1 ? point.y() : point.z();
  }
}
