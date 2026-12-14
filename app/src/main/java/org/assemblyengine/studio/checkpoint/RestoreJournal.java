package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    RestoreConflict conflict) {
  RestoreJournal(
      long checkpoint,
      boolean fromSaved,
      Long previousAfter,
      long backup,
      Restoration plan,
      Map<String, String> approved) {
    this(checkpoint, fromSaved, previousAfter, backup, plan, approved, null);
  }

  RestoreJournal {
    if (checkpoint <= 0
        || backup < 0
        || (previousAfter != null && (fromSaved || previousAfter < 0)))
      throw new IllegalArgumentException("Invalid restore checkpoints.");
    if (approved != null) approved = Map.copyOf(approved);
  }

  RestoreJournal stoppedAt(RestoreConflict failure) {
    return new RestoreJournal(
        checkpoint, fromSaved, previousAfter, backup, plan, approved, failure);
  }

  boolean retains(long id) {
    return conflict == null
        && ((!fromSaved && checkpoint == id) || Long.valueOf(id).equals(previousAfter));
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
          readApproval(json.get("was")),
          readConflict(json.get("conflict"), backup));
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

  private static Map<String, String> readApproval(Object value) {
    if (value == null) return null;
    var approved = new LinkedHashMap<String, String>();
    Json.object(value)
        .forEach((path, digest) -> {
          String text = (String) digest;
          approved.put(path, text.isEmpty() ? CheckpointStore.MISSING_FILE : text);
        });
    return approved;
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
    if (backup != 0) json.put("backup", backup);
    var was = new LinkedHashMap<String, String>();
    for (var path : plan.filePaths()) {
      String digest = approved.get(path);
      was.put(path, CheckpointStore.MISSING_FILE.equals(digest) ? "" : digest);
    }
    json.put("was", was);
    if (conflict != null)
      json.put(
          "conflict", Map.of("path", conflict.path(), "completed", describe(conflict.completed())));
    return Json.encode(json) + "\n";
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
