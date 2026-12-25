package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/// Checks selected directory bytes and static relationships without establishing freshness.
final class PlanDirectoryInspection {
  private static final int MAX_FILE_BYTES = 1_048_576;
  // `floating.json` is not split by chunk as the cell files are, and it lists every cell of each
  // thing the plan leaves in the air, written by the plan or not. A small change under a large
  // overhang can therefore make it far larger than any other plan file.
  private static final int MAX_FLOATING_BYTES = 16 * MAX_FILE_BYTES;
  private static final long MAX_TOTAL_BYTES = 67_108_864;
  private static final int MAX_ENTRIES = 10_000;
  static final int MAX_CELLS = 4096;

  sealed interface Result permits Accepted, Failure {}

  record Accepted(
      List<String> views, PlanCells.Result cells, Optional<PlanInspection.Staging> staging)
      implements Result {
    Accepted {
      views = List.copyOf(views);
    }
  }

  record Failure(PlanInspection.Status status, String reason) implements Result {}

  private PlanDirectoryInspection() {}

  /// An unlisted folder leaves the plan intact only when all its descendants are folders.
  static boolean holdsNoFile(Path folder) throws IOException {
    try {
      return unlistedFile(folder, "", new EntryBudget()) == null;
    } catch (ArtifactJson.LimitException tooMany) {
      return false;
    }
  }

  private static Failure unlistedFile(Path folder, String relative, EntryBudget entries)
      throws IOException {
    try (var children = Files.newDirectoryStream(folder)) {
      for (Path child : children) {
        entries.visit();
        String path = relative + "/" + child.getFileName();
        if (Files.isSymbolicLink(child))
          return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan directory");
        if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
          return failure(PlanInspection.Status.MALFORMED, "Unlisted plan file: " + path);
        var inner = unlistedFile(child, path, entries);
        if (inner != null) return inner;
      }
    }
    return null;
  }

  static Failure inspect(Path directory, Map<?, ?> manifest) throws IOException {
    return inspectContents(directory, manifest) instanceof Failure failure ? failure : null;
  }

  static Result inspectContents(Path directory, Map<?, ?> manifest) throws IOException {
    return inspectContents(directory, manifest, null);
  }

  /// Callers validate the manifest schema first, which restricts every companion path.
  static Result inspectContents(Path directory, Map<?, ?> manifest, Consumer<Map<?, ?>> changes)
      throws IOException {
    if (!matchesIdentity(manifest))
      return failure(PlanInspection.Status.MALFORMED, "Plan ID does not match manifest identity");

    var files = new PlanFiles((Map<?, ?>) manifest.get("files"));
    Failure layoutFailure = files.checkLayout(directory);
    if (layoutFailure != null) return layoutFailure;

    var companions = new Companions(manifest, changes);
    // Check in lexical order so the first diagnostic and the order of projected cells stay stable.
    for (String relative : files.actual) {
      Failure invalid =
          companions.inspect(directory.resolve(relative), relative, files.fingerprint(relative));
      if (invalid != null) return invalid;
    }
    return companions.finish();
  }

  private static boolean matchesIdentity(Map<?, ?> manifest) {
    // A later compile can return the same plan for a different snapshot or engine build.
    var identity = new LinkedHashMap<Object, Object>(manifest);
    identity.remove("plan_id");
    identity.remove("info");
    return manifest
        .get("plan_id")
        .equals(
            "p-"
                + digest(CanonicalJson.encode(identity).getBytes(StandardCharsets.UTF_8))
                    .substring(0, 16));
  }

  /// Counts every enumerated entry, including folders inspected only to prove they are empty.
  private static final class EntryBudget {
    private int count;

    void visit() throws ArtifactJson.LimitException {
      if (++count > MAX_ENTRIES) throw new ArtifactJson.LimitException("Plan exceeds entry limit");
    }
  }

  private static final class PlanFiles {
    private final Map<?, ?> declared;
    private final TreeSet<String> actual = new TreeSet<>();
    private final EntryBudget entries = new EntryBudget();

    PlanFiles(Map<?, ?> declared) {
      this.declared = declared;
    }

    String fingerprint(String relative) {
      return (String) declared.get(relative);
    }

