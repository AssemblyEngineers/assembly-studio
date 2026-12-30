package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.jspecify.annotations.Nullable;

/// Where one site's chosen asset archive is remembered.
///
/// The Engine has no default place for an asset archive, so the user chooses one, and the choice is
/// kept the way a saved layout is: in a file of Studio's own configuration folder named for the
/// site, never in the site. The file holds the archive's absolute path on one line.
///
/// @param file the file that holds the path, or null when this window has no configuration folder
public record AssetArchiveStore(@Nullable Path file) {
  private static final SaveQueue WRITES = new SaveQueue("studio-archive-save-");

  public CompletableFuture<Void> queueWrite(SaveQueue.Write write) {
    return file == null ? CompletableFuture.completedFuture(null) : WRITES.enqueue(file, write);
  }

  public static CompletableFuture<Void> flushWrites() {
    return WRITES.flush();
  }

  /// A store that remembers nothing, for a window opened without preferences.
  static final AssetArchiveStore NONE = new AssetArchiveStore(null);

  /// The store for a site, under the folder that holds the preferences file.
  public static AssetArchiveStore forSite(
      @Nullable StudioPreferences preferences, Path siteRoot, String siteName) {
    if (preferences == null) return NONE;
    return new AssetArchiveStore(
        preferences
            .directory()
            .resolve("asset-archives")
            .resolve(LayoutStore.stem(siteRoot, siteName) + ".txt"));
  }

  /// The archive chosen before, or empty when none was or the file cannot be read.
  public Optional<Path> read() {
    if (file == null) return Optional.empty();
    if (!awaitWrite()) return Optional.empty();
    if (!Files.isRegularFile(file)) return Optional.empty();
    try {
      var line = Files.readString(file, StandardCharsets.UTF_8).strip();
      return line.isEmpty() ? Optional.empty() : Optional.of(Path.of(line));
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  /// Remembers `archive`, replacing the file whole so a crash leaves the old choice or the new one.
  ///
  /// @throws IOException when the file cannot be written
  public void save(Path archive) throws IOException {
    if (file == null) throw new IOException("This window has no folder to keep the choice in.");
    var absolute = archive.toAbsolutePath().normalize();
    Files.createDirectories(file.getParent());
    var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
    try {
      Files.writeString(temporary, absolute + "\n", StandardCharsets.UTF_8);
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  public boolean hintDismissed() {
    return file != null && awaitWrite() && Files.isRegularFile(dismissalFile());
  }

  private boolean awaitWrite() {
    try {
      // Asked only of a store that keeps a file.
      WRITES.forFile(Objects.requireNonNull(file)).get();
      return true;
    } catch (InterruptedException cancelled) {
      Thread.currentThread().interrupt();
      return false;
    } catch (ExecutionException failure) {
      return false;
    }
  }

  public void dismissHint() throws IOException {
    if (file == null) return;
    Files.createDirectories(file.getParent());
    Files.writeString(dismissalFile(), "");
  }

  private Path dismissalFile() {
    // Callers have returned already for a store that keeps nothing.
    var kept = Objects.requireNonNull(file);
    return kept.resolveSibling(kept.getFileName() + ".hint-dismissed");
  }

  /// Forgets the choice, and remembers that the archive was removed: a site with no choice takes up
  /// the archive Studio knows for its game version, and one the builder removed must not.
  public void clear() throws IOException {
    if (file == null) return;
    Files.createDirectories(file.getParent());
    Files.writeString(file, "", StandardCharsets.UTF_8);
  }

  /// Whether the builder removed the site's archive, rather than never choosing one.
  public boolean removed() {
    if (file == null || !awaitWrite() || !Files.isRegularFile(file)) return false;
    try {
      return Files.readString(file, StandardCharsets.UTF_8).isBlank();
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
  }
}
