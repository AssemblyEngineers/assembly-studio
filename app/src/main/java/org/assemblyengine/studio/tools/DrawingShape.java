package org.assemblyengine.studio.tools;

import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;

/// The shape a retained element declares for its points. Without a closure rule and an effective
/// choice, the worker remains responsible for deciding whether it can edit the element.
public record DrawingShape(String word, boolean closed) {
  public static Optional<DrawingShape> read(WorkspaceClient.Members members) {
    var points = members.presentation().get("points");
    if (points == null) return Optional.empty();
    return points
        .closedWhen()
        .flatMap(rule ->
            effectiveChoice(members, rule.member())
                .map(choice -> new DrawingShape(choice.text(), rule.matches(choice))));
  }

  private static Optional<MemberValue.TextValue> effectiveChoice(
      WorkspaceClient.Members members, String name) {
    var choice =
        members.members().stream()
            .filter(member -> member.name().equals(name) && member.type() == MemberType.CHOICE)
            .findFirst();
    if (choice.isEmpty()) return Optional.empty();
    var facts = members.presentation().get(name);
    var value = choice.orElseThrow().written().map(Member.Written::value);
    if (facts != null) value = value.or(facts::defaultValue);
    return value
        .filter(MemberValue.TextValue.class::isInstance)
        .map(MemberValue.TextValue.class::cast);
  }

  public boolean accepts(ToolClient.ToolInfo tool) {
    return tool.gesture().orElse(null) instanceof ToolClient.Sequence sequence
        && sequence.closed() == closed;
  }
}
