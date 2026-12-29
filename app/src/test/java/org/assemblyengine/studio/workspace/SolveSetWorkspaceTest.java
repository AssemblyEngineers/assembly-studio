package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.StaleSetSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Solving everything out of date in a window on a local site: the run's proposals open as one
/// Review, and Accept or Reject decides them all together. The command's output is the Engine's,
/// from its conformance cases or in their shape for this site.
class SolveSetWorkspaceTest {
  private static final List<String> CHAIN = List.of("trunk", "bridge", "cut");
  private static final String SOLVE = "solve.out-of-date";

  @TempDir Path temp;
  private Path site;
  private StaleSetSite set;
  private WorkspaceView view;
  private DemoSite model;
  private StudioPreferences preferences;
  private SessionOperations operations;
  // What each run of the command answers, in turn.
  private final ConcurrentLinkedQueue<StaleSolveEvents.Outcome> runs =
      new ConcurrentLinkedQueue<>();

  @BeforeEach
  void open() throws Exception {
    site = Files.createDirectories(temp.resolve("chain")).toRealPath();
    set = StaleSetSite.create(site, CHAIN);
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      operations = new SessionOperations();
      model = DemoSite.openLocal(site);
      view =
          WorkspaceView.of(model)
              .changeTheme(nextTheme -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .operations(operations)
              .engine(WorkspaceEngine.none())
              .build();
      proposals(view.proposals()).noticeForTest(text -> {});
      proposals(view.proposals()).confirmationForTest((plan, unsaved) -> true);
      proposals(view.proposals()).staleSolveForTest(invocation -> this.runs.remove());
      proposals(view.proposals())
          .setBindingsForTest(
              element -> new JobClient.Binding("design.ae", element, Set.of("solved")));
    });
    WorkspaceTestSupport.awaitLoaded(view);
    ScriptedSolveEngine.connect(model.lsp(), site, temp);
    until("load the proposal", () -> ui(() -> proposals(view.proposals()).proposal() != null));
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  // Plant: a setting that is remembered but never read still shows the preview.
  @Test
  void theSettingStartsTheSolveWithoutThePreview() throws Exception {
    assertFalse(preferences.skipSolvePreview(), "the preview is on until the builder turns it off");
    runWhenAvailable(SOLVE);
    assertTrue(ui(() -> SolvePreviewSteps.showing(view).isPresent()));
    SwingUtilities.invokeAndWait(() -> view.run(SOLVE));
    assertEquals(
        SolveCommands.WAITING, ui(() -> view.statusBar().message()), "one solve waits at a time");
    SolvePreviewSteps.close(view);
    assertTrue(ui(() -> SolvePreviewSteps.showing(view).isEmpty()));

    runWhenAvailable("app.skip-solve-preview");
    assertTrue(preferences.skipSolvePreview());
    assertTrue(ui(() -> view.isActionSelected("app.skip-solve-preview")));
    runs.add(recorded("nothing-pending", 0));
    runWhenAvailable(SOLVE);
    assertTrue(ui(() -> SolvePreviewSteps.showing(view).isEmpty()));
    until("finish the solve", () -> runs.isEmpty() && settled());
    assertTrue(statusText().contains("Nothing is out of date. No files changed."), statusText());
  }

  // Plant: a checkpoint of the solved files alone leaves the design edit in place after the undo.
  @Test
  void aSetThatEditsADesignFileIsAcceptedAndUndoneWhole() throws Exception {
    var before = files();
    solve(StaleSolveEvents.parse(editingTheDesign(set.stdout()), 0));
    assertTrue(ui(() -> view.proposals().isOpen()), statusText());
    assertEquals(before, files(), "a review writes nothing");

    runWhenAvailable("proposal.accept");
    until("show Solve accepted", () -> statusText().contains("Solve accepted."));
    until("settle", this::settled);
    assertEquals("\n" + StaleSetSite.DESIGN, Files.readString(site.resolve("design.ae")));

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until("say the solve is undone", () -> statusText().contains("Solve undone."));
    until("settle", this::settled);
    assertEquals(before, files());
  }

  // Plants: a headline for the whole set leaves the builder to guess which solve no longer fits.
  @Test
  void aSetThatNoLongerFitsNamesTheElementAndChangesNothing() throws Exception {
    solve(StaleSolveEvents.parse(editingTheDesign(set.stdout()), 0));
    assertTrue(ui(() -> view.proposals().isOpen()), statusText());
    var mine = StaleSetSite.DESIGN + "# mine\n";
    Files.writeString(site.resolve("design.ae"), mine);
    var before = files();

    runWhenAvailable("proposal.accept");
    until(
        "name the element",
        () ->
            statusText()
                .contains(
                    "Studio couldn’t accept these solves because of the one for trunk. No files"
                        + " changed."));
    until("settle", this::settled);
    assertEquals(before, files());
  }

