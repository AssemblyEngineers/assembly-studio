package org.assemblyengine.studio.workspace.review;

import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.SavedText;

/// The questions Review asks the engine about a review's changes by address, and their answers.
///
/// Two kinds are asked: what the live check says changed, and, while the builder's open edits
/// conflict with the agent's, what the agent's saved files hold. Either can answer several event
/// thread turns later, after the review moved on or the window closed, so each answer is matched to
/// its request through [ReviewSession] and dropped once [#close] has run.
final class ReviewAddressRequests {
  /// What of the displayed review the requests read, and where an answer is shown.
  interface Shown {
    /// Whether a review is open.
    boolean open();

    /// Whether the builder's open edits and the agent's changes touch the same file.
    boolean conflicted();

    /// Whether the open review is a kept decision brought back by Undo.
    boolean reopened();

    /// Whether the review compares the site's saved files rather than the agent's.
    boolean reviewingSaved();

    /// Whether the saved text of `made`'s files is what the builder sees.
    SavedText savedText(Review made);

    /// The kept decision an Undo brought back, or null.
    DesignHistory.Step held();

    /// Lists `found` in the pane and brings the comparison up to date.
    void shown(List<AddressChanges.Change> found);
  }

  private final ReviewAddresses addresses;
  private final ReviewSession session;
  private final SavedReviewEvidence evidence;
  private final LanguageServer lsp;
  private final ProposalFiles files;
  private final Shown review;
  private boolean closed;

  ReviewAddressRequests(
      ReviewAddresses addresses,
      ReviewSession session,
      SavedReviewEvidence evidence,
      LanguageServer lsp,
      ProposalFiles files,
      Shown review) {
    this.addresses = addresses;
    this.session = session;
    this.evidence = evidence;
    this.lsp = lsp;
    this.files = files;
    this.review = review;
  }

  /// Asks the engine what the changed files hold, once it has checked them, and lists the changes
  /// by address. Before that the list is empty, and it never stops the review.
  void load(Review made) {
    if (review.reopened() || session.adopting() || !addresses.canCompare(made.checkpoint())) return;
    if (review.conflicted()) {
      loadSaved(made);
      return;
    }
    session.cancelSaved();
    if (!addresses.ready()) return;
    var snapshot = addresses.snapshot();
    if (review.reviewingSaved() && !evidence.addressesCurrent(review.savedText(made), snapshot))
      return;
    request(made, snapshot);
  }

  /// Asks again before a Keep when the check changed since the last question.
  void loadBeforeKeep(Review made) {
    if (!session.snapshotAsked().equals(addresses.snapshot())) load(made);
  }

  /// Asks what the accepted files hold, for the history of a Keep of a checkpoint.
  void loadAccepted(Review made) {
    if (!addresses.canCompare(made.checkpoint()) || !addresses.ready()) return;
    var snapshot = addresses.snapshot();
    var text = review.savedText(made);
    if (!evidence.addressesCurrent(text, snapshot)) {
      if (!evidence.canReadAcceptedAddresses(text, snapshot)) return;
      session.discardLiveAddresses();
    }
    if (!session.snapshotAsked().equals(snapshot)) request(made, snapshot);
  }

  /// The language service changed, so earlier answers may describe another check.
  void languageChanged() {
    addresses.languageChanged();
  }

  /// Asks again when `shown` is open and its last question was of an earlier check.
  void askAgainIfStale(Review shown) {
    if (review.open()
        && shown != null
        && addresses.ready()
        && !addresses.snapshot().equals(session.snapshotAsked())) load(shown);
  }

  private void loadSaved(Review made) {
    if (session.readingSaved() || !session.changes().isEmpty()) return;
    var request = addresses.savedChanges(made, lsp.context().orElse(null));
    session.trackSaved(request);
    files.savedAddressesNote("Reading addresses in the agent’s saved files…");
    request.whenComplete((found, failure) ->
        SwingUtilities.invokeLater(() -> {
          if (closed || !review.open() || !session.isSavedRequest(request) || !review.conflicted())
            return;
          files.savedAddressesNote(
              failure == null
                  ? ""
                  : "Studio couldn’t read addresses in the agent’s saved files."
                      + " Refresh review retries the read.");
          if (failure == null) show(found);
        }));
  }

  private void show(List<AddressChanges.Change> found) {
    if (!session.updateChanges(found)) return;
    review.shown(found);
  }

  private void request(Review made, Optional<String> snapshot) {
    var request = session.requestAddresses(snapshot);
    addresses
        .changes(made, snapshot)
        .thenAccept(found -> SwingUtilities.invokeLater(() -> complete(request, found)));
  }

  private void complete(ReviewSession.AddressRequest request, List<AddressChanges.Change> found) {
    if (closed) return;
    if (session.completeKept(request, found, review.held())) show(found);
    if (!session.isCurrent(request)) return;
    if (!addresses.ready()
        || !addresses.snapshot().equals(request.snapshot())
        || review.conflicted()
        || review.open()
            && review.reviewingSaved()
            && !evidence.addressesCurrent(review.savedText(session.review()), request.snapshot())) {
      session.retire(request);
      return;
    }
    if (!review.open()) {
      session.answerDuringDecision(found);
      return;
    }
    show(found);
  }

  /// The window closed: a saved-file read stops, and no answer still on its way is shown.
  void close() {
    closed = true;
    session.cancelSaved();
    addresses.close();
  }
}
