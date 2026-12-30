package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The approval survives a restart. A legacy conflict is a report. A world conflict keeps the
/// interrupted decision and its confirmation evidence until all the files agree again.
record RestoreJournal(
    long checkpoint,
    boolean fromSaved,
    @Nullable Long previousAfter,
    long backup,
    Restoration plan,
    @Nullable Map<String, String> approved,
    @Nullable Map<String, String> confirmed,
    boolean applying,
    @Nullable HeldReview held,
    @Nullable RestoreConflict conflict,
    long closedBy) {
  /// The exact subset of an acceptance kept available in Review after Undo.
  record HeldReview(long accepted, List<String> paths) {
    HeldReview {
      paths = List.copyOf(paths);
    }

    static @Nullable HeldReview from(@Nullable Replay replay) {
      if (replay == null) return null;
      return new HeldReview(
          replay.after().id(), replay.changes().stream().map(FileChange::path).toList());
    }

    static @Nullable HeldReview read(@Nullable Object value) {
      if (value == null) return null;
      var json = Json.object(value);
      return new HeldReview(
          (Long) Objects.requireNonNull(json.get("accepted")),
          RestoreJournal.paths(json.get("paths")));
    }

    Map<String, Object> describe() {
      return Map.of("accepted", accepted, "paths", paths);
    }
  }

  RestoreJournal(
      long checkpoint,
      boolean fromSaved,
      @Nullable Long previousAfter,
      long backup,
      Restoration plan,
      Map<String, String> approved) {
    this(
        checkpoint,
        fromSaved,
        previousAfter,
        backup,
        plan,
        approved,
        Map.of(),
        false,
        null,
        null,
        0);
  }

  RestoreJournal {
    if (checkpoint <= 0
        || backup < 0
        || (previousAfter != null && (fromSaved || previousAfter < 0)))
      throw new IllegalArgumentException("Invalid restore checkpoints.");
    if (held != null && (!Long.valueOf(0).equals(previousAfter) || held.accepted() <= checkpoint))
      throw new IllegalArgumentException("A held review requires an Undo restore record.");
    if (approved != null) approved = Map.copyOf(approved);
    if (confirmed != null) {
      confirmed = Map.copyOf(confirmed);
      if (!confirmed.isEmpty() && !Set.copyOf(plan.filePaths()).containsAll(confirmed.keySet()))
        throw new IllegalArgumentException("Confirmed files must belong to the restore.");
    }
  }

  RestoreJournal holding(@Nullable Replay acceptance) {
    return new RestoreJournal(
        checkpoint,
        fromSaved,
        previousAfter,
        backup,
        plan,
        approved,
        confirmed,
        applying,
        HeldReview.from(acceptance),
        null,
        closedBy);
  }

  /// This restore, to be dropped once the checkpoint numbered `id` is current. The mark and the
  /// state that names that checkpoint are two files, so the restore still stands if only the mark
  /// was written.
  RestoreJournal closedBy(long id) {
    return new RestoreJournal(
        checkpoint,
        fromSaved,
        previousAfter,
        backup,
        plan,
        approved,
        confirmed,
        applying,
        held,
        conflict,
        id);
  }

  /// A restored digest or [CheckpointStore#MISSING_FILE] for each confirmed mutation. Legacy
  /// records have no confirmation evidence.
  Map<String, String> confirmedFiles() {
    return confirmed == null ? Map.of() : confirmed;
  }

  RestoreJournal beginning() {
    return withProgress(confirmedFiles(), true, null);
  }

  RestoreJournal retrying(Set<String> paths) {
    var versions = new LinkedHashMap<>(confirmedFiles());
    versions.keySet().removeAll(paths);
    return withProgress(versions, true, null);
  }

  RestoreJournal confirming(Checkpoint source, Restoration completed) {
    var versions = new LinkedHashMap<>(confirmedFiles());
    // A restore reports a write only after it read the file's copy from the source.
    for (var path : completed.written())
      versions.putIfAbsent(path, Objects.requireNonNull(source.digests().get(path)));
    for (var path : completed.deleted()) versions.putIfAbsent(path, CheckpointStore.MISSING_FILE);
    return withProgress(versions, false, null);
  }

  private RestoreJournal withProgress(
      Map<String, String> versions, boolean inFlight, @Nullable RestoreConflict failure) {
    return new RestoreJournal(
        checkpoint,
        fromSaved,
        previousAfter,
        backup,
        plan,
        approved,
        versions,
        inFlight,
        held,
        failure,
        closedBy);
  }

  boolean publishes(@Nullable Checkpoint target, long previous, @Nullable Replay review) {
    return target != null
        && target.id() == checkpoint
        && Long.valueOf(previous).equals(previousAfter)
        && Objects.equals(held, HeldReview.from(review));
  }

  /// A replaced approval can be stopped only while the rest of the published attempt matches.
  boolean matchesExceptApproval(RestoreJournal other) {
    return new RestoreJournal(
            checkpoint,
            fromSaved,
            previousAfter,
            backup,
            plan,
            other.approved,
            confirmed,
            applying,
            held,
            conflict,
            closedBy)
        .equals(other);
  }

  RestoreJournal stoppedAt(RestoreConflict failure) {
    return withProgress(confirmedFiles(), false, failure);
  }

  boolean retains(long id) {
    return conflict == null
        && ((!fromSaved && checkpoint == id)
            || Long.valueOf(id).equals(previousAfter)
            || held != null && held.accepted() == id);
  }

  static RestoreJournal read(Path record) throws IOException {
    try {
      var json = Json.object(Objects.requireNonNull(Json.read(record)));
      long backup = (Long) Objects.requireNonNull(json.getOrDefault("backup", 0L));
      return new RestoreJournal(
          (Long) Objects.requireNonNull(json.get("checkpoint")),
          (Boolean) Objects.requireNonNull(json.getOrDefault("saved_source", false)),
          (Long) json.get("previous_after"),
          backup,
          readPlan(json),
          readVersions(json.get("was")),
          readVersions(json.get("confirmed")),
          (Boolean) Objects.requireNonNull(json.getOrDefault("applying", false)),
          HeldReview.read(json.get("held_review")),
          readConflict(json.get("conflict"), backup),
          (Long) Objects.requireNonNull(json.getOrDefault("closed_by", 0L)));
    } catch (RuntimeException unreadable) {
      throw new IOException("The restore record is unreadable: " + record, unreadable);
    }
  }

  private static Restoration readPlan(Map<String, @Nullable Object> json) {
    return new Restoration(
        paths(json.get("write")),
        paths(json.get("delete")),
        paths(json.getOrDefault("mkdir", List.of())),
        paths(json.getOrDefault("rmdir", List.of())));
  }

  private static List<String> paths(@Nullable Object value) {
    return Json.array(Objects.requireNonNull(value)).stream()
        .map(path -> (String) Objects.requireNonNull(path))
        .toList();
  }

  private static @Nullable Map<String, String> readVersions(@Nullable Object value) {
    if (value == null) return null;
    var versions = new LinkedHashMap<String, String>();
    Json.object(value)
        .forEach((path, digest) -> {
          String text = (String) Objects.requireNonNull(digest);
          versions.put(path, text.isEmpty() ? CheckpointStore.MISSING_FILE : text);
        });
    return versions;
  }

  private static @Nullable RestoreConflict readConflict(@Nullable Object value, long backup) {
    if (value == null) return null;
    var conflict = Json.object(value);
    return new RestoreConflict(
        (String) Objects.requireNonNull(conflict.get("path")),
        null,
        readPlan(Json.object(Objects.requireNonNull(conflict.get("completed")))),
        backup,
        null);
  }

  String text() {
    var json = describe(plan);
    json.put("checkpoint", checkpoint);
    if (previousAfter != null) json.put("previous_after", previousAfter);
    if (fromSaved) json.put("saved_source", true);
    if (held != null) json.put("held_review", held.describe());
    if (backup != 0) json.put("backup", backup);
    if (approved != null) json.put("was", describeVersions(approved));
    if (confirmed != null) json.put("confirmed", describeVersions(confirmed));
    if (applying) json.put("applying", true);
    if (closedBy != 0) json.put("closed_by", closedBy);
    if (conflict != null)
      json.put(
          "conflict", Map.of("path", conflict.path(), "completed", describe(conflict.completed())));
    return Json.encode(json) + "\n";
  }

  private Map<String, String> describeVersions(Map<String, String> versions) {
    var described = new LinkedHashMap<String, String>();
    for (var path : plan.filePaths()) {
      String digest = versions.get(path);
      if (digest != null)
        described.put(path, CheckpointStore.MISSING_FILE.equals(digest) ? "" : digest);
    }
    return described;
  }

  private static Map<String, Object> describe(Restoration plan) {
    var json = new LinkedHashMap<String, Object>();
    json.put("write", plan.written());
    json.put("delete", plan.deleted());
    json.put("mkdir", plan.createFolders());
    json.put("rmdir", plan.removeFolders());
    return json;
  }
}
