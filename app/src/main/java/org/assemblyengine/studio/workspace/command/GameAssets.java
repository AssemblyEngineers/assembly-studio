package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipFile;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The asset archive Studio knows for a game version, so a second site on the same version does not
/// build or choose one again.
///
/// The game default is a pointer to a completed archive. Builds can include a server's mods, so
/// replacing this pointer must leave the old archive available to sites that chose it.
///
/// @param directory the folder that holds the remembered paths and the archives Studio builds, or
///   null when the window has no configuration folder
public record GameAssets(@Nullable Path directory) {
  /// The archives of the games of the configuration folder `config`, which holds the preferences.
  public static GameAssets in(@Nullable Path config) {
    return new GameAssets(
        config == null ? null : config.resolve("asset-archives").resolve("games"));
  }

  /// A version as a file name: the characters of a game version, and an underscore for any other.
  private static String stem(String game) {
    return game.replaceAll("[^A-Za-z0-9._-]", "_");
  }

  /// The archive remembered for `game`, when it is still a file built for that game.
  ///
  /// The remembered path is a file anyone can replace, so the archive is read for the game it says
  /// it was built for: an archive of another version, or one that does not say, is never used.
  public Optional<Path> known(@Nullable String game) {
    if (directory == null || game == null || game.isBlank()) return Optional.empty();
    var remembered = directory.resolve(stem(game) + ".txt");
    try {
      if (!Files.isRegularFile(remembered)) return Optional.empty();
      var archive = Path.of(Files.readString(remembered, StandardCharsets.UTF_8).strip());
      if (!archive.isAbsolute() || !Files.isRegularFile(archive)) return Optional.empty();
      return archiveGame(archive).filter(game::equals).map(built -> archive);
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  /// The archive's own record of what `ae assets build` made it from.
  private static final String ARCHIVE_RECORD = "assembly-assets.json";

  /// The game version an asset archive says it was built for, or empty when it says none or cannot
  /// be read.
  public static Optional<String> archiveGame(Path archive) {
    try (var zip = new ZipFile(archive.toFile())) {
      return archiveGame(zip);
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  static Optional<String> archiveGame(ZipFile zip) {
    try {
      var entry = zip.getEntry(ARCHIVE_RECORD);
      if (entry == null || entry.getSize() > 64 * 1024) return Optional.empty();
      try (var in = zip.getInputStream(entry)) {
        var text = new String(in.readNBytes(64 * 1024), StandardCharsets.UTF_8);
        return Json.object(Objects.requireNonNull(Json.parse(text))).get("game")
                    instanceof String game
                && !game.isBlank()
            ? Optional.of(game)
            : Optional.empty();
      }
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  /// The game version of the block list `registry` stored in `site`, or empty when it has none
  /// there or it cannot be read.
  ///
  /// @param registry the selector of the block list: its digest, or a prefix of one when it came
  ///   from the command line or the initialization options, which names the one stored file whose
  ///   digest starts with it, as for `ae plan`
  public static Optional<String> registryGame(SiteScope site, @Nullable String registry) {
    if (registry == null || !registry.matches("[0-9a-f]{1,64}")) return Optional.empty();
    var stored = site.registryDirectory();
    Path file = null;
    try (var files = Files.list(stored)) {
      // A prefix that names no stored file, or several, names none the engine would read.
      var named =
          files
              .filter(path -> {
                var name = path.getFileName().toString();
                return name.matches("[0-9a-f]{64}\\.json") && name.startsWith(registry);
              })
              .limit(2)
              .toList();
      if (named.size() != 1) return Optional.empty();
      file = named.getFirst();
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
    try {
      if (!Files.isRegularFile(file)) return Optional.empty();
      return Json.object(Objects.requireNonNull(Json.read(file))).get("game") instanceof String game
              && !game.isBlank()
          ? Optional.of(game)
          : Optional.empty();
    } catch (RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  /// Names a private destination for one reviewed build without making any files yet.
  public BuildOutput newBuildOutput() {
    if (directory == null) throw new IllegalStateException("this window has no folder to build in");
    var folder = directory.toAbsolutePath().normalize().resolve("build-" + UUID.randomUUID());
    return new BuildOutput(folder.resolve("assets.zip"));
  }

  public record BuildOutput(Path path) {
    /// A build may proceed only if it created this directory itself.
    public void reserve() throws IOException {
      var folder = Objects.requireNonNull(path.getParent()); // newBuildOutput puts it in one.
      Files.createDirectories(folder.getParent());
      Files.createDirectory(folder);
    }

    /// Once the engine has finished, remove a rejected output from a directory this build reserved.
    /// Only touch the expected file and its directory, which may contain unexpected files.
    public void discard() {
      var folder = Objects.requireNonNull(path.getParent()); // newBuildOutput puts it in one.
      try {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return;
        Files.deleteIfExists(path);
        Files.deleteIfExists(folder);
      } catch (IOException | SecurityException retained) {
        // An unpublished output is safe to leave behind if it cannot be removed.
      }
    }
  }

  /// Replaces the remembered path whole. Sites may still reference the previous archive.
  public void remember(String game, Path archive) throws IOException {
    if (directory == null) return;
    Files.createDirectories(directory);
    var file = directory.resolve(stem(game) + ".txt");
    var temporary = Files.createTempFile(directory, "game", ".tmp");
    try {
      Files.writeString(
          temporary, archive.toAbsolutePath().normalize() + "\n", StandardCharsets.UTF_8);
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
