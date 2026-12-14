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
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/// Checks selected directory bytes and static relationships without establishing freshness.
final class PlanDirectoryInspection {
  private static final int MAX_FILE_BYTES = 1_048_576;
  private static final long MAX_TOTAL_BYTES = 67_108_864;
  private static final int MAX_ENTRIES = 10_000;
  static final int MAX_CELLS = 4096;

  sealed interface Result permits Accepted, Failure {}

  record Accepted(List<String> views, PlanCells.Result cells) implements Result {
    Accepted {
      views = List.copyOf(views);
    }
  }

  record Failure(PlanInspection.Status status, String reason) implements Result {}

  private PlanDirectoryInspection() {}

  /// The refusal for the first file in a folder that a plan does not have, or null when the folder
  /// holds no file at any depth.
  ///
  /// The engine's reader reads only the files of a plan, so a folder with nothing in it leaves the
  /// plan as it was written. Claude Code makes such a folder, `.claude/.cc-writes`, in whatever
  /// folder an agent's shell is in, and a plan it was in stayed one the engine applies. A file in
  /// such a folder is still refused, as the engine refuses it, and so is a link. Whether a folder
  /// holds no file and no link at any depth, so a plan reader passes over it.
  static boolean holdsNoFile(Path folder) throws IOException {
    try {
      return unlistedFile(folder, "", new int[] {0}) == null;
    } catch (ArtifactJson.LimitException tooMany) {
      return false;
    }
  }

