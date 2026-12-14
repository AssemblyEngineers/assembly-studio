package org.assemblyengine.studio.shapes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;

/// Members replies for tests of what a review says by address: an element with a list of areas,
/// each a box, and a height.
public final class AddressFixtures {
  private AddressFixtures() {}

  private static final Range RANGE = new Range(new Position(0, 0), new Position(0, 1));

  private static WorkspaceClient.MemberFacts facts(String label, String singular) {
    var none = Optional.<String>empty();
    var number = Optional.<MemberValue>empty();
    return new WorkspaceClient.MemberFacts(
        Optional.of(label),
        Optional.ofNullable(singular),
        none,
        none,
        number,
        none,
        number,
        number,
        List.of(),
        Map.of(),
        none,
        none,
        number,
        Optional.empty(),
        Optional.empty(),
        false);
  }

  /// The `areas` member: a record with a box for each of these.
  public static Member areas(Span... boxes) {
    var rows = new ArrayList<Map<String, MemberValue>>();
    for (var box : boxes) rows.add(Map.of("box", new MemberValue.BoxValue(box)));
    return new Member(
        "areas",
        MemberType.RECORDS,
        true,
        List.of(),
        List.of(new Member.Field("box", MemberType.BOX, true, List.of())),
        Optional.of(new Member.Written(new MemberValue.RecordsValue(rows), RANGE)));
  }

  /// The `height` member with this value written.
  public static Member height(long value) {
    return new Member(
        "height",
        MemberType.INTEGER,
        false,
        List.of(),
        List.of(),
        Optional.of(new Member.Written(new MemberValue.IntegerValue(value), RANGE)));
  }

  /// The reply for an element with these members, named as the Inspector names areas and height.
  public static WorkspaceClient.Members reply(String element, Member... members) {
    return new WorkspaceClient.Members(
        null,
        new WorkspaceClient.ElementRef(element, "earthwork", "earthworks"),
        List.of(members),
        Map.of(),
        Map.of("areas", facts("Areas", "Area"), "height", facts("Height", null)),
        List.of());
  }

  /// A box from x0 to x1 at one depth and height, for areas that move east and west.
  public static Span span(long x0, long x1) {
    return new Span(new Point(x0, -64, 4), new Point(x1, -56, 10));
  }
}
