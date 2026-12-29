package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.integer;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.object;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.jspecify.annotations.Nullable;

/// One journal per preferences folder, shared across sites and bounded by count and bytes.
final class MutationRecoveryStore {
  static final int MAX_RECORDS = 16;
  // A command of the most stages takes about 1 MiB of it.
  static final int MAX_BYTES = 4 * 1024 * 1024;
  private static final long VERSION = 1;
  private static final String HEADER = "{\"version\":" + VERSION + ",\"records\":[";
  private static final String FOOTER = "]}";
  private static final long LOCK_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
  private static final long LOCK_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
  private static final SaveQueue WRITES = new SaveQueue("studio-mutation-recovery-write-");
  private static final Set<String> RECORD_FIELDS =
      Set.of(
          "invocation",
          "site",
          "observed",
          "mode",
          "server",
          "plan",
          "reviewed_receipt",
          "reported_receipt",
          "status",
          "stages");

  private final Path file;
  private volatile boolean saveFailed;

  MutationRecoveryStore(Path directory) {
    file = directory.toAbsolutePath().normalize().resolve("mutation-recovery.json");
  }

  static CompletableFuture<Void> flushWrites() {
    return WRITES.flush();
  }

  boolean saveFailed() {
    return saveFailed;
  }

  void reportSaveFailure() {
    saveFailed = true;
    StudioDiagnostics.record("Could not save an uncertain world command in the settings folder");
  }

  void remember(MutationRecovery recovery) {
    WRITES.enqueue(
        file,
        () -> {
          try {
            appendWithLock(recovery);
          } catch (IOException | RuntimeException failure) {
            reportSaveFailure();
            throw failure;
          }
        });
  }

  CompletableFuture<List<MutationRecovery>> readForSite(Path canonicalSite) {
    return WRITES
        .forFile(file)
        .thenApplyAsync(
            ignored -> {
              try {
                String key = MutationRecovery.siteKey(canonicalSite);
                return read().stream().filter(record -> key.equals(record.siteKey())).toList();
              } catch (IOException failure) {
                throw new CompletionException(failure);
              }
            },
            Thread::startVirtualThread);
  }

