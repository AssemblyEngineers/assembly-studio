package org.assemblyengine.studio.tools;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.jspecify.annotations.Nullable;

/// The points of a drawing in progress, the site they must fit and why they cannot be finished yet.
///
/// It keeps these rules, which no caller needs to repeat:
/// - a box has at most two corners, and the second one marks the height step
/// - removing the second corner restores the first one to where it was picked or typed
/// - a typed first Y is a box's bottom, while a picked one is lowered into a band around the ground
/// - a height chosen with a click is not picked again by the next click
/// - an error caused by a refused height stays until a valid height replaces it
/// - a footprint's level is chosen from its two corners and forgotten whenever they change
///
/// The session decides whether a change is allowed now and reports each [DraftChange]. All calls
/// belong on the EDT.
final class DrawingDraft {
  /// How far a newly drawn box reaches below and above the ground under its two corners. Enough to
  /// cut a few blocks down and to clear grass and low growth; the third step adjusts it.
  private static final long BOX_BELOW_GROUND = 4;

  private static final long BOX_ABOVE_GROUND = 8;

  /// What is being drawn, as the session knows it now.
  ///
  /// @param placement the gesture's shape, or null when it takes no points
  /// @param host the drawing the host writes, or null for a worker tool
  /// @param heightOnly whether only the height of an existing box is changing
  record Kind(
      ToolClient.@Nullable Placement placement,
      ToolSession.@Nullable HostDraft host,
      boolean heightOnly) {
    boolean box() {
      return placement instanceof ToolClient.Box;
    }

    /// A saved box drawn again: its new corners keep the old box's bottom and top.
    boolean redrawingBox() {
      return host != null && host.placement() instanceof ToolClient.Box && !host.ghost().isEmpty();
    }

    /// A box whose height comes from a level or the design, not from a third click.
    boolean footprint() {
      return boxFootprint() != null;
    }

    ToolSession.@Nullable FootprintLevel footprintLevel() {
      var footprint = boxFootprint();
      return footprint == null ? null : footprint.level();
    }

    private ToolSession.@Nullable Footprint boxFootprint() {
      return host != null && host.placement() instanceof ToolClient.Box ? host.footprint() : null;
    }

    /// Whether the host takes the drawing's height from elsewhere, so a typed Y is not checked.
    boolean hostFootprint() {
      return host != null && host.footprint() != null;
    }
  }

  /// What a change did, for the session to report.
  sealed interface DraftChange {
    /// The change was refused. `repeated` says the same reason is already shown.
    record Refused(String reason, boolean repeated) implements DraftChange {}

    /// The draft says `message`, as when a point is placed.
    record Placed(String message) implements DraftChange {}

    /// The draft holds as many points as it takes, so none was added.
    record Full(String reason) implements DraftChange {}

    /// The points moved. `footprintResized` says a footprint's corners changed, so the levels it
    /// can reach are asked for again.
    record Moved(boolean footprintResized) implements DraftChange {}

    /// Nothing changed.
    record Same() implements DraftChange {}
  }

  private final Supplier<Kind> kind;
  private final List<Point> points = new ArrayList<>();
  // Index by vertex, since equal positions can carry different height choices.
  private final BitSet chosenHeights = new BitSet();
  private final List<Point> view = Collections.unmodifiableList(points);
  private SiteLimits limits = SiteLimits.UNKNOWN;
  private @Nullable Point groundCorner;
  private boolean typedCorner;
  private boolean heightFixed;
  private boolean refusedHeight;
  private @Nullable String error;
  private final LevelChoice levelChoice = new LevelChoice();

  DrawingDraft(Supplier<Kind> kind) {
    this.kind = kind;
  }

  List<Point> points() {
    return view;
  }

  @Nullable Point groundCorner() {
    return groundCorner;
  }

  boolean heightFixed() {
    return heightFixed;
  }

  /// Why these points cannot be finished, or null.
  @Nullable String error() {
    return error;
  }

  void error(String reason) {
    error = reason;
  }

  void clearError() {
    error = null;
  }

  /// Ends the drawing. The site's limits stay, as they belong to the site.
  void clear() {
    points.clear();
    chosenHeights.clear();
    heightFixed = false;
    refusedHeight = false;
    groundCorner = null;
    typedCorner = false;
    levelChoice.clear();
    error = null;
  }

  /// Keeps the first corner's Y as the bottom of a box, since somebody typed it. The next first
  /// corner decides again.
  void firstCornerTyped() {
    typedCorner = true;
  }

