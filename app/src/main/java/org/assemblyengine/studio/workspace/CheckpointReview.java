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
import org.assemblyengine.studio.checkpoint.CheckpointStore.Recovery;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;

/// Builds review evidence from a proposal's checkpoint and the current site. Disk work and the live
/// cells cache belong to the proposal worker. A checkpoint's second engine can be retired from the
/// event thread as soon as Review ends.
final class CheckpointReview {
  private static final int CELLS_WAIT_SECONDS = 30;
  private static final long REGION_LIMIT = 30_000_000L;

  record Opened(Proposal proposal, String reason, DemoSite.Listing files) {}

  record FinishedTurn(Review review, DemoSite.Listing files, String message) {}

  record Restored(Restoration restoration, DemoSite.Listing files, long backup) {}

  private final DemoSite site;
  private final LanguageServer lsp;
  private final CheckpointCells checkpointCells;
  private final Runnable cellsRead;
  private ProposalController.CellsSource cells = this::liveCells;
  private String askedCompile;
  private String askedPath;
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
        proposal.recovered().isPresent() ? listFilesAfterRestore() : DemoSite.Listing.none();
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

  ProposalController.AgentTurn prepareTurn(Proposal proposal)
      throws IOException, InterruptedException {
    if (proposal.isOpen())
      return new ProposalController.AgentTurn(proposal.checkpoint().orElseThrow().id(), false);
    var found = cellsPath();
    var made = proposal.startAgentTurn(found.path());
    keptCells(made.id(), found);
    return new ProposalController.AgentTurn(made.id(), true);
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
          review(
              proposal,
              today,
              today.file().isPresent()
                  ? "These cells may not include the agent’s changes."
                  : today.note());
      return new FinishedTurn(made, site.discoverDesignFiles(), "Proposal ready for review.");
    }
    if (turn.created()) {
      proposal.discardUnchanged();
      return new FinishedTurn(
          null, DemoSite.Listing.none(), "No design file changes from this turn.");
    }
    return new FinishedTurn(
        null,
        DemoSite.Listing.none(),
        "No new design file changes. The existing proposal stays open.");
  }

  Review read(Proposal proposal) throws IOException, InterruptedException {
    var today = cellsFile();
    return review(proposal, today, today.note());
  }

  Proposal.Acceptance accept(Proposal proposal) throws IOException, InterruptedException {
    return proposal.acceptForHistory(cellsPath().path());
  }

  Proposal.Acceptance keepFiles(Proposal proposal, List<Review.FileDiff> scope, boolean all)
      throws IOException {
    proposal.decide(scope, true, all);
    return proposal.isOpen() ? null : proposal.keepAcceptedProposal();
  }

  Restored rejectFiles(Proposal proposal, List<Review.FileDiff> scope, boolean all)
      throws IOException {
    var backup = proposal.nextNumber();
    return new Restored(proposal.decide(scope, false, all), listFilesAfterRestore(), backup);
  }

  Restored reject(Proposal proposal, Recovery confirmed) throws IOException {
    var backup = proposal.nextNumber();
    return new Restored(proposal.reject(confirmed), listFilesAfterRestore(), backup);
  }

  Restored recover(Proposal proposal, Recovery confirmed) throws IOException {
    var backup = proposal.recover(confirmed);
    return new Restored(confirmed.plan(), listFilesAfterRestore(), backup);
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

  private record Today(
      Optional<DesignCellsFile> file, String note, Optional<Review.Unread> unread) {}

  /// The path of today's design cells, or why there is none, in words that end the status line.
  private Found cellsPath() throws InterruptedException {
    try {
      return new Found(Optional.of(cells.path()), "", Optional.empty());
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
  private Review review(Proposal proposal, Today today, String note) throws IOException {
    var kept = proposal.review(today.file(), note);
    var made =
        kept.withUnread(
            Optional.ofNullable(unreadCheckpoints.get(kept.checkpoint())), today.unread());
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
      var path = cells.path();
      if (!path.equals(parsedPath)) {
        parsed = DesignCellsFile.read(site.root(), path);
        parsedPath = path;
      }
      // The Engine serves the cells of the compile it last bound, so while the current one has
      // stopped on findings or is still running, the cells do not show the latest edit.
      return new Today(
          Optional.of(parsed),
          !lsp.designCurrent() ? "These cells may not include your latest edits." : "",
          Optional.empty());
    } catch (IOException none) {
      return new Today(Optional.empty(), Review.CELLS_UNREAD, Optional.of(unread(none)));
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

  /// Today's design cells from the language service: the cells of the whole design, from the
  /// retained compile.
  private String liveCells() throws IOException, InterruptedException {
    var compile = lsp.elementsSnapshot();
    if (compile.isEmpty())
      throw new IOException("The engine has not finished checking the design yet.");
    if (compile.get().equals(askedCompile) && askedPath != null) return askedPath;
    var everything =
        new Span(
            new Point(-REGION_LIMIT, -REGION_LIMIT, -REGION_LIMIT),
            new Point(REGION_LIMIT, REGION_LIMIT, REGION_LIMIT));
    try {
      var reply =
          new SceneClient(ServeChannel.over(lsp))
              .designCells(compile.get(), everything)
              .get(CELLS_WAIT_SECONDS, TimeUnit.SECONDS);
      askedCompile = compile.get();
      askedPath = reply.path();
      return reply.path();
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
    cells = source;
  }
}
