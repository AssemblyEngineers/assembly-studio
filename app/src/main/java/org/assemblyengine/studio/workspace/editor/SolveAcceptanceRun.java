package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;

/// One admitted solve, or every proposal of a review set together, accepted as one transaction.
///
/// The acceptance writes on the editor's file thread and answers on the event thread. The editor's
/// reservation lasts through that answer, so close and quit stay blocked until the committed
/// decision has been published; only then does `release` run.
final class SolveAcceptanceRun {
  private final Path siteRoot;
  private final EditorFileQueue queue;
  private final DiskActivity disk;
  private final LanguageServer lsp;
  private final Consumer<Runnable> answers;
  private final Runnable release;

  /// @param answers posts the answer to the event thread
  /// @param release ends the editor's reservation, on the event thread, after the answer
  SolveAcceptanceRun(
      Path siteRoot,
      EditorFileQueue queue,
      DiskActivity disk,
      LanguageServer lsp,
      Consumer<Runnable> answers,
      Runnable release) {
    this.siteRoot = siteRoot;
    this.queue = queue;
    this.disk = disk;
    this.lsp = lsp;
    this.answers = answers;
    this.release = release;
  }

  /// Accepts `requests` on the file thread, then answers `done` with what was accepted, or why
  /// nothing was.
  void start(
      List<SolverOffer.Request> requests,
      SolverAcceptance.Host host,
      BiConsumer<List<SolverOffer>, WorkspaceEditApplier.Refused> done) {
    queue.submit(deliver -> {
      WorkspaceEditApplier.Refused problem = null;
      List<SolverOffer> accepted = null;
      try {
        var acceptance = new SolverAcceptance(siteRoot);
        accepted =
            requests.size() == 1
                ? List.of(acceptance.accept(requests.getFirst(), host))
                : acceptance.acceptSet(requests, host);
      } catch (IOException | RuntimeException e) {
        problem = refusal(requests, e);
      }
      var failed = problem;
      var offers = accepted;
      deliver.accept(answers, () -> publish(offers, failed, done));
    });
  }

  private static WorkspaceEditApplier.Refused refusal(
      List<SolverOffer.Request> requests, Exception e) {
    String reason = SolverAcceptance.refusalMessage(e);
    var details = new StringWriter();
    e.printStackTrace(new PrintWriter(details));
    var binding = requests.getFirst().binding();
    String headline =
        requests.size() > 1
            ? "Studio couldn’t accept these solves. No files changed."
            : binding == null
                ? "Studio couldn’t accept the solve."
                : "Studio couldn’t accept the solve for " + binding.element() + ".";
    return new WorkspaceEditApplier.Refused(
        reason == null ? headline : headline + " " + reason, details.toString());
  }

  private void publish(
      List<SolverOffer> offers,
      WorkspaceEditApplier.Refused failed,
      BiConsumer<List<SolverOffer>, WorkspaceEditApplier.Refused> done) {
    // Keep close and quit blocked through publication of the committed decision.
    try {
      if (failed == null) disk.recheck(destinations(offers));
      else disk.recheck();
      done.accept(offers, failed);
    } finally {
      release.run();
    }
    if (failed == null)
      for (var offer : offers)
        lsp.watchedFileChanged(
            offer.solved().to(),
            offer.previousFingerprint() == null
                ? LanguageServer.FileEvent.CREATED
                : LanguageServer.FileEvent.CHANGED);
  }

  private static List<Path> destinations(List<SolverOffer> offers) {
    var paths = new LinkedHashSet<Path>();
    for (var offer : offers) {
      paths.add(offer.solved().to());
      for (var companion : offer.companions()) paths.add(companion.to());
    }
    return List.copyOf(paths);
  }
}
