package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SolveAdmission;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.jspecify.annotations.Nullable;

/// The solve under review and its acceptance admission. A review set is one offer in solve order,
/// so no member can be submitted separately. The editor and transaction still check file versions,
/// fingerprints and destinations before writing.
final class SolveReviews {
  static final String UNSHOWN =
      "Studio couldn’t show this result, so it can’t be accepted. No files changed.";

  sealed interface Offer permits Single, Batch {
    List<SolverOffer.Request> requests();
  }

  record Single(
      SolverOffer.Request request,
      SolverOffer offer,
      JobPreviews.Origin origin,
      List<SolverAcceptance.FileSummary> files,
      List<SolverAcceptance.DesignText> designs)
      implements Offer {
    @Override
    public List<SolverOffer.Request> requests() {
      return List.of(request);
    }

    /// A survey answers for no element, so it has no solved design file of its own.
    boolean survey() {
      return offer.design() == null;
    }

    boolean worldSurvey() {
      var result = request.result();
      return survey() && result != null && result.surveyGuard().isPresent();
    }

    boolean designChanged(@Nullable Long openVersion) {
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
      List<SolverAcceptance.DesignText> designs,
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

    record Unsaved(Path design) implements Block {}

    record EditorUnavailable(SolveAdmission admission) implements Block {}
  }

  record AcceptanceFacts(
      long designGeneration,
      @Nullable Long openVersion,
      boolean ownsJob,
      SolveAdmission editorAdmission) {}

  enum Admission {
    READY,
    WAIT_FOR_EDITOR,
    EDITOR_CLOSED,
    ALREADY_QUEUED,
    STALE_DESIGN,
    STALE_REVIEW,
    REPLACED_PRESS,
    REPLACED_REVIEW
  }

  record Deferred(Single review, long designGeneration) {}

  private record Active(Offer offer, boolean stale) {}

  // UI transitions run on the event thread. The transaction checks review identity and
  // invalidation together on the editor's I/O thread.
  private volatile @Nullable Active active;
  private @Nullable Deferred deferred;
  // The latest time a design file is known to have changed, by System.nanoTime.
  private OptionalLong designChanged = OptionalLong.empty();

  boolean open() {
    return active != null;
  }

  @Nullable Single single() {
    var now = active;
    return now != null && now.offer() instanceof Single single ? single : null;
  }

  @Nullable Batch batch() {
    var now = active;
    return now != null && now.offer() instanceof Batch batch ? batch : null;
  }

  void show(Offer offer) {
    active = new Active(offer, false);
  }

  /// Opens `offer` and runs `show`, which puts it on screen. Accept writes all that the offer
  /// holds, so when `show` fails part way the offer is dropped and `takeDown` runs, before the
  /// failure goes on.
  void show(Offer offer, Runnable show, Runnable takeDown) {
    show(offer);
    boolean shown = false;
    try {
      show.run();
      shown = true;
    } finally {
      if (!shown && active != null && active.offer() == offer) {
        clear();
        takeDown.run();
      }
    }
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

  /// Keeps the time, whatever is under review: a change after a solve started counts against its
  /// result, also when that result has yet to open.
  void heardDesignChange(long observedAt) {
    if (designChanged.isEmpty() || observedAt - designChanged.getAsLong() >= 0)
      designChanged = OptionalLong.of(observedAt);
  }

  private boolean changedSince(long start) {
    return designChanged.isPresent() && designChanged.getAsLong() - start >= 0;
  }

  /// A survey answers for no element, so a later change leaves what it found.
  boolean changedSinceStart(Single review) {
    return designChanged.isPresent() && !review.survey() && changedSince(review.origin().since());
  }

  boolean designFileChanged(long observedAt) {
    var batch = batch();
    if (batch == null || observedAt - batch.started() < 0) return false;
    requireRerun(batch);
    return true;
  }

  boolean outOfDate(Batch batch, long designGeneration) {
    return needsRerun() || designGeneration != batch.generation() || changedSince(batch.started());
  }

  @Nullable Block batchBlock(
      long designGeneration, Predicate<Path> unsaved, Supplier<SolveAdmission> editor) {
    // Only asked while a set is open.
    var batch = Objects.requireNonNull(batch());
    if (outOfDate(batch, designGeneration)) return Block.OutOfDate.INSTANCE;
    for (var member : batch.members()) {
      // A set holds only solves, and a solve offer names its design.
      var design = Objects.requireNonNull(member.offer().design());
      // The command line solved the saved file, so an open one may hold only that text.
      if (unsaved.test(design)) return new Block.Unsaved(design);
    }
    var admission = editor.get();
    return admission == SolveAdmission.READY ? null : new Block.EditorUnavailable(admission);
  }

  boolean deferred() {
    return deferred != null;
  }

  Admission admission(Single review, AcceptanceFacts facts) {
    return admit(review, facts.designGeneration(), facts);
  }

  private Admission admit(Single review, long pressedGeneration, AcceptanceFacts facts) {
    if (review == null || review != single()) return Admission.REPLACED_REVIEW;
    // Opening or closing a design can change its version without advancing the edit generation.
    // World surveys recheck only the paths they touch at publication, even after a wait.
    if (pressedGeneration != facts.designGeneration() && !review.worldSurvey()
        || review.designChanged(facts.openVersion())
        || changedSinceStart(review)) return Admission.STALE_DESIGN;
    if (!facts.ownsJob()) return Admission.REPLACED_REVIEW;
    if (needsRerun()) return Admission.STALE_REVIEW;
    if (deferred != null) return Admission.ALREADY_QUEUED;
    return switch (facts.editorAdmission()) {
      case READY -> Admission.READY;
      case BUSY -> Admission.WAIT_FOR_EDITOR;
      case CLOSED -> Admission.EDITOR_CLOSED;
    };
  }

  /// A waiting press belongs to this exact review. Only a world survey can outlive an unrelated
  /// edit.
  Deferred defer(Single review, long designGeneration) {
    if (deferred == null) deferred = new Deferred(review, designGeneration);
    return deferred;
  }

  @Nullable Deferred cancelDeferred() {
    var waiting = deferred;
    deferred = null;
    return waiting;
  }

  @Nullable Deferred pending() {
    return deferred;
  }

  /// Keep the exact press until the editor is ready. A scheduled resume can outlive Cancel and must
  /// leave a later press alone even if both were made against the same review and generation.
  Admission resume(Deferred waiting, AcceptanceFacts facts) {
    if (waiting == null || deferred != waiting) return Admission.REPLACED_PRESS;
    if (facts.editorAdmission() == SolveAdmission.BUSY) return Admission.WAIT_FOR_EDITOR;
    cancelDeferred();
    // Report loss of the job first when both ownership and the design changed during the wait.
    if (!facts.ownsJob()) return Admission.REPLACED_REVIEW;
    return admit(waiting.review(), waiting.designGeneration(), facts);
  }
}
