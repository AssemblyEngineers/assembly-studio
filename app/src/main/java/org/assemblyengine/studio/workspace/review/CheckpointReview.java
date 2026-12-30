package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Recovery;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.CheckpointStore.StaleReview;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.checkpoint.RestoreInterrupted;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.DecisionInvalidations;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.workspace.editor.RestoreSummary;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Decision;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.jspecify.annotations.Nullable;

/// Builds review evidence from a proposal's checkpoint and the current site. Disk work and the live
/// cells cache belong to the proposal worker. A checkpoint's second engine can be retired from the
/// event thread as soon as Review ends.
final class CheckpointReview {
  private static final int CELLS_WAIT_SECONDS = 30;
  private volatile long cellsWaitSeconds = CELLS_WAIT_SECONDS;
  private static final long REGION_LIMIT = 30_000_000L;
  private static final String CHECKING = "The engine is still checking the design.";
  private static final String NO_CHECKPOINT_CELLS =
      "The checkpoint was saved without cells. Review the file changes.";
  private static final String NO_SAVED_CHANGE_CELLS =
      "No cells were saved with these changes. Review the file changes.";

  record Opened(
      @Nullable Proposal proposal,
      @Nullable String reason,
      DemoSite.Listing files,
      @Nullable RestoreConflict conflict) {}

  record FinishedTurn(
      @Nullable Review review,
      List<Review.FileDiff> liveChanges,
      DemoSite.Listing files,
      String message,
      Optional<ReviewCompile> compile) {}

  /// Only cells read from the live engine carry its compile. A reopened review uses saved cells.
  record Read(
      Review review, Optional<ReviewCompile> compile, DecisionInvalidations invalidations) {}

  record Undo(
      Decision decision,
      Restoration plan,
      List<LeftAlone> leftAlone,
      ProposalWork.Operation<Restored> apply) {}

  /// @param leftAlone the kits the restore neither wrote nor deleted
  /// @param heldOpen whether the review stayed open for a kit the checkpoint holds
  record Restored(
      AppliedRestore applied,
      DemoSite.Listing files,
      long backup,
      Optional<String> interruption,
      Optional<RestoreConflict> conflict,
      List<LeftAlone> leftAlone,
      boolean heldOpen) {
    Restored(AppliedRestore applied, DemoSite.Listing files, long backup) {
      this(applied, files, backup, List.of(), false);
    }

    Restored(
        AppliedRestore applied,
        DemoSite.Listing files,
        long backup,
        List<LeftAlone> leftAlone,
        boolean heldOpen) {
      this(applied, files, backup, Optional.empty(), Optional.empty(), leftAlone, heldOpen);
    }

    /// What to add to the account of this restore when it left files as they were.
    String notRestored() {
      if (leftAlone.isEmpty()) return "";
      var left = " Some files were not restored: " + LeftAlone.list(leftAlone, 3, ", ") + ".";
      return heldOpen
          ? left + " Review stays open so you can try again once the way is clear."
          : left;
    }

    Restoration restoration() {
      return applied.plan();
    }
  }

  private final DemoSite site;
  private final LanguageServer lsp;
  private final CheckpointCells checkpointCells;
  private final Runnable cellsRead;
  private ProposalController.@Nullable CellsSource testCells;
  private @Nullable LiveCells cachedCells;

  // Only this window knows why a checkpoint kept no cells. The saved checkpoint records absence.
  private final Map<Long, Review.Unread> unreadCheckpoints = new ConcurrentHashMap<>();

  CheckpointReview(
      DemoSite site,
      LanguageServer lsp,
      Function<LanguageContext, @Nullable LanguageServer> openEngine,
      Runnable cellsRead) {
    this.site = site;
    this.lsp = lsp;
    this.cellsRead = cellsRead;
    checkpointCells = new CheckpointCells(site.root(), openEngine);
  }

  Opened open(Path checkpoints) {
    Proposal proposal;
    try {
      var world = site.world().orElse(null);
      if (world != null) world.checkCurrent();
      proposal =
          world == null
              ? Proposal.open(checkpoints, site.root())
              : Proposal.open(checkpoints, world.format());
    } catch (RestoreConflict conflict) {
      return stopped(conflict);
    } catch (IOException | RuntimeException failure) {
      return new Opened(
          null,
          "Checkpoints are unavailable: " + failure.getMessage(),
          DemoSite.Listing.none(),
          null);
    }
    return opened(proposal);
  }