  private static Failure unlistedFile(Path folder, String relative, int[] entries)
      throws IOException {
    try (var children = Files.newDirectoryStream(folder)) {
      for (Path child : children) {
        if (++entries[0] > MAX_ENTRIES)
          throw new ArtifactJson.LimitException("Plan exceeds entry limit");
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

  static Result inspectContents(Path directory, Map<?, ?> manifest, Consumer<Map<?, ?>> changes)
      throws IOException {
    var identity = new LinkedHashMap<Object, Object>(manifest);
    identity.remove("plan_id");
    identity.remove("info");
    if (!manifest
        .get("plan_id")
        .equals(
            "p-"
                + digest(CanonicalJson.encode(identity).getBytes(StandardCharsets.UTF_8))
                    .substring(0, 16)))
      return failure(PlanInspection.Status.MALFORMED, "Plan ID does not match manifest identity");

    Map<?, ?> declared = (Map<?, ?>) manifest.get("files");
    var actual = new TreeSet<String>();
    int[] entries = {0};
    try (var roots = Files.newDirectoryStream(directory)) {
      for (Path entry : roots) {
        if (++entries[0] > MAX_ENTRIES)
          throw new ArtifactJson.LimitException("Plan exceeds entry limit");
        if (Files.isSymbolicLink(entry))
          return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan directory");
        String name = entry.getFileName().toString();
        if (Set.of("renders", "ir").contains(name)) {
          if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
            return failure(
                PlanInspection.Status.UNREADABLE, "Plan auxiliary path is not a directory");
          continue;
        }
        if (Set.of("cells", "reports").contains(name)) {
          if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
            return failure(PlanInspection.Status.UNREADABLE, "Plan file group is not a directory");
          try (var children = Files.newDirectoryStream(entry)) {
            for (Path child : children) {
              if (++entries[0] > MAX_ENTRIES)
                throw new ArtifactJson.LimitException("Plan exceeds entry limit");
              if (Files.isSymbolicLink(child))
                return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan file group");
              String relative = name + "/" + child.getFileName();
              if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                var stray = unlistedFile(child, relative, entries);
                if (stray != null) return stray;
                continue;
              }
              if (relative.endsWith(".gz"))
                return failure(
                    PlanInspection.Status.MALFORMED, PlanManifestSchema.retiredLayout(relative));
              if (!declared.containsKey(relative))
                return failure(PlanInspection.Status.MALFORMED, "Unlisted plan file: " + relative);
              if (!Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS))
                return failure(
                    PlanInspection.Status.UNREADABLE,
                    "Plan entry is not a regular file: " + relative);
              actual.add(relative);
            }
          }
        } else if (!declared.containsKey(name)
            && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
          var stray = unlistedFile(entry, name, entries);
          if (stray != null) return stray;
        } else {
          if (name.endsWith(".gz"))
            return failure(PlanInspection.Status.MALFORMED, PlanManifestSchema.retiredLayout(name));
          if (!name.equals("manifest.json") && !declared.containsKey(name))
            return failure(PlanInspection.Status.MALFORMED, "Unlisted plan file: " + name);
          if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))
            return failure(
                PlanInspection.Status.UNREADABLE, "Plan entry is not a regular file: " + name);
          if (!name.equals("manifest.json")) actual.add(name);
        }
      }
    }
    if (!actual.equals(declared.keySet()))
      return failure(PlanInspection.Status.PARTIAL, "Declared plan file is absent");
    var relationships = new PlanRelationships(manifest);
    var cells = new ArrayList<PlanCells.Cell>();
    PlanCells.Status cellStatus = PlanCells.Status.AVAILABLE;
    // RenderInputs.views at the pinned contract adds these even without views.json.
    var views = new TreeSet<String>(List.of("iso", "top"));
    long total = 0;
    for (String relative : actual) {
      Path file = directory.resolve(relative);
      byte[] bytes;
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readNBytes(MAX_FILE_BYTES + 1);
      }
      if (bytes.length > MAX_FILE_BYTES)
        throw new ArtifactJson.LimitException("Plan file exceeds byte limit");
      total += bytes.length;
      if (total > MAX_TOTAL_BYTES)
        throw new ArtifactJson.LimitException("Plan exceeds total byte limit");
      String text = ArtifactJson.decode(bytes);
      Object value = ArtifactJson.parse(text);
      if (relative.startsWith("reports/") && !(value instanceof Map<?, ?>))
        return failure(PlanInspection.Status.MALFORMED, "Plan report must be an object");
      if (!declared.get(relative).equals("sha256:" + digest(bytes)))
        return failure(
            PlanInspection.Status.MALFORMED, "Plan file fingerprint mismatch: " + relative);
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
        case "views.json" -> {
          PlanCompanionSchema.views(value);
          for (Object view : (List<?>) ((Map<?, ?>) value).get("views"))
            views.add((String) ((Map<?, ?>) view).get("name"));
        }
        case "downgrades.json" -> PlanCompanionSchema.downgrades(value);
        default -> {
          if (relative.startsWith("cells/")) {
            PlanCellsSchema.validate(value);
            relationships.cells(relative, value);
            if (changes != null) {
              for (Object item : (List<?>) value) {
                var cell = (Map<?, ?>) item;
                if ("write".equals(cell.get("kind")) || "clear".equals(cell.get("kind")))
                  changes.accept(cell);
              }
            } else if (cellStatus == PlanCells.Status.AVAILABLE) {
              for (Object item : (List<?>) value) {
                if (cells.size() == MAX_CELLS) {
                  cellStatus = PlanCells.Status.LIMIT_EXCEEDED;
                  cells.clear();
                  break;
                }
                Map<?, ?> cell = (Map<?, ?>) item;
                List<?> at = (List<?>) cell.get("at");
                if (at.stream()
                    .map(Long.class::cast)
                    .anyMatch(n -> n < Integer.MIN_VALUE || n > Integer.MAX_VALUE)) {
                  cellStatus = PlanCells.Status.UNSUPPORTED_COORDINATE;
                  cells.clear();
                  break;
                }
                cells.add(cell(cell, at));
              }
            }
          }
        }
      }
    }
    relationships.finish();
    if (changes != null) return new Accepted(List.copyOf(views), PlanCells.unavailable());
    String cellReason =
        switch (cellStatus) {
          case AVAILABLE ->
              "Plan cells read. They may no longer match your design or the world. Create a new plan to review current saved files.";
          case LIMIT_EXCEEDED -> "This plan has more cells than Studio can count here.";
          case UNSUPPORTED_COORDINATE ->
              "Some cells in this plan are outside the range Studio can show.";
          case UNAVAILABLE -> throw new IllegalStateException();
        };
    return new Accepted(List.copyOf(views), new PlanCells.Result(cellStatus, cellReason, cells));
  }

  private static PlanCells.Cell cell(Map<?, ?> cell, List<?> at) {
    var owner =
        cell.get("owner") instanceof Map<?, ?> value
            ? new PlanCells.Owner((String) value.get("element"), (String) value.get("role"))
            : null;
    return new PlanCells.Cell(
        ((Long) at.get(0)).intValue(),
        ((Long) at.get(1)).intValue(),
        ((Long) at.get(2)).intValue(),
        PlanCells.Kind.valueOf(((String) cell.get("kind")).toUpperCase(java.util.Locale.ROOT)),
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
