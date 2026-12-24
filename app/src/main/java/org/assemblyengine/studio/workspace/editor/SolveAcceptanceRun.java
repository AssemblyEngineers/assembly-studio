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
  private final Runnable followDisk;

  /// @param answers posts the answer to the event thread
  /// @param release ends the editor's reservation, on the event thread, after the answer
  /// @param followDisk has the open tabs take up the design files an acceptance rewrote
  SolveAcceptanceRun(
      Path siteRoot,
      EditorFileQueue queue,
      DiskActivity disk,
      LanguageServer lsp,
      Consumer<Runnable> answers,
      Runnable release,
      Runnable followDisk) {
    this.siteRoot = siteRoot;
    this.queue = queue;
    this.disk = disk;
    this.lsp = lsp;
    this.answers = answers;
    this.release = release;
    this.followDisk = followDisk;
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
    String headline = requests.size() > 1 ? setHeadline(e) : singleHeadline(requests.getFirst());
    return new WorkspaceEditApplier.Refused(
        reason == null ? headline : headline + " " + reason, details.toString());
  }

  private static String singleHeadline(SolverOffer.Request request) {
    if (request.survey() != null) return "Studio couldn’t accept the survey.";
    var binding = request.binding();
    return binding == null
        ? "Studio couldn’t accept the solve."
        : "Studio couldn’t accept the solve for " + binding.element() + ".";
  }

  private static String setHeadline(Exception e) {
    var whose =
        SolverAcceptance.refusedElement(e)
            .map(element -> " because of the one for " + element)
            .orElse("");
    var untouched = SolverAcceptance.mayHaveChanged(e) ? "" : " No files changed.";
    return "Studio couldn’t accept these solves" + whose + "." + untouched;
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
    if (failed == null) announce(offers);
  }

  /// Tells the engine of the files it reads, lists new ones and reloads rewritten design files. A
  /// tab with unsaved text keeps it and says its file changed, as after an agent's edit.
  private void announce(List<SolverOffer> offers) {
    boolean rewrote = false, created = false;
    for (var offer : offers) {
      for (var file : offer.solved()) tell(file.file().to(), file.previousFingerprint() == null);
      for (var file : offer.data()) tell(file.to(), true);
      for (var edit : offer.edits()) tell(edit.file(), edit.creates());
      rewrote |= !offer.edits().isEmpty();
      created |=
          !offer.data().isEmpty()
              || offer.edits().stream().anyMatch(SolverOffer.DesignEdit::creates);
    }
    if (rewrote) followDisk.run();
    if (created) disk.filesChanged();
  }

  private void tell(Path file, boolean created) {
    lsp.watchedFileChanged(
        file, created ? LanguageServer.FileEvent.CREATED : LanguageServer.FileEvent.CHANGED);
  }

  private static List<Path> destinations(List<SolverOffer> offers) {
    var paths = new LinkedHashSet<Path>();
    offers.forEach(offer -> paths.addAll(offer.destinations()));
    return List.copyOf(paths);
  }
}
