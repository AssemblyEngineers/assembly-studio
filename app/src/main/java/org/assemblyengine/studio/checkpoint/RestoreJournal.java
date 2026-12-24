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

/// The approval survives a restart. A recorded conflict makes the journal a report so an
/// interrupted decision cannot resume after the user has seen it fail.
record RestoreJournal(
    long checkpoint,
    boolean fromSaved,
    Long previousAfter,
    long backup,
    Restoration plan,
    Map<String, String> approved,
    Map<String, String> confirmed,
    boolean applying,
    HeldReview held,
    RestoreConflict conflict,
    long closedBy) {
  /// The exact subset of an acceptance kept available in Review after Undo.
  record HeldReview(long accepted, List<String> paths) {
    HeldReview {
      paths = List.copyOf(paths);
    }

    static HeldReview from(Replay replay) {
      if (replay == null) return null;
      return new HeldReview(
          replay.after().id(), replay.changes().stream().map(FileChange::path).toList());
    }

    static HeldReview read(Object value) {
      if (value == null) return null;
      var json = Json.object(value);
      return new HeldReview((Long) json.get("accepted"), RestoreJournal.paths(json.get("paths")));
    }

    Map<String, Object> describe() {
      return Map.of("accepted", accepted, "paths", paths);
    }
  }

  RestoreJournal(
      long checkpoint,
      boolean fromSaved,
      Long previousAfter,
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

  RestoreJournal holding(Replay acceptance) {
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

  RestoreJournal confirming(Checkpoint source, Restoration completed) {
    var versions = new LinkedHashMap<>(confirmedFiles());
    for (var path : completed.written()) versions.putIfAbsent(path, source.digests().get(path));
    for (var path : completed.deleted()) versions.putIfAbsent(path, CheckpointStore.MISSING_FILE);
    return withProgress(versions, false, null);
  }

  private RestoreJournal withProgress(
      Map<String, String> versions, boolean inFlight, RestoreConflict failure) {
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

  boolean publishes(Checkpoint target, long previous, Replay review) {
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
      var json = Json.object(Json.read(record));
      long backup = (Long) json.getOrDefault("backup", 0L);
      return new RestoreJournal(
          (Long) json.get("checkpoint"),
          (Boolean) json.getOrDefault("saved_source", false),
          (Long) json.get("previous_after"),
          backup,
          readPlan(json),
          readVersions(json.get("was")),
          readVersions(json.get("confirmed")),
          (Boolean) json.getOrDefault("applying", false),
          HeldReview.read(json.get("held_review")),
          readConflict(json.get("conflict"), backup),
          (Long) json.getOrDefault("closed_by", 0L));
    } catch (RuntimeException unreadable) {
      throw new IOException("The restore record is unreadable: " + record, unreadable);
    }
  }

  private static Restoration readPlan(Map<String, Object> json) {
    return new Restoration(
        paths(json.get("write")),
        paths(json.get("delete")),
        paths(json.getOrDefault("mkdir", List.of())),
        paths(json.getOrDefault("rmdir", List.of())));
  }

  private static List<String> paths(Object value) {
    return Json.array(value).stream().map(String.class::cast).toList();
  }

  private static Map<String, String> readVersions(Object value) {
    if (value == null) return null;
    var versions = new LinkedHashMap<String, String>();
    Json.object(value)
        .forEach((path, digest) -> {
          String text = (String) digest;
          versions.put(path, text.isEmpty() ? CheckpointStore.MISSING_FILE : text);
        });
    return versions;
  }

  private static RestoreConflict readConflict(Object value, long backup) {
    if (value == null) return null;
    var conflict = Json.object(value);
    return new RestoreConflict(
        (String) conflict.get("path"),
        null,
        readPlan(Json.object(conflict.get("completed"))),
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