    Failure checkLayout(Path directory) throws IOException {
      try (var roots = Files.newDirectoryStream(directory)) {
        for (Path entry : roots) {
          entries.visit();
          Failure invalid = checkRoot(entry);
          if (invalid != null) return invalid;
        }
      }
      if (!actual.equals(declared.keySet()))
        return failure(PlanInspection.Status.PARTIAL, "Declared plan file is absent");
      return null;
    }

    private Failure checkRoot(Path entry) throws IOException {
      if (Files.isSymbolicLink(entry))
        return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan directory");
      String name = entry.getFileName().toString();
      if (Set.of("renders", "ir").contains(name)) {
        // Their contents belong to independent readers.
        return Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
            ? null
            : failure(PlanInspection.Status.UNREADABLE, "Plan auxiliary path is not a directory");
      }
      if (Set.of("cells", "reports").contains(name)) return checkGroup(entry, name);
      if (!declared.containsKey(name) && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
        return unlistedFile(entry, name, entries);
      return checkFile(entry, name);
    }

    private Failure checkGroup(Path group, String name) throws IOException {
      if (!Files.isDirectory(group, LinkOption.NOFOLLOW_LINKS))
        return failure(PlanInspection.Status.UNREADABLE, "Plan file group is not a directory");
      try (var children = Files.newDirectoryStream(group)) {
        for (Path child : children) {
          entries.visit();
          if (Files.isSymbolicLink(child))
            return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan file group");
          String relative = name + "/" + child.getFileName();
          Failure invalid =
              Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                  ? unlistedFile(child, relative, entries)
                  : checkFile(child, relative);
          if (invalid != null) return invalid;
        }
      }
      return null;
    }

    private Failure checkFile(Path file, String relative) {
      if (relative.endsWith(".gz"))
        return failure(PlanInspection.Status.MALFORMED, PlanManifestSchema.retiredLayout(relative));
      boolean isManifest = relative.equals("manifest.json");
      if (!isManifest && !declared.containsKey(relative))
        return failure(PlanInspection.Status.MALFORMED, "Unlisted plan file: " + relative);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        return failure(
            PlanInspection.Status.UNREADABLE, "Plan entry is not a regular file: " + relative);
      if (!isManifest) actual.add(relative);
      return null;
    }
  }

  private static final class Companions {
    private final PlanRelationships relationships;
    private final Consumer<Map<?, ?>> changes;
    private final SchematicCells schematic;
    // RenderInputs.views at the pinned contract adds these even without views.json.
    private final TreeSet<String> views = new TreeSet<>(List.of("iso", "top"));
    private long total;

    Companions(Map<?, ?> manifest, Consumer<Map<?, ?>> changes) {
      relationships = new PlanRelationships(manifest);
      this.changes = changes;
      schematic = changes == null ? new SchematicCells() : null;
    }

    Failure inspect(Path file, String relative, String fingerprint) throws IOException {
      int limit = relative.equals("floating.json") ? MAX_FLOATING_BYTES : MAX_FILE_BYTES;
      byte[] bytes = readBytes(file, relative, limit);
      Object value = ArtifactJson.parse(ArtifactJson.decode(bytes, limit));
      if (relative.startsWith("reports/") && !(value instanceof Map<?, ?>))
        return failure(PlanInspection.Status.MALFORMED, "Plan report must be an object");
      if (!fingerprint.equals("sha256:" + digest(bytes)))
        return failure(
            PlanInspection.Status.MALFORMED, "Plan file fingerprint mismatch: " + relative);
      validate(relative, value);
      return null;
    }

    private byte[] readBytes(Path file, String relative, int limit) throws IOException {
      byte[] bytes;
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readNBytes(limit + 1);
      }
      if (bytes.length > limit)
        throw new ArtifactJson.LimitException(
            "Plan file is larger than " + limit / MAX_FILE_BYTES + " MB: " + relative);
      total += bytes.length;
      if (total > MAX_TOTAL_BYTES)
        throw new ArtifactJson.LimitException("Plan exceeds total byte limit");
      return bytes;
    }

