package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// The verdict of one successful, read-only Engine inspection. Only [World] supplies a scope for a
/// world session. An unsettled world can open for editing, but world changes must wait.
public final class WorldInspection {
  private static final String COMMAND = "ae world inspect --json";

  private WorldInspection() {}

  public sealed interface Result permits World, Convertible, Interrupted, Invalid, Newer {}

  /// A handshake can publish its inspection much later, after the server has initialized.
  public record Read(World world, long started, long finished) {
    public boolean before(Read other) {
      return finished - other.started < 0;
    }
  }

  public record World(WorldFormat format, Assembly assembly, @Nullable Pending pending)
      implements Result {
    /// Settlement can change between launches. The declaration and assembly must still describe the
    /// same scope before Studio reopens any documents.
    public boolean sameScope(World other) {
      return format.sameScope(other.format) && assembly.equals(other.assembly);
    }

    /// A move needs a unique destination assembly. A second assembly may have appeared since
    /// inspection, so check the physical headers again before offering or applying the repair.
    public boolean allowsHeaderMove(Path file) {
      var selected = Path.of(assembly.name());
      if (!file.equals(Path.of("world.ae")) && !file.equals(selected.resolve("assembly.ae")))
        return false;
      try {
        checkCurrent();
        try (var folders = Files.newDirectoryStream(format.root())) {
          for (var folder : folders) {
            var name = folder.getFileName();
            if (name.equals(selected) || name.toString().startsWith(".")) continue;
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!Files.notExists(folder.resolve("assembly.ae"), LinkOption.NOFOLLOW_LINKS))
              return false;
          }
        }
        return true;
      } catch (IOException | java.nio.file.DirectoryIteratorException unavailable) {
        return false;
      }
    }

