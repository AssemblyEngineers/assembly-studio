package org.assemblyengine.studio.workspace.review;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.Publication;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.SavedText;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.Standing;
import org.jspecify.annotations.Nullable;

/// Admits live evidence to a comparison of saved files on the event thread. The checkpoint supplies
/// the files and Before. Only a check of the saved inputs can supply findings, and only its current
/// binding can supply After and live addresses. ReviewSession owns the requests and the evidence
/// retained by a decision.
final class SavedReviewEvidence {
  private static final String UNSAVED =
      "Review shows the saved files because there are unsaved edits.";
  private static final String UNCHECKED =
      "Findings and cells are unavailable until the saved design has been checked.";

  /// A present findings list records a check even when it found nothing.
  record Update(
      Review review, Optional<List<Finding>> findings, boolean unsaved, boolean retireAddresses) {}

  private final LanguageServer server;
  private @Nullable Publication published;
  private boolean unsaved;

  SavedReviewEvidence(LanguageServer server) {
    this.server = server;
  }

  void clear() {
    published = null;
    unsaved = false;
  }

  Update publish(
      Review review,
      Optional<ReviewCompile> compile,
      Publication observed,
      SavedText text,
      boolean projectSolves) {
    unsaved = text != SavedText.MATCHES;
    if (unsaved) return withhold(review);
    var compared = checkedCells(review, compile, observed, projectSolves);
    var findings = observed.forReview(review).inFiles();
    if (!observed.stillCurrent(server)) return withhold(review);
    boolean retireAddresses = !observed.sameCheck(published);
    published = observed;
    // A failed source check can still report findings. Its retained binding cannot describe After.
    return new Update(
        compared,
        observed.assess(findings).standing() == Standing.CURRENT
            ? Optional.of(findings)
            : Optional.empty(),
        false,
        retireAddresses);
  }

  private Review checkedCells(
      Review review, Optional<ReviewCompile> compile, Publication observed, boolean projectSolves) {
    if (compile.isPresent()) {
      if (!observed.hasCurrentBinding()) return withoutLiveCells(review, UNCHECKED);
      if (observed.earlierCells(compile))
        return withoutLiveCells(review, "These cells are from an earlier design check.");
    }
    return projectSolves ? ReviewSolveStanding.project(review, false, null, server) : review;
  }

  Optional<Update> invalidate(Review review, SavedText text) {
    boolean edited = text != SavedText.MATCHES;
    // Undo clears the unsaved notice immediately, even if the check is still pending.
    if ((published == null && unsaved == edited) || current(text)) return Optional.empty();
    unsaved = edited;
    return Optional.of(withhold(review));
  }

  private Update withhold(Review review) {
    published = null;
    return new Update(
        withoutLiveCells(review, unsaved ? UNSAVED : UNCHECKED), Optional.empty(), unsaved, true);
  }

  private static Review withoutLiveCells(Review review, String note) {
    return review.withDesign(Optional.empty(), note, Optional.empty());
  }

  boolean current(SavedText text) {
    return published != null && text == SavedText.MATCHES && published.stillCurrent(server);
  }

  boolean addressesCurrent(SavedText text, Optional<String> snapshot) {
    return published != null
        && text == SavedText.MATCHES
        && published.matchesCurrentBinding(server, snapshot);
  }

  /// Keep can encounter a newer check before the pane has shown it. That check can supply history
  /// without replacing the publication of the open comparison.
  boolean canReadAcceptedAddresses(SavedText text, Optional<String> snapshot) {
    return text == SavedText.MATCHES
        && ProposedFileCheck.observe(server, List::of).matchesCurrentBinding(server, snapshot);
  }
}
