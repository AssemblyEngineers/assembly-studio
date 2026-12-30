package org.assemblyengine.studio.workspace.worldchange;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// Keeps pending verification in Studio's preferences so it can be shown when the site reopens.
public final class PendingOperationStore implements SiteOperationVerification.Progress {
  private static final int MAX_RECORD_BYTES = 1024 * 1024;
  static final SaveQueue WRITES = new SaveQueue("studio-operation-write-");

  private final Path file;
  private final Path site;

  public PendingOperationStore(Path file, Path site) {
    this.file = file;
    this.site = site.toAbsolutePath().normalize();
  }

  @Override
  public CompletableFuture<@Nullable State> load() {
    return load(file, site);
  }

  @Override
  public CompletableFuture<Void> save(State state) {
    if (!site.equals(state.operation().site()))
      return CompletableFuture.failedFuture(
          new IOException("Verification belongs to another site."));
    return save(file, state);
  }

  public static Path file(Path preferencesDirectory, Path site, String siteName) {
    return preferencesDirectory
        .resolve("operations")
        .resolve(LayoutStore.stem(site, siteName) + ".json");
  }

  /// Look up every name for this root. The old site and the world can have different display names.
  /// An unreadable record is as unsafe as one with outstanding work.
  public static List<Path> unfinished(Path preferencesDirectory, Path root) throws IOException {
    var directory = preferencesDirectory.resolve("operations");
    var suffix = LayoutStore.stem(root, "") + ".json";
    var pending = new ArrayList<Path>();
    try (var files = Files.newDirectoryStream(directory, "*" + suffix)) {
      for (var file : files) {
        var state = load(file, root).join();
        if (state != null && OperationFollowThrough.pending(state)) pending.add(file);
      }
    } catch (NoSuchFileException absent) {
      return List.of();
    }
    pending.sort(Path::compareTo);
    return List.copyOf(pending);
  }

  static CompletableFuture<@Nullable State> load(Path file, Path site) {
    var record = file.toAbsolutePath().normalize();
    var root = site.toAbsolutePath().normalize();
    // Capture the barrier at open, before dispatching the read. Atomic replacement makes the
    // record whole even if a later write starts while it is being read.
    return WRITES
        .forFile(record)
        .thenApplyAsync(
            ignored -> read(record, root),
            task -> Thread.ofVirtual().name("studio-operation-read").start(task));
  }

  private static @Nullable State read(Path file, Path root) {
    try {
      var attributes =
          Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (!attributes.isRegularFile())
        throw new IOException("Pending verification is not a regular file.");
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        var bytes = input.readNBytes(MAX_RECORD_BYTES + 1);
        if (bytes.length > MAX_RECORD_BYTES)
          throw new IOException("Pending verification exceeds the record size limit.");
        var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var state = OperationFollowThrough.decode(text, root);
        if (state == null) throw new IOException("Pending verification record is invalid.");
        return state;
      }
    } catch (NoSuchFileException absent) {
      return null;
    } catch (IOException unreadable) {
      throw new CompletionException(unreadable);
    }
  }

  static CompletableFuture<Void> save(Path file, State state) {
    var record = file.toAbsolutePath().normalize();
    return WRITES.enqueue(record, () -> write(record, payload(state)));
  }

  private static byte @Nullable [] payload(State state) throws IOException {
    if (!OperationFollowThrough.pending(state)) return null;
    var text = OperationFollowThrough.encode(state);
    if (!StandardCharsets.UTF_8.newEncoder().canEncode(text))
      throw new IOException("Pending verification is not valid UTF-8.");
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_RECORD_BYTES)
      throw new IOException("Pending verification exceeds the record size limit.");
    // Legacy records can load with a discarded snapshot. A new write must preserve the snapshot
    // it promises to resume against, or leave the prior record intact and report the failure.
    var root = state.operation().site().toAbsolutePath().normalize();
    var restored = OperationFollowThrough.decode(text, root);
    if (restored == null || !Objects.equals(restored.snapshot(), state.snapshot()))
      throw new IOException("Pending verification cannot be restored.");
    return bytes;
  }

  public static CompletableFuture<Void> flushWrites() {
    return WRITES.flush();
  }

  private static void write(Path file, byte @Nullable [] bytes) throws IOException {
    if (bytes == null) {
      Files.deleteIfExists(file);
      return;
    }
    Files.createDirectories(file.getParent());
    var temporary = Files.createTempFile(file.getParent(), "pending-", ".tmp");
    try {
      Files.write(temporary, bytes);
      DurableFiles.force(temporary);
      DurableFiles.replace(temporary, file);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
