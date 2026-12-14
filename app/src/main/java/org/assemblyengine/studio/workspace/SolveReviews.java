package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.StaleSolveEvents;

/// The solve under review and its acceptance admission. A review set is one offer in solve order,
/// so no member can be submitted separately. The editor and transaction still check file versions,
/// fingerprints and destinations before writing.
final class SolveReviews {
  sealed interface Offer permits Single, Batch {
    List<SolverOffer.Request> requests();
  }

  record Single(
      SolverOffer.Request request,
      SolverOffer offer,
      JobPreviews.Origin origin,
      List<SolverAcceptance.FileSummary> files)
      implements Offer {
    @Override
    public List<SolverOffer.Request> requests() {
      return List.of(request);
    }

    boolean designChanged(Long openVersion) {
      return !Objects.equals(openVersion, offer.version());
    }

    boolean changesNothing() {
      return !files.isEmpty() && files.stream().allMatch(file -> "Unchanged".equals(file.change()));
    }
  }

  record Member(
      StaleSolveEvents.Job job,
      SolverOffer.Request request,
      SolverOffer offer,
      List<SolverAcceptance.FileSummary> files,
      JobReport report) {}

  record Batch(List<Member> members, long generation, long started) implements Offer {
    Batch {
      members = List.copyOf(members);
    }

    @Override
    public List<SolverOffer.Request> requests() {
      return members.stream().map(Member::request).toList();
    }
  }

  sealed interface Block {
    enum OutOfDate implements Block {
      INSTANCE
    }

    record CloseFile(Path design) implements Block {}

    record Wait(String reason) implements Block {}
  }

  record Deferred(Single review, long generation) {}

  enum Refusal {
    REPLACED,
    DESIGN_CHANGED
  }

  private record Active(Offer offer, boolean stale) {}

  // UI transitions run on the event thread. The transaction checks review identity and
  // invalidation together on the editor's I/O thread.
  private volatile Active active;
  private Deferred deferred;

  boolean open() {
    return active != null;
  }

  Single single() {
    var now = active;
    return now != null && now.offer() instanceof Single single ? single : null;
  }

  Batch batch() {
    var now = active;
    return now != null && now.offer() instanceof Batch batch ? batch : null;
  }

  void show(Offer offer) {
    active = new Active(offer, false);
  }

  void clear() {
    active = null;
  }

  boolean needsRerun() {
    var now = active;
    return now != null && now.stale();
  }

  void requireRerun(Offer expected) {
    var now = active;
    if (now != null && now.offer() == expected && !now.stale()) active = new Active(expected, true);
  }

  boolean canCommit(Offer expected, Predicate<Single> owns) {
    var now = active;
    if (now == null || now.offer() != expected || now.stale()) return false;
    return !(expected instanceof Single single) || owns.test(single);
  }

  boolean designFileChanged(long observedAt) {
    var batch = batch();
    if (batch == null || observedAt - batch.started() < 0) return false;
    requireRerun(batch);
    return true;
  }

  boolean outOfDate(Batch batch, long designGeneration) {
    return needsRerun() || designGeneration != batch.generation();
  }

  Block batchBlock(long designGeneration, Predicate<Path> open, Supplier<String> admission) {
    var batch = batch();
    if (outOfDate(batch, designGeneration)) return Block.OutOfDate.INSTANCE;
    for (var member : batch.members()) {
      var design = member.offer().design();
      // The command line solved the saved file and supplied no open document version.
      if (open.test(design)) return new Block.CloseFile(design);
    }
    var why = admission.get();
    return why == null ? null : new Block.Wait(why);
  }

  boolean deferred() {
    return deferred != null;
  }

  /// Waiting is available only for one solve. The press belongs to that exact review and edit
  /// generation even if an equivalent job or document version appears later.
  Deferred defer(long designGeneration) {
    deferred = new Deferred(Objects.requireNonNull(single()), designGeneration);
    return deferred;
  }

  void cancelDeferred() {
    deferred = null;
  }

  Deferred pending() {
    return deferred;
  }

  /// A scheduled resume belongs to the press that queued it, even after Cancel and a new press.
  boolean claim(Deferred waiting) {
    if (waiting == null || deferred != waiting) return false;
    cancelDeferred();
    return true;
  }

  Refusal deferredRefusal(Deferred waiting, long designGeneration, Predicate<Single> owns) {
    if (waiting.review() != single() || !owns.test(waiting.review())) return Refusal.REPLACED;
    return waiting.generation() == designGeneration ? null : Refusal.DESIGN_CHANGED;
  }
}
