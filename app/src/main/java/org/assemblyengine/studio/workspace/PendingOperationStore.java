package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.lifecycle.SaveQueue;

/// Keeps pending verification in Studio's preferences so it can be shown when the site reopens.
final class PendingOperationStore {
  private static final int MAX_RECORD_BYTES = 1024 * 1024;
  static final SaveQueue WRITES = new SaveQueue("studio-operation-write-");

  private PendingOperationStore() {}

  static Path file(Path preferencesDirectory, Path site, String siteName) {
    return preferencesDirectory
        .resolve("operations")
        .resolve(LayoutStore.stem(site, siteName) + ".json");
  }

  static CompletableFuture<OperationFollowThrough.State> load(Path file, Path site) {
    var root = site.toAbsolutePath().normalize();
    return CompletableFuture.supplyAsync(
        () -> read(file, root),
        task -> Thread.ofVirtual().name("studio-operation-read").start(task));
  }

  private static OperationFollowThrough.State read(Path file, Path root) {
    try {
      WRITES.forFile(file).join();
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        var bytes = input.readNBytes(MAX_RECORD_BYTES + 1);
        if (bytes.length > MAX_RECORD_BYTES) return null;
        return OperationFollowThrough.decode(new String(bytes, StandardCharsets.UTF_8), root);
      }
    } catch (IOException | RuntimeException unreadable) {
      // The receipts are still available when an unreadable record is skipped.
      return null;
    }
  }

  static CompletableFuture<Void> save(Path file, OperationFollowThrough.State state) {
    String text =
        OperationFollowThrough.pending(state) ? OperationFollowThrough.encode(state) : null;
    return WRITES.enqueue(file, () -> write(file, text));
  }

  private static void write(Path file, String text) throws IOException {
    if (text == null) {
      Files.deleteIfExists(file);
      return;
    }
    Files.createDirectories(file.getParent());
    var temporary = Files.createTempFile(file.getParent(), "pending-", ".tmp");
    try {
      Files.writeString(temporary, text);
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