  /// A partial world restore can refuse the open itself. Keep its exact versions for confirmation.
  static Opened stopped(RestoreConflict conflict) {
    return new Opened(null, conflict.getMessage(), DemoSite.Listing.none(), conflict);
  }

  Opened opened(Proposal proposal) {
    var listing =
        proposal.recovered().isPresent()
                || proposal.interruptedRestore().flatMap(RestoreConflict::applied).isPresent()
            ? listFilesAfterRestore()
            : DemoSite.Listing.none();
    return new Opened(proposal, null, listing, null);
  }

  /// A second window may have retired the journal, leaving no local recovery report. Read the
  /// resulting file list on the worker even then, so the event thread can just publish it.
  Opened resumed(Opened opened) {
    var proposal = opened.proposal();
    if (proposal == null
        || proposal.waitingForRestore().isPresent()
        || proposal.recovered().isPresent()
        || proposal.interruptedRestore().isPresent()) return opened;
    return new Opened(proposal, null, listFilesAfterRestore(), null);
  }

  void openCells() {
    checkpointCells.open();
  }

  void retryCells() {
    checkpointCells.retry();
  }

  void closeCells() {
    checkpointCells.close();
  }

  long save(Proposal proposal) throws IOException, InterruptedException {
    var found = cellsPath();
    proposal.saveCheckpoint(found.path());
    var checkpoint = proposal.nextNumber() - 1;
    keptCells(checkpoint, found);
    return checkpoint;
  }

  String startNamed(Proposal proposal, Proposal.NamedSource source)
      throws IOException, InterruptedException {
    long deadline = cellsDeadline();
    awaitNamedBaseCheck(deadline);
    var found = cellsPath(deadline);
    keptCells(proposal.startNamed(found.path(), source).id(), found);
    return found.note();
  }

  /// Give the pre-edit check a chance to settle. A named proposal writes its edits immediately
  /// after taking the checkpoint, so that check cannot be recovered from the live engine later.
  private void awaitNamedBaseCheck(long deadline) throws InterruptedException {
    if (!namedBaseCheckPending()) return;
    var settled = new CountDownLatch(1);
    Runnable observe =
        () -> {
          if (!namedBaseCheckPending()) settled.countDown();
        };
    var stop = lsp.onChange(observe);
    try {
      observe.run();
      // The file checkpoint can still be taken if the engine gives no answer in time.
      settled.await(remainingNanos(deadline), TimeUnit.NANOSECONDS);
    } finally {
      stop.run();
    }
  }

  private boolean namedBaseCheckPending() {
    if (testCells != null || !EngineReadiness.accepts(lsp.state())) return false;
    return lsp.checkingDesign()
        || lsp.completedDesignCheck().map(LanguageServer.DesignCheck::bound).orElse(true)
            && !lsp.elementVersions().equals(lsp.fileVersions());
  }

  /// Loading optional geometry can involve a slow engine request. Until it returns, quitting can
  /// retire the request without creating a checkpoint or sending a prompt.
  ProposalWork.Operation<ProposalController.AgentTurn> prepareTurn(Proposal proposal)
      throws InterruptedException {
    if (proposal.isOpen()) {
      long id = proposal.checkpoint().orElseThrow().id();
      return () -> new ProposalController.AgentTurn(id, false, leftAlone(proposal));
    }
    var found = cellsPath();
    return () -> {
      var made = proposal.startAgentTurn(found.path());
      keptCells(made.id(), found);
      return new ProposalController.AgentTurn(made.id(), true, leftAlone(proposal));
    };
  }

