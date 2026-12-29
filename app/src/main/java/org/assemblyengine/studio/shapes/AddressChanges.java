package org.assemblyengine.studio.shapes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// What changed in a design, said as the builder reads it: by element and address, from the members
/// replies before and after, with the names the Inspector uses ([MemberNames]).
///
/// "Area 1 moved 1 block east (min 4 → 5, max 10 → 11)" and "berm: Height 1 → 2" are the two forms:
/// a box that kept its size moved, and any other written value shows what it was and is. A row or
/// an element that is new or gone says so. Nothing here reads a file: the replies are the engine's
/// own account of the written values.
public final class AddressChanges {
  private AddressChanges() {}

  /// How a place differs.
  public enum Kind {
    ADDED,
    REMOVED,
    CHANGED
  }

  /// One change.
  ///
  /// @param element the element the place is in
  /// @param part the address inside it, or null for the element itself
  /// @param address the place's name, as the Inspector names it: "Area 1", "Height", or the
  ///   element's name
  /// @param sentence what happened, in one line
  /// @param kind how the place differs
  /// @param before where its box was, when it has one and had one
  /// @param after where its box is, when it has one and has one
  public record Change(
      String element,
      @Nullable ShapeId part,
      String address,
      String sentence,
      Kind kind,
      Optional<Span> before,
      Optional<Span> after) {
    public Change {
      Objects.requireNonNull(element);
      Objects.requireNonNull(address);
      Objects.requireNonNull(sentence);
    }

    /// The place as a [DesignAddress], for selecting it.
    public DesignAddress designAddress() {
      return new DesignAddress(element, part);
    }
  }

  /// Compares the elements of two replies sets.
  ///
  /// @param before the members of each element before, by element name
  /// @param after the members of each element after, by element name
  /// @param known whether a name is an element of the design, for rows that refer to elements
  public static List<Change> compare(
      Map<String, WorkspaceClient.Members> before,
      Map<String, WorkspaceClient.Members> after,
      Predicate<String> known) {
    var names = new TreeSet<String>();
    names.addAll(before.keySet());
    names.addAll(after.keySet());
    var changes = new ArrayList<Change>();
    for (var name : names) {
      var was = before.get(name);
      var is = after.get(name);
      if (was == null) {
        changes.add(
            new Change(
                name, null, name, name + " added", Kind.ADDED, Optional.empty(), Optional.empty()));
      } else if (is == null) {
        changes.add(
            new Change(
                name,
                null,
                name,
                name + " removed",
                Kind.REMOVED,
                Optional.empty(),
                Optional.empty()));
      } else compareElement(name, was, is, known, changes);
    }
    return List.copyOf(changes);
  }

  private static void compareElement(
      String element,
      WorkspaceClient.Members was,
      WorkspaceClient.Members is,
      Predicate<String> known,
      List<Change> changes) {
    var before = new TreeMap<String, Member>();
    var order = new ArrayList<String>();
    for (var member : was.members()) before.put(member.name(), member);
    for (var member : is.members()) order.add(member.name());
    // The current declaration drives Inspector order. Removed members follow in their old order.
    for (var member : was.members()) if (!order.contains(member.name())) order.add(member.name());
    var after = new TreeMap<String, Member>();
    for (var member : is.members()) after.put(member.name(), member);
    for (var name : order) {
      var old = before.get(name);
      var now = after.get(name);
      // The name came from one of the two replies, so a member gone from the new one is in the old.
      var member = now != null ? now : Objects.requireNonNull(old);
      var reply = now != null ? is : was;
      compareMember(element, member, reply, value(old), value(now), known, changes);
    }
  }

