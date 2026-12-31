package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Local evidence for a plan run. Library designs require a verified library inventory, so a lock
/// that selects one cannot be confirmed by a scan of the assembly alone.
public final class WorldPlanInputs {
  private WorldPlanInputs() {}

  public static Set<Path> verifyLock(WorldFormat world, SitePath.Observation lock)
      throws IOException {
    // A lock can retain formatting from the old site. Its exact bytes are hashed separately.
    var value = read(lock, false);
    if (!value.keySet().equals(Set.of("components", "libraries"))
        || !(value.get("components") instanceof Map<?, ?>)
        || !(value.get("libraries") instanceof Map<?, ?> libraries))
      throw new IOException("Cannot verify all world lock inputs.");
    var folders = new HashSet<Path>();
    for (var entry : libraries.entrySet()) {
      if (!(entry.getValue() instanceof String fingerprint)
          || !ArtifactSha256.isFingerprint(fingerprint))
        throw new IOException("Invalid library fingerprint in world.lock.");
      var folder = Path.of(".ae-world", "libraries", fingerprint.substring(7));
      if (folders.add(folder)) verifyLibrary(world.root(), folder, fingerprint);
    }
    return Set.copyOf(folders);
  }

  /// The lock pins the canonical list of paths and byte fingerprints, including designs and library
  /// metadata that never appear in the plan's data_files.
  private static void verifyLibrary(Path root, Path folder, String fingerprint) throws IOException {
    var store = SitePath.observe(root, folder);
    if (store == null || !store.attributes().isDirectory())
      throw new IOException("Missing library: " + folder);
    var files = new TreeMap<String, String>(CanonicalJson::compareCodePoints);
    var directory = root.resolve(folder);
    try (var walk = Files.walk(directory)) {
      for (var file : (Iterable<Path>) walk::iterator) {
        if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
        var observed = SitePath.observe(root, root.relativize(file));
        if (observed == null || !observed.attributes().isRegularFile())
          throw new IOException("Invalid library file: " + file);
        SitePath.requireSingleLink(file, file);
        var digest =
            observed.read(input -> {
              var hash = ArtifactSha256.newDigest();
              input.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), hash));
              return ArtifactSha256.finishFingerprint(hash);
            });
        files.put(SitePath.slashed(directory.relativize(file)), digest);
      }
    } catch (java.io.UncheckedIOException failure) {
      throw failure.getCause();
    }
    store.verify();
    var pairs = new ArrayList<List<String>>();
    files.forEach((name, digest) -> pairs.add(List.of(name, digest)));
    var actual =
        ArtifactSha256.fingerprint(CanonicalJson.encode(pairs).getBytes(StandardCharsets.UTF_8));
    if (!actual.equals(fingerprint))
      throw new IOException("Library fingerprint mismatch: " + folder);
  }

  /// The model includes only the table entries for data the validated manifest names.
  public static byte @Nullable [] bindings(
      WorldFormat world, SitePath.@Nullable Observation table, Map<String, String> hashes)
      throws IOException {
    checkSolvedInventory(world, hashes);
    var entries = table == null ? Map.of() : read(table, true);
    var selected = new HashMap<String, Object>();
    for (var data : hashes.entrySet()) {
      var local = data.getKey().substring(world.assembly().length() + 1);
      var value = entries.get(local);
      if (value == null && !entries.containsKey(local) && !local.startsWith("data/solved/"))
        continue;
      if (!(value instanceof Map<?, ?> binding)
          || !binding.keySet().equals(Set.of("file", "bindings"))
          || !data.getValue().equals(binding.get("file"))
          || !(binding.get("bindings") instanceof List<?> pairs)
          || pairs.isEmpty())
        throw new IOException("Missing or inconsistent solution binding: " + local);
      checkPairs(world, pairs);
      selected.put(local, binding);
    }
    if (selected.isEmpty()) return null;
    return CanonicalJson.encode(selected).getBytes(StandardCharsets.UTF_8);
  }

  private static void checkSolvedInventory(WorldFormat world, Map<String, String> hashes)
      throws IOException {
    var root = world.root();
    Path folder = Path.of(world.assembly(), "data", "solved");
    if (SitePath.observe(root, folder) == null) return;
    // A newly added solved file can invalidate the inventory even if the old manifest never
    // named it. Keep the traversal on the selected side of the assembly boundary.
    try (var files = Files.walk(root.resolve(folder))) {
      for (var file : files.toList()) {
        if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            || !hashes.containsKey(SitePath.slashed(root.relativize(file))))
          throw new IOException("Unexpected solved file: " + file);
        SitePath.requireSingleLink(file, file);
      }
    } catch (java.io.UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  private static void checkPairs(WorldFormat world, List<?> pairs) throws IOException {
    String previous = "";
    for (var item : pairs) {
      if (!(item instanceof List<?> pair)
          || pair.size() != 2
          || !(pair.get(0) instanceof String element)
          || !PlanManifestSchema.elementName(element, world.assembly())
          || !(pair.get(1) instanceof String member)
          || !member.matches(WorldFormat.NAME)) throw new IOException("Invalid solution binding.");
      String key = element + "\0" + member;
      if (key.compareTo(previous) <= 0) throw new IOException("Unordered solution bindings.");
      previous = key;
    }
  }

  private static Map<?, ?> read(SitePath.Observation file, boolean canonical) throws IOException {
    try {
      var text = file.read(ArtifactJson::read);
      var value = canonical ? ArtifactJson.parse(text) : Json.parse(text);
      if (value instanceof Map<?, ?> map) return map;
      throw new IOException("Expected a world input object.");
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Invalid world input.", invalid);
    }
  }
}