  FinishedTurn finishTurn(Proposal proposal, ProposalController.AgentTurn turn)
      throws IOException, InterruptedException {
    if (proposal.checkpoint().orElseThrow().id() != turn.checkpoint())
      throw new IllegalStateException("The agent turn’s proposal checkpoint changed.");
    if (proposal.hasChanges()) {
      // The first comparison can use a cached compile. The editor must adopt the files
      // before the live engine check can describe what the agent actually saved.
      var today = cellsFile(true);
      var made =
          compare(
              proposal,
              today,
              today.file().isPresent()
                  ? "These cells may not include the agent’s changes."
                  : today.note());
      proposal.applyInvalidations(made.invalidations());
      // Review retains rows for undone changes. Only the other rows describe the current files.
      var decisions = proposal.decidedFiles();
      var liveChanges =
          made.review().files().stream()
              .filter(file -> decisions.get(file.path()) != FileDecision.UNDONE)
              .toList();
      return new FinishedTurn(
          made.review(),
          liveChanges,
          site.discoverDesignFiles(),
          "Proposal ready for review." + cannotRestore(made.review().compared().leftAlone()),
          today.compile());
    }
    var left = cannotRestore(proposal.leftAlone());
    if (turn.created()) {
      proposal.discardUnchanged();
      return new FinishedTurn(
          null,
          List.of(),
          DemoSite.Listing.none(),
          "No design file changes from this turn." + left,
          Optional.empty());
    }
    return new FinishedTurn(
        null,
        List.of(),
        DemoSite.Listing.none(),
        "No new design file changes. The existing proposal stays open." + left,
        Optional.empty());
  }

  /// What the agent is warned about is advice. A comparison that fails must not stop the turn,
  /// which may be the one that repairs the file it failed on.
  private static List<LeftAlone> leftAlone(Proposal proposal) {
    try {
      return proposal.leftAlone();
    } catch (IOException unreadable) {
      return List.of();
    }
  }

  private static String cannotRestore(List<LeftAlone> files) {
    return files.isEmpty() ? "" : " Studio can’t restore " + LeftAlone.list(files, 3, ", ") + ".";
  }

  Read read(Proposal proposal) throws IOException, InterruptedException {
    if (proposal.reopened()) return readHeld(proposal);
    var today = cellsFile(proposal.agentReview());
    return compare(proposal, today, today.note());
  }

  private Read readHeld(Proposal proposal) throws IOException {
    // Undo holds the accepted revisions. Neither today's check nor an overlay of today's files
    // can establish the cells of those revisions.
    var compared = proposal.compare(Optional.empty(), "");
    var held = compared.review();
    var after = held.afterUnread();
    if (held.after().isEmpty() && after.isEmpty())
      after = Optional.of(new Review.Unread(NO_SAVED_CHANGE_CELLS, ""));
    var review = held.withUnread(held.beforeUnread(), after);
    return new Read(
        review.withDesign(review.design(), checkpointNote(review), review.after()),
        Optional.empty(),
        compared.invalidations());
  }

  /// Ends a held review by way of copies, which accepts the files as [#accept] does.
  Proposal.ClosedByCopies closeWithCopies(Proposal proposal)
      throws IOException, InterruptedException {
    return proposal.saveCopiesAndClose(cellsPath().path());
  }

  Proposal.Acceptance accept(Proposal proposal, Review reviewed)
      throws IOException, InterruptedException {
    return proposal.acceptForHistory(reviewed, cellsPath().path());
  }

  ProposalWork.PreparedKeep<Proposal.@Nullable Acceptance> prepareFileKeep(
      Proposal proposal, Decision decision) throws StaleReview {
    if (proposal.view() != decision.view())
      throw new StaleReview("The proposed files changed. Refresh the review and decide again.");
    return approval -> {
      approval.reserve();
      // Only agent files are decided one by one, and they come from a comparison.
      var comparison = Objects.requireNonNull(decision.comparison());
      proposal.keepReviewedFiles(comparison, decision.files(), !decision.command().singleFile());
      return proposal.isOpen() ? null : proposal.keepAcceptedProposal();
    };
  }

  Undo prepareFileUndo(Proposal proposal, Decision decision) {
    // Undoing one file says nothing about the others; undoing them all does.
    var left =
        decision.command().singleFile()
            ? List.<LeftAlone>of()
            // Only agent files are decided one by one, and they come from a comparison.
            : Objects.requireNonNull(decision.comparison()).compared().leftAlone();
    return new Undo(
        decision,
        Review.restorationFor(decision.files()),
        left,
        () -> rejectFiles(proposal, decision, left));
  }