  private static void compareMember(
      String element,
      Member member,
      WorkspaceClient.Members reply,
      @Nullable MemberValue oldValue,
      @Nullable MemberValue newValue,
      Predicate<String> known,
      List<Change> changes) {
    if (Objects.equals(oldValue, newValue)) return;
    if (member.type() == MemberType.RECORDS) {
      records(
          element,
          member,
          reply,
          oldValue instanceof MemberValue.RecordsValue r ? r : null,
          newValue instanceof MemberValue.RecordsValue r ? r : null,
          known,
          changes);
      return;
    }
    var part = new ShapeId(member.name(), -1, null);
    var label = MemberNames.address(reply, part, known);
    if (member.type() == MemberType.BOX) {
      box(element, part, label, oldValue, newValue, changes);
      return;
    }
    changes.add(
        new Change(
            element,
            part,
            label,
            element + ": " + label + " " + valueChange(oldValue, newValue, member.type()),
            oldValue == null ? Kind.ADDED : newValue == null ? Kind.REMOVED : Kind.CHANGED,
            Optional.empty(),
            Optional.empty()));
  }

  private static @Nullable MemberValue value(@Nullable Member member) {
    return member == null ? null : member.written().map(Member.Written::value).orElse(null);
  }

  private static void records(
      String element,
      Member member,
      WorkspaceClient.Members reply,
      MemberValue.@Nullable RecordsValue was,
      MemberValue.@Nullable RecordsValue is,
      Predicate<String> known,
      List<Change> changes) {
    var before = was == null ? List.<Map<String, MemberValue>>of() : was.rows();
    var after = is == null ? List.<Map<String, MemberValue>>of() : is.rows();
    for (int row = 0; row < Math.max(before.size(), after.size()); row++) {
      var shape = new ShapeId(member.name(), row, null);
      var name = MemberNames.address(reply, shape, known);
      var old = row < before.size() ? before.get(row) : null;
      var now = row < after.size() ? after.get(row) : null;
      var span = box(now != null ? now : old, member);
      if (old == null) {
        changes.add(
            new Change(element, shape, name, name + " added", Kind.ADDED, Optional.empty(), span));
        continue;
      }
      if (now == null) {
        changes.add(
            new Change(
                element,
                shape,
                name,
                name + " removed",
                Kind.REMOVED,
                box(old, member),
                Optional.empty()));
        continue;
      }
      for (var field : member.fields()) {
        var oldField = old.get(field.name());
        var newField = now.get(field.name());
        if (Objects.equals(oldField, newField)) continue;
        var id = new ShapeId(member.name(), row, field.name());
        if (field.type() == MemberType.BOX) {
          box(element, id, name, oldField, newField, changes);
          continue;
        }
        var full = MemberNames.address(reply, id, known);
        int arrow = full.indexOf(" › ");
        var label = arrow < 0 ? full : full.substring(arrow + 3);
        changes.add(
            new Change(
                element,
                id,
                full,
                name + ": " + label + " " + valueChange(oldField, newField, field.type()),
                oldField == null ? Kind.ADDED : newField == null ? Kind.REMOVED : Kind.CHANGED,
                box(old, member),
                box(now, member)));
      }
    }
  }

  private static Optional<Span> box(@Nullable Map<String, MemberValue> row, Member member) {
    if (row == null) return Optional.empty();
    for (var field : member.fields())
      if (field.type() == MemberType.BOX && row.get(field.name()) instanceof MemberValue.BoxValue b)
        return Optional.of(b.span());
    return Optional.empty();
  }

  private static void box(
      String element,
      ShapeId id,
      String address,
      @Nullable MemberValue was,
      @Nullable MemberValue is,
      List<Change> changes) {
    var before = was instanceof MemberValue.BoxValue b ? b.span() : null;
    var after = is instanceof MemberValue.BoxValue b ? b.span() : null;
    if (before == null || after == null) {
      changes.add(
          new Change(
              element,
              id,
              address,
              address + (before == null ? " added" : " removed"),
              before == null ? Kind.ADDED : Kind.REMOVED,
              Optional.ofNullable(before),
              Optional.ofNullable(after)));
      return;
    }
    changes.add(
        new Change(
            element,
            id,
            address,
            address + " " + boxSentence(before, after),
            Kind.CHANGED,
            Optional.of(before),
            Optional.of(after)));
  }

