package org.assemblyengine.studio.proposal;

import java.time.Instant;
import java.util.Optional;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;

/// A working note in the published annotations contract.
///
/// Spatial notes and review comments share this shape. A review comment names the checkpoint in
/// `proposal`; file and element context need not have a world position or snapshot.
public record Annotation(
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
        snapshot,
        status,
        element,
        file,
        line,
        memberAddress,
        note,
        false);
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
}
