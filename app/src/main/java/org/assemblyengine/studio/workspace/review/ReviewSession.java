package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.jspecify.annotations.Nullable;

/// The comparison being reviewed in one workspace. Its live address request is scoped to the
/// current files and compile. A keep can take ownership of that request for its undo history even
/// if the comparison closes before the answer arrives. Access belongs to the event thread.
final class ReviewSession {
  private record Contents(long checkpoint, List<Review.FileDiff> files) {
    Contents(Review review) {
      this(review.checkpoint(), review.files());
    }
  }

  static final class AddressRequest {
    private final Optional<String> snapshot;

    private AddressRequest(Optional<String> snapshot) {
      this.snapshot = snapshot;
    }

    Optional<String> snapshot() {
      return snapshot;
    }
  }

  private @Nullable Review review;
  private @Nullable Review adopting;
  private @Nullable Contents contents;
  private List<AddressChanges.Change> changes = List.of();
  private @Nullable AddressRequest live;
  private @Nullable CompletableFuture<List<AddressChanges.Change>> saved;
  private final Map<DesignHistory.Step, List<AddressChanges.Change>> kept = new WeakHashMap<>();
  private final Map<AddressRequest, List<DesignHistory.Step>> awaiting = new HashMap<>();
  private int answersWhileClosing;

  @Nullable Review review() {
    return review;
  }

  void show(Review next, boolean reopened) {
    review = next;
    var nextContents = new Contents(next);
    if (nextContents.equals(contents)) return;
    contents = nextContents;
    cancelSaved();
    if (!reopened) changes = List.of();
    live = null;
  }

  /// A new comparison has yet to be read. Its contents are reconciled when it arrives.
  void clearReview() {
    review = null;
  }

  void reopen(DesignHistory.Step step) {
    clearReview();
    changes = kept.getOrDefault(step, List.of());
  }

  void closeReview() {
    clearReview();
    contents = null;
    adopting = null;
    cancelSaved();
    live = null;
    changes = List.of();
  }

  /// The editor can adopt an agent's saved files asynchronously. Its completion cannot publish an
  /// older listing or release the disk reservation for a newer adoption.
  void beginAdoption(Review next) {
    adopting = next;
  }

  boolean adopting() {
    return adopting != null;
  }

  boolean finishAdoption(Review expected) {
    if (adopting != expected) return false;
    adopting = null;
    return true;
  }

  List<AddressChanges.Change> changes() {
    return changes;
  }

  boolean updateChanges(List<AddressChanges.Change> found) {
    if (changes.equals(found)) return false;
    changes = found;
    return true;
  }

  /// Retires the live answer when its check can no longer describe the comparison.
  void discardLiveAddresses() {
    live = null;
    changes = List.of();
  }

  Optional<String> snapshotAsked() {
    return live == null ? Optional.empty() : live.snapshot();
  }

  AddressRequest requestAddresses(Optional<String> snapshot) {
    live = new AddressRequest(snapshot);
    return live;
  }

  boolean isCurrent(@Nullable AddressRequest request) {
    return request != null && live == request;
  }

  void retire(AddressRequest request) {
    if (isCurrent(request)) live = null;
  }

  /// Disk can close the proposal before the event thread records the acceptance.
  void answerDuringDecision(List<AddressChanges.Change> found) {
    answersWhileClosing++;
    changes = found;
  }

  int answersWhileClosing() {
    return answersWhileClosing;
  }

  void keep(DesignHistory.Step step, Supplier<Optional<String>> currentSnapshot) {
    kept.put(step, changes);
    var request = live;
    if (changes.isEmpty()
        && request != null
        && request.snapshot().isPresent()
        && request.snapshot().equals(currentSnapshot.get()))
      awaiting.computeIfAbsent(request, ignored -> new ArrayList<>()).add(step);
  }

  /// Delivers a late answer to the steps that kept this request, before considering the live view.
  boolean completeKept(
      AddressRequest request,
      List<AddressChanges.Change> found,
      DesignHistory.@Nullable Step reopened) {
    var steps = awaiting.remove(request);
    if (steps == null) return false;
    for (var step : steps) kept.put(step, found);
    return steps.contains(reopened);
  }

  @Nullable List<AddressChanges.Change> keptChanges(DesignHistory.Step step) {
    return kept.get(step);
  }

  void forget(DesignHistory.Step step) {
    kept.remove(step);
    awaiting.values().forEach(steps -> steps.remove(step));
    awaiting.values().removeIf(List::isEmpty);
  }

  boolean readingSaved() {
    return saved != null;
  }

  void trackSaved(CompletableFuture<List<AddressChanges.Change>> request) {
    saved = request;
  }

  boolean isSavedRequest(CompletableFuture<List<AddressChanges.Change>> request) {
    return saved == request;
  }

  void retryFailedSaved() {
    if (saved != null && saved.isCompletedExceptionally()) cancelSaved();
  }

  void cancelSaved() {
    if (saved != null) saved.cancel(false);
    saved = null;
  }
}