  Undo prepareCheckpointUndo(Proposal proposal, Decision decision) throws IOException {
    // The store checks the approved plan and saved bytes again before writing. Review can refresh
    // its evidence while the dialog is open without replacing that approval.
    var confirmed = proposal.pendingReject();
    return new Undo(
        decision, confirmed.plan(), confirmed.leftAlone(), () -> reject(proposal, confirmed));
  }

  private Restored rejectFiles(Proposal proposal, Decision decision, List<LeftAlone> left)
      throws IOException {
    // Only agent files are decided one by one, and they come from a comparison.
    var comparison = Objects.requireNonNull(decision.comparison());
    var restored =
        proposal.undoReviewedFiles(comparison, decision.files(), !decision.command().singleFile());
    var applied =
        new AppliedRestore(decision.view().checkpoint().orElseThrow(), restored.restoration());
    return new Restored(
        applied, listFilesAfterRestore(), restored.backup(), left, !stillOut(proposal).isEmpty());
  }

  Restored reject(Proposal proposal, Recovery confirmed) throws IOException {
    var rejected = proposal.reject(confirmed);
    var applied = new AppliedRestore(confirmed.source(), rejected.restoration());
    // What was not put back is what the disk says now, which the plan could not know.
    var left = new LinkedHashMap<String, LeftAlone>();
    confirmed.leftAlone().forEach(file -> left.put(file.path(), file));
    var missing = stillOut(proposal);
    missing.forEach(file -> left.putIfAbsent(file.path(), file));
    return new Restored(
        applied,
        listFilesAfterRestore(),
        rejected.backup(),
        List.copyOf(left.values()),
        !missing.isEmpty());
  }

  private static List<LeftAlone> stillOut(Proposal proposal) {
    try {
      return proposal.isOpen() ? proposal.unrestored() : List.of();
    } catch (IOException unreadable) {
      // The restore is done. Only the sentence about why Review stays open is lost.
      return List.of();
    }
  }

  Restored recover(Proposal proposal, Recovery confirmed) throws IOException {
    var backup = proposal.recover(confirmed);
    var applied = new AppliedRestore(confirmed.source(), confirmed.plan());
    return new Restored(applied, listFilesAfterRestore(), backup, confirmed.leftAlone(), false);
  }

  /// Publish confirmed steps on an interrupted restore without treating the decision as complete.
  /// Failures with no confirmed progress still propagate, except conflicts have their own report.
  Restored restore(ProposalWork.Operation<Restored> operation)
      throws IOException, InterruptedException {
    try {
      return operation.run();
    } catch (RestoreConflict stopped) {
      return new Restored(
          stopped.applied().orElseThrow(),
          listFilesAfterRestore(),
          stopped.backup().orElse(0),
          Optional.of(RestoreSummary.stopped(stopped)),
          Optional.of(stopped).filter(RestoreConflict::canResolve),
          List.of(),
          false);
    } catch (RestoreInterrupted stopped) {
      return new Restored(
          stopped.applied(),
          listFilesAfterRestore(),
          stopped.backup().orElse(0),
          Optional.of(RestoreSummary.stopped(stopped)),
          Optional.empty(),
          List.of(),
          false);
    }
  }

  private DemoSite.Listing listFilesAfterRestore() {
    try {
      return site.discoverDesignFiles();
    } catch (RuntimeException unreadable) {
      // A failed listing does not undo the restore. The file watcher can list the site again.
      return DemoSite.Listing.none();
    }
  }

  private record Found(Optional<String> path, String note, Optional<Review.Unread> unread) {}

  private record CellsBinding(
      ReviewCompile compile, Map<String, Integer> versions, Optional<LanguageContext> context) {}

  private record CellsPath(String path, Optional<CellsBinding> binding) {}

  private static final class CellsSuperseded extends IOException {
    CellsSuperseded(@Nullable Throwable cause) {
      super(CHECKING, cause);
    }
  }

  private record LiveCells(CellsPath location, DesignCellsFile file) {}

  private record Today(
      Optional<DesignCellsFile> file,
      Optional<CellsBinding> binding,
      String note,
      Optional<Review.Unread> unread) {
    Optional<ReviewCompile> compile() {
      return binding.map(CellsBinding::compile);
    }
  }

