package org.assemblyengine.studio.workspace.inspector;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.api.Jobs.Box;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient.Members;
import org.assemblyengine.studio.serve.WorkspaceClient.Settings;
import org.jspecify.annotations.Nullable;

/// Projects the two independently loaded inspector replies for one component. A level picker can
/// ask on each pointer move, so reuse the projection while the inspector keeps the same replies.
final class LevelSettingsBinding {
  private @Nullable Members selection;
  private @Nullable Settings site;
  private @Nullable LevelSettings projection;

  Optional<LevelSettings> resolve(
      String component,
      String element,
      Members members,
      Settings settings,
      boolean bindingCurrent) {
    var owner = members.element();
    if (!owner.component().equals(component) || !owner.name().equals(element))
      return Optional.empty();
    // The opt-in list certifies known protections for its binding. A finding can mark that same
    // binding stale, and an overtaken binding can still supply scalars from its retained text.
    Optional<List<Box>> protections = bindingCurrent ? settings.protections() : Optional.empty();
    if (members != selection
        || settings != site
        || projection == null
        || !projection.protections().equals(protections)) {
      var source = members.retained();
      var groupSource = settings.retained();
      if (source.compile() != groupSource.compile()
          || !source.snapshot().equals(groupSource.snapshot())
          || !source.versions().equals(groupSource.versions())) return Optional.empty();
      projection = project(members, settings, protections);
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

  private static LevelSettings project(
      Members members, Settings settings, Optional<List<Box>> protections) {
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
    return new LevelSettings(values, groups, protections);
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
