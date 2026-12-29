package org.assemblyengine.studio.lsp;

import static org.assemblyengine.studio.lsp.LspValues.integer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.ElementKey;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;
import org.jspecify.annotations.Nullable;

/// The retained engine binding and its freshness. A refresh can report an older binding while a
/// check is outstanding or has findings. The file versions identify the text it used.
final class ElementSnapshot {
  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
  static final ElementSnapshot EMPTY =
      new ElementSnapshot(new Binding(null, Map.of(), Map.of()), true);

  private final Binding binding;
  private final boolean stale;

  private ElementSnapshot(Binding binding, boolean stale) {
    this.binding = binding;
    this.stale = stale;
  }

  static ElementSnapshot decode(Object value) {
    var root = Json.object(value);
    var snapshot = snapshot(root.get("snapshot"));
    if (!(root.get("stale") instanceof Boolean stale))
      throw new IllegalArgumentException("Invalid snapshot");
    // Refused before the other members are asked for, which an empty reply like this may leave out.
    if (snapshot == null && !stale) throw new IllegalArgumentException("Invalid empty snapshot");
    var rows = Json.array(Objects.requireNonNull(root.get("elements"), "Missing member"));
    var versions = Json.object(Objects.requireNonNull(root.get("versions"), "Missing member"));
    if (snapshot == null) {
      if (!rows.isEmpty() || !versions.isEmpty())
        throw new IllegalArgumentException("Invalid empty snapshot");
      return EMPTY;
    }

    versions.keySet().forEach(ElementSnapshot::requireCanonicalPath);
    var elements = new LinkedHashMap<ElementKey, Declaration>();
    for (var row : rows) {
      var declaration = declaration(Json.object(Objects.requireNonNull(row, "Missing member")));
      var element = declaration.element();
      var key = new ElementKey(element.path(), element.first(), element.firstCharacter(), snapshot);
      if (elements.putIfAbsent(key, declaration) != null)
        throw new IllegalArgumentException("Duplicate identity");
    }
    return new ElementSnapshot(new Binding(snapshot, decodeVersions(versions), elements), stale);
  }

  Binding binding() {
    return binding;
  }

  @Nullable String snapshot() {
    return binding.snapshot;
  }

  Map<String, Integer> versions() {
    return binding.versions;
  }

  boolean stale() {
    return stale;
  }

  List<Element> elements() {
    return binding.elements;
  }

  List<ElementKey> keys() {
    return binding.keys;
  }

  boolean contains(ElementKey key) {
    return binding.byKey.containsKey(key);
  }

  @Nullable ElementKey uniqueKey(@Nullable String name) {
    return name == null ? null : binding.uniqueNames.get(name);
  }

  boolean lowered(ElementKey key) {
    var declaration = binding.byKey.get(key);
    return declaration != null && declaration.lowered();
  }

  ElementSnapshot asStale() {
    return stale ? this : new ElementSnapshot(binding, true);
  }

  /// Compare the whole binding at refresh so cell reads can check its identity by reference. A
  /// change in freshness alone leaves both acquired and outstanding reads valid.
  ElementSnapshot retainingBindingFrom(ElementSnapshot previous) {
    if (!binding.matches(previous.binding)) return this;
    return stale == previous.stale ? previous : new ElementSnapshot(previous.binding, stale);
  }

  /// The wire reply omits the declaration, so the caller first checks the binding it requested.
  ElementCells cells(CellResponse response) throws IOException {
    var declaration = binding.byKey.get(response.key());
    if (declaration == null) throw ServeRefusal.superseded();
    if (!binding.versions.equals(response.versions()) || !response.hasStaleFlag())
      throw new IOException("Mismatched cell versions");
    if (!declaration.lowered()) throw new IOException("Element was not lowered");
    return new ElementCells(declaration.element().name(), binding.versions, response.runs());
  }

  /// Reads a reply to `ae/elementCells` for `key`, as [CellResponse#decode] does.
  @FunctionalInterface
  interface CellDecoding {
    CellResponse decode(ElementKey key, Object value) throws ServeRefusal;
  }