  private void appendWithLock(MutationRecovery recovery) throws IOException {
    Files.createDirectories(file.getParent());
    // Lock a stable sibling so another instance can merge against the replacement journal.
    // Closing the channel releases the lock. Removing its file would split future writers.
    var lock = file.resolveSibling("mutation-recovery.lock");
    try (var channel =
        FileChannel.open(
            lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
      acquireLock(channel);
      append(recovery);
    }
  }

  private static void acquireLock(FileChannel channel) throws IOException {
    long deadline = System.nanoTime() + LOCK_WAIT_NANOS;
    do {
      if (tryLock(channel)) return;
      long remaining = deadline - System.nanoTime();
      if (remaining > 0) {
        try {
          TimeUnit.NANOSECONDS.sleep(Math.min(remaining, LOCK_POLL_NANOS));
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IOException(
              "Interrupted while waiting to save uncertain commands.", interrupted);
        }
      }
    } while (deadline - System.nanoTime() > 0);
    // The preferences write queue also serves other folders. Leave them a turn even if this
    // journal's lock stays held for the rest of the session.
    throw new IOException("Timed out waiting to save uncertain commands.");
  }

  private static boolean tryLock(FileChannel channel) throws IOException {
    try {
      return channel.tryLock() != null;
    } catch (OverlappingFileLockException heldInThisProcess) {
      return false;
    }
  }

  private void append(MutationRecovery recovery) throws IOException {
    var records = new ArrayList<>(read());
    if (records.stream().anyMatch(record -> record.invocationId().equals(recovery.invocationId())))
      return;
    if (records.size() == MAX_RECORDS) records.removeFirst();
    records.add(recovery);
    writeAtomically(payload(records));
  }

  private static byte[] payload(List<MutationRecovery> records) throws IOException {
    var kept = new ArrayDeque<String>();
    int bytes = HEADER.length() + FOOTER.length();
    for (var record : records.reversed()) {
      // Every encoded field is ASCII. The validated maximum stage count lets any one record fit.
      String encoded = Json.encode(encodeRecord(record));
      int added = encoded.length() + (kept.isEmpty() ? 0 : 1);
      if (bytes + added > MAX_BYTES) break;
      kept.addFirst(encoded);
      bytes += added;
    }
    if (kept.isEmpty()) throw new IOException("The newest saved mutation exceeds the size limit.");
    return (HEADER + String.join(",", kept) + FOOTER).getBytes(StandardCharsets.UTF_8);
  }

  private void writeAtomically(byte[] bytes) throws IOException {
    var temporary = Files.createTempFile(file.getParent(), "mutation-recovery-", ".tmp");
    try {
      try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        var buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
        channel.force(true);
      }
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private List<MutationRecovery> read() throws IOException {
    try {
      var attributes =
          Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (!attributes.isRegularFile())
        throw new IOException("Saved mutations are not a regular file.");
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        var bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES)
          throw new IOException("Saved mutations exceed the size limit.");
        return decode(
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
      }
    } catch (NoSuchFileException absent) {
      return List.of();
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Saved mutation records are invalid.", invalid);
    }
  }

  private static List<MutationRecovery> decode(String text) {
    var journal = object(Json.parse(text));
    keys(journal, Set.of("version", "records"), Set.of());
    if (integer(journal, "version") != VERSION
        || !(journal.get("records") instanceof List<?> records)
        || records.size() > MAX_RECORDS) throw new IllegalArgumentException("Invalid journal");
    var decoded = new ArrayList<MutationRecovery>();
    var invocations = new HashSet<UUID>();
    for (var value : records) {
      var record = decodeRecord(object(value));
      if (!invocations.add(record.invocationId()))
        throw new IllegalArgumentException("Duplicate saved command ID");
      decoded.add(record);
    }
    return List.copyOf(decoded);
  }

  private static Map<String, @Nullable Object> encodeRecord(MutationRecovery record) {
    return Map.of(
        "invocation", record.invocationId().toString(),
        "site", record.siteKey(),
        "observed", record.observedAt().toEpochMilli(),
        "mode", record.mode().name(),
        "server", record.server(),
        "plan", record.plan(),
        "reviewed_receipt", optionalId(record.reviewedReceipt()),
        "reported_receipt", optionalId(record.reportedReceipt()),
        "status", record.capturedStatus().name(),
        "stages", record.stages().stream().map(MutationRecoveryStore::encodeStage).toList());
  }

  private static MutationRecovery decodeRecord(Map<String, @Nullable Object> record) {
    keys(record, RECORD_FIELDS, Set.of());
    var invocation = string(record, "invocation");
    var id = UUID.fromString(invocation);
    if (!id.toString().equals(invocation))
      throw new IllegalArgumentException("Invalid saved command ID");
    if (!(record.get("observed") instanceof Long observed))
      throw new IllegalArgumentException("Invalid time for a saved command");
    if (!(record.get("stages") instanceof List<?> stages)
        || stages.size() > MutationRecovery.MAX_STAGES)
      throw new IllegalArgumentException("Invalid saved stage count");
    return new MutationRecovery(
        id,
        string(record, "site"),
        Instant.ofEpochMilli(observed),
        MutationReview.Mode.valueOf(string(record, "mode")),
        string(record, "server"),
        string(record, "plan"),
        absentId(string(record, "reviewed_receipt")),
        absentId(string(record, "reported_receipt")),
        MutationOutcome.Status.valueOf(string(record, "status")),
        stages.stream().map(MutationRecoveryStore::decodeStage).toList());
  }

  // Store stage facts without the paths or other fields already established by the report.
  private static List<Object> encodeStage(MutationRecovery.Stage stage) {
    return List.of(stage.index(), stage.receipt(), optionalId(stage.reverses()), stage.cells());
  }

  private static MutationRecovery.Stage decodeStage(Object value) {
    if (!(value instanceof List<?> stage)
        || stage.size() != 4
        || !(stage.get(0) instanceof Long index)
        || !(stage.get(1) instanceof String receipt)
        || !(stage.get(2) instanceof String reverses)
        || !(stage.get(3) instanceof Long cells))
      throw new IllegalArgumentException("Invalid saved stage");
    return new MutationRecovery.Stage(index, receipt, absentId(reverses), cells);
  }

  private static String optionalId(@Nullable String id) {
    return id == null ? "" : id;
  }

  private static @Nullable String absentId(String id) {
    return id.isEmpty() ? null : id;
  }
}
