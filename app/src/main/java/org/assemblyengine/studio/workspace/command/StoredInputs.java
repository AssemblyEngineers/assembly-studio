package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The stored snapshots, manifests and registry dumps a site holds, found by the file names the
/// Engine's store gives them: `<sha256>.json` under `.ae/snapshots/`, `.ae/manifests/` and
/// `.ae/registry/`.
///
/// Only names are read, and the small manifests for the tiles they name. The language service reads
/// and checks the files when it is told to use one, so a file that is not what its name says is
/// refused there and not trusted here.
public record StoredInputs(
    List<Stored> snapshots, List<Stored> registries, Map<String, Set<String>> manifestTiles) {
  private static final Pattern NAME = Pattern.compile("([0-9a-f]{64})\\.json");
  private static final int MANIFEST_LIMIT = 8 * 1024 * 1024;
  private static final Comparator<Stored> BY_MODIFIED_AND_DIGEST =
      Comparator.comparing(Stored::modified).thenComparing(Stored::digest);

  /// One stored file.
  ///
  /// @param digest the 64 hexadecimal digits of its name
  /// @param kind `snapshot`, `manifest` or `registry dump`
  /// @param modified when the file was last written, which says which of two is newer
  /// @param partOfFetch a tile that a stored whole-site manifest names. Every fetch saves the
  ///   manifest and its tiles together, so the tile is the same fetch again, written in the same
  ///   minute, and a chooser that listed both would offer one fetch twice under one time.
  public record Stored(String digest, String kind, Instant modified, boolean partOfFetch) {
    Stored(String digest, String kind, Instant modified) {
      this(digest, kind, modified, false);
    }

    /// Dates lead the chooser label; the full identifier stays in the picker value.
    String label() {
      return ArtifactDate.fileTime(modified)
          + " · "
          + (kind.equals("manifest")
              ? "Full fetch"
              : kind.equals("snapshot") ? "Tile" : "Block list")
          + " · "
          + digest.substring(0, 12);
    }
  }

  public StoredInputs {
    snapshots = List.copyOf(snapshots);
    registries = List.copyOf(registries);
    manifestTiles = Map.copyOf(manifestTiles);
  }

  Optional<Stored> newestSnapshot() {
    return newestSnapshot(null);
  }

  /// Excludes the staged snapshot and any tiles it names when following stored files. [#snapshots]
  /// still includes those files for explicit choices. Prefer a manifest over a tile, then use
  /// modification time and digest so filesystem listing order never decides the context.
  public Optional<Stored> newestSnapshot(@Nullable String staged) {
    var stagedTiles =
        staged == null ? Set.<String>of() : manifestTiles.getOrDefault(staged, Set.of());
    return snapshots.stream()
        .filter(file -> !file.digest().equals(staged))
        .filter(file -> !file.kind().equals("snapshot") || !stagedTiles.contains(file.digest()))
        .max(
            Comparator.comparing((Stored file) -> file.kind().equals("manifest"))
                .thenComparing(BY_MODIFIED_AND_DIGEST));
  }

  /// The most recently written registry dump.
  public Optional<Stored> newestRegistry() {
    return registries.stream().max(BY_MODIFIED_AND_DIGEST);
  }

  /// The snapshots a chooser offers: each fetch once, as its whole-site manifest, and a tile only
  /// when no manifest names it. The one in use and the one remembered for the site stay, whatever
  /// they are, so a chooser can always show what the site has and what was chosen for it.
  ///
  /// @param kept the digests to keep on offer, any of them null
  public static List<Stored> choices(List<Stored> snapshots, @Nullable String... kept) {
    var keep = java.util.Arrays.stream(kept).filter(java.util.Objects::nonNull).toList();
    return snapshots.stream()
        .filter(file -> !file.partOfFetch() || keep.contains(file.digest()))
        .toList();
  }

  /// Lists a site's stored files. Blocks on the file system, so it belongs off the event thread.
  public static StoredInputs list(Path site) throws IOException {
    return list(SiteScope.legacy(site));
  }

  public static StoredInputs list(SiteScope scope) throws IOException {
    scope.checkCurrent();
    var store = scope.root().resolve(scope.store());
    var snapshots = new ArrayList<Stored>();
    var directory = store.resolve("manifests");
    var manifests = names(directory, "manifest");
    var manifestTiles = new HashMap<String, Set<String>>();
    var named = new HashSet<String>();
    for (var manifest : manifests) {
      var members = tiles(directory.resolve(manifest.digest() + ".json"));
      manifestTiles.put(manifest.digest(), members);
      named.addAll(members);
    }
    for (var tile : names(store.resolve("snapshots"), "snapshot"))
      snapshots.add(
          named.contains(tile.digest())
              ? new Stored(tile.digest(), tile.kind(), tile.modified(), true)
              : tile);
    snapshots.addAll(manifests);
    snapshots.sort(
        Comparator.comparingInt((Stored file) -> file.kind().equals("manifest") ? 0 : 1)
            .thenComparing(Comparator.comparing(Stored::modified).reversed())
            .thenComparing(Stored::digest));
    scope.checkCurrent();
    return new StoredInputs(
        snapshots, names(store.resolve("registry"), "registry dump"), manifestTiles);
  }

  /// The digests of the tiles a manifest names, or none when it cannot be read. A manifest is a few
  /// hundred bytes per tile, so it is read whole within a bound.
  private static Set<String> tiles(Path manifest) {
    try (var input = Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS)) {
      var bytes = input.readNBytes(MANIFEST_LIMIT + 1);
      if (bytes.length > MANIFEST_LIMIT) return Set.of();
      var found = new HashSet<String>();
      var manifestText = new String(bytes, StandardCharsets.UTF_8);
      if (Json.object(Objects.requireNonNull(Json.parse(manifestText))).get("tiles")
          instanceof List<?> listed)
        for (var tile : listed)
          if (Json.object(tile).get("digest") instanceof String digest
              && SiteArtifacts.digest(digest) != null) found.add(SiteArtifacts.digest(digest));
      return Set.copyOf(found);
    } catch (IOException | RuntimeException unreadable) {
      // A manifest that does not read names no tile, so its tiles stay on offer.
      return Set.of();
    }
  }

  private static List<Stored> names(Path directory, String kind) throws IOException {
    var found = new ArrayList<Stored>();
    try (var entries = Files.newDirectoryStream(directory)) {
      for (Path entry : entries) {
        var match = NAME.matcher(entry.getFileName().toString());
        if (match.matches() && Files.isRegularFile(entry))
          found.add(new Stored(match.group(1), kind, Files.getLastModifiedTime(entry).toInstant()));
      }
    } catch (NoSuchFileException absent) {
      return List.of();
    }
    found.sort(Comparator.comparing(Stored::modified).reversed().thenComparing(Stored::digest));
    return found;
  }
}