  /// Whether a footprint with a level setting has both corners, so its level is chosen now.
  boolean footprintLevelStep() {
    return kind.get().footprintLevel() != null && points.size() == 2;
  }

  void groundAt(BiFunction<Point, Point, @Nullable Point> sample) {
    levelChoice.groundAt(sample);
  }

  /// Reads the ground under the footprint again and returns whether the level shown changed.
  boolean resampleGround() {
    var level = kind.get().footprintLevel();
    return level != null
        && points.size() == 2
        && levelChoice.resample(level, points.getFirst(), points.getLast());
  }

  /// A footprint resized at its level step asks for its level again.
  private void footprintResized() {
    var level = kind.get().footprintLevel();
    if (level == null || points.size() != 2) return;
    levelChoice.unpick();
    levelChoice.sample(level, points.getFirst(), points.getLast());
  }

  void pickLevel(Point at) {
    // A level is picked at the level step, which a drawing with a level setting alone has.
    levelChoice.pick(Objects.requireNonNull(kind.get().footprintLevel()), at);
  }

  /// The level the footprint is written at, or null while it has none.
  @Nullable MemberValue levelValue() {
    var level = kind.get().footprintLevel();
    return level == null ? null : levelChoice.value(level);
  }

  @Nullable Point levelPick() {
    return levelChoice.pickedAt();
  }

  boolean levelPicked() {
    return levelChoice.picked();
  }

  boolean usesGroundLevel() {
    var level = kind.get().footprintLevel();
    return level != null && levelChoice.fromGround(level);
  }

  boolean usesDefaultLevel() {
    var level = kind.get().footprintLevel();
    return level != null && levelChoice.fromDefault(level);
  }

  /// The Y a footprint is shown at: a redrawn box's, else its level's, else the ground's.
  long footprintY() {
    var now = kind.get();
    // Only a footprint drawing asks for its Y.
    var redrawY = Objects.requireNonNull(host().footprint()).redrawY();
    if (redrawY != null) return redrawY;
    if (now.footprintLevel() != null) {
      var value = levelValue();
      if (value instanceof MemberValue.IntegerValue integer) return integer.value();
      if (value != null) return Math.round(ElementShapes.Level.height(value));
    }
    return groundCorner == null ? 0 : groundCorner.y();
  }

  /// Starts a height change with the box being changed.
  void startHeight(List<Point> box) {
    error = null;
    points.addAll(box);
  }

  /// Keeps only `point`, as a picked level is written.
  void only(Point point) {
    points.clear();
    points.add(point);
  }

  @Nullable String heightError(long y) {
    return limits.heightError(y);
  }

  /// Whether the third step of a box, its height, is open.
  boolean heightStep() {
    var now = kind.get();
    return now.box() && points.size() == 2 && !now.redrawingBox() && !now.footprint();
  }

  DraftChange siteBounds(@Nullable Span value) {
    var next = new SiteLimits(value);
    if (limits.equals(next)) return new DraftChange.Same();
    limits = next;
    if (!kind.get().box() || points.size() != 2) return new DraftChange.Same();
    error = boxError();
    return new DraftChange.Moved(false);
  }

  /// Why the two corners do not make a box that fits the site, or null.
  @Nullable String boxError() {
    var now = kind.get();
    var first = points.getFirst();
    var last = points.getLast();
    if (now.redrawingBox() || now.footprint()) return limits.footprintError(first, last);
    if (now.heightOnly() && first.y() == last.y()) return limits.heightError(first.y());
    return limits.boxError(first, last);
  }

  /// Whether the last height asked for was refused, though the box itself kept its own.
  boolean refusesHeight() {
    return refusedHeight;
  }

  /// Why a finished box cannot be written: a refused height wins over the corners.
  @Nullable String finishError() {
    return refusedHeight ? error : boxError();
  }

  @Nullable String typedPointError(Point point) {
    return limits.typedPointError(point, !kind.get().hostFootprint());
  }

  @Nullable String typedHeightError(long y) {
    return limits.typedHeightError(y);
  }

  DraftChange append(Point point) {
    var now = kind.get();
    // A point is added only to a gesture that takes points.
    if (points.size() >= Objects.requireNonNull(now.placement()).max())
      return new DraftChange.Full("Remove a point before adding another.");
    if (now.box()) {
      String reason = now.footprint() ? null : limits.heightError(point.y());
      if (reason == null && !points.isEmpty())
        reason = limits.footprintError(points.getFirst(), point);
      if (reason != null) return new DraftChange.Refused(reason, false);
      if (points.isEmpty()) {
        groundCorner = point;
        typedCorner = false;
      }
    } else if (now.hostFootprint()) {
      String reason = typedPointError(point);
      if (reason != null) return new DraftChange.Refused(reason, false);
    }
    error = null;
    points.add(point);
    return new DraftChange.Placed(
        now.box() && points.size() == 1
            ? "Place the opposite corner."
            : points.size() + (points.size() == 1 ? " point placed." : " points placed."));
  }

