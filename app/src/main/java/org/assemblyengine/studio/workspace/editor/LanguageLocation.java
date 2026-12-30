package org.assemblyengine.studio.workspace.editor;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Location;
import org.jspecify.annotations.Nullable;

/// A semantic destination inside the site. Its range still needs the destination's actual text.
public record LanguageLocation(Path file, LanguageRange range) {
  static List<LanguageLocation> read(Path root, @Nullable Object reply) {
    var locations =
        reply instanceof List<?> list ? list : reply == null ? List.of() : List.of(reply);
    var destinations = new ArrayList<LanguageLocation>(locations.size());
    for (var item : locations) {
      var location = readLocation(root, item);
      if (location != null) destinations.add(location);
    }
    return List.copyOf(destinations);
  }

  private static @Nullable LanguageLocation readLocation(Path root, @Nullable Object item) {
    if (!(item instanceof Map<?, ?> map) || !(map.get("uri") instanceof String uri)) return null;
    var range = LanguageRange.read(map.get("range"));
    if (range == null) return null;
    try {
      var address = URI.create(uri);
      if (!"file".equalsIgnoreCase(address.getScheme())) return null;
      var path = Path.of(address).toAbsolutePath().normalize();
      return path.startsWith(root) && !path.equals(root)
          ? new LanguageLocation(root.relativize(path), range)
          : null;
    } catch (IllegalArgumentException | SecurityException invalid) {
      return null;
    }
  }

  Location destination() {
    return new Location(file, range.start().line() + 1, range.start().column() + 1);
  }

  String label() {
    var destination = destination();
    return file + ":" + destination.line() + ":" + destination.column();
  }
}
