package org.assemblyengine.studio.workspace.review;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.ActionContext.CommandTargets;
import org.assemblyengine.studio.actions.ActionContext.DisplayedTarget;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.RedoKeep;
import org.assemblyengine.studio.proposal.ProposalView;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.SavedText;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Finish;
import org.assemblyengine.studio.workspace.review.ReviewScene.CellNotice;
import org.jspecify.annotations.Nullable;

/// The review on screen: what the pane, the comparison and the 3D view show of the open review, the
/// evidence that backs it, the questions asked of the engine about its changes by address, and the
/// identity of what is shown, which a command captured at a press checks before it runs.
///
/// What is shown changes only on the event thread. A press captures the revision of the compared
/// files, the agent's publication on screen, the one redo the settled review offers and the
/// generation of its file choices; a decision that finishes later runs only while they still hold.
final class DisplayedReview {
  private static final String REVIEW_FILE_CHANGED = "The selected review changed.";
  private static final String REVIEW_CHANGED = "The review changed.";
  private static final DisplayedTarget NO_REVIEW_FILE = DisplayedTarget.absent(REVIEW_FILE_CHANGED);
  private static final DisplayedTarget NO_REVIEW = DisplayedTarget.absent(REVIEW_CHANGED);

  private final ReviewPane pane;
  private final ReviewComparison comparison;
  private final ReviewScene scene;
  private final OpenReview review;
  private final ReviewSession session;
  private final ReviewSteps steps;
  private final ProposalHistory history;
  private final Supplier<List<Path>> dirtyFiles;
  private final DemoSite site;
  private final LanguageServer lsp;
  private final ReviewAddresses addresses;
  private final SolveReviews solves;
  private final Supplier<List<Finding>> liveFindings;
  private final SavedReviewEvidence savedEvidence;
  private final ReviewAddressRequests requests;

  /// The review's lifetime ends when the agent takes ownership, even if the checkpoint stays.
  private long generation;

  /// One redo for the current settled review.
  private @Nullable RedoKeep redoKeep;

  private @Nullable ProposalView displayedAgentProposal;
  // Menu items can outlive the comparison. Its revision identifies the displayed files and inputs.
  private long revision;
  // An old comparison can stay visible after a read fails. Finishing needs a successful read.
  private boolean finishNeedsRefresh;
  private CellNotice cellNotice = CellNotice.SHARED;
  private ReviewView view = ReviewView.CHANGES;

  /// @param dirtyFiles the files the editor holds unsaved, the only thing read of the editor
  /// @param liveFindings the findings now listed, which are the live ones
  DisplayedReview(
      ReviewPane pane,
      ReviewComparison comparison,
      ReviewScene scene,
      OpenReview review,
      ReviewSession session,
      ReviewSteps steps,
      ProposalHistory history,
      Supplier<List<Path>> dirtyFiles,
      DemoSite site,
      LanguageServer lsp,
      ReviewAddresses addresses,
      SolveReviews solves,
      Supplier<List<Finding>> liveFindings) {
    this.pane = pane;
    this.comparison = comparison;
    this.scene = scene;
    this.review = review;
    this.session = session;
    this.steps = steps;
    this.history = history;
    this.dirtyFiles = dirtyFiles;
    this.site = site;
    this.lsp = lsp;
    this.addresses = addresses;
    this.solves = solves;
    this.liveFindings = liveFindings;
    this.savedEvidence = new SavedReviewEvidence(lsp);
    this.requests =
        new ReviewAddressRequests(addresses, session, savedEvidence, lsp, pane.proposalFiles, this);
  }

  /// The questions about the shown review's changes by address.
  ReviewAddressRequests requests() {
    return requests;
  }

  /// The review last shown, or null.
  @Nullable Review current() {
    return session.review();
  }

  // ---- what a decision reads of the review on screen ----

  /// The decisions the shown review allows, waiting while the agent's changes on screen are not the
  /// publication they were read from.
  ReviewDecisions decisions() {
    var state = proposal().view();
    boolean waiting =
        state.agentProposal() && pane.showingAgent() && displayedAgentProposal != state;
    return new ReviewDecisions(state, current(), waiting);
  }

  /// The revision of the compared files and inputs on screen.
  long revision() {
    return revision;
  }

  /// The generation of the file choices on screen, which an agent turn or a closed review retires.
  long generation() {
    return generation;
  }

  /// The agent's publication on screen, or null.
  @Nullable ProposalView agentPublication() {
    return displayedAgentProposal;
  }

  /// Whether the comparison on screen may be older than the files, because a read failed.
  boolean needsRefresh() {
    return finishNeedsRefresh;
  }

  /// A read of the review failed, so finishing waits for a fresh one.
  void refreshFailed() {
    finishNeedsRefresh = true;
  }

