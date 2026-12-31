package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.jspecify.annotations.Nullable;

/// The source and dependency paths behind a catalog's design comparisons. A write to a folder can
/// replace any input below it. Sort paths during the read so finding those inputs needs only a
/// prefix lookup and visits to the matching entries.
public final class PlanInputScope {
  public static final PlanInputScope EMPTY = new PlanInputScope(List.of(), List.of());

  private final @Nullable String assembly;
  private final NavigableSet<String> sources = new TreeSet<>();
  private final Set<String> plans = new HashSet<>();
  private final NavigableMap<String, Set<String>> byDependency = new TreeMap<>();

  PlanInputScope(List<Path> designs, List<SiteArtifacts.Plan> saved) {
    this(null, designs, saved);
  }

  PlanInputScope(@Nullable WorldFormat world, List<Path> designs, List<SiteArtifacts.Plan> saved) {
    assembly = world == null ? null : world.assembly();
    if (assembly == null) sources.add("ae.lock");
    else {
      sources.add("world.ae");
      sources.add(assembly + "/assembly.ae");
      sources.add("world.lock");
      sources.add(".ae-world/format.json");
      sources.add(".ae-world/bindings/" + assembly + ".json");
      sources.add(assembly + "/data/solved");
    }
    for (var design : designs) sources.add(SitePath.slashed(design));
    for (var plan : saved) {
      var inputs = plan.designInputs();
      if (inputs == null || plan.historical()) continue;
      plans.add(plan.id());
      for (var data : inputs.dataFiles())
        byDependency.computeIfAbsent(data, ignored -> new HashSet<>()).add(plan.id());
    }
  }

  /// Source selection and the root lock are common to every plan. Only the validated manifest can
  /// make a data file an input to a particular plan.
  public Set<String> affected(Path root, @Nullable List<Path> changed) {
    if (changed == null) return Set.copyOf(plans);
    var affected = new HashSet<String>();
    for (var written : changed) {
      var path = root.resolve(written).normalize();
      if (!path.startsWith(root)) continue;
      var relative = root.relativize(path);
      var name = SitePath.slashed(relative);
      if (name.isEmpty() || isDesign(relative) || touchesSource(name)) return Set.copyOf(plans);
      collectDependencies(name, affected);
    }
    return affected;
  }

  private boolean isDesign(Path relative) {
    if (assembly == null) return DemoSite.isDesignFilePath(relative);
    return relative.startsWith(assembly)
        && relative.getNameCount() > 1
        && DemoSite.isDesignFilePath(relative.subpath(1, relative.getNameCount()));
  }

  private boolean touchesSource(String name) {
    if (assembly != null
        && (name.startsWith(assembly + "/data/solved/")
            || name.equals(".ae-world/libraries")
            || name.startsWith(".ae-world/libraries/"))) return true;
    if (sources.contains(name)) return true;
    var prefix = name + "/";
    var first = sources.ceiling(prefix);
    return first != null && first.startsWith(prefix);
  }

  private void collectDependencies(String name, Set<String> affected) {
    var exact = byDependency.get(name);
    if (exact != null) affected.addAll(exact);
    var prefix = name + "/";
    for (var entry : byDependency.tailMap(prefix, true).entrySet()) {
      if (!entry.getKey().startsWith(prefix)) break;
      affected.addAll(entry.getValue());
    }
  }
}
