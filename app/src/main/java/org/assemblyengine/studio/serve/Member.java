package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// A member an element's kind or a settings group declares, with the value the site gives it.
///
/// @param required whether a block of the kind must set the member
/// @param words the words of a `CHOICE`, empty for any other type
/// @param fields the fields of a `RECORDS`, empty for any other type
/// @param written the value and where it is written, or empty when the site does not set the member
public record Member(
    String name,
    MemberType type,
    boolean required,
    List<String> words,
    List<Field> fields,
    Optional<Written> written) {
  public Member {
    words = List.copyOf(words);
    fields = List.copyOf(fields);
  }

  /// A declaration can survive a change to the written value or its source range. Callers restoring
  /// an edit or selection must validate that written binding separately.
  public boolean sameDeclarationAs(Member other) {
    return name.equals(other.name)
        && type == other.type
        && required == other.required
        && words.equals(other.words)
        && fields.equals(other.fields);
  }

  /// A field of a `RECORDS` member. A descriptor without `presence` is required.
  public record Field(String name, MemberType type, boolean required, List<String> words) {
    public Field {
      words = List.copyOf(words);
    }
  }

  /// A value in the site's text.
  ///
  /// @param range from the first character of the value to the character after its last, or null in
  ///   a declaration a form made for a value the design does not write yet
  public record Written(MemberValue value, WorkspaceEdit.@Nullable Range range) {}

  static Member of(Object json) {
    var type = MemberType.of(Wire.string(json, "type"));
    var fields = new ArrayList<Field>();
    if (Json.object(json).get("fields") != null)
      for (Object item : Wire.array(json, "fields"))
        fields.add(
            new Field(
                Wire.string(item, "name"),
                MemberType.of(Wire.string(item, "type")),
                !Json.object(item).containsKey("presence"),
                Wire.strings(item, "words")));
    Optional<Written> written = Optional.empty();
    if (Json.object(json).get("value") != null)
      written =
          Optional.of(
              new Written(
                  MemberValue.of(type, fields, Wire.value(json, "value")),
                  WorkspaceEdit.Range.of(Wire.value(json, "range"))));
    return new Member(
        Wire.string(json, "name"),
        type,
        "required".equals(Wire.string(json, "presence")),
        Wire.strings(json, "words"),
        fields,
        written);
  }
}
