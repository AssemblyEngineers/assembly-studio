package org.assemblyengine.studio.view3d;

import java.util.Objects;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.Members;
import org.jspecify.annotations.Nullable;

/// The declaration and value a grip edit expects to see on its next inspection.
record GripInspection(ElementTarget target, Members origin, TypedHandles.Change change) {
  enum Match {
    WITHDRAWN,
    ORIGINAL,
    EDITED,
    UNRELATED
  }

  Match compare(@Nullable ElementTarget nextTarget, @Nullable Members next) {
    if (next == null) return Match.WITHDRAWN;
    if (!target.equals(nextTarget)
        || !origin.element().equals(next.element())
        || !origin.presentation().equals(next.presentation())) return Match.UNRELATED;
    if (origin.retained().versions().equals(next.retained().versions())
        && origin.members().equals(next.members())) return Match.ORIGINAL;
    return onlyEditedFileAdvanced(next) && matchesEditedDeclaration(next)
        ? Match.EDITED
        : Match.UNRELATED;
  }

  private boolean onlyEditedFileAdvanced(Members next) {
    var before = origin.retained().versions();
    var after = next.retained().versions();
    var file = target.path();
    if (!before.keySet().equals(after.keySet())
        || !before.containsKey(file)
        // The key sets are equal and hold the file.
        || Objects.requireNonNull(after.get(file)) <= before.get(file)) return false;
    return before.entrySet().stream()
        .allMatch(entry ->
            entry.getKey().equals(file) || entry.getValue().equals(after.get(entry.getKey())));
  }

  private boolean matchesEditedDeclaration(Members next) {
    if (origin.members().size() != next.members().size()) return false;
    boolean foundEditedMember = false;
    for (int i = 0; i < origin.members().size(); i++) {
      var old = origin.members().get(i);
      var current = next.members().get(i);
      if (!old.sameDeclarationAs(current)) return false;
      // The complete written value binds a positional index to its point or record.
      boolean edited = old.name().equals(change.member());
      foundEditedMember |= edited;
      var expected =
          edited ? change.value() : old.written().map(Member.Written::value).orElse(null);
      if (!Objects.equals(expected, current.written().map(Member.Written::value).orElse(null)))
        return false;
    }
    return foundEditedMember;
  }
}
