package org.assemblyengine.studio.proposal;

import java.time.Instant;
import java.util.Optional;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;

/// A working note in the published annotations contract.
///
/// Spatial notes and review comments share this shape. A spatial note marks either a single cell
/// (`at`) or an inclusive 3D cell range (`box`), never both. A review comment names the checkpoint
/// in `proposal`; file and element context need not have a world position or snapshot.
public record Annotation(
    String id,
    Optional<Instant> created,
    Optional<Long> proposal,
    Optional<Position> at,
    Optional<Box> box,
    Optional<String> snapshot,
    Status status,
    Optional<String> element,
    Optional<String> file,
    Optional<Integer> line,
    Optional<MemberAddress> memberAddress,
    String note,
    boolean lostAssociation,
    boolean physicalFile) {
  public Annotation {
    if (at.isPresent() && box.isPresent()) {
      throw new IllegalArgumentException("Annotation cannot have both point and box");
    }
  }

  public Annotation(
      String id,
      Optional<Instant> created,
      Optional<Long> proposal,
      Optional<Position> at,
      Optional<Box> box,
      Optional<String> snapshot,
      Status status,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      Optional<MemberAddress> memberAddress,
      String note,
      boolean lostAssociation) {
    this(
        id,
        created,
        proposal,
        at,
        box,
        snapshot,
        status,
        element,
        file,
        line,
        memberAddress,
        note,
        lostAssociation,
        false);
  }

  public Annotation(
      String id,
      Optional<Instant> created,
      Optional<Long> proposal,
      Optional<Position> at,
      Optional<String> snapshot,
      Status status,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      Optional<MemberAddress> memberAddress,
      String note,
      boolean lostAssociation) {
    this(
        id,
        created,
        proposal,
        at,
        Optional.empty(),
        snapshot,
        status,
        element,
        file,
        line,
        memberAddress,
        note,
        lostAssociation);
  }

  public Annotation(
      String id,
      Optional<Instant> created,
      Optional<Long> proposal,
      Optional<Position> at,
      Optional<String> snapshot,
      Status status,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      Optional<MemberAddress> memberAddress,
      String note) {
    this(
        id,
        created,
        proposal,
        at,
        Optional.empty(),
        snapshot,
        status,
        element,
        file,
        line,
        memberAddress,
        note,
        false);
  }

  /// Whether this note marks a point or box in world coordinates.
  public boolean isSpatial() {
    return at.isPresent() || box.isPresent();
  }

  /// The cell anchor used for pins and point-oriented summaries: the point itself, or the box's top
  /// center.
  public Optional<Position> anchor() {
    return at.or(() -> box.map(Box::anchor));
  }

  /// Compact coordinate summary for lists, cards and accessibility.
  public String locationLabel() {
    if (at.isPresent()) {
      var p = at.get();
      return "X " + p.x() + "  Y " + p.y() + "  Z " + p.z();
    }
    return box.map(Box::coordinatesLabel).orElse("");
  }

  /// The engine's member address and the name it had when the note was made.
  public record MemberAddress(ShapeId part, String label) {
    String inElement(String element) {
      return element + " › " + label;
    }
  }

  public String addressLabel() {
    return element
        .map(name -> memberAddress.map(part -> part.inElement(name)).orElse(name))
        .orElse("");
  }

  public enum Status {
    OPEN,
    DONE
  }

  public record Position(int x, int y, int z) {}

  /// An axis-aligned box with inclusive minimum and maximum cell corners.
  public record Box(Position min, Position max) {
    public Box {
      if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
        throw new IllegalArgumentException("Box min must not exceed max");
      }
    }

    public static Box spanning(Position a, Position b) {
      return new Box(
          new Position(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z())),
          new Position(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z())));
    }

    /// Top-center cell of the box, computed without integer overflow.
    public Position anchor() {
      return new Position(midpoint(min.x(), max.x()), max.y(), midpoint(min.z(), max.z()));
    }

    private static int midpoint(int a, int b) {
      return (a & b) + ((a ^ b) >> 1);
    }

    public long width() {
      return (long) max.x() - min.x() + 1;
    }

    public long height() {
      return (long) max.y() - min.y() + 1;
    }

    public long depth() {
      return (long) max.z() - min.z() + 1;
    }

    public String sizeLabel() {
      return width() + " × " + height() + " × " + depth();
    }

    public String coordinatesLabel() {
      return "X "
          + range(min.x(), max.x())
          + "  Y "
          + range(min.y(), max.y())
          + "  Z "
          + range(min.z(), max.z());
    }

    public String copyRange() {
      return min.x() + " " + min.y() + " " + min.z() + " to " + max.x() + " " + max.y() + " "
          + max.z();
    }

    private static String range(int low, int high) {
      return low == high ? Integer.toString(low) : low + ".." + high;
    }
  }
}
