package org.assemblyengine.studio.workspace.inspector;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient.MemberFacts;
import org.jspecify.annotations.Nullable;

/// What the person sees each setting of one form hold: the reading that filled the form, overtaken
/// by what the form itself has saved since. A held edit is made only if the design still says so.
final class SeenValues {
  private final Map<String, Optional<MemberValue>> saved = new HashMap<>();

  /// What `member` shows as an edit of it is made. A save of it that lands while that edit waits is
  /// what the edit follows.
  Supplier<Optional<MemberValue>> of(String member, Optional<MemberValue> written) {
    var shown = saved.getOrDefault(member, written);
    return () -> saved.getOrDefault(member, shown);
  }

  void saved(String member, Optional<MemberValue> value) {
    saved.put(member, value);
  }

  /// A new reading filled the form.
  void clear() {
    saved.clear();
  }

  /// Whether `now` still says of a setting what the person saw. An unset setting shows what it
  /// inherits or defaults to, so that has to stand too.
  static boolean stands(
      Member saw,
      @Nullable MemberFacts sawFacts,
      Optional<MemberValue> value,
      Member now,
      @Nullable MemberFacts nowFacts) {
    return now.sameDeclarationAs(saw)
        && now.written().map(Member.Written::value).equals(value)
        && (value.isPresent() || Objects.equals(unset(sawFacts), unset(nowFacts)));
  }

  private static @Nullable Object unset(@Nullable MemberFacts facts) {
    return facts == null ? null : List.of(facts.inheritedValue(), facts.defaultValue());
  }
}
