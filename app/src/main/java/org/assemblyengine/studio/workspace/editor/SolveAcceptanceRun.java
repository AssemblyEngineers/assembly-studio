package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.workspace.editor.EditorFileOperations.DiskRead;
import org.assemblyengine.studio.workspace.editor.EditorFileOperations.OpenDocument;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// One admitted solve, or every proposal of a review set together, accepted as one transaction.
///
/// The acceptance writes on the editor's file thread and answers on the event thread. The editor's
/// reservation lasts through that answer, so close and quit stay blocked until the committed
/// decision has been published; only then does `release` run.
final class SolveAcceptanceRun {
  /// The open tabs and their shared history, which an acceptance that rewrites an open file
  /// reaches.
  ///
  /// @param show puts a tab's newly read text in it without a step of its typing history
  /// @param follow has the open tabs follow the disk
  record Tabs(OpenFiles files, DesignHistory history, Consumer<Tab> show, Runnable follow) {}

  private final Path siteRoot;
  private final @Nullable WorldFormat world;
  private final EditorFileQueue queue;
  private final DiskActivity disk;
  private final LanguageServer lsp;
  private final Consumer<Runnable> answers;
  private final Runnable release;
  private final Tabs tabs;

  /// @param answers posts the answer to the event thread
  /// @param release ends the editor's reservation, on the event thread, after the answer
  SolveAcceptanceRun(
      Path siteRoot,
      @Nullable WorldFormat world,
      EditorFileQueue queue,
      DiskActivity disk,
      LanguageServer lsp,
      Consumer<Runnable> answers,
      Runnable release,
      Tabs tabs) {
    this.siteRoot = siteRoot;
    this.world = world;
    this.queue = queue;
    this.disk = disk;
    this.lsp = lsp;
    this.answers = answers;
    this.release = release;
    this.tabs = tabs;
  }

  /// Accepts `requests` on the file thread, then answers `done` with what was accepted, or why
  /// nothing was.
  void start(
      List<SolverOffer.Request> requests,
      SolverAcceptance.Host host,
      BiConsumer<@Nullable List<SolverOffer>, WorkspaceEditApplier.@Nullable Refused> done) {
    var open = new HashMap<Path, OpenDocument>();
    for (var tab : tabs.files().all()) open.put(tab.editor.file(), OpenDocument.capture(tab));
    queue.submit(deliver -> {
      WorkspaceEditApplier.Refused problem = null;
      List<SolverOffer> accepted = null;
      try {
        var acceptance =
            world == null ? new SolverAcceptance(siteRoot) : new SolverAcceptance(world);
        accepted =
            requests.size() == 1
                ? List.of(acceptance.accept(requests.getFirst(), host))
                : acceptance.acceptSet(requests, host);
      } catch (IOException | RuntimeException e) {
        problem = refusal(requests, e);
      }
      var failed = problem;
      var offers = accepted;
      var written = offers == null ? List.<DiskRead>of() : readBack(open, offers);
      deliver.accept(answers, () -> publish(offers, written, failed, done));
    });
  }

  // The open files as this acceptance left them, read before this thread can write again.
  private static List<DiskRead> readBack(Map<Path, OpenDocument> open, List<SolverOffer> offers) {
    return destinations(offers).stream()
        .map(open::get)
        .filter(Objects::nonNull)
        .map(OpenDocument::read)
        .filter(read -> read.staged() != null)
        .toList();
  }

  static WorkspaceEditApplier.Refused refusal(List<SolverOffer.Request> requests, Exception e) {
    var details = new StringWriter();
    e.printStackTrace(new PrintWriter(details));
    // A conversion that left every file alone is the whole answer.
    if (NewerWorld.stopped(e) && !SolverAcceptance.mayHaveChanged(e))
      return new WorkspaceEditApplier.Refused(NewerWorld.SENTENCE, details.toString());
    String reason = SolverAcceptance.refusalMessage(e);
    boolean set = requests.size() > 1;
    String headline = set ? setHeadline(e) : singleHeadline(requests.getFirst());
    // A set's refusal always says whether files changed, and so does one with no reason to give.
    if ((set || reason == null) && !SolverAcceptance.mayHaveChanged(e) && !saysUnchanged(reason))
      headline += " No files changed.";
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
    return "Studio couldn’t accept these solves" + whose + ".";
  }

  private static boolean saysUnchanged(@Nullable String reason) {
    return reason != null
        && (reason.contains("No files changed.") || reason.contains("Studio changed no files."));
  }

  private void publish(
      @Nullable List<SolverOffer> offers,
      List<DiskRead> written,
      WorkspaceEditApplier.@Nullable Refused failed,
      BiConsumer<@Nullable List<SolverOffer>, WorkspaceEditApplier.@Nullable Refused> done) {
    // Keep close and quit blocked through publication of the committed decision.
    try {
      // An acceptance with no problem has its offers.
      if (failed == null) disk.recheck(destinations(Objects.requireNonNull(offers)));
      else disk.recheck();
      var texts = new HashMap<Path, String>();
      for (var read : written) {
        // readBack keeps only the reads that got their file.
        var staged = Objects.requireNonNull(read.staged());
        texts.put(read.target().tab().editor.file(), staged.text());
        take(read);
      }
      tabs.history().recordingWritten(texts, () -> done.accept(offers, failed));
    } finally {
      release.run();
    }
    if (failed == null) announce(Objects.requireNonNull(offers));
  }

  /// Puts what was written in a tab as a replay does, so that the shared step is the last thing its
  /// history holds and the write doesn't read as typing done after it. A tab with unsaved text
  /// keeps it, and following the disk says its file changed.
  private void take(DiskRead read) {
    var tab = read.target().tab();
    if (!tabs.files().all().contains(tab)
        || tab.buffer.document() != read.target().document()
        || OpenFiles.dirty(tab)) return;
    tab.buffer.publishReload(Objects.requireNonNull(read.staged()));
    tabs.show().accept(tab);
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
    if (rewrote) tabs.follow().run();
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