  DraftChange setHeight(long y, boolean fixed) {
    var last = points.getLast();
    long base = points.getFirst().y();
    String reason = limits.heightError(y);
    if (reason == null && (kind.get().heightOnly() ? y < base : y <= base))
      reason = "Choose a top above the bottom.";
    refusedHeight = reason != null;
    if (reason != null) return new DraftChange.Refused(reason, reason.equals(error));
    if (y == last.y() && error == null && !fixed) return new DraftChange.Same();
    if (y != last.y()) points.set(1, new Point(last.x(), y, last.z()));
    error = null;
    heightFixed = fixed;
    return new DraftChange.Moved(false);
  }

  DraftChange adjustBoxEdge(boolean bottom, long y) {
    var first = points.getFirst();
    var last = points.getLast();
    int index = (first.y() <= last.y()) == bottom ? 0 : 1;
    var current = points.get(index);
    long other = points.get(1 - index).y();
    String reason = limits.heightError(y);
    if (reason == null
        && ((bottom ? y > other : y < other) || y == other && !kind.get().heightOnly()))
      reason = bottom ? "Choose a bottom below the top." : "Choose a top above the bottom.";
    refusedHeight = reason != null;
    if (reason != null) return new DraftChange.Refused(reason, reason.equals(error));
    if (current.y() == y && error == null) return new DraftChange.Same();
    points.set(index, new Point(current.x(), y, current.z()));
    error = null;
    return new DraftChange.Moved(false);
  }

  /// Moves the bottom or top by `delta`, unless that would leave the coordinate range.
  DraftChange nudgeBoxEdge(boolean bottom, int delta) {
    long a = points.getFirst().y(), b = points.getLast().y();
    long y = bottom ? Math.min(a, b) : Math.max(a, b);
    if (delta > 0 ? y < Long.MAX_VALUE : y > Long.MIN_VALUE)
      return adjustBoxEdge(bottom, y + delta);
    return new DraftChange.Same();
  }

  /// A corner of a redrawn box. It keeps the old box's bottom and top.
  DraftChange redrawCorner(Point point) {
    var old = host().ghost();
    if (points.isEmpty()) {
      groundCorner = point;
      error = null;
      points.add(new Point(point.x(), old.getFirst().y(), point.z()));
      return new DraftChange.Placed("Place the opposite corner.");
    }
    if (points.size() != 1) return new DraftChange.Same();
    String reason = limits.footprintError(points.getFirst(), point);
    if (reason != null) return new DraftChange.Refused(reason, false);
    points.add(new Point(point.x(), old.getLast().y(), point.z()));
    error = null;
    return new DraftChange.Moved(false);
  }

  /// Why `point` cannot be the opposite corner of the first one, or null.
  @Nullable String oppositeCornerError(Point point) {
    String reason = limits.footprintError(points.getFirst(), point);
    if (reason == null && !kind.get().footprint()) reason = limits.heightError(point.y());
    return reason;
  }

  /// A box drawn with two clicks gets a band around the ground the clicks landed on, not the site's
  /// whole height: a full height box reaches bedrock and anything built far above. Lowers a picked
  /// first corner to the band's floor, leaves a typed one where it is, and returns the opposite
  /// corner at the band's top.
  Point band(Point point) {
    var now = kind.get();
    var first = points.getFirst();
    long groundMin = Math.min(first.y(), point.y());
    long groundMax = Math.max(first.y(), point.y());
    long floor =
        typedCorner && !now.footprint()
            ? first.y()
            : Math.max(Long.MIN_VALUE + BOX_BELOW_GROUND, groundMin) - BOX_BELOW_GROUND;
    long top = Math.min(Long.MAX_VALUE - BOX_ABOVE_GROUND, groundMax) + BOX_ABOVE_GROUND;
    var heights = now.footprint() ? footprintHeights() : null;
    if (heights != null) {
      floor = heights.floor();
      top = heights.ceiling();
    } else if (limits.wholeHeight() != null && !now.footprint()) {
      floor = Math.max(floor, limits.wholeHeight().floor());
      top = Math.min(top, limits.wholeHeight().ceiling());
    }
    if (floor != first.y()) points.set(0, new Point(first.x(), floor, first.z()));
    return new Point(point.x(), top, point.z());
  }

