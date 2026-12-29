package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The checkpoints `state.json` names, and the next number to give. A value, never changed: the
/// store replaces its whole state only after the file holding the new one has been replaced, so a
/// failed write leaves memory and disk agreeing on the old state.
///
/// Not locked: the store builds and publishes it only under its own lock.
///
/// @param current the checkpoint a restore goes back to, or null before the first
/// @param previous the checkpoint undoing an accept goes back to, or null
/// @param retainedCurrent while tentative, the current checkpoint from before the turn, or null
/// @param retainedPrevious while tentative, the previous checkpoint from before the turn, or null
/// @param tentative whether `current` is a turn checkpoint that a discard can still drop
/// @param next the number the next checkpoint or saved copy takes
/// @param held the review kept open after an undo, whose before side is `current`, or null
record StoreState(
    @Nullable Checkpoint current,
    @Nullable Checkpoint previous,
    @Nullable Checkpoint retainedCurrent,
    @Nullable Checkpoint retainedPrevious,
    boolean tentative,
    long next,
    @Nullable Replay held) {
  static final StoreState EMPTY = new StoreState(null, null, null, null, false, 1, null);

  /// The ids `state.json` holds, before the store reads the manifests they name.
  record Ids(
      long next,
      @Nullable Long current,
      @Nullable Long previous,
      boolean tentative,
      @Nullable Long retainedCurrent,
      @Nullable Long retainedPrevious,
      RestoreJournal.@Nullable HeldReview held) {}

  /// Parses the ids in `stateFile`. A missing or mistyped field fails with a runtime exception,
  /// which the store reports as an unreadable state.
  static Ids parse(Path stateFile) throws IOException {
    var json = Json.object(Objects.requireNonNull(Json.read(stateFile)));
    return new Ids(
        (Long) Objects.requireNonNull(json.get("next")),
        (Long) json.get("current"),
        (Long) json.get("previous"),
        Boolean.TRUE.equals(json.get("tentative")),
        (Long) json.get("retained_current"),
        (Long) json.get("retained_previous"),
        RestoreJournal.HeldReview.read(json.get("held_review")));
  }

  /// `now` becomes current and `before` previous, forgetting any turn history. The next number
  /// never goes back and stays above `now`.
  StoreState committed(Checkpoint now, @Nullable Checkpoint before, @Nullable Replay held) {
    return new StoreState(now, before, null, null, false, Math.max(next, now.id() + 1), held);
  }

  /// A turn checkpoint becomes current while the accept history it replaces is retained for a
  /// discard.
  StoreState tentative(Checkpoint taken) {
    return new StoreState(
        taken, null, current, previous, true, Math.max(next, taken.id() + 1), null);
  }

  /// The turn checkpoint is dropped and the retained history is current again. The next number
  /// stays, so the dropped number is never reused.
  StoreState discarded() {
    return new StoreState(retainedCurrent, retainedPrevious, null, null, false, next, null);
  }

  StoreState withNext(long following) {
    return new StoreState(
        current, previous, retainedCurrent, retainedPrevious, tentative, following, held);
  }

  /// Whether the folder `name` under `checkpoints/` is a checkpoint this state names.
  boolean names(String name) {
    return names(current, name)
        || names(previous, name)
        || names(retainedCurrent, name)
        || names(retainedPrevious, name)
        || (held != null && names(held.after(), name));
  }

  private static boolean names(@Nullable Checkpoint checkpoint, String name) {
    return checkpoint != null && name.equals(Long.toString(checkpoint.id()));
  }

  /// Whether `journal` has already been published into this state, or closed over by it, so only
  /// its retirement is left.
  boolean publishes(RestoreJournal journal) {
    return closedOver(journal)
        || journal.publishes(current, previous == null ? 0 : previous.id(), held);
  }

  /// Whether this state accepted the site as it was while `journal` was still pending.
  boolean closedOver(RestoreJournal journal) {
    return current != null && current.id() == journal.closedBy();
  }

  /// The exact text of `state.json`, which earlier Studio versions also read.
  String text() {
    return "{\"current\":"
        + id(current)
        + ",\"previous\":"
        + id(previous)
        + ",\"next\":"
        + next
        + ",\"tentative\":"
        + tentative
        + ",\"retained_current\":"
        + id(retainedCurrent)
        + ",\"retained_previous\":"
        + id(retainedPrevious)
        + heldReviewText()
        + "}\n";
  }

  private static String id(@Nullable Checkpoint checkpoint) {
    return checkpoint == null ? "null" : Long.toString(checkpoint.id());
  }

  private String heldReviewText() {
    if (held == null) return "";
    return ",\"held_review\":"
        + Json.encode(Objects.requireNonNull(RestoreJournal.HeldReview.from(held)).describe());
  }
}