  /// The path of today's design cells, or why there is none, in words that end the status line.
  private Found cellsPath() throws InterruptedException {
    return cellsPath(cellsDeadline());
  }

  private Found cellsPath(long deadline) throws InterruptedException {
    try {
      var waiting = waitingForCells();
      if (waiting.isPresent()) throw new IOException(waiting.get());
      return new Found(
          Optional.of(readCells(true, deadline).location().path()), "", Optional.empty());
    } catch (IOException none) {
      var unread = unread(none);
      return new Found(
          Optional.empty(),
          " The checkpoint keeps no cells. " + unread.reason(),
          Optional.of(unread));
    }
  }

  /// Remembers why the checkpoint just made keeps no cells, so its review can say so.
  private void keptCells(long checkpoint, Found found) {
    checkpointCells.open();
    if (found.unread().isPresent()) unreadCheckpoints.put(checkpoint, found.unread().get());
    else unreadCheckpoints.remove(checkpoint);
  }

  /// The review of the files and cells as they are now, with why any cells are missing.
  private Read compare(Proposal proposal, Today today, String note) throws IOException {
    var compared = proposal.compare(today.file(), note);
    var kept = compared.review();
    // A failed read of a saved copy belongs to that copy. Only an intentionally absent copy may
    // be read again using today's inputs.
    boolean rebuild = kept.beforeUnread().isEmpty();
    var made =
        kept.withUnread(
            kept.beforeUnread()
                .or(() -> Optional.ofNullable(unreadCheckpoints.get(kept.checkpoint()))),
            today.unread());
    if (rebuild) {
      // Rebuild Before with the inputs that produced After. The live selection can change
      // while the worker is reading the compared files.
      var inputs = today.binding().map(CellsBinding::context).orElseGet(lsp::context);
      made = withCheckpointCells(made, inputs);
    }
    // Agent Review has a separate Before and After display that presents the exact refusal.
    if (!proposal.agentReview())
      made = made.withDesign(made.design(), checkpointNote(made), made.after());
    return new Read(made, today.compile(), compared.invalidations());
  }

  private static String checkpointNote(Review review) {
    if (review.after().isEmpty())
      return review.afterUnread().map(Review.Unread::reason).orElse(review.designNote());
    if (!review.designNote().isBlank() || review.before().isPresent()) return review.designNote();
    return review
        .beforeAgain()
        .map(Review.Again::says)
        .or(() -> review.beforeUnread().map(Review.Unread::reason))
        .orElse(NO_CHECKPOINT_CELLS);
  }

  private Review withCheckpointCells(Review made, Optional<LanguageContext> inputs) {
    // A checkpoint that kept no cells is read again from its own files once the inputs allow it,
    // so the review can still measure the change.
    var now = checkpointCells.cells(made, inputs, cellsRead);
    if (now.cells().isEmpty()) return made.withBeforeAgain(now.says());
    var again = now.cells().get();
    return made.withBeforeReadAgain(
        again, made.after().map(after -> DesignChanges.compare(again, after)));
  }

  private Today cellsFile(boolean agent) throws InterruptedException {
    var waiting = waitingForCells();
    if (waiting.isPresent()) {
      // Only agent readbacks can draw retained cells while a newer check is pending or failed.
      // Pass the original binding so publication can qualify the drawing and withhold counts.
      // Cells that still match are there.
      if (agent && retainedCellsStillMatch())
        return liveEvidence(Objects.requireNonNull(cachedCells));
      return awaitingCells(waiting.get());
    }
    try {
      return liveEvidence(readCells(false, cellsDeadline()));
    } catch (CellsSuperseded pending) {
      return awaitingCells(CHECKING);
    } catch (IOException none) {
      return new Today(
          Optional.empty(), Optional.empty(), Review.CELLS_UNREAD, Optional.of(unread(none)));
    }
  }

  private static Today awaitingCells(String reason) {
    return new Today(Optional.empty(), Optional.empty(), reason, Optional.empty());
  }

  private static Today liveEvidence(LiveCells read) {
    return new Today(Optional.of(read.file()), read.location().binding(), "", Optional.empty());
  }

