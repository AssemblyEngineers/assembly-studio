package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Recovery;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.DecisionInvalidations;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.workspace.ReviewDecisions.Decision;

/// Builds review evidence from a proposal's checkpoint and the current site. Disk work and the live
/// cells cache belong to the proposal worker. A checkpoint's second engine can be retired from the
/// event thread as soon as Review ends.
final class CheckpointReview {
  private static final int CELLS_WAIT_SECONDS = 30;
  private static final long REGION_LIMIT = 30_000_000L;

  record Opened(Proposal proposal, String reason, DemoSite.Listing files) {}

  record FinishedTurn(
      Review review,
      List<Review.FileDiff> liveChanges,
      DemoSite.Listing files,
      String message,
      Optional<ReviewCompile> compile) {}

  /// Only cells read from the live engine carry its compile. A reopened review uses saved cells.
  record Read(
      Review review, Optional<ReviewCompile> compile, DecisionInvalidations invalidations) {}

  record Undo(Decision decision, Restoration plan, ProposalWork.Operation<Restored> apply) {}

  record Restored(
      AppliedRestore applied,
      DemoSite.Listing files,
      long backup,
      Optional<RestoreConflict> interruption) {
    Restored(AppliedRestore applied, DemoSite.Listing files, long backup) {
      this(applied, files, backup, Optional.empty());
    }

    Restoration restoration() {
      return applied.plan();
    }
  }

  private final DemoSite site;
  private final LanguageServer lsp;
  private final CheckpointCells checkpointCells;
  private final Runnable cellsRead;
  private ProposalController.CellsSource testCells;
  private CellsPath cachedCells;
  private String parsedPath;
  private DesignCellsFile parsed;

  // Only this window knows why a checkpoint kept no cells. The saved checkpoint records absence.
  private final Map<Long, Review.Unread> unreadCheckpoints = new ConcurrentHashMap<>();

  CheckpointReview(
      DemoSite site,
      LanguageServer lsp,
      Function<LanguageContext, LanguageServer> openEngine,
      Runnable cellsRead) {
    this.site = site;
    this.lsp = lsp;
    this.cellsRead = cellsRead;
    checkpointCells = new CheckpointCells(site.root(), openEngine);
  }

  Opened open(Path checkpoints) {
    Proposal proposal;
    try {
      proposal = Proposal.open(checkpoints, site.root());
    } catch (IOException | RuntimeException failure) {
      return new Opened(
          null, "Checkpoints are unavailable: " + failure.getMessage(), DemoSite.Listing.none());
    }
    var listing =
        proposal.recovered().isPresent()
                || proposal.interruptedRestore().flatMap(RestoreConflict::applied).isPresent()
            ? listFilesAfterRestore()
            : DemoSite.Listing.none();
    return new Opened(proposal, null, listing);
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
    var found = cellsPath();
    keptCells(proposal.startNamed(found.path(), source).id(), found);
    return found.note();
  }

  /// Loading optional geometry can involve a slow engine request. Until it returns, quitting can
  /// retire the request without creating a checkpoint or sending a prompt.
  ProposalWork.Operation<ProposalController.AgentTurn> prepareTurn(Proposal proposal)
      throws InterruptedException {
    if (proposal.isOpen()) {
      var existing =
          new ProposalController.AgentTurn(proposal.checkpoint().orElseThrow().id(), false);
      return () -> existing;
    }
    var found = cellsPath();
    return () -> {
      var made = proposal.startAgentTurn(found.path());
      keptCells(made.id(), found);
      return new ProposalController.AgentTurn(made.id(), true);
    };
  }