    private void validate(String relative, Object value) {
      switch (relative) {
        case "registry.json" -> RegistrySchema.validate(value);
        case "order.json" -> {
          PlanCompanionSchema.order(value);
          relationships.order(value);
        }
        case "stages.json" -> {
          PlanCompanionSchema.stages(value);
          relationships.stages(value);
        }
        case "floating.json" -> {
          PlanCompanionSchema.floating(value);
          relationships.floating(value);
        }
        case "views.json" -> {
          PlanCompanionSchema.views(value);
          for (Object view : (List<?>) ((Map<?, ?>) value).get("views"))
            views.add((String) ((Map<?, ?>) view).get("name"));
        }
        case "downgrades.json" -> PlanCompanionSchema.downgrades(value);
        default -> {
          if (relative.startsWith("cells/")) validateCells(relative, value);
        }
      }
    }

    private void validateCells(String relative, Object value) {
      PlanCellsSchema.validate(value);
      relationships.cells(relative, value);
      var group = (List<?>) value;
      if (schematic != null) {
        schematic.add(group);
      } else {
        for (Object item : group) {
          var cell = (Map<?, ?>) item;
          if ("write".equals(cell.get("kind")) || "clear".equals(cell.get("kind")))
            changes.accept(cell);
        }
      }
    }

    Accepted finish() {
      var staging = relationships.finish();
      return new Accepted(
          List.copyOf(views),
          schematic == null ? PlanCells.unavailable() : schematic.result(),
          staging);
    }
  }

  /// An incomplete schematic has no cells. Companion validation continues after projection stops.
  private static final class SchematicCells {
    private final List<PlanCells.Cell> cells = new ArrayList<>();
    private PlanCells.Status status = PlanCells.Status.AVAILABLE;

    void add(List<?> group) {
      if (status != PlanCells.Status.AVAILABLE) return;
      for (Object item : group) {
        if (cells.size() == MAX_CELLS) {
          discard(PlanCells.Status.LIMIT_EXCEEDED);
          return;
        }
        var cell = (Map<?, ?>) item;
        var position = PlanCellPosition.fromValidatedCell(cell);
        if (!position.fitsPreview()) {
          discard(PlanCells.Status.UNSUPPORTED_COORDINATE);
          return;
        }
        cells.add(toSchematicCell(cell, position));
      }
    }

    private void discard(PlanCells.Status failure) {
      status = failure;
      cells.clear();
    }

    PlanCells.Result result() {
      String reason =
          switch (status) {
            case AVAILABLE ->
                "Plan cells read. They may no longer match your design or the world. Create a new plan to review current saved files.";
            case LIMIT_EXCEEDED -> "This plan has more cells than Studio can count here.";
            case UNSUPPORTED_COORDINATE ->
                "Some cells in this plan are outside the range Studio can show.";
            case UNAVAILABLE -> throw new IllegalStateException();
          };
      return new PlanCells.Result(status, reason, cells);
    }
  }

  private static PlanCells.Cell toSchematicCell(Map<?, ?> cell, PlanCellPosition at) {
    var owner =
        cell.get("owner") instanceof Map<?, ?> value
            ? new PlanCells.Owner((String) value.get("element"), (String) value.get("role"))
            : null;
    return new PlanCells.Cell(
        (int) at.x(),
        (int) at.y(),
        (int) at.z(),
        PlanCells.Kind.valueOf(((String) cell.get("kind")).toUpperCase(Locale.ROOT)),
        owner,
        names(cell.get("co_owners")),
        names(cell.get("elements")),
        content(cell.get("from")),
        content(cell.get("to")));
  }

  private static List<String> names(Object value) {
    if (value == null) return List.of();
    return ((List<?>) value).stream().map(String.class::cast).toList();
  }

  private static PlanCells.Content content(Object value) {
    if (value == null) return null;
    var map = (Map<?, ?>) value;
    var properties = new LinkedHashMap<String, String>();
    ((Map<?, ?>) map.get("properties")).forEach((k, v) -> properties.put((String) k, (String) v));
    return new PlanCells.Content(
        (String) map.get("block"), properties, (String) map.get("payload"));
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static Failure failure(PlanInspection.Status status, String reason) {
    return new Failure(status, reason);
  }
}