  private boolean retainedCellsStillMatch() {
    if (cachedCells == null || !lsp.checkedWithChosenInputs()) return false;
    return cachedCells.location().binding().filter(this::stillRetained).isPresent();
  }

  private Optional<String> waitingForCells() {
    if (testCells != null) return Optional.empty();
    var state = lsp.state();
    if (state == LanguageServer.State.UNAVAILABLE || state == LanguageServer.State.STOPPED)
      return Optional.of("Connect the engine in Engine settings to compare cells.");
    if (lsp.checkingDesign()
        || state == LanguageServer.State.RELOADING
        || lsp.selectingSavedInputs()) return Optional.of(CHECKING);
    var stop = lsp.checkStop();
    if (stop.isPresent()) return stop.map(LanguageServer.CheckStop::sentence);
    if (!lsp.checkedWithChosenInputs()) return Optional.of(CHECKING);
    if (lsp.completedDesignCheck().filter(check -> !check.bound()).isPresent())
      return Optional.of(
          "The design check could not place cells. Open Findings to fix the design.");
    return lsp.elementsSnapshot().isEmpty() ? Optional.of(CHECKING) : Optional.empty();
  }

  private LiveCells readCells(boolean recheckFile, long deadline)
      throws IOException, InterruptedException {
    var location = cellsLocation(deadline);
    // Only a validated file enters the cache. A missing file leaves the next read free to ask
    // the engine for it again. Saving also checks that the file still exists on disk.
    if (!recheckFile
        && location.binding().isPresent()
        && cachedCells != null
        && location.equals(cachedCells.location())) return cachedCells;
    cachedCells = null;
    try {
      var file = DesignCellsFile.read(site.root(), location.path());
      cachedCells = new LiveCells(location, file);
      return cachedCells;
    } catch (MalformedReply failure) {
      throw new IOException(
          "Studio couldn’t read the engine’s cells file. Review the file changes.", failure);
    } catch (IOException failure) {
      throw new IOException(
          "The engine’s cells file is missing or unreadable. Refresh review to try again.",
          failure);
    }
  }

  /// Why cells could not be read: the reason the source gave, and the exact answer behind it for
  /// the Details area. A refusal keeps the engine's code, message and data word for word.
  static Review.Unread unread(IOException none) {
    String reason =
        none.getMessage() == null || none.getMessage().isBlank()
            ? "Studio couldn’t read the cells."
            : none.getMessage();
    String detail;
    if (none.getCause() instanceof ServeError refusal)
      detail = "ae/scene/designCells: " + refusal.refusal().details();
    else if (none.getCause() instanceof TimeoutException)
      detail = "ae/scene/designCells: no answer within " + CELLS_WAIT_SECONDS + " seconds";
    else if (none.getCause() != null) detail = none.getCause().toString();
    else if (none.getClass() != IOException.class) detail = none.toString();
    else detail = "";
    return new Review.Unread(reason, detail);
  }

  private CellsPath cellsLocation(long deadline) throws IOException, InterruptedException {
    if (testCells != null) return new CellsPath(testCells.path(), Optional.empty());
    var binding = cellsBinding();
    try {
      return requestCells(binding, deadline);
    } catch (CellsSuperseded moved) {
      // A newer binding can publish before the old request is refused. Use that publication
      // now. If nothing new has bound, the next engine notification prompts a fresh review.
      if (remainingNanos(deadline) == 0) throw moved;
      var current = cellsBinding();
      if (current.equals(binding)) throw moved;
      return requestCells(current, deadline);
    }
  }

  private CellsBinding cellsBinding() throws CellsSuperseded {
    long connection = lsp.connectionGeneration();
    var context = lsp.context();
    var snapshot = lsp.elementsSnapshot().orElseThrow(() -> new CellsSuperseded(null));
    var binding =
        new CellsBinding(
            new ReviewCompile(connection, snapshot), Map.copyOf(lsp.elementVersions()), context);
    if (!lsp.checkedWithChosenInputs() || !stillRetained(binding)) throw new CellsSuperseded(null);
    return binding;
  }

