package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/// The store's `restore.json`, which exists only while a restore is under way or a recorded
/// conflict is kept as a report. A restore writes it before it changes the site, so a crash in
/// between can be finished on the next open.
///
/// The file is one a person could edit, so every change to an existing record first checks that the
/// file still holds the record the caller last published: [#replace] and [#retire] refuse when it
/// does not, rather than overwrite or drop a record they did not write.
///
/// Not locked: the store calls it only under its own lock.
final class RestoreRecord {
  private final Path file;

  /// @param folder the store folder the record lives in
  RestoreRecord(Path folder) {
    this.file = folder.resolve("restore.json");
  }

  /// The record, or null when there is none.
  ///
  /// @throws IOException if it exists and cannot be read
  @Nullable RestoreJournal read() throws IOException {
    return Files.isRegularFile(file) ? RestoreJournal.read(file) : null;
  }

  /// Whether there is certainly no record. Anything at the path, even an unreadable one, counts as
  /// a record.
  boolean absent() {
    return Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
  }

  /// Refuses while a restore is unfinished. A record that only reports a conflict does not block.
  ///
  /// @throws IOException if a record exists that is unreadable or not a stopped conflict
  void requireNone() throws IOException {
    if (absent()) return;
    var journal = read();
    if (journal == null || journal.conflict() == null)
      throw new IOException("An earlier restore is still pending. Nothing changed.");
  }

  /// Writes `journal` as the record, replacing any earlier one whole.
  void record(RestoreJournal journal) throws IOException {
    StoreFiles.replace(file, journal.text());
  }

  /// Replaces the record `expected` with `next`, or does nothing when they are equal.
  ///
  /// @throws IOException if the file no longer holds `expected`, or cannot be written
  void replace(RestoreJournal expected, RestoreJournal next) throws IOException {
    requireRecord(expected);
    if (expected.equals(next)) return;
    StoreFiles.replace(file, next.text());
  }

  /// Removes the record `expected`, which the restore it describes has settled.
  ///
  /// @throws IOException if the file no longer holds `expected`, or cannot be removed
  void retire(RestoreJournal expected) throws IOException {
    requireRecord(expected);
    Files.delete(file);
  }

  /// Removes whatever record there is, for a decision that settles a stopped restore outright.
  void delete() throws IOException {
    Files.deleteIfExists(file);
  }

  boolean unchanged(@Nullable RestoreJournal expected) throws IOException {
    if (expected == null) return absent();
    // A conflict reloaded from disk has no live recovery callback. Compare the recorded evidence.
    var current = read();
    return current != null && expected.text().equals(current.text());
  }

  private void requireRecord(RestoreJournal expected) throws IOException {
    if (!unchanged(expected))
      throw new IOException("The pending restore changed before Studio could record progress.");
  }
}