    public void checkCurrent() throws IOException {
      var root = format.root();
      if (!format.assembly().equals(assembly.name()))
        throw new IOException("Assembly identity mismatch: " + root);
      requireHeader(root, Path.of("world.ae"));
      requireHeader(root, Path.of(assembly.name(), "assembly.ae"));
      if (!Files.notExists(root.resolve(SiteFile.NAME), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Competing site header: " + root.resolve(SiteFile.NAME));
      format.checkCurrent();
    }

    /// Check markers that can appear after the last inspection without changing the declaration.
    /// The Engine still decides settlement and assembly identity on a fresh inspection.
    public void checkSolveLayout() throws IOException {
      for (var marker : List.of(".ae-world/.publish-pending", ".ae-world/ownership/pending.json")) {
        if (!Files.notExists(format.root().resolve(marker), LinkOption.NOFOLLOW_LINKS))
          throw new IOException("Settle the world before solving. Pending work at " + marker);
      }
      // Format 2 admits only one assembly.
      try (var entries = Files.newDirectoryStream(format.root())) {
        for (var entry : entries) {
          var name = entry.getFileName().toString();
          if (name.startsWith(".")
              || name.equals(assembly.name())
              || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
          var header = entry.resolve("assembly.ae");
          if (!Files.notExists(header, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("This version supports one assembly. Found another at " + header);
        }
      }
    }
  }

  public record Assembly(String name, String dimension, Point min, Point max) {
    public Assembly {
      checkDimension(dimension);
      if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z())
        throw new IllegalArgumentException("Each minimum must be at or below its maximum.");
    }
  }

  public static void checkDimension(String dimension) {
    if (dimension.length() > 256 || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
      throw new IllegalArgumentException("Enter a dimension resource ID.");
  }

  public record Point(long x, long y, long z) {}

  public record Pending(String path, String operation, String settlement) {}

  public record Convertible(String name, String reason) implements Result {}

  public record Interrupted(String path, String reason, @Nullable String operation, String recovery)
      implements Result {}

  public record Invalid(String path, String reason) implements Result {}

  public record Newer(String path) implements Result {}

  /// Run [#COMMAND] in [NewerWorld#inspectionRoot] for the selection. Pass the original selection
  /// here, so a different assembly cannot silently take its place. For a legacy site inspected
  /// explicitly, use the site directory for both. A missing command, nonzero exit or output on
  /// stderr must be rejected by the process caller before decoding stdout.
  public static Result read(Path selected, byte[] stdout) throws IOException {
    Path folder = selected.toAbsolutePath().normalize();
    Path root = NewerWorld.inspectionRoot(folder).orElse(folder);
    try {
      String line = ArtifactJson.decode(stdout);
      if (!line.endsWith("\n")) throw malformed();
      var fields =
          object(
              ArtifactJson.parse(line.substring(0, line.length() - 1)),
              "assemblies",
              "engine",
              "features",
              "kind",
              "operation",
              "path",
              "reason",
              "settlement",
              "world");
      checkEngine(fields.get("engine"));
      if (!List.of().equals(fields.get("features"))) throw malformed();
      String path = string(fields.get("path"));
      String kind = string(fields.get("kind"));
      if (kind.equals("world")) return world(root, folder, fields, path);
      if (!List.of().equals(fields.get("assemblies"))) throw malformed();
      return closed(root, folder, fields, path, kind);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Invalid response from " + COMMAND + ".", invalid);
    }
  }

  private static void checkEngine(@Nullable Object value) {
    var engine = object(value, "read", "write", "features");
    if (!List.of(2L).equals(engine.get("read"))
        || !List.of(2L).equals(engine.get("write"))
        || !List.of().equals(engine.get("features")))
      throw new IllegalArgumentException(
          "The Engine must support reading and writing world format 2.");
  }

  private static Result closed(Path root, Path folder, Map<?, ?> fields, String path, String kind)
      throws IOException {
    String reason = string(fields.get("reason"));
    var operation = fields.get("operation");
    var settlement = fields.get("settlement");
    if (kind.equals("interrupted")) {
      if (fields.get("world") != null
          || !"ae world recover".equals(settlement)
          || operation != null && !"convert".equals(operation) && !"undo".equals(operation))
        throw malformed();
      return new Interrupted(path, reason, (String) operation, "ae world recover");
    }
    if (operation != null || settlement != null) throw malformed();
    if (kind.equals("convertible")) {
      if (!path.equals(SiteFile.NAME) || !root.equals(folder) || NewerWorld.at(root))
        throw malformed();
      requireHeader(root, Path.of(SiteFile.NAME));
      return new Convertible(name(fields.get("world")), reason);
    }
    if (!kind.equals("invalid") || fields.get("world") != null) throw malformed();
    return invalid(root, path, reason);
  }

  private static Result invalid(Path root, String path, String reason) throws IOException {
    // Unsupported declarations are reported as invalid by the Engine, with no identity.
    if ((path.equals(WorldFormat.FORMAT) || path.equals("world.ae"))
        && Files.isRegularFile(root.resolve(WorldFormat.FORMAT), LinkOption.NOFOLLOW_LINKS)
        && WorldFormat.newer(root)) return new Newer(WorldFormat.FORMAT);
    return new Invalid(path, reason);
  }

  private static World world(Path root, Path selected, Map<?, ?> fields, String path)
      throws IOException {
    if (fields.get("reason") != null
        || !(fields.get("assemblies") instanceof List<?> assemblies)
        || assemblies.size() != 1) throw malformed();
    Assembly assembly = assembly(assemblies.getFirst());
    Pending pending = pending(fields, path);
    if (!selected.equals(root) && !selected.equals(root.resolve(assembly.name())))
      throw new IOException("The selected folder is not the inspected assembly: " + selected);
    var format = WorldFormat.read(root, name(fields.get("world")), assembly.name());
    var world = new World(format, assembly, pending);
    world.checkCurrent();
    return world;
  }

  private static void requireHeader(Path root, Path path) throws IOException {
    var header = SitePath.observe(root, path);
    if (header == null || !header.attributes().isRegularFile())
      throw new IOException("Missing header: " + root.resolve(path));
  }

  private static @Nullable Pending pending(Map<?, ?> fields, String path) {
    var operation = fields.get("operation");
    var settlement = fields.get("settlement");
    if (operation == null && settlement == null && path.equals("world.ae")) return null;
    String kind = string(operation);
    boolean matches =
        switch (kind) {
          case "index" -> path.equals(".ae-world/ownership/pending.json");
          case "publish" -> path.equals(".ae-world/.publish-pending");
          case "apply", "rollback" ->
              path.matches("\\.ae-world/history/entries/r-[0-9]{12}/receipt\\.json");
          default -> false;
        };
    if (!matches || !"ae world settle".equals(settlement)) throw malformed();
    return new Pending(path, kind, "ae world settle");
  }

  private static Assembly assembly(@Nullable Object value) {
    var fields = object(value, "bounds", "dimension", "name");
    String dimension = string(fields.get("dimension"));
    var bounds = object(fields.get("bounds"), "min", "max");
    Point min = point(bounds.get("min"));
    Point max = point(bounds.get("max"));
    return new Assembly(name(fields.get("name")), dimension, min, max);
  }

  private static Point point(@Nullable Object value) {
    if (!(value instanceof List<?> coordinates)
        || coordinates.size() != 3
        || !(coordinates.get(0) instanceof Long x)
        || !(coordinates.get(1) instanceof Long y)
        || !(coordinates.get(2) instanceof Long z)) throw malformed();
    return new Point(x, y, z);
  }

  private static Map<?, ?> object(@Nullable Object value, String... keys) {
    if (value instanceof Map<?, ?> map && map.keySet().equals(Set.of(keys))) return map;
    throw malformed();
  }

  private static String name(@Nullable Object value) {
    String name = string(value);
    if (!name.matches(WorldFormat.NAME)) throw malformed();
    return name;
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String text && !text.isBlank()) return text;
    throw malformed();
  }

  private static IllegalArgumentException malformed() {
    return new IllegalArgumentException("Invalid world inspection");
  }
}
