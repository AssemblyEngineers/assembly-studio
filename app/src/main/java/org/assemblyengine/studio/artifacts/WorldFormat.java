package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.assemblyengine.studio.contracts.WorldFolder;
import org.jspecify.annotations.Nullable;

/// The record boundary for a world already identified by the Engine's inspection. An artifact
/// reader must never infer a legacy scope from a directory or a local name.
public final class WorldFormat {
  static final String NAME = "[a-z][a-z0-9_]*";
  public static final String FORMAT = ".ae-world/format.json";
  private final Path root;
  private final String world;
  private final String assembly;
  private final String declaration;
  private final @Nullable Legacy legacy;

  record Legacy(
      long receipts,
      long acceptances,
      @Nullable String manifest,
      Map<String, Optional<String>> plans,
      @Nullable String renamedDesign) {}

  private WorldFormat(
      Path root, String world, String assembly, String declaration, @Nullable Legacy legacy) {
    this.root = root;
    this.world = world;
    this.assembly = assembly;
    this.declaration = declaration;
    this.legacy = legacy;
  }

  /// A new world has no conversion record or required features.
  public static String newDeclaration(String world, String assembly) {
    checkNames(world, assembly);
    return CanonicalJson.encode(Map.of("features", List.of(), "format", 2L, "world", world));
  }

  private static void checkNames(String world, String assembly) {
    if (!world.matches(NAME)) throw new IllegalArgumentException("Invalid world name.");
    checkAssemblyName(assembly);
  }

  public static void checkAssemblyName(String assembly) {
    if (!assembly.matches(NAME)) throw new IllegalArgumentException("Invalid assembly name.");
    if (Set.of("shared", "index", "receipts").contains(assembly))
      throw new IllegalArgumentException("Reserved assembly name: " + assembly);
  }

  /// Checks the on-disk declaration against the inspected identity. The opener checks the headers.
  public static WorldFormat read(Path root, String world, String assembly) throws IOException {
    Path directory = root.toAbsolutePath().normalize();
    Path file = directory.resolve(FORMAT);
    String text = declaration(directory);
    try {
      var members = members(text);
      if (newer(members)) throw new IllegalArgumentException(NewerWorld.TITLE);
      if (!members
          .keySet()
          .equals(
              members.containsKey("legacy")
                  ? Set.of("features", "format", "world", "legacy")
                  : Set.of("features", "format", "world")))
        throw new IllegalArgumentException("Invalid world declaration");
      checkNames(world, assembly);
      if (!world.equals(members.get("world")))
        throw new IllegalArgumentException("World identity mismatch");
      Legacy legacy =
          members.containsKey("legacy") ? legacy(members.get("legacy"), assembly) : null;
      return new WorldFormat(directory, world, assembly, text, legacy);
    } catch (IllegalArgumentException invalid) {
      throw new IOException(file + ": " + invalid.getMessage(), invalid);
    }
  }