  /// The redo the settled review offers, or null.
  @Nullable RedoKeep redoKeep() {
    return redoKeep;
  }

  /// Offers `token` as the settled review's redo, or none.
  void offerRedo(@Nullable RedoKeep token) {
    redoKeep = token;
  }

  /// The file choices on screen no longer describe the review.
  void retireChoices() {
    generation++;
    redoKeep = null;
  }

  /// The review ended: no agent's publication is shown and nothing waits for a fresh read.
  void ended() {
    displayedAgentProposal = null;
    finishNeedsRefresh = false;
  }

  /// The saved files' evidence belongs to the review that ended.
  void clearEvidence() {
    savedEvidence.clear();
  }

  // ---- showing a review ----

  /// Shows `made`, read from the files and design cells for `state`, and asks what it changed by
  /// address.
  void show(Review made, Optional<ReviewCompile> cellsCompile, ProposalView state) {
    // Selection callbacks can run while the pane installs new rows. Keep the gate closed until the
    // displayed rows and decisions agree, including when the ledger stayed the same.
    var previous = current();
    if (previous == null || !previous.compared().equals(made.compared())) {
      revision++;
      displayedAgentProposal = null;
    }
    if (displayedAgentProposal != state) displayedAgentProposal = null;
    if (redoKeep != null && made.files().stream().noneMatch(file -> redoKeep.matches(state, file)))
      redoKeep = null;
    boolean reopened = state.reopened();
    var decisions = new ReviewDecisions(state, made);
    if (decisions.showsAgentFiles()) {
      savedEvidence.clear();
      cellNotice = CellNotice.SHARED;
      var observed = ProposedFileCheck.observe(lsp, liveFindings);
      made = observed.caution(made, cellsCompile, reopened);
      session.show(made, reopened);
      if (session.changes().isEmpty() && !session.readingSaved())
        pane.proposalFiles.savedAddressesNote("");
      presentAgentReview(
          made, decisions, observed, observed.inFiles(made), observed.earlierCells(cellsCompile));
      displayedAgentProposal = state;
      if (finishNeedsRefresh) steps.clearProblem();
      finishNeedsRefresh = false;
    } else if (reopened) {
      savedEvidence.clear();
      if (!state.agentReview())
        made = ReviewSolveStanding.project(made, true, history.reopenedStanding(), lsp);
      session.show(made, true);
      // Undo restores the Before files. The findings of their check do not belong to held After.
      presentCheckpointReview(made, Optional.empty(), CellNotice.IN_REVIEW);
    } else {
      presentSavedEvidence(
          savedEvidence.publish(
              made,
              cellsCompile,
              ProposedFileCheck.observe(lsp, liveFindings),
              savedText(made),
              !state.agentReview()));
    }
    // Each branch above has shown a review.
    requests.load(Objects.requireNonNull(current()));
    comparison.show();
  }

  private void presentSavedEvidence(SavedReviewEvidence.Update evidence) {
    if (evidence.retireAddresses()) session.discardLiveAddresses();
    session.show(evidence.review(), false);
    presentCheckpointReview(
        evidence.review(),
        evidence.findings(),
        evidence.unsaved() ? CellNotice.UNSAVED : CellNotice.IN_REVIEW);
  }

  /// The site's proposal. Nothing shows or decides a review before the site has opened it, and it
  /// stays once it is open.
  private Proposal proposal() {
    return Objects.requireNonNull(review.proposal());
  }

  /// Whether the saved text of `made`'s files is what the builder sees.
  SavedText savedText(Review made) {
    return ProposedFileCheck.savedText(made, proposal().decidedFiles(), dirtyDesign(), lsp::buffer);
  }

  /// Whether the review compares the site's saved files rather than the agent's.
  boolean reviewingSaved() {
    return current() != null && !pane.showingAgent() && !proposal().reopened();
  }

  /// Whether what is shown of the saved files still describes them.
  boolean evidenceAvailable() {
    if (!reviewingSaved()) return true;
    // Saved files are reviewed only while a review is on screen.
    return savedEvidence.current(savedText(Objects.requireNonNull(current())));
  }

  /// Keep the saved diff and the checkpoint's cells visible while the next check is pending. Retire
  /// the address request as well, so an answer cannot republish spatial evidence.
  void invalidateSavedEvidence() {
    if (!reviewingSaved()) return;
    var compared = Objects.requireNonNull(current());
    savedEvidence
        .invalidate(compared, savedText(compared))
        .ifPresent(evidence -> {
          presentSavedEvidence(evidence);
          review.stale();
        });
  }

