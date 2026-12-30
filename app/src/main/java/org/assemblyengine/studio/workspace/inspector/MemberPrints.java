package org.assemblyengine.studio.workspace.inspector;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.jspecify.annotations.Nullable;

/// Which of an element's settings the host cannot print a value for, or cannot remove.
///
/// A recorded demo can print only the edits it recorded, so its other settings are read-only.
record MemberPrints(Set<String> cannotSet, Set<String> cannotRemove) {
  static final MemberPrints ALL = new MemberPrints(Set.of(), Set.of());

  static final String DEMO_CELLS_READ_ONLY = "Read-only demo settings. Open a local site to edit.";

  /// Asks `workspace` which of `reply`'s settings it can print at the reply's snapshot.
  static MemberPrints read(
      WorkspaceClient workspace,
      WorkspaceClient.ElementTarget target,
      WorkspaceClient.Members reply) {
    var cannotSet = new HashSet<String>();
    var cannotRemove = new HashSet<String>();
    var snapshot = reply.retained().snapshot();
    for (var member : reply.members()) {
      var name = member.name();
      if (!canPrintSet(workspace, target, snapshot, member)) cannotSet.add(name);
      if (!member.required() && !workspace.canPrint(PrintRequest.remove(target, name).at(snapshot)))
        cannotRemove.add(name);
    }
    return new MemberPrints(Set.copyOf(cannotSet), Set.copyOf(cannotRemove));
  }

  private static boolean canPrintSet(
      WorkspaceClient workspace,
      WorkspaceClient.ElementTarget target,
      String snapshot,
      Member member) {
    if (member.type() == MemberType.CHOICE)
      return member.words().stream()
          .anyMatch(word ->
              workspace.canPrint(
                  PrintRequest.set(target, member.name(), new MemberValue.TextValue(word))
                      .at(snapshot)));
    return workspace.canPrintSet(target, member.name(), snapshot);
  }

  @Nullable String unavailable(String member, boolean remove) {
    return (remove ? cannotRemove : cannotSet).contains(member) ? DEMO_CELLS_READ_ONLY : null;
  }

  /// Whether no setting of `members` can be changed at all.
  boolean readOnly(List<Member> members) {
    return !members.isEmpty()
        && members.stream()
            .allMatch(member ->
                cannotSet.contains(member.name())
                    && (member.required()
                        || member.written().isEmpty()
                        || cannotRemove.contains(member.name())));
  }
}
