package org.assemblyengine.studio.workspace;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient.Members;
import org.assemblyengine.studio.serve.WorkspaceClient.Settings;

/// Projects the two independently loaded inspector replies for one component. A level picker can
/// ask on each pointer move, so reuse the projection while the inspector keeps the same replies.
final class LevelSettingsBinding {
  private Members selection;
  private Settings site;
  private LevelSettings projection;

  Optional<LevelSettings> resolve(
      String component, String element, Members members, Settings settings) {
    var owner = members.element();
    if (!owner.component().equals(component) || !owner.name().equals(element))
      return Optional.empty();
    if (members != selection || settings != site) {
      var source = members.retained();
      var groupSource = settings.retained();
      if (source.compile() != groupSource.compile()
          || !source.snapshot().equals(groupSource.snapshot())
          || !source.versions().equals(groupSource.versions())) return Optional.empty();
      projection = project(members, settings);
      selection = members;
      site = settings;
    }
    return Optional.of(projection);
  }

  void clear() {
    selection = null;
    site = null;
    projection = null;
  }

  private static LevelSettings project(Members members, Settings settings) {
    var values = new LinkedHashMap<String, String>();
    for (var member : members.members()) {
      members.effective(member).ifPresent(value -> putScalar(values, member.name(), value));
    }
    var groups = new LinkedHashMap<String, Map<String, String>>();
    for (var group : settings.groups()) {
      if (!group.component().equals(members.element().component())) continue;
      var effective = new LinkedHashMap<String, String>();
      group
          .effective()
          .forEach((name, setting) ->
              setting.value().ifPresent(value -> putScalar(effective, name, value)));
      groups.put(group.group(), effective);
    }
    // Matching stale replies can still supply scalars for the retained text. Protection facts
    // require both replies to describe the current compile.
    return new LevelSettings(
        values,
        groups,
        members.retained().stale() || settings.retained().stale()
            ? Optional.empty()
            : settings.protections());
  }

  private static void putScalar(Map<String, String> fields, String name, MemberValue value) {
    switch (value) {
      case MemberValue.TextValue text -> fields.put(name, text.text());
      case MemberValue.NumberValue number -> fields.put(name, number.spelling());
      case MemberValue.IntegerValue integer -> fields.put(name, Long.toString(integer.value()));
      default -> {
        // Boxes, positions and lists are outside the level settings contract.
      }
    }
  }
}