  private void presentAgentReview(
      Review made,
      ReviewDecisions decisions,
      ProposedFileCheck.Publication observed,
      List<Finding> findings,
      boolean earlierCells) {
    var state = decisions.view();
    if (!pane.showingAgent()) scene.clear();
    var conflict = decisions.conflict(dirtyFiles.get());
    var check = agentCheck(made, state, observed, findings);
    boolean cellsPending = check.cellsPending() && conflict == null && !earlierCells;
    var cells = check.comparison(made, conflict != null);
    comparison.compareCells(cells);
    scene.prepareComparison(cells, cellsPending);
    pane.proposalFiles.redoKeepPath(redoKeep == null ? null : redoKeep.path());
    pane.showAgent(
        made,
        state.checkpoint().orElseThrow().designFiles().size(),
        decisions.presentation(),
        check.message(),
        check.action(),
        cellsPending);
    pane.proposalFiles.setFindings(
        findings,
        ProposedFileCheck.stoppingElsewhere(observed.findings(), findings),
        check.standing());
    pane.proposalFiles.reviewNotices(
        conflict,
        made.files().stream().anyMatch(file -> !file.data() && file.text())
            && !addresses.canCompare(made.checkpoint()));
    pane.setAddresses(session.changes());
  }

  private ProposedFileCheck agentCheck(
      Review made,
      ProposalView state,
      ProposedFileCheck.Publication observed,
      List<Finding> findings) {
    if (state.reopened()) return ProposedFileCheck.held();
    if (session.adopting()) return ProposedFileCheck.adopting();
    return observed.assessFiles(made, state.decidedFiles(), dirtyDesign(), lsp::buffer, findings);
  }

  private List<Path> dirtyDesign() {
    return dirtyFiles.get().stream()
        .filter(path -> site.designFiles().contains(path) || lsp.buffer(path).isPresent())
        .toList();
  }

  private void presentCheckpointReview(
      Review made, Optional<List<Finding>> findings, CellNotice checkpointNotice) {
    comparison.compareCells(null);
    var proposal = proposal();
    var fallback = proposal.agentReview() ? ReviewPane.Source.AGENT : ReviewPane.Source.CHECKPOINT;
    var source = reviewSource(proposal.namedSource().orElse(null), fallback);
    cellNotice =
        source != ReviewPane.Source.CHECKPOINT && checkpointNotice == CellNotice.IN_REVIEW
            ? CellNotice.SHARED
            : checkpointNotice;
    pane.showReview(made, source, cellNotice, proposal.reopened());
    view = pane.view();
    showReviewScene(view, made);
    pane.setFindings(findings.orElseGet(List::of), findings.isPresent());
    pane.setAddresses(session.changes());
  }

  private void showReviewScene(ReviewView next, Review made) {
    scene.show(next, made, cellNotice);
    updateSourceCellNotice(comparison.reviewSelected());
  }

  /// Says in the 3D view that its cells are of unsaved files, while the comparison is hidden.
  void updateSourceCellNotice(boolean reviewVisible) {
    scene.showUnsavedNotice(
        !review.closed()
            && !reviewVisible
            && current() != null
            && cellNotice == CellNotice.UNSAVED);
  }

  static ReviewPane.Source reviewSource(
      Proposal.@Nullable NamedSource source, ReviewPane.Source fallback) {
    return source == null ? fallback : new ReviewPane.Source(source.title(), source.extension());
  }

  // ---- moving within the review on screen ----

  /// The side of the checkpoint the pane shows.
  ReviewView view() {
    return view;
  }

  /// The pane chose `next`: the 3D view follows once the pane shows it.
  void viewChosen(ReviewView next) {
    invalidateSavedEvidence();
    if (pane.view() != next) return;
    view = next;
    if (current() != null) showReviewScene(next, current());
  }

  /// Reveals the declaration of `name` in the checkpoint's source, on `side` where it exists.
  void revealCheckpointSource(String name, DiffView.Side side) {
    if (!pane.showingCheckpoint() || !comparison.reviewSelected()) return;
    if (revealCheckpointSide(name, side)) return;
    // An added or removed declaration can only be found on the side where it exists.
    if (side == DiffView.Side.AFTER) revealCheckpointSide(name, DiffView.Side.BEFORE);
    else if (evidenceAvailable()) revealCheckpointSide(name, DiffView.Side.AFTER);
  }

  private boolean revealCheckpointSide(String name, DiffView.Side side) {
    var shown = current();
    // A published solve drops the review before the pane shows the next one.
    if (shown == null) return false;
    var element = addresses.sourceElement(shown.checkpoint(), name, side == DiffView.Side.BEFORE);
    if (element.isEmpty()) return false;
    var target = element.get();
    var diff = pane.selectCheckpointSource(target.path());
    if (diff == null) return false;
    comparison.resume();
    diff.revealLines(side, target.first() + 1, target.last() + 1);
    review.changed();
    return true;
  }

  /// The side of the checkpoint's source that matches the side the pane shows.
  DiffView.Side checkpointSourceSide() {
    return view == ReviewView.BEFORE ? DiffView.Side.BEFORE : DiffView.Side.AFTER;
  }