  /// The result names its binding by digest. The requested path and start identify the declaration,
  /// so the name for the resulting cells comes from the view that accepts them.
  record CellResponse(
      ElementKey key, Map<String, Integer> versions, List<Run> runs, boolean hasStaleFlag) {
    CellResponse {
      versions = Map.copyOf(versions);
      runs = List.copyOf(runs);
    }

    static CellResponse decode(ElementKey key, Object value) throws ServeRefusal {
      var root = Json.object(value);
      if (!key.snapshot().equals(root.get("snapshot"))) throw ServeRefusal.superseded();
      var runs = new ArrayList<Run>();
      for (var row : Json.array(Objects.requireNonNull(root.get("runs"), "Missing member")))
        runs.add(run(Json.object(Objects.requireNonNull(row, "Missing member"))));
      // The binding can become stale between the two replies without changing its versions.
      return new CellResponse(
          key,
          decodeVersions(
              Json.object(Objects.requireNonNull(root.get("versions"), "Missing member"))),
          runs,
          root.get("stale") instanceof Boolean);
    }
  }

  /// One continuously retained binding. It has reference identity, even if a later report restores
  /// its contents after a different binding was published.
  static final class Binding {
    private final @Nullable String snapshot;
    private final Map<String, Integer> versions;
    private final List<Element> elements;
    private final List<ElementKey> keys;
    private final Map<ElementKey, Declaration> byKey;
    private final Map<String, ElementKey> uniqueNames;

    private Binding(
        @Nullable String snapshot,
        Map<String, Integer> versions,
        Map<ElementKey, Declaration> ordered) {
      this.snapshot = snapshot;
      this.versions = versions;
      // Both public lists retain the same engine order from the checked identity map.
      elements = ordered.values().stream().map(Declaration::element).toList();
      keys = List.copyOf(ordered.keySet());
      byKey = Map.copyOf(ordered);
      var names = new HashMap<String, ElementKey>();
      var ambiguous = new HashSet<String>();
      ordered.forEach((key, declaration) -> {
        var name = declaration.element().name();
        if (names.putIfAbsent(name, key) != null) ambiguous.add(name);
      });
      names.keySet().removeAll(ambiguous);
      uniqueNames = Map.copyOf(names);
    }

    private boolean matches(Binding previous) {
      return this == previous
          || (Objects.equals(snapshot, previous.snapshot)
              && versions.equals(previous.versions)
              && keys.equals(previous.keys)
              && byKey.equals(previous.byKey));
    }
  }

  private record Declaration(Element element, boolean lowered) {}

  private static @Nullable String snapshot(@Nullable Object value) {
    if (value == null) return null;
    if (value instanceof String digest && DIGEST.matcher(digest).matches()) return digest;
    throw new IllegalArgumentException("Invalid snapshot");
  }

  private static Map<String, Integer> decodeVersions(Map<String, @Nullable Object> values) {
    var versions = new HashMap<String, Integer>();
    values.forEach((path, value) -> versions.put(path, integer(value)));
    return Map.copyOf(versions);
  }

  private static Declaration declaration(Map<String, @Nullable Object> row) {
    if (!(row.get("name") instanceof String name)
        || !(row.get("kind") instanceof String kind)
        || !(row.get("component") instanceof String component)
        || !(row.get("path") instanceof String path)
        || !(row.get("lowered") instanceof Boolean lowered))
      throw new IllegalArgumentException("Invalid element");
    requireCanonicalPath(path);
    var range = Json.object(Objects.requireNonNull(row.get("range"), "Missing member"));
    var start = Position.decode(range.get("start"));
    var end = Position.decode(range.get("end"));
    if (end.precedes(start)) throw new IllegalArgumentException("Invalid range");
    var box = elementBox(row, lowered);
    var element =
        new Element(
            name,
            kind,
            component,
            path,
            start.line(),
            end.line(),
            box,
            start.character(),
            end.character(),
            decodeTaken(row.get("taken"), lowered));
    return new Declaration(element, lowered);
  }