  // Plants: a refresh that reads a set as a checkpoint proposal says Studio couldn’t refresh Review
  // over it, and a set kept off the refresh must still refuse a file changed under it.
  @Test
  void aRefreshUnderASetSaysNothingAndAChangedFileStillRefusesAccept() throws Exception {
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    SwingUtilities.invokeAndWait(() -> view.proposals().languageChanged());
    // Longer than Review waits before it reads again.
    Thread.sleep(1_000);
    until("settle", this::settled);
    assertFalse(statusText().contains("couldn’t refresh Review"), statusText());
    assertEquals(List.of("1. trunk", "2. bridge", "3. cut"), paneLabels("reviewSetElement"));

    Files.writeString(site.resolve(StaleSetSite.GROUND), "ground changed by hand");
    var before = files();
    runWhenAvailable("proposal.accept");
    until("refuse the set", () -> statusText().contains("No files changed."));
    until("settle", this::settled);
    assertEquals(before, files());
  }

  // Plants: accepting without having the tabs follow the disk leaves the old text on screen, and
  // taking Studio's own reload or write for a later change drops the confirmation and its Undo.
  @Test
  void anOpenDesignFileTheSetEditsShowsTheNewText() throws Exception {
    var file = Path.of("extra.ae");
    Files.writeString(site.resolve(file), "# extra\n");
    var stdout = editing(set.stdout(), "extra.ae", "# extra\n");
    // The site watcher polls, so the acceptance has the tabs follow the disk itself.
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    solve(StaleSolveEvents.parse(stdout, 0));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "open the file",
        () ->
            ui(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));

    runWhenAvailable("proposal.accept");
    until(
        "reload the tab",
        () -> ui(() -> view.editorPanel().selectedEditor().area().getText().equals("\n# extra\n")));
    until("settle", this::settled);
    assertTrue(statusText().contains("Solve accepted."), statusText());

    // The watcher sees the accept's own write after the accept is said.
    SwingUtilities.invokeAndWait(() -> view.proposals().designFileChanged(System.nanoTime()));
    assertTrue(statusText().contains("Solve accepted."), statusText());

