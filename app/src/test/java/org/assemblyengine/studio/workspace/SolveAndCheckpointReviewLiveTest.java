package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.EarthworksSite.selector;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SiteWatchTestSupport;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ToolLayer;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises solve and checkpoint review against Engine and Earthworks. Only the current Review
/// result governs Solve availability, and checkpoint changes preserve existing elements on undo.
class SolveAndCheckpointReviewLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final String CANCEL_SOLVE = "solve.cancel";
  private static final String RUNNING_JOB = "Solving bay.grade…";
  private static final String CANCEL_TOOL_JOB = "tools.cancel-job";
  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServerSession engine;
  private SessionOperations operations;
  private Path site;

  private interface Condition {
    boolean ready() throws Exception;
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(20);
    }
  }

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void undoingKeptCheckpointChangesDoesNotRemoveAnExistingElement() throws Exception {
    open(Theme.DARK);
    awaitQuiet();
    runWhenAvailable(ProposalController.SAVE_CHECKPOINT);
    await(
        () -> edt(() -> !proposals(view.proposals()).busy()),
        () -> "Checkpoint did not save: " + state());
    var original = moveGradeAndSave();
    runWhenAvailable(ProposalController.REVIEW);
    await(
        this::reviewShowsGradeChangedWithUnknownCells,
        () -> "The first review did not show the pending solve: " + state());
    runWhenAvailable(ProposalController.ACCEPT);
    await(
        () -> edt(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()),
        () -> "Keep did not finish: " + state());

    undoKeptChanges(original);
    await(() -> engine.designCurrent(), () -> "The restored design was not checked: " + state());
    await(
        this::reviewShowsGradeChangedWithUnknownCells,
        () -> "Reopened Review did not show grade as changed: " + state());
    assertRestoredGrade();
  }

  private String moveGradeAndSave() throws Exception {
    var original = Files.readString(site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN));
    var moved =
        original
            .replace("min = [4, -64, 4]", "min = [5, -64, 4]")
            .replace("max = [10, -56, 10]", "max = [11, -56, 10]");
    assertNotEquals(original, moved);
    SwingUtilities.invokeAndWait(() -> {
      var editor = ExtensionUiFixture.currentEditor(view.editorPanel());
      editor.replaceRange(moved, 0, editor.getDocument().getLength());
      view.editorPanel().saveDesignFiles(saved -> {});
    });
    await(
        () ->
            moved.equals(Files.readString(site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN)))
                && edt(() -> !view.editorPanel().hasUnsavedDesignFiles()),
        () -> "The edit was not saved: " + state());
    await(
        () ->
            engine.designCurrent()
                && engine.diagnostics().stream()
                    .anyMatch(
                        d -> "bay.grade".equals(d.namedPart()) && SolveStanding.of(d).needed()),
        () -> "The edit was not checked: " + engine.diagnostics());
    return original;
  }

  private boolean reviewShowsGradeChangedWithUnknownCells() throws Exception {
    return edt(() -> {
      var review = proposals(view.proposals()).pane().review();
      return review != null
          && review.design().isPresent()
          && review.design().orElseThrow().elements().stream()
              .anyMatch(element ->
                  element.name().equals("bay.grade")
                      && element.kind() == DesignChanges.Kind.CHANGED
                      && element.cells().isEmpty());
    });
  }

  private void undoKeptChanges(String original) throws Exception {
    await(
        () -> edt(() -> view.editorPanel().designHistoryReason(false) == null),
        () -> "Undo is unavailable: " + state());
    SwingUtilities.invokeAndWait(() -> {
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(view.editorPanel().selectedEditor().area(), "edit.undo");
      }
    });
    await(
        () ->
            edt(() ->
                view.proposals().isOpen() && original.equals(view.editorPanel().currentText())),
        () -> "Undo did not restore the design and reopen Review: " + state());
  }

  private void assertRestoredGrade() throws Exception {
    edt(() -> {
      var review = proposals(view.proposals()).pane().review();
      var grade =
          review.design().orElseThrow().elements().stream()
              .filter(e -> e.name().equals("bay.grade"))
              .findFirst()
              .orElseThrow();
      assertEquals(0, grade.cellsRemoved());
      assertTrue(review.designNote().contains("Keep changes, then solve bay.grade"));
      return null;
    });
    // The changes by address come from their own request to the engine, answered after Review
    // shows the design, so they are awaited, not read once the design is there.
    await(
        () ->
            edt(() ->
                proposals(view.proposals()).addressChangesForTest().stream()
                    .anyMatch(change -> change.sentence().contains("Area 1 moved 1 block east"))),
        () -> "Address changes: " + edt(() -> proposals(view.proposals()).addressChangesForTest()));
  }

  @Test
  void checkpointReviewDoesNotCallAnUnsolvedGradeRemoved() throws Exception {
    open(Theme.DARK);
    // A pad at the ground's own level would leave no solved cells for the checkpoint to hold.
    solveIntoReview("min = [6, -64, 6]", "min = [7, -64, 6]");
    runWhenAvailable(ProposalController.ACCEPT);
    await(
        () -> edt(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()),
        () -> "Solve was not accepted: " + state());
    saveCheckpointWithAddresses();
    var grade = site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN);
    var before = Files.readString(grade);
    var after =
        before
            .replace("min = [4, -64, 4]", "min = [5, -64, 4]")
            .replace("max = [10, -56, 10]", "max = [11, -56, 10]");
    assertNotEquals(before, after);
    Files.writeString(grade, after);
    await(
        () -> edt(() -> view.editorPanel().currentText().equals(after)),
        () -> "The edit did not reach the editor: " + state());
    await(
        () ->
            engine.diagnostics().stream()
                .anyMatch(d -> "bay.grade".equals(d.namedPart()) && SolveStanding.of(d).needed()),
        () -> "The engine did not report the pending solve: " + engine.diagnostics());
    awaitQuiet();
    runWhenAvailable(ProposalController.REVIEW);
    await(
        () ->
            edt(() -> {
              var review = proposals(view.proposals()).pane().review();
              return review != null
                  && review.design().isPresent()
                  && review.design().get().elements().stream()
                      .anyMatch(e -> e.name().equals("bay.grade"));
            }),
        () -> "The checkpoint comparison did not show grade: " + state());
    await(
        () ->
            edt(() ->
                proposals(view.proposals()).addressChangesForTest().stream()
                    .anyMatch(change -> change.sentence().contains("Area 1 moved 1 block east"))),
        () -> "The area move was not listed: " + state());
    edt(() -> {
      var review = proposals(view.proposals()).pane().review();
      assertTrue(
          review.before().orElseThrow().runs().stream()
              .anyMatch(run -> run.elements().contains("bay.grade")),
          "the checkpoint contains solved grade cells");
      assertTrue(
          review.after().orElseThrow().runs().stream()
              .noneMatch(run -> run.elements().contains("bay.grade")),
          "the edit has no solved grade cells");
      var gradeChange =
          review.design().orElseThrow().elements().stream()
              .filter(e -> e.name().equals("bay.grade"))
              .findFirst()
              .orElseThrow();
      assertEquals(org.assemblyengine.studio.review.DesignChanges.Kind.CHANGED, gradeChange.kind());
      assertTrue(gradeChange.cells().isEmpty());
      assertEquals(0, gradeChange.cellsRemoved());
      assertTrue(review.designNote().contains("Keep changes, then solve bay.grade"));
      assertTrue(
          proposals(view.proposals()).addressChangesForTest().stream()
              .anyMatch(change -> change.sentence().contains("Area 1 moved 1 block east")),
          () -> "Address changes: " + proposals(view.proposals()).addressChangesForTest());
      return null;
    });
    edt(this::revealGradeSourceInCheckpointComparison);
  }

  private void saveCheckpointWithAddresses() throws Exception {
    awaitQuiet();
    await(engine::designCurrent, () -> "The accepted design did not bind: " + state());
    var id = edt(() -> proposals(view.proposals()).proposal().nextNumber());
    runWhenAvailable(ProposalController.SAVE_CHECKPOINT);
    await(
        () ->
            edt(() ->
                !proposals(view.proposals()).busy()
                    && proposals(view.proposals()).addressesCapturedForTest(id)),
        () -> "The checkpoint's original addresses did not arrive: " + state());
  }

  private Void revealGradeSourceInCheckpointComparison() {
    var pane = proposals(view.proposals()).pane();
    pane.showChangesTab();
    pane.changeTree().select("bay.grade");
    assertGradeSourceComparison(pane);
    assertTrue(view.editorPanel().closeCurrent(), "Close pauses the comparison.");
    var address =
        pane.addresses().changes().stream()
            .filter(change -> change.sentence().contains("Area 1 moved 1 block east"))
            .findFirst()
            .orElseThrow();
    var row = pane.addresses().row(address);
    try (var focus = new DesignEditUndoTest.Focus()) {
      focus.pressReturn(row);
    }
    assertGradeSourceComparison(pane);
    return null;
  }

  private void assertGradeSourceComparison(ReviewTestHooks.Pane pane) {
    assertEquals(0, pane.tabs().getSelectedIndex());
    assertEquals("bay/grade.ae", pane.checkpointFile().path());
    var shown = (DiffView) ExtensionUiFixture.named(view.editorPanel(), "reviewDiff");
    assertNotNull(shown, () -> "The editor shows no comparison. On screen: " + shownText(view));
    assertEquals(1, shown.currentChange());
  }

  /// The design file edited after the solve, which Review reports at once, then Reject.
  @Test
  void rejectingAnInvalidatedSolveLetsSolveRunAgain() throws Exception {
    open(Theme.DARK);
    solveIntoReview();
    invalidate();

    runWhenAvailable(ReviewTestHooks.REJECT);
    await(() -> edt(() -> !view.proposals().isOpen()), () -> "Reject left Review open: " + state());
    assertSolveRunsAgain();
  }

  /// Solve pressed while the engine checks a file the disk reported, with nothing unsaved, as when
  /// the watcher reported a change late. The run widget says the solve waits for the design check
  /// and offers Cancel solve, as Review does for Accept; once the check settles, the solve starts
  /// by itself and Review opens.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aSolveHeldByADesignCheckSaysSoAndStartsByItself(Theme theme) throws Exception {
    open(theme);
    var hold = holdChecksAfterReject();
    pressSolveDuringTheCheck();
    await(
        () -> edt(() -> solveButton().getText().equals("Cancel solve")),
        () -> "Solve did not say it waits: " + state());
    edt(() -> {
      var wait = (JLabel) ExtensionUiFixture.named(view, "workspaceSolveWait");
      assertTrue(wait.isVisible());
      assertEquals(EditorPanel.SOLVE_ADMISSION_WAIT, wait.getText());
      assertTrue(solveButton().isEnabled());
      assertNull(view.unavailableReason(CANCEL_SOLVE));
      assertFalse(view.proposals().isOpen());
      assertFalse(shows(view, RUNNING_JOB), "nothing runs yet: the run widget alone says it waits");
      // Drawing waits too, and says for what; Cancel solve, not Cancel tool job, owns it.
      assertEquals(ToolLayer.SOLVE_WAITS, view.unavailableReason("tools.draw"));
      assertEquals(
          ToolLayer.SOLVE_WAITS, view.toolsForTest().layer().unavailableReason("handles.next"));
      assertEquals(
          "The solve hasn’t started. Cancel solve stops it while it waits.",
          view.unavailableReason(CANCEL_TOOL_JOB));
      return null;
    });
    ReviewScreenshotTest.shoot("solve-waits-for-check", theme, view, WINDOW);
    hold.run();
    // Once the solve really starts the strip shows, drawing says a job runs, and Cancel tool job
    // is available, until the result opens in Review.
    boolean runningSaysSo = false;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy())) {
      if (System.nanoTime() >= deadline) fail("The held solve did not start by itself: " + state());
      runningSaysSo |=
          edt(() ->
              shows(view, RUNNING_JOB)
                  && RUNNING_JOB.equals(view.unavailableReason("tools.draw"))
                  && view.unavailableReason(CANCEL_TOOL_JOB) == null);
      Thread.sleep(2);
    }
    assertTrue(runningSaysSo, "the running solve shows the strip and offers Cancel tool job");
    assertNotNull(edt(() -> view.unavailableReason(CANCEL_SOLVE)));
    assertFalse(edt(() -> ExtensionUiFixture.named(view, "workspaceSolveWait").isVisible()));
  }

  /// Escape in the run widget cancels the held solve before it reaches the engine.
  @Test
  void escapeInTheRunWidgetCancelsTheHeldSolve() throws Exception {
    open(Theme.DARK);
    var hold = holdChecksAfterReject();
    pressSolveDuringTheCheck();
    await(
        () -> edt(() -> view.unavailableReason(CANCEL_SOLVE) == null),
        () -> "Solve did not wait: " + state());
    edt(() -> {
      var solve = solveButton();
      var widget = (JComponent) solve.getParent();
      var key = KeyStroke.getKeyStroke("ESCAPE");
      var binding = widget.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
      assertEquals(CANCEL_SOLVE, binding);
      var pressed =
          new KeyEvent(
              solve, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
      assertTrue(
          SwingUtilities.notifyAction(widget.getActionMap().get(binding), key, pressed, solve, 0));
      assertNotNull(view.unavailableReason(CANCEL_SOLVE), "nothing waits any more");
      assertNotEquals("Cancel solve", solve.getText());
      assertNull(
          widget.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key),
          "Escape is free again");
      return null;
    });
    var line = edt(this::statusText);
    assertTrue(line.contains("Solve cancelled."), line);
    assertFalse(line.contains("Job cancelled"), line);
    hold.run();
    awaitQuiet();
    await(
        () -> edt(() -> view.unavailableReason(SOLVE) == null),
        () -> "Solve did not become available after cancelling the held solve: " + state());
    assertCancelledSolveDoesNotStart();
    assertFalse(edt(() -> view.proposals().isOpen()), "the cancelled solve never started");
    assertSolveRunsAgain();
  }

  private void assertCancelledSolveDoesNotStart() throws Exception {
    // The settled check can queue a resume. Watch for the job itself as well as its result.
    var started = new CountDownLatch(1);
    var watch =
        edt(() -> {
          var timer =
              new Timer(
                  10,
                  event -> {
                    if (shows(view, RUNNING_JOB) || view.proposals().isOpen()) started.countDown();
                  });
          timer.setInitialDelay(0);
          timer.start();
          return timer;
        });
    try {
      assertFalse(started.await(1, TimeUnit.SECONDS), "the cancelled solve started");
    } finally {
      SwingUtilities.invokeAndWait(watch::stop);
    }
  }

  /// Solves and rejects, then holds every design check from the next disk report on: each check
  /// that settles is followed at once by another, as a design that keeps changing on disk does.
  /// Running the returned release lets the last one settle.
  private Runnable holdChecksAfterReject() throws Exception {
    solveIntoReview();
    runWhenAvailable(ReviewTestHooks.REJECT);
    await(() -> edt(() -> !view.proposals().isOpen()), () -> "Reject left Review open: " + state());
    awaitQuiet();
    await(
        () -> edt(() -> view.unavailableReason(SOLVE) == null),
        () -> "Solve stayed unavailable after Reject: " + state());
    assertFalse(edt(() -> view.editorPanel().hasUnsavedDesignFiles()));
    var holding = new java.util.concurrent.atomic.AtomicBoolean(true);
    // Listeners hear a settled check before the held solve's resume reaches the event thread.
    var stop =
        engine.onChange(() -> {
          if (holding.get() && !engine.checkingDesign()) reportGrade();
        });
    reportGrade();
    return () -> {
      holding.set(false);
      stop.run();
    };
  }

  private void reportGrade() {
    engine.watchedFileChanged(
        EarthworksWorkspaceFixture.WORLD_DESIGN, LanguageServer.FileEvent.CHANGED);
  }

  // Plant: a survey starts beside a solve that waits for the check, which then runs into it.
  @Test
  void aSurveyGivesUpTheSolveThatWaitsForTheCheck() throws Exception {
    open(Theme.DARK);
    var hold = holdChecksAfterReject();
    // With nothing selected Studio solves the last element again, which it holds for the check.
    edt(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      source.setCaretPosition(source.getDocument().getLength());
      return null;
    });
    await(
        () ->
            edt(() -> {
              if (!engine.checkingDesign() || view.unavailableReason("solve.last-element") != null)
                return false;
              view.run("solve.last-element");
              return view.unavailableReason(CANCEL_SOLVE) == null;
            }),
        () ->
            "The last solve was never held for a design check: "
                + edt(() -> view.unavailableReason("solve.last-element"))
                + ", "
                + state());
    edt(() -> {
      view.extensionSession()
          .loadedModules()
          .getFirst()
          .context()
          .jobs()
          .startSurvey(
              new Jobs.SurveyRequest(
                  "copy_style", Jobs.SurveyArea.DRAWN_BOX, Map.of(), "surveyed.ae"));
      assertNotNull(view.unavailableReason(CANCEL_SOLVE), "the survey gave the solve up");
      return null;
    });
    hold.run();
  }

  /// The module rereads the design after the report, so Solve comes back while the check runs.
  private void pressSolveDuringTheCheck() throws Exception {
    await(
        () ->
            edt(() -> {
              if (!engine.checkingDesign() || view.unavailableReason(SOLVE) != null) return false;
              view.run(SOLVE);
              return true;
            }),
        () -> "Solve was never available during a design check: " + state());
    SolvePreviewSteps.start(view);
  }

  private javax.swing.AbstractButton solveButton() {
    return (javax.swing.AbstractButton) ExtensionUiFixture.named(view, "workspaceSolve");
  }

  /// A disk event can reach the Engine watcher before the editor publishes that its save finished.
  @Test
  void studiosOwnSaveStartsNoSecondCheckButAnOutsideChangeStillArrives() throws Exception {
    open(Theme.DARK);
    var grade = site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN);
    var watched = SiteWatchTestSupport.nextObservation(engine, grade);
    await(engine::designCurrent, () -> "The original source was not checked: " + state());
    long priorCompile =
        engine.completedDesignCheck().map(LanguageServer.DesignCheck::compile).orElse(-1L);
    var deliver = new CompletableFuture<Runnable>();
    long edited =
        edt(() -> {
          EditorTestHooks.saveDelivery(view.editorPanel(), deliver::complete);
          long previous = engine.designCheckRevision();
          ExtensionUiFixture.currentEditor(view.editorPanel()).insert("# Saved\n", 0);
          long requested = engine.designCheckRevision();
          assertTrue(requested > previous, "The edit must request a check");
          return requested;
        });
    SwingUtilities.invokeAndWait(() -> view.editorPanel().saveDesignFiles(saved -> {}));

    Runnable publish = deliver.get(15, TimeUnit.SECONDS);
    try {
      assertFalse(watched.get(15, TimeUnit.SECONDS), "The watcher forwarded Studio's own save");
      await(
          () ->
              engine.designCurrent()
                  && engine
                      .completedDesignCheck()
                      .filter(check -> check.compile() > priorCompile)
                      .isPresent(),
          () -> "The edited source was not checked before save publication: " + state());
      assertEquals(edited, engine.designCheckRevision(), "The watcher rechecked Studio's own save");
    } finally {
      SwingUtilities.invokeAndWait(publish);
    }
    assertEquals(edited + 1, engine.designCheckRevision(), "The save must request a check");
    assertFalse(edt(() -> view.editorPanel().hasUnsavedDesignFiles()));
    String saved = Files.readString(grade);
    assertTrue(saved.startsWith("# Saved\n"));
    await(engine::designCurrent, () -> "The save check did not settle: " + state());
    assertEquals(edited + 1, engine.designCheckRevision(), "The results started another check");

    changeGradeOutsideStudio(grade, saved + "# Outside\n");
    changeGradeOutsideStudio(grade, saved);
  }

  private void changeGradeOutsideStudio(Path grade, String text) throws Exception {
    var forwarded = SiteWatchTestSupport.nextForwardedChange(engine, grade);
    Files.writeString(grade, text);
    await(
        () -> edt(() -> view.editorPanel().currentText().equals(text)),
        () -> "The outside change did not reach the editor: " + state());
    forwarded.get(15, TimeUnit.SECONDS);
  }

  /// Solve again replaces the outdated result still in Review. Reject clears the replacement and
  /// leaves Solve ready for the next run.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void solvingAgainReplacesTheOutOfDateResult(Theme theme) throws Exception {
    open(theme);
    solveIntoReview();
    invalidate();
    assertEquals(
        ReviewTestHooks.DESIGN_CHANGED,
        edt(() -> view.unavailableReason(ProposalController.ACCEPT)));

    runWhenAvailable(SOLVE);
    SolvePreviewSteps.start(view);
    await(
        () ->
            edt(() ->
                view.proposals().isOpen()
                    && !proposals(view.proposals()).busy()
                    && view.unavailableReason(ProposalController.ACCEPT) == null),
        () -> "The new result did not replace the out-of-date one: " + state());
    assertNull(
        edt(() ->
            ReviewTestHooks.waiting(view.proposals().previews(), engine.connectionGeneration())));
    assertTrue(
        edt(() -> statusText().contains("Solve bay.grade replaced the out-of-date solve.")),
        state());
    // Solve also waits while the editor reads the design file the new result selects, so its
    // reason is awaited rather than read once Accept is ready.
    await(
        () ->
            edt(() -> "Review the proposed solution first.".equals(view.unavailableReason(SOLVE))),
        () -> "Solve did not wait for Review: " + edt(() -> view.unavailableReason(SOLVE)));
    ReviewScreenshotTest.shoot("solve-replaced", theme, view, WINDOW);

    runWhenAvailable(ReviewTestHooks.REJECT);
    await(() -> edt(() -> !view.proposals().isOpen()), () -> "Reject left Review open: " + state());
    assertSolveRunsAgain();
  }

  /// During engine startup the snapshot chip and Site tree retain the last known selection and
  /// elements. The preview attributes the wait to startup because the design is unchanged.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anEngineThatIsStartingKeepsTheSnapshotAndTheElements(Theme theme) throws Exception {
    open(theme);
    awaitQuiet();
    String chip =
        edt(() ->
            ((javax.swing.AbstractButton) ExtensionUiFixture.named(view, "workspaceSnapshot"))
                .getText());
    assertTrue(chip.startsWith("World snapshot · "), chip);
    // An engine that never answers stays in its start, as a slow one does for its first minute.
    var stall = Files.createFile(temporary.resolve("stall"));
    var wrapper =
        stallingEngine(Path.of(engine.connection().orElseThrow().command().getFirst()), stall);
    new SiteScope(site, engine.world().orElseThrow()).connect(engine, Engine.of(wrapper));
    await(
        () -> engine.state() == LanguageServer.State.RELOADING,
        () -> "The new engine did not start: " + engine.state());
    SwingTestSignals.awaitState(
        () ->
            solveButton().getToolTipText() != null
                && solveButton().getToolTipText().contains("The engine is starting."),
        "the Solve widget to reflect the starting engine",
        60);
    assertEquals(
        chip,
        edt(() ->
            ((javax.swing.AbstractButton) ExtensionUiFixture.named(view, "workspaceSnapshot"))
                .getText()));
    var rows = edt(this::treeRows);
    assertTrue(rows.contains("bay.grade") && rows.contains("bay.berm"), rows.toString());
    assertFalse(edt(this::labels).contains("Element not found"), "the element is not missing");
    for (var text : edt(this::labels))
      assertFalse(
          text.contains("before your last change"), "the engine switch is no edit: " + text);
    ReviewScreenshotTest.shoot("engine-starting-with-snapshot", theme, view, WINDOW);
  }

  private List<String> treeRows() {
    var tree = WorkspaceTestSupport.component(view, javax.swing.JTree.class);
    var rows = new java.util.ArrayList<String>();
    var nodes =
        ((javax.swing.tree.DefaultMutableTreeNode) tree.getModel().getRoot()).preorderEnumeration();
    while (nodes.hasMoreElements()) {
      var node = (javax.swing.tree.DefaultMutableTreeNode) nodes.nextElement();
      rows.add(
          String.valueOf(SiteTreeTest.item(new javax.swing.tree.TreePath(node.getPath())).text()));
    }
    return rows;
  }

  private List<String> labels() {
    var found = new java.util.ArrayList<String>();
    collectLabels(view, found);
    return found;
  }

  private static void collectLabels(Component root, List<String> into) {
    if (root instanceof JLabel label && label.isVisible() && label.getText() != null)
      into.add(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectLabels(child, into);
  }

  /// Typing and undoing it leaves the same text with a newer version, which the solve no longer
  /// matches, so Review says at once that the result can no longer be accepted.
  private void invalidate() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int end = source.getDocument().getLength();
      source.insert("#", end);
      source.replaceRange("", end, end + 1);
    });
    awaitQuiet();
    await(
        () ->
            edt(() ->
                ReviewTestHooks.DESIGN_CHANGED.equals(
                    view.unavailableReason(ProposalController.ACCEPT))),
        () -> "Review did not say the solve is out of date: " + state());
    assertTrue(edt(() -> view.proposals().isOpen()), state());
  }

  /// A press that waits for the design check, then Reject before the check finishes.
  @Test
  void rejectingAWaitingAcceptLetsSolveRunAgainAndAcceptsNothing() throws Exception {
    open(Theme.DARK);
    var solved = site.resolve("bay/data/solved/grade.solved");
    byte[] before = Files.readAllBytes(solved);
    solveIntoReview();

    SwingUtilities.invokeAndWait(() -> {
      var token = operations.begin();
      try {
        assertEquals(
            EditorPanel.SOLVE_ADMISSION_WAIT, view.unavailableReason(ProposalController.ACCEPT));
        view.run(ProposalController.ACCEPT);
        assertNull(view.unavailableReason(ReviewTestHooks.CANCEL_ACCEPT), "accept waits");
        assertNull(view.unavailableReason(ReviewTestHooks.REJECT));
        view.run(ReviewTestHooks.REJECT);
      } finally {
        token.workerExited();
        token.published();
      }
    });
    await(() -> edt(() -> !view.proposals().isOpen()), () -> "Reject left Review open: " + state());
    assertNotNull(edt(() -> view.unavailableReason(ReviewTestHooks.CANCEL_ACCEPT)));
    assertSolveRunsAgain();
    assertArrayEquals(before, Files.readAllBytes(solved), "the waiting accept never ran");
  }

  /// When the editor has unsaved changes, Review uses a separate engine to read the agent's saved
  /// files. If that engine stalls, Refresh review retries the read so Review can list the changes
  /// once an engine responds.
  @Test
  void refreshReviewRetriesAFailedReadOfTheAgentsSavedFiles() throws Exception {
    var stall = temporary.resolve("stall");
    open(Theme.DARK, stall);
    awaitQuiet();
    await(
        () -> edt(() -> proposals(view.proposals()).agentTurnUnavailableReason() == null),
        () ->
            "An agent turn could not start: "
                + edt(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    var turn = edt(() -> view.proposals().prepareAgentTurn()).get(60, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> ExtensionUiFixture.currentEditor(view.editorPanel()).insert("# Mine\n", 0));
    var grade = site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN);
    String saved = Files.readString(grade);
    assertTrue(saved.contains("level = -60"));
    Files.writeString(grade, saved.replace("level = -60", "level = -62"));
    Files.createFile(stall);
    edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(60, TimeUnit.SECONDS);
    String failed =
        "Studio couldn’t read addresses in the agent’s saved files. Refresh review retries the read.";
    await(
        () -> edt(() -> texts().contains(failed)),
        () -> "The stalled read was not reported: " + reviewState());
    assertTrue(edt(() -> proposals(view.proposals()).addressChangesForTest().isEmpty()));

    Files.delete(stall);
    runWhenAvailable(ReviewTestHooks.REFRESH);
    await(
        () -> edt(() -> !proposals(view.proposals()).addressChangesForTest().isEmpty()),
        () -> "Refresh review did not read the saved files again: " + reviewState());
    assertFalse(edt(() -> texts().contains(failed)));
    assertEquals("# Mine\n" + saved, edt(() -> view.editorPanel().currentText()));
  }

  private String reviewState() throws Exception {
    return edt(() ->
        "agent review shown="
            + proposals(view.proposals()).pane().showingAgent()
            + ", addresses="
            + proposals(view.proposals()).addressChangesForTest()
            + ", texts="
            + texts());
  }

  /// The texts Review shows, through visible components only.
  private List<String> texts() {
    var found = new java.util.ArrayList<String>();
    collectTexts(proposals(view.proposals()).pane().component(), found);
    return found;
  }

  private static void collectTexts(Component root, List<String> into) {
    if (!root.isVisible()) return;
    if (root instanceof javax.swing.text.JTextComponent text) into.add(text.getText());
    if (root instanceof JLabel label && label.getText() != null) into.add(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectTexts(child, into);
  }

  /// Whether a visible text under `root` says `text`.
  private static boolean shows(Component root, String text) {
    var found = new java.util.ArrayList<String>();
    collectTexts(root, found);
    return found.stream().anyMatch(shown -> shown.contains(text));
  }

  private void assertSolveRunsAgain() throws Exception {
    await(
        () -> edt(() -> view.unavailableReason(SOLVE) == null),
        () -> "Solve stayed unavailable after Reject: " + state());
    runWhenAvailable(SOLVE);
    SolvePreviewSteps.start(view);
    await(
        () -> edt(() -> view.proposals().isOpen()),
        () -> "Solving again did not open Review: " + state());
  }

  private void open(Theme theme) throws Exception {
    open(theme, null);
  }

  /// @param stall while this file exists, every engine started after the window opens never
  ///   answers, as a stalled engine does
  private void open(Theme theme, Path stall) throws Exception {
    var fixture = EarthworksSite.copyAsBuiltTo(temporary.resolve("site"));
    site = fixture.site();
    var model = EarthworksWorkspaceFixture.world(fixture);
    engine = (LanguageServerSession) model.lsp();
    var executable = stall == null ? fixture.engine() : stallingEngine(fixture.engine(), stall);
    var preferences =
        EarthworksSite.preferences(
            temporary.resolve("state"), site, fixture.studioModuleDigest(), executable);
    operations = new SessionOperations();
    view =
        edt(() -> {
          StudioTheme.install(theme);
          var runs = new MutationRuns();
          return WorkspaceView.of(model)
              .changeTheme(t -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .operations(operations)
              .build();
        });
    loadGrade();
  }

  private Path stallingEngine(Path executable, Path marker) throws Exception {
    var wrapper = Files.createDirectories(temporary.resolve("engine")).resolve("ae");
    Files.writeString(
        wrapper,
        "#!/bin/sh\nif [ \"$1\" = serve ] && [ -e '"
            + marker
            + "' ]; then exec /bin/sleep 120; fi\nexec '"
            + executable
            + "' \"$@\"\n");
    assertTrue(wrapper.toFile().setExecutable(true));
    return wrapper;
  }

  private void loadGrade() throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.WORLD_DESIGN, 1, 1));
    await(
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED,
        () -> "The engine did not start: " + engine.state());
    engine
        .setContext(
            LanguageContext.Change.select(selector(site.resolve(".ae-world/snapshots"))),
            LanguageContext.Change.select(selector(site.resolve(".ae-world/registry"))))
        .get(60, TimeUnit.SECONDS);
    await(
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
        () -> "The engine did not publish grade: " + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("bay.grade");
      view.setSize(WINDOW);
    });
  }

  /// Changes the design so the solve has something to propose, solves and waits for Review.
  private void solveIntoReview() throws Exception {
    solveIntoReview("level = -60", "level = -61");
  }

  /// Makes one edit first, because solving a design that is already solved opens no Review.
  private void solveIntoReview(String before, String after) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf(before);
      assertTrue(at >= 0);
      source.replaceRange(after, at, at + before.length());
      view.reveal("bay.grade");
    });
    await(
        () -> engine.diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
        () -> "The engine did not report the edit: " + engine.diagnostics());
    runWhenAvailable(SOLVE);
    SolvePreviewSteps.start(view);
    await(
        () -> edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()),
        () -> "The Review did not open: " + state());
    awaitQuiet();
  }

  private void awaitQuiet() throws Exception {
    await(
        () ->
            !engine.checkingDesign()
                && edt(() -> !operations.pending() && !view.editorPanel().isBusy()),
        () -> "The design check did not finish: " + state());
  }

  private void runWhenAvailable(String id) throws Exception {
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }),
        () -> id + " stayed unavailable: " + state());
  }

  private String state() throws Exception {
    return edt(() ->
        "review open="
            + view.proposals().isOpen()
            + ", busy="
            + proposals(view.proposals()).busy()
            + ", Solve: "
            + view.unavailableReason(SOLVE)
            + ", Accept: "
            + view.unavailableReason(ProposalController.ACCEPT)
            + ", Reject: "
            + view.unavailableReason(ReviewTestHooks.REJECT)
            + ", status: "
            + statusText()
            + ", on screen: "
            + shownText(view));
  }

  /// Everything the window says, since a solve that ends early gives its reason in a notice.
  private static List<String> shownText(Component at) {
    if (!at.isVisible()) return List.of();
    var said = new java.util.ArrayList<String>();
    if (at instanceof JLabel label && label.getText() != null && !label.getText().isBlank())
      said.add(label.getText());
    if (at instanceof javax.swing.text.JTextComponent area && !area.getText().isBlank())
      said.add(area.getText());
    if (at instanceof Container container)
      for (var child : container.getComponents()) said.addAll(shownText(child));
    return said;
  }

  private String statusText() {
    var text = new StringBuilder();
    collect(view.statusBar(), text);
    return text.toString();
  }

  private static void collect(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }
}
