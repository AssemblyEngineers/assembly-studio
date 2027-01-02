package org.assemblyengine.studio.workspace.inspector;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ResourceIds;
import org.assemblyengine.studio.serve.ServeError;
import org.jspecify.annotations.Nullable;

/// The engine refused a value that holds a malformed resource id.
///
/// The engine's refusal names the setting but not the field or the reason. Studio reads both from
/// the declared types, and only after the refusal: the engine alone decides what it takes.
final class MalformedId extends RuntimeException {
  private final ServeError.Rejected refusal;

  private MalformedId(String sentence, ServeError.Rejected refusal) {
    super(sentence, refusal);
    this.refusal = refusal;
  }

  ServeError.Rejected refusal() {
    return refusal;
  }

  /// The failure to report for `failure`, which is itself unless the engine refused the value.
  static Throwable explain(Throwable failure, String sentence) {
    return InspectorEdits.unwrap(failure) instanceof ServeError.Rejected refusal
            && "Invalid value".equals(refusal.getMessage())
        ? new MalformedId(sentence, refusal)
        : failure;
  }

  /// A sentence about the first malformed id in `value`, or null if there is none.
  static @Nullable String in(
      MemberValue value, Member member, MemberPresentation.Provider presentations) {
    if (member.type() == MemberType.RESOURCE_ID)
      return malformed(value) ? "It " + ResourceIds.RULE + "." : null;
    if (!(value instanceof MemberValue.RecordsValue records)) return null;
    var presentation = presentations.member(member);
    for (int row = 0; row < records.rows().size(); row++)
      for (var field : ids(member))
        if (malformed(records.rows().get(row).get(field.name())))
          return presentation.rowName(row)
              + ": "
              + presentation.field(field.name()).label()
              + " "
              + ResourceIds.RULE
              + ".";
    return null;
  }

  private static List<Member.Field> ids(Member member) {
    return member.fields().stream().filter(f -> f.type() == MemberType.RESOURCE_ID).toList();
  }

  private static boolean malformed(@Nullable MemberValue value) {
    return value instanceof MemberValue.TextValue id && !ResourceIds.valid(id.text());
  }

  String sentence() {
    return Objects.requireNonNull(getMessage());
  }
}