    Files.writeString(site.resolve(file), "# somebody else's\n");
    SwingUtilities.invokeAndWait(() -> view.proposals().designFileChanged(System.nanoTime()));
    assertFalse(statusText().contains("Solve accepted."), statusText());
  }

  // The watch service of some systems polls, so the notice of a save can come after a set opened.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "extra.ae"})
  void aLateNoticeOfStudiosOwnSaveLeavesTheSetToAccept(String name) throws Exception {
    var file = designInTab(name);
    saveTyped(file, "# saved\n");
    closeTab(file);
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    assertEquals(null, settledAcceptReason(), "the set opens to be accepted");

    notice(file);

    assertEquals(null, settledAcceptReason());
  }

  @Test
  void aLateNoticeOfAFileStudioWroteAndReportedLeavesTheSetToAccept() throws Exception {
    var file = site.resolve("extra.ae");
    Files.writeString(file, "# written\n");
    model.lsp().filesWritten(List.of(file));
    solve(StaleSolveEvents.parse(set.stdout(), 0));

    notice(file);

    assertEquals(null, settledAcceptReason());
  }

  @Test
  void aLateNoticeOfAFileAnotherProgramWroteAsksForANewSolve() throws Exception {
    var file = site.resolve("extra.ae");
    Files.writeString(file, "# before\n");
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    Files.writeString(file, "# somebody else's\n");

    notice(file);

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  // One notice stands for Studio's save and for what another program did to the file after it.
  @ParameterizedTest
  @ValueSource(strings = {"changed", "removed", "put back", "put back with its old time"})
  void anOutsideChangeInOneNoticeWithStudiosSaveAsksForANewSolve(String change) throws Exception {
    var file = designInTab("extra.ae");
    saveTyped(file, "# saved\n");
    closeTab(file);
    var saved = Files.readString(file);
    var time = Files.getLastModifiedTime(file);
    solve(StaleSolveEvents.parse(set.stdout(), 0));

    if (change.equals("removed")) Files.delete(file);
    else Files.writeString(file, "# somebody else's\n");
    if (change.startsWith("put back")) Files.writeString(file, saved);
    if (change.endsWith("old time")) Files.setLastModifiedTime(file, time);
    notice(file);

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  @Test
  void anOutsideChangeInOneNoticeWithAnotherFilesSaveAsksForANewSolve() throws Exception {
    var other = site.resolve("other.ae");
    Files.writeString(other, "# before\n");
    var file = designInTab("extra.ae");
    saveTyped(file, "# saved\n");
    closeTab(file);
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    Files.writeString(other, "# somebody else's\n");

    notice(other, file);

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  @Test
  void aLateNoticeOfAFileStudioWroteAfterTheSolveStartedAsksForANewSolve() throws Exception {
    var file = site.resolve("extra.ae");
    Files.writeString(file, "# before\n");
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    Files.writeString(file, "# written since\n");
    model.lsp().filesWritten(List.of(file));

    notice(file);

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  // A save in another program and then Solve is ordinary use, however late the notice comes.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "extra.ae"})
  void aSaveInAnotherProgramBeforeSolveHeardLateLeavesTheSetToAccept(String name) throws Exception {
    var file = site.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "# saved elsewhere\n");
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    assertEquals(null, settledAcceptReason(), "the set opens to be accepted");

    notice(file);
    assertEquals(null, settledAcceptReason());

    Files.writeString(file, "# saved elsewhere again\n");
    notice(file);
    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  // Each file keeps its stamp when its folder moves, so its date has to stay with its path.
  @ParameterizedTest
  @CsvSource({"data/kits/spare.aekit, data/aside/spare.aekit", "plots/east.ae, aside/east.ae"})
  void aFolderSwappedAfterTheSolveStartedAsksForANewSolve(String name, String aside)
      throws Exception {
    var file = site.resolve(name);
    var other = site.resolve(aside);
    for (var made : List.of(file, other)) {
      Files.createDirectories(made.getParent());
      Files.writeString(made, "# " + made.getParent().getFileName() + "\n");
    }
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    assertEquals(null, settledAcceptReason(), "the set opens to be accepted");

    var held = site.resolve("held");
    Files.move(file.getParent(), held);
    Files.move(other.getParent(), file.getParent());
    Files.move(held, other.getParent());
    notice(file);

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  // No set is open to mark while its solves run and their results are matched.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "extra.ae"})
  void anOutsideChangeHeardWhileTheSetIsSolvedAsksForANewSolve(String name) throws Throwable {
    var file = site.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "# before\n");

    solveDoing(() -> {
      Files.writeString(file, "# somebody else's\n");
      notice(file);
    });

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "extra.ae"})
  void aNoticeOfStudiosOwnSaveHeardWhileTheSetIsSolvedLeavesItToAccept(String name)
      throws Throwable {
    var file = designInTab(name);
    saveTyped(file, "# saved\n");
    closeTab(file);

    solveDoing(() -> notice(file));

    assertEquals(null, settledAcceptReason());
  }

  // Notices of two writes can come in the other order, and the later write is the one that counts.
  @Test
  void aSaveDuringTheRunHeardBeforeAnEarlierOneStillAsksForANewSolve() throws Throwable {
    var earlier = designInTab("extra.ae");
    saveTyped(earlier, "# saved\n");
    closeTab(earlier);
    var later = site.resolve("other.ae");

    solveDoing(() -> {
      try (var recording = model.lsp().savedDocumentWrites().beginWrite(later)) {
        Files.writeString(later, "# written since\n");
        recording.saved("# written since\n");
      }
      notice(later);
      notice(earlier);
    });

    assertEquals(ReviewTestHooks.SET_CHANGED, reason("proposal.accept"));
  }

  /// Solves, with `meanwhile` happening after the run started and before its set opens.
  private void solveDoing(Executable meanwhile) throws Throwable {
    var matching = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .setBindingsForTest(element -> {
              matching.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return new JobClient.Binding("design.ae", element, Set.of("solved"));
            }));
    runs.add(StaleSolveEvents.parse(set.stdout(), 0));
    startSolve();
    assertTrue(matching.await(20, java.util.concurrent.TimeUnit.SECONDS));
    try {
      meanwhile.execute();
    } finally {
      release.countDown();
    }
    until("finish the solve", () -> runs.isEmpty() && settled());
    assertTrue(ui(() -> view.proposals().isOpen()), statusText());
  }

  /// Makes `name` in the site and opens it in a tab.
  private Path designInTab(String name) throws Exception {
    var relative = Path.of(name);
    var file = site.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "# before\n");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(relative));
    until(
        "open " + name,
        () ->
            ui(() ->
                relative.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
    return file;
  }

  private void saveTyped(Path file, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().setText(text));
    runWhenAvailable("file.save");
    until("save " + file, () -> text.equals(Files.readString(file)) && settled());
    until("leave nothing unsaved", () -> ui(() -> !view.editorPanel().dirty()));
  }

  private void closeTab(Path file) throws Exception {
    var relative = site.relativize(file);
    runWhenAvailable("file.close-tab");
    until("close " + relative, () -> ui(() -> !relative.equals(view.editorPanel().currentFile())));
  }

  /// Sends the watcher a notice of `files` now, which is after the set opened.
  private void notice(Path... files) throws Exception {
    until("watch the site", () -> ui(() -> view.siteNoticeForTest(List.of(files))));
    SwingUtilities.invokeAndWait(() -> {});
  }

  // Plant: the step of a set takes the open file's saved text before the tab has read the write.
  @Test
  void aSetThatEditsADesignOpenInATabIsUndoneAndRedone() throws Exception {
    var file = Path.of("extra.ae");
    Files.writeString(site.resolve(file), "# extra\n");
    var before = files();
    var stdout = editing(set.stdout(), "extra.ae", "# extra\n");
    // The site watcher polls, so the acceptance has the tabs take the written text itself.
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    solve(StaleSolveEvents.parse(stdout, 0));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "open the file",
        () ->
            ui(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));

    runWhenAvailable("proposal.accept");
    until("show Solve accepted", () -> statusText().contains("Solve accepted."));
    until("settle", this::settled);
    var accepted = files();
    var written = "\n# extra\n";
    assertEquals(written, ui(() -> view.editorPanel().currentText()));

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until("say the solve is undone", () -> statusText().contains("Solve undone."));
    until("settle", this::settled);
    assertEquals(before, files());
    assertEquals("# extra\n", ui(() -> view.editorPanel().currentText()));

    until("offer redo", () -> ui(() -> view.editorPanel().designHistoryReason(true)) == null);
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(area, "edit.redo");
      }
    });
    until("redo the set", () -> settled() && files().equals(accepted));
    assertEquals(written, ui(() -> view.editorPanel().currentText()));
  }

  // Plant: the set counts as open before its rows are on screen.
  @Test
  void aSetThatFailsToShowCannotBeAccepted() throws Exception {
    var before = files();
    var pane = ui(() -> proposals(view.proposals()).pane().component());
    SwingUtilities.invokeAndWait(() -> FailingReview.in(pane));

    runs.add(StaleSolveEvents.parse(editingTheDesign(set.stdout()), 0));
    startSolve();
    until(
        "say the set couldn't be shown",
        () -> statusText().contains("so it can’t be accepted. No files changed."));
    until("settle", this::settled);

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertNotNull(reason("proposal.accept"));
    assertEquals(before, files());
  }

  // Plant: the headline and the reason each end with "No files changed."
  @Test
  void aRefusedSetSaysOnceThatNothingChanged() throws Exception {
    var latin = new byte[] {'#', ' ', (byte) 0xff, '\n'};
    Files.write(site.resolve("extra.ae"), latin);
    var digest = MessageDigest.getInstance("SHA-256").digest(latin);
    var stdout =
        editing(set.stdout(), "extra.ae", "")
            .replace(StaleSetSite.sha(""), "sha256:" + HexFormat.of().formatHex(digest));
    solve(StaleSolveEvents.parse(stdout, 0));

    runWhenAvailable("proposal.accept");
    until("refuse the set", () -> statusText().contains("Studio couldn’t accept these solves"));

    var said = statusText();
    assertEquals(said.indexOf("changed"), said.lastIndexOf("changed"), said);
  }

  /// The run's output with a design file edit added to the last job's offer.
  private String editingTheDesign(String stdout) {
    return editing(stdout, "design.ae", StaleSetSite.DESIGN);
  }

  /// The run's output with a line added at the start of `name`, which holds `text`, by the last
  /// job's offer.
  private String editing(String stdout, String name, String text) {
    var lines = new ArrayList<>(stdout.lines().toList());
    var finished = Json.object(Json.parse(lines.removeLast()));
    var last = Json.object(Json.array(finished.get("review")).getLast());
    var start = Map.of("line", 0L, "character", 0L);
    var design = new LinkedHashMap<String, Object>();
    design.put("kind", "designFile");
    design.put("uri", site.resolve(name).toUri().toString());
    // The command has no open document to give a version of.
    design.put("version", null);
    design.put("fingerprint", StaleSetSite.sha(text));
    design.put(
        "edits", List.of(Map.of("range", Map.of("start", start, "end", start), "newText", "\n")));
    Json.array(Json.object(last.get("edit")).get("documentChanges")).add(design);
    lines.add(Json.encode(finished));
    return String.join("\n", lines) + "\n";
  }

  private static StaleSolveEvents.Outcome recorded(String name, int exit) throws IOException {
    try (InputStream in =
        SolveSetWorkspaceTest.class.getResourceAsStream(
            "/contracts/solve-stale/" + name + ".jsonl")) {
      return StaleSolveEvents.parse(
          new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8), exit);
    }
  }

  private void solve(StaleSolveEvents.Outcome outcome) throws Exception {
    runs.add(outcome);
    startSolve();
    until("finish the solve", () -> runs.isEmpty() && settled());
  }

  /// Asks for the solve and answers the preview with Enter.
  private void startSolve() throws Exception {
    runWhenAvailable(SOLVE);
    SolvePreviewSteps.start(view);
  }

  private boolean settled() throws Exception {
    return ui(() -> !proposals(view.proposals()).busy() && !operations.pending());
  }

  /// Every file of the site but the job directories, by content.
  private Map<String, String> files() throws IOException {
    var state = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (var p : paths.filter(Files::isRegularFile).toList()) {
        var name = site.relativize(p).toString();
        if (!name.startsWith(".ae/")) state.put(name, Files.readString(p));
      }
    }
    return state;
  }

  @Test
  void reviewShowsEachWaitingJobAndItsInputOutsideTheProposals() throws Exception {
    var set = (StaleSolveEvents.ReviewSet) StaleSolveEvents.parse(this.set.stdout(), 0);
    solve(
        new StaleSolveEvents.ReviewSet(
            set.jobs(),
            List.of(
                new StaleSolveEvents.Deferred("tail", "trunk"),
                new StaleSolveEvents.Deferred("bank", "trunk"))));
    assertEquals(
        List.of("tail waits for trunk.", "bank waits for trunk."), paneLabels("reviewSetDeferred"));
    assertEquals(List.of("1. trunk", "2. bridge", "3. cut"), paneLabels("reviewSetElement"));
  }

  // Plant: accepting the proposals one at a time, each with its own checkpoint, leaves trunk and
  // bridge after one undo; dropping the chained store check refuses bridge.
  @Test
  void theSetOpensAsOneReviewAndIsAcceptedWhole() throws Exception {
    var before = files();
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(List.of("1. trunk", "2. bridge", "3. cut"), paneLabels("reviewSetElement"));
    assertEquals(List.of(), paneLabels("reviewSetDeferred"));
    assertEquals(before, files(), "a review writes nothing");
    assertTrue(statusText().contains("3 solves are ready for review."), statusText());

    SwingUtilities.invokeAndWait(() -> {
      var check = operations.begin();
      try {
        assertEquals(
            EditorPanel.SOLVE_ADMISSION_WAIT, view.unavailableReason(ProposalController.ACCEPT));
        view.run(ProposalController.ACCEPT);
        assertFalse(view.proposals().solveAcceptanceDeferred());
      } finally {
        check.workerExited();
        check.published();
      }
    });
    until("finish the design check", this::settled);
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(before, files(), "the set waits for a second press");

    runWhenAvailable("proposal.accept");
    until("show Solve accepted", () -> statusText().contains("Solve accepted."));
    until("settle", this::settled);
    assertFalse(ui(() -> view.proposals().isOpen()));
    for (var element : CHAIN)
      assertEquals("solved " + element, Files.readString(site.resolve(StaleSetSite.data(element))));
    assertEquals("ground after cut", Files.readString(site.resolve(StaleSetSite.GROUND)));

    // One undo restores every file the set saved.
    // The files are read once the undo says it is done, and not while it runs: a restore writes
    // each file beside its target and moves it, so a listing taken meanwhile can name a temporary
    // file that is gone when it is read.
    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until("say the solve is undone", () -> statusText().contains("Solve undone."));
    until("settle", this::settled);
    assertEquals(before, files(), "and no temporary file of the restore is left");
  }

  // Plant: a cancel that only stops the command lets a set whose results are being matched to
  // their elements open after Cancel said it was cancelling.
  @Test
  void cancelWhileResultsAreMatchedOpensNoSet() throws Exception {
    var before = files();
    var matching = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .setBindingsForTest(element -> {
              matching.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return new JobClient.Binding("design.ae", element, Set.of("solved"));
            }));
    runs.add(StaleSolveEvents.parse(set.stdout(), 0));
    startSolve();
    assertTrue(matching.await(20, java.util.concurrent.TimeUnit.SECONDS));
    assertNull(reason("solve.cancel"), "Cancel is offered while results are matched");
    SwingUtilities.invokeAndWait(() -> view.run("solve.cancel"));
    assertTrue(statusText().contains("Cancelling the solve."), statusText());
    release.countDown();
    until(
        "say the finished run was cancelled",
        () ->
            statusText()
                .contains(
                    "Solve cancelled. No files changed. The finished solves of trunk, bridge, cut"
                        + " stay in .ae/jobs."));
    until("settle", this::settled);
    assertFalse(ui(() -> view.proposals().isOpen()), "no set opens");
    assertEquals(List.of(), paneLabels("reviewSetElement"));
    assertEquals(before, files());
  }

  // Plant: closing the workspace while a run is in flight leaves the engine's command running,
  // and its set opens in a window that has gone.
  @Test
  void closingDuringARunCancelsItAndOpensNoSet() throws Exception {
    var running = new java.util.concurrent.CountDownLatch(1);
    var finish = new java.util.concurrent.CountDownLatch(1);
    var outcome = StaleSolveEvents.parse(set.stdout(), 0);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .staleSolveForTest(invocation -> {
              running.countDown();
              try {
                finish.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return outcome;
            }));
    startSolve();
    assertTrue(running.await(20, java.util.concurrent.TimeUnit.SECONDS));
    assertFalse(ui(() -> proposals(view.proposals()).staleSolveCancelledForTest()));
    try {
      SwingUtilities.invokeAndWait(() -> view.proposals().close());
      assertTrue(ui(() -> proposals(view.proposals()).staleSolveCancelledForTest()));
    } finally {
      finish.countDown();
    }
    assertFalse(ui(() -> view.proposals().isOpen()), "no set opens");
    assertEquals(List.of(), paneLabels("reviewSetElement"));
  }

  // Plant: the run's cancel reports "Cancelling the solve." even when the window closing is what
  // cancelled it, so a window that has gone is told about a solve nobody asked to stop. The run's
  // own answer never arrives once the window closed: the Review lane drops it.
  @Test
  void closingDuringARunSaysNothingOfTheCancel() throws Exception {
    var running = new java.util.concurrent.CountDownLatch(1);
    var finish = new java.util.concurrent.CountDownLatch(1);
    var outcome = StaleSolveEvents.parse(set.stdout(), 0);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .staleSolveForTest(invocation -> {
              running.countDown();
              try {
                finish.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return outcome;
            }));
    startSolve();
    assertTrue(running.await(20, java.util.concurrent.TimeUnit.SECONDS));
    var before = statusText();
    try {
      SwingUtilities.invokeAndWait(() -> view.proposals().close());
      assertTrue(ui(() -> proposals(view.proposals()).staleSolveCancelledForTest()));
      assertEquals(before, statusText(), "closing says nothing of the cancel it caused");
    } finally {
      finish.countDown();
    }
  }

  // Plant: calling the jobs of a run that finished before the cancel came unfinished.
  @Test
  void cancelRacingAFinishedRunSaysTheJobsFinished() throws Exception {
    var running = new java.util.concurrent.CountDownLatch(1);
    var finish = new java.util.concurrent.CountDownLatch(1);
    var outcome = StaleSolveEvents.parse(set.stdout(), 0);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .staleSolveForTest(invocation -> {
              running.countDown();
              try {
                finish.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              // The command wrote its whole review set before the stop landed.
              return outcome;
            }));
    startSolve();
    assertTrue(running.await(20, java.util.concurrent.TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> view.run("solve.cancel"));
    finish.countDown();
    until("settle", () -> statusText().contains("Solve cancelled.") && settled());
    assertTrue(
        statusText()
            .contains(
                "Solve cancelled. No files changed. The finished solves of trunk, bridge, cut stay"
                    + " in .ae/jobs."),
        statusText());
    assertFalse(statusText().contains("unfinished"), statusText());
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  // Plant: a Reject that keeps the review set open, or writes the first proposal, fails this.
  @Test
  void rejectDecidesTheWholeSetAndWritesNothing() throws Exception {
    var before = files();
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    runWhenAvailable("proposal.reject");
    until("close the review", () -> !ui(() -> view.proposals().isOpen()));
    assertEquals(before, files());
    assertTrue(statusText().contains("Solves rejected. No files changed."), statusText());
  }

  // Plant: opening an empty Review for an empty set leaves a review open and blocks the next run.
  @Test
  void nothingOutOfDateOpensNoReviewAndASecondRunChangesNothing() throws Exception {
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    runWhenAvailable("proposal.accept");
    until("show Solve accepted", () -> statusText().contains("Solve accepted."));
    until("settle", this::settled);
    var accepted = files();

    // As the Engine's chain case answers a second run once its set is accepted (again.txt).
    solve(recorded("nothing-pending", 0));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("Nothing is out of date. No files changed."), statusText());
    assertEquals(accepted, files());
    assertNull(reason(SOLVE), "another run can start");
  }

  // Plant: showing the run's findings without the cycle's element names drops "a, b" and "d".
  @Test
  void aCycleOpensNoReviewAndNamesTheLoop() throws Exception {
    var before = files();
    solve(recorded("cycle", 1));
    assertFalse(ui(() -> view.proposals().isOpen()));
    var said = statusText();
    assertTrue(said.contains("read each other’s results in a loop"), said);
    assertTrue(said.contains("a, b; d"), said);
    assertEquals(before, files());
  }

  // Plant: a Refused outcome that opens the jobs done before the stop as a Review fails isOpen.
  @Test
  void aStoppedOrFailedJobOffersNoPartOfTheRun() throws Exception {
    var before = files();
    solve(recorded("stopped", 1));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("bridge stopped, so no solve is offered."), statusText());
    solve(recorded("failed", 1));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("cut failed, so no solve is offered."), statusText());
    assertEquals(before, files());
  }

  // Plant: a headline without the stop's position leaves the builder to open Details for it.
  @Test
  void aStopAfterSolveStaleSaysWhereItStopped() throws Exception {
    solve(stoppedAtACell());
    assertFalse(ui(() -> view.proposals().isOpen()));
    var said = statusText();
    assertTrue(
        said.contains("bridge stopped, so no solve is offered. At 83, -42, 75."), () -> said);
  }

  // Plants: details that drop the cells lose the position, and a stop with no action to show it
  // leaves the view unmarked.
  @Test
  void inAWindowAStopAfterSolveStaleCanBeShownInTheView() throws Exception {
    solve(stoppedAtACell());
    openStopDetails();
    var details = ui(() -> dialogText());
    assertTrue(details.contains("(cells 83, -42, 75 to 83, -42, 75)"), () -> details);
    assertNull(drawnStop(), "nothing is marked before the click");

    showStopFromDetails();
  }

  // Plant: an outline that only the next run takes away marks a cell of a design that has moved on.
  @Test
  void inAWindowAnEditTakesTheOutlineOfARunsStopAway() throws Exception {
    openDesign(Path.of("design.ae"));
    solve(stoppedAtACell());
    openStopDetails();
    showStopFromDetails();

    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().insert("# moved\n", 0));

    until("take the outline away", () -> drawnStop() == null);
  }

  // Plant: an Escape that answers only for a walk or a survey leaves the outline up for good.
  @Test
  void inAWindowEscapeInTheViewTakesTheOutlineOfARunsStopAway() throws Exception {
    solve(stoppedAtACell());
    openStopDetails();
    showStopFromDetails();

    SwingUtilities.invokeAndWait(() -> {
      var pane = view.view3dPane();
      var key = pane.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke("ESCAPE"));
      var escape = pane.getActionMap().get(key);
      escape.actionPerformed(new ActionEvent(pane, ActionEvent.ACTION_PERFORMED, null));
      assertNull(pane.shownStopForTest());
      assertFalse(
          pane.getActionMap().get("studio.leaveWalk").isEnabled(),
          "Escape is left to others again");
    });
  }

  // Plant: a run's outline that clears the view's one stop takes the messages panel's with it.
  @Test
  void inAWindowAStopOfTheMessagesPanelReturnsWhenARunsOutlineGoes() throws Exception {
    openDesign(Path.of("design.ae"));
    solve(stoppedAtACell());
    var held = new Span(new Point(1, 2, 3), new Point(4, 5, 6));
    // The messages panel shows and clears its own stop through this call.
    SwingUtilities.invokeAndWait(() -> view.view3dPane().showStop(held, null));
    openStopDetails();
    showStopFromDetails();

    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().insert("# moved\n", 0));

    until("show the held stop again", () -> held.equals(drawnStop()));
  }

  private Span drawnStop() throws Exception {
    return ui(() -> view.view3dPane().shownStopForTest());
  }

  private void openStopDetails() throws Exception {
    SwingUtilities.invokeLater(
        () -> ((JButton) named(view.statusBar(), "statusRecovery")).doClick());
    until("open Details", () -> ui(() -> dialogButton("Show in view") != null));
  }

  private void showStopFromDetails() throws Exception {
    SwingUtilities.invokeLater(() -> dialogButton("Show in view").doClick());
    var cell = new Point(83, -42, 75);
    until("mark the cell", () -> new Span(cell, cell).equals(drawnStop()));
  }

  private static JButton dialogButton(String text) {
    for (var window : Window.getWindows())
      if (window.isShowing())
        for (var button : buttons(window)) if (text.equals(button.getText())) return button;
    return null;
  }

  private static List<JButton> buttons(Container root) {
    var found = new ArrayList<JButton>();
    for (var child : root.getComponents()) {
      if (child instanceof JButton button) found.add(button);
      if (child instanceof Container container) found.addAll(buttons(container));
    }
    return found;
  }

  private static String dialogText() {
    var text = new StringBuilder();
    for (var window : Window.getWindows()) if (window.isShowing()) collect(window, text);
    return text.toString();
  }

  private static StaleSolveEvents.Outcome stoppedAtACell() throws IOException {
    try (InputStream in =
        SolveSetWorkspaceTest.class.getResourceAsStream("/contracts/solve-stale/stopped.jsonl")) {
      var stop =
          "\"stops\":[{\"box\":{\"max\":[83,-42,75],\"min\":[83,-42,75]},\"reason\":\"This block"
              + " changed since the Saved solution was accepted.\"}]";
      var stdout =
          new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8)
              .replace("\"stops\":[]", stop);
      return StaleSolveEvents.parse(stdout, 1);
    }
  }

  // Plants: a set that ignores design edits stays acceptable, and Accept writes proposals solved
  // from a design that no longer exists; a notice shown for every kind of block repeats the
  // banner and asks for a close that would not help.
  @Test
  void aDesignEditMakesTheSetOutOfDate() throws Exception {
    var before = files();
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    // The design check that follows the solve ends on its own thread.
    until("offer the acceptance", () -> reason("proposal.accept") == null);
    var file = Path.of("design.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "open the design",
        () ->
            ui(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
    SwingUtilities.invokeAndWait(() -> {
      var text = view.editorPanel().selectedEditor().area();
      text.insert("# moved\n", 0);
    });
    until(
        "say the set is out of date",
        () -> ReviewTestHooks.SET_CHANGED.equals(reason("proposal.accept")));
    // Review says so at once, with Solve to make a new set in its place.
    var banner = bannerText();
    assertTrue(banner.contains(ReviewTestHooks.SET_CHANGED), banner);
    // The banner says it once. design.ae is open too, but closing it would not make this set
    // acceptable, so the notice that asks for that stays hidden.
    assertFalse(
        ui(() ->
            named(proposals(view.proposals()).pane().component(), "reviewSetAcceptBlocked")
                .isVisible()),
        "only the banner speaks for an out of date set");
    // Reject still closes it, and nothing was written.
    runWhenAvailable("proposal.reject");
    until("close the review", () -> !ui(() -> view.proposals().isOpen()));
    var after = files();
    after.remove("design.ae");
    before.remove("design.ae");
    assertEquals(before, after);
  }

  // Plant: a set that wants every solved design closed blocks a file with nothing to lose, and a
  // tab that keeps the text it had would save it over what the set wrote.
  @Test
  void anOpenDesignFileThatMatchesItsFileIsAcceptedAndShowsTheNewText() throws Exception {
    var file = Path.of("design.ae");
    var saved = Files.readString(site.resolve(file));
    // The site watcher polls, so the acceptance has the tabs take the written text itself.
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    solve(StaleSolveEvents.parse(editing(set.stdout(), "design.ae", saved), 0));
    openDesign(file);
    until("offer the acceptance", () -> reason("proposal.accept") == null);
    assertEquals("", blockedText());

    runWhenAvailable("proposal.accept");
    until("show Solve accepted", () -> statusText().contains("Solve accepted."));
    until("settle", this::settled);
    assertEquals("\n" + saved, Files.readString(site.resolve(file)));
    assertEquals("\n" + saved, ui(() -> view.editorPanel().currentText()));
  }

  // Plant: a check that asks only whether the file is open, or nothing at all, lets the set write
  // under text the file doesn't hold. The unsaved work is painted cells still on their way to the
  // text, which changes no text and so leaves the set in date.
  @Test
  void anUnsavedChangeBlocksAcceptUntilItIsGone() throws Exception {
    var file = Path.of("design.ae");
    var before = files();
    openDesign(file);
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    until("offer the acceptance", () -> reason("proposal.accept") == null);
    var coming = new AtomicBoolean(true);
    SwingUtilities.invokeAndWait(() -> {
      EditorTestHooks.comingEdits(view.editorPanel(), coming::get);
      // Cells on their way report nothing until they reach the text, so ask Review to look again.
      view.proposals().fileOperationsChanged();
    });
    var why =
        "Save or discard the change in design.ae to accept. These solves were made from the saved"
            + " file.";
    assertEquals(why, reason("proposal.accept"));
    until("say why in Review", () -> why.equals(blockedText()));

    coming.set(false);
    SwingUtilities.invokeAndWait(() -> view.proposals().fileOperationsChanged());
    until("clear the reason", () -> blockedText().isEmpty());
    runWhenAvailable("proposal.accept");
    until("show Solve accepted", () -> statusText().contains("Solve accepted."));
    until("settle", this::settled);
    assertEquals(before.get("design.ae"), files().get("design.ae"));
  }

  // Plant: Accept answering with what it knew when the pane was last drawn takes the set anyway.
  @Test
  void textTypedBetweenTheOfferAndTheClickRefusesAccept() throws Exception {
    var file = Path.of("design.ae");
    var before = files();
    solve(StaleSolveEvents.parse(set.stdout(), 0));
    openDesign(file);
    until("offer the acceptance", () -> reason("proposal.accept") == null);
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().selectedEditor().area().insert("# typed\n", 0);
      view.run("proposal.accept");
    });
    until("settle", this::settled);
    until(
        "say the set is out of date",
        () -> ReviewTestHooks.SET_CHANGED.equals(reason("proposal.accept")));
    assertEquals(before, files());
    assertTrue(ui(() -> view.editorPanel().currentText()).startsWith("# typed\n"));
  }

  private void openDesign(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "open the design",
        () ->
            ui(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
  }

  private String blockedText() throws Exception {
    return ui(() -> {
      var shown = named(proposals(view.proposals()).pane().component(), "reviewSetAcceptBlocked");
      return shown == null || !shown.isVisible()
          ? ""
          : ((javax.swing.text.JTextComponent) shown).getText();
    });
  }

  // ---- helpers ----

  private interface Condition {
    boolean holds() throws Exception;
  }

  private void until(String stage, Condition condition) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!condition.holds()) {
      SwingUtilities.invokeAndWait(() -> {});
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "Timed out waiting to "
                + stage
                + ". Status: "
                + statusText()
                + ". Solve: "
                + reason(SOLVE)
                + ". Accept: "
                + reason("proposal.accept"));
      Thread.sleep(5);
    }
  }

  private <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  /// Why Accept is off once no design check runs: one that is still running turns it off for a
  /// moment, which is not what these tests ask about.
  private String settledAcceptReason() throws Exception {
    var settled = new AtomicReference<String>();
    // Keeps the reading that ended the wait: another check can start before a second one.
    until(
        "finish the design check",
        () -> {
          settled.set(reason(ProposalController.ACCEPT));
          return !EditorPanel.SOLVE_ADMISSION_WAIT.equals(settled.get());
        });
    return settled.get();
  }

  private String reason(String id) throws Exception {
    return ui(() -> view.unavailableReason(id));
  }

  private void runWhenAvailable(String id) throws Exception {
    until(
        "run " + id,
        () ->
            ui(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }));
  }

  private String statusText() throws Exception {
    return ui(() -> {
      var text = new StringBuilder();
      collect(view.statusBar(), text);
      return text.toString();
    });
  }

  private static void collect(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof javax.swing.text.JTextComponent area && !area.getText().isEmpty())
      text.append(area.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }

  private String bannerText() throws Exception {
    return ui(() -> {
      var text = new StringBuilder();
      var banner = named(proposals(view.proposals()).pane().component(), "reviewSolveOutOfDate");
      if (banner != null && banner.isVisible()) collect(banner, text);
      return text.toString();
    });
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private List<String> paneLabels(String name) throws Exception {
    return paneLabels(name, null);
  }

  private List<String> paneLabels(String name, String only) throws Exception {
    return ui(() -> {
      var found = new ArrayList<String>();
      find(proposals(view.proposals()).pane().component(), name, found);
      return only == null ? found : found.stream().filter(only::equals).distinct().toList();
    });
  }

  private static void find(Component root, String name, List<String> found) {
    if (name.equals(root.getName()) && root instanceof JLabel label) found.add(label.getText());
    if (name.equals(root.getName()) && root instanceof javax.swing.text.JTextComponent text)
      found.add(text.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) find(child, name, found);
  }
}