  private boolean stillRetained(CellsBinding binding) {
    return binding.compile().connection() == lsp.connectionGeneration()
        && lsp.elementsSnapshot().filter(binding.compile().snapshot()::equals).isPresent()
        && binding.versions().equals(lsp.elementVersions())
        && binding.context().equals(lsp.context());
  }

  private CellsPath requestCells(CellsBinding binding, long deadline)
      throws IOException, InterruptedException {
    var source = Optional.of(binding);
    if (cachedCells != null && source.equals(cachedCells.location().binding()))
      return cachedCells.location();
    var compile = binding.compile();
    var everything =
        new Span(
            new Point(-REGION_LIMIT, -REGION_LIMIT, -REGION_LIMIT),
            new Point(REGION_LIMIT, REGION_LIMIT, REGION_LIMIT));
    // A snapshot names a binding on the connection that issued it. Wait without sampling a newer
    // check: the publication thread decides what the answer can still establish.
    var channel = ServeChannel.pinned(ServeChannel.over(lsp), compile.connection(), () -> {});
    var request = new SceneClient(channel).designCells(compile.snapshot(), everything);
    try {
      var reply = request.get(remainingNanos(deadline), TimeUnit.NANOSECONDS);
      // Agent review can qualify an older drawing of the same inputs. A change of inputs
      // invalidates it even if the engine answered the original request successfully.
      if (!binding.context().equals(lsp.context())) throw new CellsSuperseded(null);
      if (!compile.snapshot().equals(reply.compile())
          || !binding.versions().equals(reply.versions()))
        throw new IOException(
            "The engine returned cells for a different design check. Refresh review to try again.");
      return new CellsPath(reply.path(), source);
    } catch (InterruptedException interrupted) {
      request.cancel(false);
      throw interrupted;
    } catch (ExecutionException | TimeoutException e) {
      request.cancel(false);
      var cause = e.getCause() == null ? e : e.getCause();
      if (cause instanceof ServeError.ContentModified || !stillRetained(binding))
        throw new CellsSuperseded(cause);
      throw new IOException(reason(cause, binding.context()), cause);
    }
  }

  private long cellsDeadline() {
    return System.nanoTime() + TimeUnit.SECONDS.toNanos(cellsWaitSeconds);
  }

  /// Whether this checkpoint keeps no cells only because the engine was checking the design then.
  boolean savedDuringACheckForTest(long checkpoint) {
    var unread = unreadCheckpoints.get(checkpoint);
    return unread != null && unread.reason().equals(CHECKING);
  }

  /// Lets a test on a busy machine wait for cells that a review otherwise goes ahead without.
  void cellsWaitForTest(Duration limit) {
    cellsWaitSeconds = limit.toSeconds();
  }

  private static long remainingNanos(long deadline) {
    return Math.max(0, deadline - System.nanoTime());
  }

  /// Why a request for the design cells was refused, in words for the reviewer. The Engine refuses
  /// with `no_design` when the compile has not lowered an element, which is a fact about the site,
  /// not about the request: lowering needs both a stored snapshot and a registry dump, so when one
  /// is not chosen the reviewer is told which.
  static String reason(Throwable cause, Optional<LanguageContext> context) {
    if (cause instanceof MalformedReply)
      return "Studio couldn’t read the engine’s answer for the cells. Review the file changes.";
    if (cause instanceof ServeError refusal) {
      if (refusal.data().get("finding") instanceof Map<?, ?> finding
          && "no_design".equals(finding.get("cause"))) {
        if (context.map(LanguageContext::snapshot).isEmpty())
          return "No world snapshot is chosen for design checks, so the engine has placed no"
              + " cells. Choose a snapshot to see them.";
        if (context.map(LanguageContext::registry).isEmpty())
          return "No block list is chosen for design checks, so the engine has placed no cells."
              + " Choose a block list to see them.";
        return "The engine has not placed the cells of any element yet.";
      }
      return "The engine could not provide cells. " + refusal.describe();
    }
    if (cause instanceof TimeoutException)
      return "The engine did not send the cells in time. It may still be checking the design.";
    return "The engine did not return a usable result for the cells.";
  }

  void sourceForTest(ProposalController.CellsSource source) {
    testCells = source;
  }
}
