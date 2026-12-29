package org.assemblyengine.studio.view3d;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Distinguishes additions from renames, moves and declarations that the engine first reads after
/// an error clears. The history belongs to one open site, independent of its camera.
public final class ElementDiscovery {
  /// An element without a lowered shape still has a name and a declaration. Its extent is null.
  public record Update(
      Map<String, @Nullable Extent> boxes,
      Set<String> missingSources,
      List<String> added,
      boolean current) {
    public Update {
      boxes = Collections.unmodifiableMap(new LinkedHashMap<>(boxes));
      missingSources = Set.copyOf(missingSources);
      added = List.copyOf(added);
    }
  }

  private record Location(Path path, int line, int column) {}

  private final Path site;
  private final Set<String> seen = new HashSet<>();
  private final Set<Path> unreadAtOpen = new HashSet<>();
  private final Map<String, Path> moves = new HashMap<>();
  private Map<Location, Element> previous = Map.of();
  private boolean initialized;

  public ElementDiscovery(Path site) {
    this.site = site;
  }

  /// An explicit Move block is worth showing even if the name was already visible elsewhere.
  public void moved(String name, Path file) {
    moves.put(name, site.resolve(file).normalize());
  }

  public Optional<Update> checked(LanguageServer server) {
    var state = server.state();
    if (state != LanguageServer.State.READY && state != LanguageServer.State.PAUSED
        || server.checkingDesign()) return Optional.empty();
    var errors = new HashSet<Path>();
    for (var finding : server.diagnostics()) {
      if (finding.error() && finding.file() != null)
        errors.add(site.resolve(finding.file()).normalize());
    }
    return checked(server.elements(), errors, server.designCurrent());
  }

  Optional<Update> checked(List<Element> elements, Set<Path> errors, boolean current) {
    // The first complete check establishes the baseline. Older retained bindings would make
    // pre-existing declarations look new once the engine finally reads the whole site.
    if (!initialized && !current) return Optional.empty();
    var places = new LinkedHashMap<Location, Element>();
    var boxes = new LinkedHashMap<String, @Nullable Extent>();
    for (var element : elements) {
      var file = site.resolve(element.path()).normalize();
      places.put(new Location(file, element.first(), element.firstCharacter()), element);
      boxes.put(element.name(), extent(element.box()));
    }
    if (!initialized) {
      initialized = true;
      seen.addAll(boxes.keySet());
      unreadAtOpen.addAll(errors);
      previous = places;
      return Optional.empty();
    }
    var missing = current ? Set.<String>of() : missingSources(places);
    var added = new ArrayList<String>();
    for (var entry : places.entrySet()) {
      var element = entry.getValue();
      if (!missing.contains(element.name())
          && shouldAnnounce(entry.getKey(), element, boxes.keySet())) added.add(element.name());
    }
    previous = places;
    unreadAtOpen.retainAll(errors);
    return Optional.of(new Update(boxes, missing, added, current));
  }

  private boolean shouldAnnounce(Location location, Element element, Set<String> names) {
    boolean first = seen.add(element.name());
    if (moves.remove(element.name(), location.path())) return true;
    if (!first || unreadAtOpen.contains(location.path())) return false;
    var last = previous.get(location);
    return last == null || names.contains(last.name()) || !sameShape(last, element);
  }

  private static boolean sameShape(Element left, Element right) {
    return Objects.equals(left.kind(), right.kind())
        && Objects.equals(left.component(), right.component())
        && Objects.equals(left.box(), right.box());
  }

  /// Undo can remove a file while the engine is still reporting its last good binding. Consult each
  /// file only once, and leave those names eligible for a later addition.
  private static Set<String> missingSources(Map<Location, Element> places) {
    var absent = new HashMap<Path, Boolean>();
    var missing = new HashSet<String>();
    places.forEach((location, element) -> {
      if (absent.computeIfAbsent(
          location.path(), file -> !Files.exists(file, LinkOption.NOFOLLOW_LINKS)))
        missing.add(element.name());
    });
    return missing;
  }

  private static @Nullable Extent extent(LanguageServer.@Nullable Box box) {
    return box == null
        ? null
        : new Extent(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
  }
}