  private static void requireCanonicalPath(String spelling) {
    var normalized = Path.of(spelling).normalize();
    if (normalized.startsWith("..")) throw new IllegalArgumentException("Document outside site");
    // The empty relative path is the site folder. The wire names files exactly as discovered.
    if (spelling.isEmpty()
        || normalized.getRoot() != null
        || !SitePath.slashed(normalized).equals(spelling))
      throw new IllegalArgumentException("Invalid path");
  }

  private record Position(int line, int character) {
    static Position decode(@Nullable Object value) {
      var position = Json.object(Objects.requireNonNull(value, "Missing member"));
      var line = integer(position.get("line"));
      var character = integer(position.get("character"));
      if (line < 0 || character < 0) throw new IllegalArgumentException("Invalid range");
      return new Position(line, character);
    }

    boolean precedes(Position other) {
      return line < other.line || (line == other.line && character < other.character);
    }
  }

  private static @Nullable Box elementBox(Map<String, @Nullable Object> element, boolean lowered) {
    if (!element.containsKey("box")) return null;
    if (!lowered) throw new IllegalArgumentException("Invalid box");
    var value = element.get("box");
    if (value == null) return null;
    if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException("Invalid box");
    var box = Json.object(value);
    var min = Corner.decode(box.get("min"));
    var max = Corner.decode(box.get("max"));
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z())
      throw new IllegalArgumentException("Invalid box");
    return new Box(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
  }

  private record Corner(int x, int y, int z) {
    static Corner decode(@Nullable Object value) {
      var coordinates = Json.array(Objects.requireNonNull(value, "Missing member"));
      if (coordinates.size() != 3) throw new IllegalArgumentException("Invalid box");
      return new Corner(
          integer(coordinates.get(0)), integer(coordinates.get(1)), integer(coordinates.get(2)));
    }
  }

  private static Run run(Map<String, @Nullable Object> row) {
    var block = row.get("block");
    if (!(row.get("role") instanceof String role) || !validBlock(role, block))
      throw new IllegalArgumentException("Invalid cell run");
    int x = integer(row.get("x"));
    int length = integer(row.get("length"));
    // Run.lastX() is an int and is used as the inclusive end by callers.
    if (length <= 0 || (long) x + length - 1 > Integer.MAX_VALUE)
      throw new IllegalArgumentException("Invalid cell run");
    return new Run(
        integer(row.get("y")),
        integer(row.get("z")),
        x,
        length,
        role,
        (@Nullable String) block,
        takenBy(row.get("takenBy")));
  }

  /// The wire omits `takenBy` for cells the element keeps, so absence decodes to null.
  private static @Nullable String takenBy(@Nullable Object value) {
    if (value == null) return null;
    if (value instanceof String by && !by.isEmpty()) return by;
    throw new IllegalArgumentException("Invalid cell run");
  }

  /// The wire omits `taken` for an element that lost nothing, and never sends it empty.
  private static List<Taken> decodeTaken(@Nullable Object value, boolean lowered) {
    if (value == null) return List.of();
    if (!lowered) throw new IllegalArgumentException("Invalid taken");
    var taken = new ArrayList<Taken>();
    for (var row : Json.array(value)) {
      var entry = Json.object(Objects.requireNonNull(row, "Missing member"));
      int cells = integer(entry.get("cells"));
      if (!(entry.get("by") instanceof String by) || by.isEmpty() || cells < 1)
        throw new IllegalArgumentException("Invalid taken");
      taken.add(new Taken(by, cells));
    }
    if (taken.isEmpty()) throw new IllegalArgumentException("Invalid taken");
    return taken;
  }

  private static boolean validBlock(String role, @Nullable Object block) {
    return switch (role) {
      case "adopt" -> block == null;
      case "clear" -> "minecraft:air".equals(block);
      case "write" -> block instanceof String name && !name.isEmpty();
      default -> false;
    };
  }
}
