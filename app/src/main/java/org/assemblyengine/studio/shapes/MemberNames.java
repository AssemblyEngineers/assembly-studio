package org.assemblyengine.studio.shapes;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// Default builder-facing names when a member declares no presentation label or singular.
public final class MemberNames {
  private MemberNames() {}

  public static String label(String name) {
    String words = name.replace('_', ' ');
    return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  public static String label(String name, Optional<String> label) {
    return label.orElseGet(() -> label(name));
  }

  public static String singular(String label) {
    return label.endsWith("s") ? label.substring(0, label.length() - 1) : label;
  }

  public static String singular(String label, Optional<String> singular) {
    return singular.orElseGet(() -> singular(label));
  }

  public static String address(WorkspaceClient.Members reply, DesignAddress address) {
    return address.part() == null ? address.element() : address(reply, address.part());
  }

  public static String address(WorkspaceClient.Members reply, ShapeId part) {
    return address(reply, part, name -> true);
  }

  public static String address(
      WorkspaceClient.Members reply, ShapeId part, Predicate<String> knownElement) {
    var facts = reply.presentation().get(part.member());
    String name = facts == null ? label(part.member()) : label(part.member(), facts.label());
    if (part.row() < 0) return name;
    String row =
        (facts == null ? singular(name) : singular(name, facts.singular()))
            + " "
            + (part.row() + 1);
    for (var member : reply.members()) {
      if (!member.name().equals(part.member())) continue;
      var reference = referenceAt(member, part.row());
      if (reference != null) return referenceRow(reference, row, knownElement);
      return fieldAddress(member, part.field(), facts, row);
    }
    return row;
  }

  private static @Nullable String referenceAt(Member member, int row) {
    if (member.type() != MemberType.ELEMENTS) return null;
    var value = member.written().map(Member.Written::value).orElse(null);
    if (value instanceof MemberValue.ElementsValue refs && row < refs.names().size())
      return refs.names().get(row);
    return null;
  }

  private static String fieldAddress(
      Member member,
      @Nullable String name,
      WorkspaceClient.@Nullable MemberFacts facts,
      String row) {
    if (name == null) return row;
    for (var field : member.fields()) {
      if (!field.name().equals(name)) continue;
      // A geometry field is presented as the row itself in the Inspector.
      if (field.type() == MemberType.BOX || field.type() == MemberType.POSITIONS) return row;
      var presentation = facts == null ? null : facts.fields().get(name);
      return row + " › " + (presentation == null ? label(name) : label(name, presentation.label()));
    }
    return row;
  }

  public static String referenceRow(
      String reference, String numbered, Predicate<String> knownElement) {
    if (reference.isBlank()) return numbered;
    return knownElement.test(reference) ? reference : reference + " (no such element)";
  }

  public static String pickLevel(String name) {
    return "Pick " + name.toLowerCase(Locale.ROOT);
  }

  static String shape(WorkspaceClient.Members reply, Member member, boolean row) {
    var facts = reply.presentation().get(member.name());
    String label = facts == null ? label(member.name()) : label(member.name(), facts.label());
    if (!row) return label;
    return facts == null ? singular(label) : singular(label, facts.singular());
  }
}