  /// An invalid inspection has no identity. Recognize a later declaration without granting access
  /// or trying to interpret its fields as format 2.
  static boolean newer(Path root) throws IOException {
    try {
      return newer(members(declaration(root)));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private static Map<?, ?> members(String text) {
    if (ArtifactJson.parse(text) instanceof Map<?, ?> members) return members;
    throw new IllegalArgumentException("Invalid world declaration");
  }

  private static boolean newer(Map<?, ?> members) {
    if (!(members.get("format") instanceof Long version)
        || version < 2
        || !(members.get("world") instanceof String name)
        || !name.matches(NAME)
        || !(members.get("features") instanceof List<?> features))
      throw new IllegalArgumentException("Invalid world declaration");
    String previous = "";
    for (var feature : features) {
      if (!(feature instanceof String next) || CanonicalJson.compareCodePoints(previous, next) >= 0)
        throw new IllegalArgumentException("Invalid world features");
      previous = next;
    }
    return version > 2 || !features.isEmpty();
  }

  private static String declaration(Path root) throws IOException {
    Path file = root.resolve(FORMAT);
    for (Path part = file; part != null; part = part.getParent()) {
      if (WorldFiles.isSymbolicLink(part)) {
        if (part.startsWith(root) && WorldFolder.holding(root))
          throw WorldFolder.swapped(root.relativize(part));
        throw new IOException("Linked world path: " + part);
      }
    }
    NewerWorld.checkConversion(root);
    if (!WorldFiles.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Missing world declaration: " + file);
    String text = ArtifactJson.read(file);
    NewerWorld.checkConversion(root);
    return text;
  }

  /// A new file may have no entry yet. Its assembly and every existing parent must still be
  /// accessible to the module, including when another process adds a nested world mid-edit.
  public void checkAssemblyFile(Path file) throws IOException {
    var folder = Path.of(assembly);
    if (!file.startsWith(folder) || file.equals(folder) || !file.normalize().equals(file))
      throw new IOException("Outside the open assembly: " + file);
    var local = folder.relativize(file);
    var base = root.resolve(folder);
    var observed = SitePath.observe(root, file);
    SitePath.requireWritable(base, local);
    for (var name : List.of("site.ae", "ae.lock", ".ae"))
      if (!WorldFiles.notExists(base.resolve(name), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Conflicting site path: " + folder.resolve(name));
    for (var parent = file.getParent(); parent != null; parent = parent.getParent())
      SitePath.checkAssemblyDirectory(root.resolve(parent), parent);
    if (observed != null) {
      SitePath.requireSingleLink(root.resolve(file), file);
      observed.verify();
    }
  }

  /// A read must not straddle conversion or take its scope from an earlier declaration.
  public void checkCurrent() throws IOException {
    if (!declaration.equals(declaration(root)))
      throw new IOException("World declaration changed: " + root.resolve(FORMAT));
  }

  private static Legacy legacy(@Nullable Object value, String assembly) {
    if (!(value instanceof Map<?, ?> fields)
        || !fields
            .keySet()
            .equals(
                fields.containsKey("design_paths")
                    ? Set.of(
                        "acceptances",
                        "archive",
                        "assembly",
                        "design_paths",
                        "manifest",
                        "plans",
                        "receipts")
                    : Set.of("acceptances", "archive", "assembly", "manifest", "plans", "receipts"))
        || !assembly.equals(fields.get("assembly"))
        || !(fields.get("plans") instanceof Map<?, ?> plans)
        || fingerprint(fields.get("archive")) == null) throw invalidLegacy();
    var fingerprints = new HashMap<String, Optional<String>>();
    for (var entry : plans.entrySet()) {
      if (!(entry.getKey() instanceof String id) || !id.matches("p-[0-9a-f]{16}"))
        throw invalidLegacy();
      fingerprints.put(id, Optional.ofNullable(fingerprint(entry.getValue())));
    }
    String renamed = null;
    if (fields.containsKey("design_paths")) {
      if (!(fields.get("design_paths") instanceof Map<?, ?> paths)
          || paths.size() != 1
          || !(paths.get("assembly.ae") instanceof String name)
          || !name.matches("assembly_design(?:_(?:[2-9]|[1-9][0-9]+))?\\.ae"))
        throw invalidLegacy();
      renamed = name;
    }
    return new Legacy(
        sequence(fields.get("receipts")),
        sequence(fields.get("acceptances")),
        fingerprint(fields.get("manifest")),
        Map.copyOf(fingerprints),
        renamed);
  }

  private static long sequence(@Nullable Object value) {
    if (value instanceof Long number && number >= 0 && number <= 999_999_999_999L) return number;
    throw invalidLegacy();
  }

  private static @Nullable String fingerprint(@Nullable Object value) {
    if (value == null) return null;
    if (value instanceof String hash && ArtifactSha256.isFingerprint(hash)) return hash;
    throw invalidLegacy();
  }

  private static IllegalArgumentException invalidLegacy() {
    return new IllegalArgumentException("Invalid legacy boundary");
  }

  /// Two inspections can describe the same assembly without sharing an object.
  public boolean sameScope(WorldFormat other) {
    return root.equals(other.root)
        && assembly.equals(other.assembly)
        && declaration.equals(other.declaration);
  }

  public Path root() {
    return root;
  }

  /// A saved follow-up must refer to the same declaration, including its historical boundary.
  public String declarationFingerprint() {
    return ArtifactSha256.fingerprint(
        declaration.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  public String world() {
    return world;
  }

  public String assembly() {
    return assembly;
  }

  public boolean converted() {
    return legacy != null;
  }

  /// The former assembly.ae design has one physical spelling, distinct from the header.
  public @Nullable String renamedDesign() {
    return legacy == null ? null : legacy.renamedDesign();
  }

  @Nullable Legacy legacy() {
    return legacy;
  }

  boolean importedReceipt(String id) {
    return legacy != null && Long.parseLong(id.substring(2)) <= legacy.receipts();
  }
}