  /// "moved 1 block east (min 4 → 5, max 10 → 11)", or "resized (min 4 → 3, max 10 → 12)".
  static String boxSentence(Span before, Span after) {
    long dx = after.min().x() - before.min().x();
    long dy = after.min().y() - before.min().y();
    long dz = after.min().z() - before.min().z();
    boolean sameSize =
        after.max().x() - before.max().x() == dx
            && after.max().y() - before.max().y() == dy
            && after.max().z() - before.max().z() == dz;
    var corners = new ArrayList<String>();
    var min = corner("min", before.min(), after.min());
    var max = corner("max", before.max(), after.max());
    if (min != null) corners.add(min);
    if (max != null) corners.add(max);
    var detail = " (" + String.join(", ", corners) + ")";
    if (!sameSize) return "resized" + detail;
    var steps = new ArrayList<String>();
    if (dx != 0) steps.add(blocks(Math.abs(dx), dx > 0 ? "east" : "west"));
    if (dy != 0) steps.add(blocks(Math.abs(dy), dy > 0 ? "up" : "down"));
    if (dz != 0) steps.add(blocks(Math.abs(dz), dz > 0 ? "south" : "north"));
    return "moved " + String.join(" and ", steps) + detail;
  }

  private static String blocks(long count, String direction) {
    return count + (count == 1 ? " block " : " blocks ") + direction;
  }

  private static @Nullable String corner(String name, Point was, Point is) {
    if (was.equals(is)) return null;
    int differing =
        (was.x() != is.x() ? 1 : 0) + (was.y() != is.y() ? 1 : 0) + (was.z() != is.z() ? 1 : 0);
    if (differing == 1) {
      if (was.x() != is.x()) return name + " " + was.x() + " → " + is.x();
      if (was.y() != is.y()) return name + " " + was.y() + " → " + is.y();
      return name + " " + was.z() + " → " + is.z();
    }
    return name + " " + point(was) + " → " + point(is);
  }

  private static String point(Point point) {
    return point.x() + ", " + point.y() + ", " + point.z();
  }

  private static String valueChange(
      @Nullable MemberValue was, @Nullable MemberValue is, MemberType type) {
    if (type == MemberType.POSITIONS
        && was instanceof MemberValue.PositionsValue a
        && is instanceof MemberValue.PositionsValue b) {
      if (a.points().size() != b.points().size())
        return a.points().size() + " → " + b.points().size() + " points";
      int moved = 0;
      for (int i = 0; i < a.points().size(); i++)
        if (!a.points().get(i).equals(b.points().get(i))) moved++;
      return moved + (moved == 1 ? " point moved" : " points moved");
    }
    return text(was) + " → " + text(is);
  }

  private static String text(@Nullable MemberValue value) {
    return switch (value) {
      case null -> "not set";
      case MemberValue.IntegerValue n -> Long.toString(n.value());
      case MemberValue.NumberValue n -> n.spelling();
      case MemberValue.TextValue t -> t.text();
      case MemberValue.BoxValue b ->
          "min " + point(b.span().min()) + ", max " + point(b.span().max());
      case MemberValue.PositionsValue p ->
          p.points().size() + (p.points().size() == 1 ? " point" : " points");
      case MemberValue.ElementsValue e ->
          e.names().isEmpty() ? "none" : String.join(", ", e.names());
      case MemberValue.RecordsValue r ->
          r.rows().size() + (r.rows().size() == 1 ? " row" : " rows");
      case MemberValue.IntegersValue i -> i.toJson().toString();
      case MemberValue.PropertiesValue p -> p.text();
      case MemberValue.UnsupportedValue u -> String.valueOf(u.json());
    };
  }
}