  /// The second corner of a footprint, which needs no height step.
  DraftChange footprintCorner(Point corner) {
    points.add(corner);
    footprintResized();
    error = null;
    return new DraftChange.Moved(true);
  }

  @Nullable String boxDimensionsError(long width, long length) {
    if (width < 1) return "Width must be at least 1 block.";
    if (length < 1) return "Length must be at least 1 block.";
    if (!kind.get().box() || points.isEmpty())
      return "Choose a first corner before setting the box size.";
    Point first = points.getFirst();
    Point current = points.size() > 1 ? points.getLast() : first;
    Point next;
    try {
      next =
          new Point(
              Math.addExact(first.x(), width - 1),
              current.y(),
              Math.addExact(first.z(), length - 1));
    } catch (ArithmeticException overflow) {
      return "The box size is outside the coordinate range.";
    }
    String reason = typedPointError(next);
    if (reason == null) reason = limits.footprintError(first, next);
    return reason;
  }

  /// The second corner for a box of this size. Call only when [#boxDimensionsError] is null.
  Point sizedCorner(long width, long length) {
    var first = points.getFirst();
    var current = points.size() > 1 ? points.getLast() : first;
    return new Point(first.x() + width - 1, current.y(), first.z() + length - 1);
  }

  /// Moves the second corner of a two-corner box to `next`.
  DraftChange resize(Point next) {
    if (points.getLast().equals(next) && error == null) return new DraftChange.Same();
    points.set(1, next);
    error = null;
    refusedHeight = false;
    footprintResized();
    return new DraftChange.Moved(true);
  }

  DraftChange removeLast() {
    error = null;
    refusedHeight = false;
    if (points.size() == 2 && groundCorner != null && !kind.get().redrawingBox())
      points.set(0, groundCorner);
    heightFixed = false;
    levelChoice.clear();
    points.removeLast();
    chosenHeights.clear(points.size());
    return new DraftChange.Placed("Last point removed.");
  }

  /// The drawing the host writes, for what only such a drawing does.
  private ToolSession.HostDraft host() {
    return Objects.requireNonNull(kind.get().host());
  }

  List<Integer> explicitHeights() {
    return chosenHeights.stream().boxed().toList();
  }

  DraftChange chooseHeight(int index, long y) {
    var point = points.get(index);
    points.set(index, new Point(point.x(), y, point.z()));
    chosenHeights.set(index);
    clearError();
    return new DraftChange.Moved(false);
  }

  DraftChange movePoint(int index, Point point) {
    points.set(index, point);
    chosenHeights.clear(index);
    clearError();
    return new DraftChange.Moved(false);
  }

  DraftChange insertPoint(int index, Point point) {
    if (points.size() >= Objects.requireNonNull(kind.get().placement()).max())
      return new DraftChange.Full("Remove a point before adding another.");
    for (int i = points.size(); i > index; i--) chosenHeights.set(i, chosenHeights.get(i - 1));
    chosenHeights.clear(index);
    points.add(index, point);
    clearError();
    return new DraftChange.Placed("Point inserted.");
  }

  DraftChange removePoint(int index) {
    points.remove(index);
    for (int i = index; i < points.size(); i++) chosenHeights.set(i, chosenHeights.get(i + 1));
    chosenHeights.clear(points.size());
    clearError();
    return new DraftChange.Placed("Point removed.");
  }

  /// The points the gesture sends: a box as its lowest and highest corners.
  List<Point> gesturePoints() {
    var now = kind.get();
    if (!now.box()) return List.copyOf(points);
    Point a = points.getFirst(), b = points.getLast();
    var heights = now.footprint() && !now.redrawingBox() ? footprintHeights() : null;
    long floor = heights != null ? heights.floor() : Math.min(a.y(), b.y());
    long ceiling = heights != null ? heights.ceiling() : Math.max(a.y(), b.y());
    return List.of(
        new Point(Math.min(a.x(), b.x()), floor, Math.min(a.z(), b.z())),
        new Point(Math.max(a.x(), b.x()), ceiling, Math.max(a.z(), b.z())));
  }

  /// The Y extent of the box a footprint writes: the one the design's boxes of this kind already
  /// have, else the whole height of the site; null when neither is known.
  private ToolSession.@Nullable Heights footprintHeights() {
    var heights = Objects.requireNonNull(host().footprint()).heights();
    if (heights != null) return heights;
    return limits.wholeHeight();
  }
}
