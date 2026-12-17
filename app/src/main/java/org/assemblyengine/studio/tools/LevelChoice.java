package org.assemblyengine.studio.tools;

import java.util.Objects;
import java.util.function.BiFunction;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;

/// The level a footprint is written at. A level the person picked wins, then the setting's default,
/// then the ground under the footprint's centre. A footprint with none of them has no level yet.
final class LevelChoice {
  private BiFunction<Point, Point, Point> groundAt = (a, b) -> null;
  private MemberValue picked;
  private Point pickedAt;
  private MemberValue ground;

  /// Reads the top solid block under the centre of the footprint with corners `a` and `b`, or null
  /// where no ground is loaded.
  void groundAt(BiFunction<Point, Point, Point> sample) {
    groundAt = sample;
  }

  /// Reads the ground under a new or resized footprint. A default level makes it irrelevant.
  void sample(ToolSession.FootprintLevel level, Point a, Point b) {
    if (level.initial() == null) ground = groundUnder(level, a, b);
  }

  /// Reads the ground again, as when more of the world loads, and returns whether the level shown
  /// changed. A pick or a default level does not depend on it.
  boolean resample(ToolSession.FootprintLevel level, Point a, Point b) {
    if (level.initial() != null || picked != null) return false;
    var next = groundUnder(level, a, b);
    if (Objects.equals(ground, next)) return false;
    ground = next;
    return true;
  }

  private MemberValue groundUnder(ToolSession.FootprintLevel level, Point a, Point b) {
    var top = groundAt.apply(a, b);
    return top == null ? null : level.at(top.y());
  }

  void pick(ToolSession.FootprintLevel level, Point at) {
    picked = level.at(at.y());
    pickedAt = at;
  }

  /// A resized footprint asks for its level again.
  void unpick() {
    picked = null;
    pickedAt = null;
  }

  void clear() {
    unpick();
    ground = null;
  }

  MemberValue value(ToolSession.FootprintLevel level) {
    if (picked != null) return picked;
    if (level.initial() != null) return level.initial();
    return ground;
  }

  Point pickedAt() {
    return pickedAt;
  }

  boolean picked() {
    return picked != null;
  }

  boolean fromGround(ToolSession.FootprintLevel level) {
    return picked == null && level.initial() == null && ground != null;
  }

  boolean fromDefault(ToolSession.FootprintLevel level) {
    return picked == null && level.initial() != null;
  }
}