  // ---- what the address requests read ----

  /// Whether a review is open.
  boolean open() {
    return review.isOpen();
  }

  /// Whether the builder's open edits and the agent's changes touch the same file.
  boolean conflicted() {
    return current() != null && decisions().conflict(dirtyFiles.get()) != null;
  }

  /// Whether the open review is a kept decision brought back by Undo.
  boolean reopened() {
    return proposal().reopened();
  }

  /// The kept decision an Undo brought back, or null.
  DesignHistory.@Nullable Step held() {
    return history.reopened();
  }

  /// Lists `found` in the pane and brings the comparison up to date.
  void shown(List<AddressChanges.Change> found) {
    pane.setAddresses(found);
    comparison.show();
  }

  // ---- what a press captured ----

  /// What each command pressed now acts on, checked again when it runs.
  CommandTargets captureTargets() {
    var sameReview = captureReviewPublication();
    var file = captureSelectedReviewFile(sameReview);
    var displayedRedo = captureRedoKeep(file);
    var wholeReview = captureWholeReview(sameReview);
    var decision = captureSolveDecision(wholeReview);
    return id ->
        switch (id) {
          case "proposal.accept-file",
              "proposal.reject-file",
              ProposalController.ACCEPT_CHANGE,
              ProposalController.REJECT_CHANGE,
              ProposalController.UNDO_KEEP ->
              file;
          case ProposalController.REDO_KEEP -> displayedRedo;
          case ProposalController.CLOSE_UNCHANGED,
              ProposalController.SAVE_COPIES,
              ProposalController.REVIEW_FILES ->
              wholeReview;
          case ProposalController.ACCEPT, ProposalController.REJECT -> decision;
          default -> null;
        };
  }

  private @Nullable BooleanSupplier captureReviewPublication() {
    var owner = review.proposal();
    var publication = owner == null ? null : owner.view();
    if (publication == null || !publication.isOpen()) return null;
    var captured = generation;
    var savedOwner = new WeakReference<>(owner);
    var shown = new WeakReference<>(publication);
    return () ->
        !review.closed()
            && review.proposal() != null
            && savedOwner.get() == review.proposal()
            && review.proposal().view() == shown.get()
            && captured == generation;
  }

  private DisplayedTarget captureSelectedReviewFile(@Nullable BooleanSupplier sameReview) {
    // The publication fixes the checkpoint side. The path and digest identify the saved side
    // even when a refresh replaces the row.
    if (sameReview == null || !pane.showingAgent()) return NO_REVIEW_FILE;
    var row = pane.proposalFiles.selectedRow();
    if (row == null) return NO_REVIEW_FILE;
    var file = new ReviewFileVersion(row.path(), row.digest());
    boolean visible = comparison.reviewSelected();
    return new DisplayedTarget(
        () ->
            pane.showingAgent()
                && visible == comparison.reviewSelected()
                && sameReview.getAsBoolean()
                && file.matches(pane.proposalFiles.selectedRow()),
        REVIEW_FILE_CHANGED);
  }

  private DisplayedTarget captureRedoKeep(DisplayedTarget file) {
    if (file == NO_REVIEW_FILE || redoKeep == null) return NO_REVIEW_FILE;
    var redo = new WeakReference<>(redoKeep);
    return new DisplayedTarget(
        () -> file.current().getAsBoolean() && redoKeep != null && redo.get() == redoKeep,
        REVIEW_FILE_CHANGED);
  }

  private DisplayedTarget captureWholeReview(@Nullable BooleanSupplier sameReview) {
    if (sameReview == null || solves.open()) return NO_REVIEW;
    var finish = agentFinish();
    var captured = revision;
    return new DisplayedTarget(
        () ->
            !solves.open()
                && sameReview.getAsBoolean()
                && captured == revision
                && finish == agentFinish(),
        REVIEW_CHANGED);
  }

  private DisplayedTarget captureSolveDecision(DisplayedTarget proposalDecision) {
    var offer = activeSolveOffer();
    if (offer == null) return proposalDecision;
    var shown = new WeakReference<>(offer);
    return new DisplayedTarget(
        () -> {
          var current = activeSolveOffer();
          return !review.closed() && current != null && current == shown.get();
        },
        proposalDecision.changedReason());
  }

  private SolveReviews.@Nullable Offer activeSolveOffer() {
    var single = solves.single();
    return single != null ? single : solves.batch();
  }

  private record ReviewFileVersion(String path, String digest) {
    private boolean matches(Review.@Nullable FileDiff row) {
      return row != null && path.equals(row.path()) && digest.equals(row.digest());
    }
  }

  private @Nullable Finish agentFinish() {
    return review.proposal() == null ? null : decisions().agentFinish();
  }
}
