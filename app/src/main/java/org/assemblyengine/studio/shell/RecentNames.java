package org.assemblyengine.studio.shell;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The name each recent site is listed under.
///
/// A site is known by its folder name. When two listed sites share one, the name of the folder
/// above each is added, so a person can tell `pavilion (client-a)` from `pavilion (client-b)`
/// without reading the path.
final class RecentNames {
  private RecentNames() {}

  static Map<Path, String> of(List<Path> sites) {
    var counts = new HashMap<String, Integer>();
    for (var site : sites) counts.merge(folderName(site), 1, Integer::sum);
    var names = new HashMap<Path, String>();
    for (var site : sites) {
      var name = folderName(site);
      var parent = site.getParent() == null ? null : site.getParent().getFileName();
      names.put(
          site,
          Objects.requireNonNull(counts.get(name)) > 1 && parent != null
              ? name + " (" + parent + ")"
              : name);
    }
    return names;
  }

  private static String folderName(Path site) {
    var name = site.getFileName();
    return name == null ? site.toString() : name.toString();
  }
}