  FinishedTurn finishTurn(Proposal proposal, ProposalController.AgentTurn turn)
      throws IOException, InterruptedException {
    if (proposal.checkpoint().orElseThrow().id() != turn.checkpoint())
      throw new IllegalStateException("The agent turn's proposal checkpoint changed.");
    if (proposal.hasChanges()) {
      // The first comparison can use a cached compile. The editor must adopt the files
      // before the live engine check can describe what the agent actually saved.
      var today = cellsFile();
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
          "Proposal ready for review.",
          today.compile());
    }
    if (turn.created()) {
      proposal.discardUnchanged();
      return new FinishedTurn(
          null,
          List.of(),
          DemoSite.Listing.none(),
          "No design file changes from this turn.",
          Optional.empty());
    }
    return new FinishedTurn(
        null,
        List.of(),
        DemoSite.Listing.none(),
        "No new design file changes. The existing proposal stays open.",
        Optional.empty());
  }

  Read read(Proposal proposal) throws IOException, InterruptedException {
    var today = cellsFile();
    return compare(proposal, today, today.note());
  }

  Proposal.Acceptance accept(Proposal proposal, Review reviewed)
      throws IOException, InterruptedException {
    return proposal.acceptForHistory(reviewed, cellsPath().path());
  }

  Proposal.Acceptance keepFiles(Proposal proposal, Decision decision) throws IOException {
    proposal.keepReviewedFiles(
        decision.comparison(), decision.files(), !decision.command().singleFile());
    return proposal.isOpen() ? null : proposal.keepAcceptedProposal();
  }

  Undo prepareFileUndo(Proposal proposal, Decision decision) {
    return new Undo(
        decision, Review.restorationFor(decision.files()), () -> rejectFiles(proposal, decision));
  }

  Undo prepareCheckpointUndo(Proposal proposal, Decision decision) throws IOException {
    // The store checks the approved plan and saved bytes again before writing. Review can refresh
    // its evidence while the dialog is open without replacing that approval.
    var confirmed = proposal.pendingReject();
    return new Undo(decision, confirmed.plan(), () -> reject(proposal, confirmed));
  }

  private Restored rejectFiles(Proposal proposal, Decision decision) throws IOException {
    var backup = proposal.nextNumber();
    var restored =
        proposal.undoReviewedFiles(
            decision.comparison(), decision.files(), !decision.command().singleFile());
    var applied = new AppliedRestore(decision.view().checkpoint().orElseThrow(), restored);
    return new Restored(applied, listFilesAfterRestore(), backup);
  }

  Restored reject(Proposal proposal, Recovery confirmed) throws IOException {
    var backup = proposal.nextNumber();
    var applied = new AppliedRestore(confirmed.source(), proposal.reject(confirmed));
    return new Restored(applied, listFilesAfterRestore(), backup);
  }

  Restored recover(Proposal proposal, Recovery confirmed) throws IOException {
    var backup = proposal.recover(confirmed);
    var applied = new AppliedRestore(confirmed.source(), confirmed.plan());
    return new Restored(applied, listFilesAfterRestore(), backup);
  }

  /// A conflict after the first move has a real site change to publish even though the requested
  /// decision did not finish.
  Restored restore(ProposalWork.Operation<Restored> operation)
      throws IOException, InterruptedException {
    try {
      return operation.run();
    } catch (RestoreConflict stopped) {
      return new Restored(
          stopped.applied().orElseThrow(),
          listFilesAfterRestore(),
          stopped.backup().orElse(0),
          Optional.of(stopped));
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

  private record CellsPath(String path, Optional<ReviewCompile> compile) {}

  private record Today(
      Optional<DesignCellsFile> file,
      Optional<ReviewCompile> compile,
      String note,
      Optional<Review.Unread> unread) {}

  /// The path of today's design cells, or why there is none, in words that end the status line.
  private Found cellsPath() throws InterruptedException {
    try {
      return new Found(Optional.of(cellsLocation().path()), "", Optional.empty());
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
    var made =
        kept.withUnread(
            Optional.ofNullable(unreadCheckpoints.get(kept.checkpoint())), today.unread());
    var compile = proposal.reopened() ? Optional.<ReviewCompile>empty() : today.compile();
    return new Read(withCheckpointCells(made), compile, compared.invalidations());
  }

  private Review withCheckpointCells(Review made) {
    // A checkpoint that kept no cells is read again from its own files once the inputs allow it,
    // so the review can still measure the change.
    var now = checkpointCells.cells(made, lsp.context(), cellsRead);
    if (now.cells().isEmpty()) return made.withBeforeAgain(now.says());
    var again = now.cells().get();
    return made.withBeforeReadAgain(
        again, made.after().map(after -> DesignChanges.compare(again, after)));
  }

  private Today cellsFile() throws InterruptedException {
    try {
      var located = cellsLocation();
      if (!located.path().equals(parsedPath)) {
        parsed = DesignCellsFile.read(site.root(), located.path());
        parsedPath = located.path();
      }
      return new Today(Optional.of(parsed), located.compile(), "", Optional.empty());
    } catch (IOException none) {
      return new Today(
          Optional.empty(), Optional.empty(), Review.CELLS_UNREAD, Optional.of(unread(none)));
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

  private CellsPath cellsLocation() throws IOException, InterruptedException {
    if (testCells != null) return new CellsPath(testCells.path(), Optional.empty());
    long connection = lsp.connectionGeneration();
    var snapshot = lsp.elementsSnapshot();
    if (snapshot.isEmpty())
      throw new IOException("The engine has not finished checking the design yet.");
    var compile = Optional.of(new ReviewCompile(connection, snapshot.get()));
    if (cachedCells != null
        && compile.equals(cachedCells.compile())
        && connection == lsp.connectionGeneration()) return cachedCells;
    var everything =
        new Span(
            new Point(-REGION_LIMIT, -REGION_LIMIT, -REGION_LIMIT),
            new Point(REGION_LIMIT, REGION_LIMIT, REGION_LIMIT));
    // A snapshot names a binding on the connection that issued it. Wait without sampling a newer
    // check: the publication thread decides what the answer can still establish.
    var channel = ServeChannel.pinned(ServeChannel.over(lsp), connection, () -> {});
    try {
      var reply =
          new SceneClient(channel)
              .designCells(snapshot.get(), everything)
              .get(CELLS_WAIT_SECONDS, TimeUnit.SECONDS);
      if (!snapshot.get().equals(reply.compile()))
        throw new IOException("The engine returned cells for a different design check.");
      cachedCells = new CellsPath(reply.path(), compile);
      return cachedCells;
    } catch (ExecutionException | TimeoutException e) {
      var cause = e.getCause() == null ? e : e.getCause();
      throw new IOException(reason(cause, lsp.context()), cause);
    }
  }

  /// Why a request for the design cells was refused, in words for the reviewer. The Engine refuses
  /// with `no_design` when the compile has not lowered an element, which is a fact about the site,
  /// not about the request: lowering needs both a stored snapshot and a registry dump, so when one
  /// is not chosen the reviewer is told which.
  static String reason(Throwable cause, Optional<LanguageContext> context) {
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
