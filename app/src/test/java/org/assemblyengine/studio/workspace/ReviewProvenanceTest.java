package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.ReviewEngineReplies;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReviewProvenanceTest {
  private Path design = Path.of("grade.ae");
  private Path auxiliary = Path.of("landform.ae");
  private Path platform = Path.of("platform.ae");
  private static final String AUXILIARY_SAVED = "# A separate design file.\n";
  private static final String UNCOUNTED = "Cell counts are not known yet";
  private static final String CHECKED = "Checked as proposed. No findings in the changed files.";
  // What Review says when it published while the engine was checking, and so read no cells.
  private static final List<String> WAITING_FOR_ENGINE =
      List.of("The engine is still checking the design.", "Checking the proposed files…");

  @TempDir Path temporary;
  private EarthworksWorkspaceFixture fixture;
  private WorkspaceView view;
  private LanguageServerSession engine;
  private ReviewEngineReplies replies;

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
    else if (engine != null) engine.close();
  }

  @ParameterizedTest(name = "Refresh supersedes the held reply: {0}")
  @ValueSource(booleans = {false, true})
  void countsWaitForTheSameCompileAsThePublishedCheck(boolean superseded) throws Exception {
    var replies = openProposalForManualRefresh();
    var compileA = changeOverlay(cells("extra", 2, "air"));
    try (var earlier = replies.hold(compileA)) {
      refresh();
      awaitHeldRead(earlier, compileA);

      // The stored block list has no oak leaves, which stops a plan. Stone up here floats, and not
      // every engine holds that against a plan.
      var compileB = changeOverlay(cells("extra", 4, "oak_leaves"));
      assertTrue(engine.diagnostics().stream().anyMatch(f -> "extra".equals(f.namedPart())));
      try (var current = replies.hold(compileB)) {
        // A refresh requested while A is held retires A before its worker can publish.
        if (superseded) refresh();
        earlier.deliver();
        if (!superseded) {
          awaitEarlierCells();
          refresh();
        }

        awaitHeldRead(current, compileB);
        if (superseded) {
          assertEquals(0, onEdt(() -> cellsInReview("extra")), "the retired read cannot publish");
        }
        current.deliver();
        awaitReview(
            () -> cellsInReview("extra") == 4 && afterNote().isEmpty() && counts().isEmpty(),
            "the counted cells from the current check");
      }
    }
  }

  /// Waits for Review's read of `compile` to reach the engine. See [#awaitReview] for why it may
  /// ask Review again.
  private void awaitHeldRead(ReviewEngineReplies.Held held, String compile) throws Exception {
    awaitReview(held.answered()::isDone, "Review's read of compile " + compile);
  }

  /// Waits up to twenty seconds for `reached`, asking Review again while it says the engine is
  /// checking and the engine has since finished.
  ///
  /// The engine can begin a check of its own after this test saw it current, as when the site
  /// watcher reports a file the agent turn wrote. A refresh that lands in that check publishes
  /// "still checking" without asking for cells, and Studio refreshes again when the engine tells it
  /// the check is over. This test mutes those notices to order the held reads, so it gives that
  /// refresh itself.
  private void awaitReview(BooleanSupplier reached, String expected) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (!onEdt(reached::getAsBoolean)) {
      if (System.nanoTime() >= deadline)
        fail("Timed out waiting for " + expected + ". " + reviewState());
      if (WAITING_FOR_ENGINE.contains(onEdt(this::afterNote)) && engine.designCurrent()) refresh();
      Thread.sleep(50);
    }
  }

  /// What Review asked the engine for and shows, and what the engine says, for a failure message.
  private String reviewState() throws Exception {
    return "Cells reads asked for "
        + (replies == null ? List.of() : replies.asked())
        + "; engine designCurrent="
        + engine.designCurrent()
        + " checking="
        + engine.checkingDesign()
        + " chosenInputs="
        + engine.checkedWithChosenInputs()
        + " stop="
        + engine.checkStop()
        + " snapshot="
        + engine.elementsSnapshot()
        + "; Review shows "
        + onEdt(() -> cellsInReview("platform"))
        + " platform cells, says: "
        + onEdt(this::afterNote)
        + " / "
        + onEdt(this::counts);
  }

  private void awaitEarlierCells() throws Exception {
    awaitState(() -> cellsInReview("extra") == 2, "the cells from the earlier check");
    assertEquals("These cells are from an earlier design check.", onEdt(this::afterNote));
    assertEquals(UNCOUNTED, onEdt(this::counts));
    assertEquals(ReviewTestHooks.elsewhereText(1), onEdt(this::elsewhere));
  }

  @Test
  void aFailedSourceCheckKeepsCachedCellsWithoutCounts() throws Exception {
    var replies = openProposalForManualRefresh();
    var compile = changeOverlay(cells("extra", 2, "air"));
    refresh();
    awaitState(() -> cellsInReview("extra") == 2 && counts().isEmpty(), "the counted cells");

    engine.changeDocument(auxiliary, "cells extra {");
    EngineWaits.await(
        engine,
        () ->
            !engine.checkingDesign()
                && engine.completedDesignCheck().filter(check -> !check.bound()).isPresent()
                && engine.diagnostics().stream()
                    .anyMatch(f -> f.file().equals(auxiliary.toString())),
        "the failed source check");
    assertEquals(compile, engine.elementsSnapshot().orElseThrow(), "the retained binding");

    try (var freshRead = replies.hold(compile)) {
      refresh();
      awaitState(
          () ->
              freshRead.answered().isDone()
                  || (cellsInReview("extra") == 2 && UNCOUNTED.equals(counts())),
          "the cached cells with counts withheld");
      assertFalse(freshRead.answered().isDone(), "Review used the cached cells");
      assertFalse(onEdt(this::afterNote).isBlank(), "the cached cells need a caution");
    }
  }

  @Test
  void anUnchangedFileWithUnsavedEditsCannotSupplyTheSavedFileVerdict() throws Exception {
    makeSite();
    var saved = Files.readString(fixture.site().resolve(design));
    int declaration = saved.indexOf("landform berm");
    assertTrue(declaration > 0);
    open(null);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(auxiliary));
    awaitState(
        () -> auxiliary.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy(),
        "the unchanged design file to open");
    propose(design, saved.substring(0, declaration) + cells("platform", 2, "air"));

    awaitState(() -> hasVisibleFindings() && check().contains("finding"), "the saved-file finding");
    assertTrue(engine.diagnostics().stream().anyMatch(f -> f.message().contains("berm")));
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append(saved.substring(declaration)));
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && engine.diagnostics().isEmpty(),
        "the live check to use the declaration from the open file");
    refresh();
    awaitState(
        () -> cellsInReview("platform") == 2 && (CHECKED.equals(check()) || findingsAreStale()),
        "the Review publication of the check with the open file");

    assertEquals(AUXILIARY_SAVED, Files.readString(fixture.site().resolve(auxiliary)));
    assertEquals(
        List.of(design.toString()),
        onEdt(() ->
            proposals(view.proposals()).review().files().stream()
                .map(file -> file.path())
                .toList()));
    assertFalse(CHECKED.equals(onEdt(this::check)), "Review must withhold the saved-file verdict");
    assertTrue(onEdt(this::findingsAreStale));
    assertEquals(onEdt(this::check), onEdt(this::afterNote));
    assertEquals(UNCOUNTED, onEdt(this::counts));

    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    awaitState(() -> CHECKED.equals(check()) && counts().isEmpty(), "the saved proposal's verdict");
    assertFalse(onEdt(this::hasVisibleFindings));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void reviewWithholdsLiveEvidenceUntilTheBufferMatchesTheSavedDiff(boolean extension)
      throws Exception {
    makeSiteWithCheckpointCells();
    var original = Files.readString(fixture.site().resolve(design));
    open(null);
    openFile(design);
    var moved = moveArea(original);
    var saved = moved + cells("platform", 2, "stone");
    openSavedReview(extension, original, saved);
    awaitCheckpointEvidence();
    var findings = onEdt(this::checkpointFindingCount);
    var addresses = onEdt(() -> proposals(view.proposals()).pane().addresses().changes());

    editWhileTheReviewWorkerWaits(moved + cells("platform", 4, "air"), saved);
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && !platformFinding(),
        "the live check to clear the finding in the open tab");
    assertCheckpointEvidenceWithheld(saved);
    if (!extension) captureWithheldFindings();

    replaceOpenDesign(saved);
    EngineWaits.await(engine, () -> engine.designCurrent() && platformFinding(), "the saved text");
    awaitCheckpointEvidence();
    assertEquals(findings, onEdt(this::checkpointFindingCount));
    assertEquals(addresses, onEdt(() -> proposals(view.proposals()).pane().addresses().changes()));
  }

  @Test
  void undoKeepShowsTheDecidedCellsWithoutFindingsFromTheRestoredFile() throws Exception {
    makeSiteWithCheckpointCells();
    var original = Files.readString(fixture.site().resolve(design)) + cells("original", 2, "stone");
    write(design, original);
    open(null);
    openFile(design);
    saveCheckpoint();
    var saved = movedAreaWithFinding(original);
    saveAndOpenCheckpoint(saved);
    awaitCheckpointEvidence();
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.ACCEPT));
    awaitState(
        () -> !view.proposals().isOpen() && !proposals(view.proposals()).busy(), "Keep to finish");

    SwingUtilities.invokeAndWait(() -> view.run(ReviewTestHooks.UNDO_ACCEPT));
    EngineWaits.await(
        engine,
        () ->
            engine.designCurrent()
                && !platformFinding()
                && engine.diagnostics().stream()
                    .anyMatch(f -> elementName("original").equals(f.namedPart())),
        "the findings of the restored file");
    refresh();
    awaitState(
        () -> proposals(view.proposals()).proposal().reopened() && cellsInReview("platform") == 2,
        "the reopened comparison of the decided cells");
    assertEquals(original, Files.readString(fixture.site().resolve(design)));
    assertEquals(
        saved, onEdt(() -> proposals(view.proposals()).review().files().getFirst().after()));
    assertEquals(0, onEdt(this::checkpointFindingCount), "the restored file has a different check");
  }

  @Test
  void aFailedCheckOfTheSavedFileReportsFindingsWithoutTheRetainedCells() throws Exception {
    makeSiteWithCheckpointCells();
    var replies = new ReviewEngineReplies();
    open(replies);
    openFile(design);
    EngineWaits.await(engine, engine::designCurrent, "the open checkpoint files to bind");
    saveCheckpoint();
    var valid = movedAreaWithFinding(Files.readString(fixture.site().resolve(design)));
    replaceOpenDesign(valid);
    saveOpenDesign();
    EngineWaits.await(
        engine, () -> engine.designCurrent() && platformFinding(), "the valid saved edit");
    SwingUtilities.invokeAndWait(replies::manualRefresh);
    var binding = engine.elementsSnapshot().orElseThrow();

    try (var cells = replies.hold(binding)) {
      SwingUtilities.invokeAndWait(() -> view.run(ProposalController.REVIEW));
      cells.answered().get(20, TimeUnit.SECONDS);

      var invalid = valid + "\ncells unfinished {";
      replaceOpenDesign(invalid);
      saveOpenDesign();
      EngineWaits.await(
          engine,
          () ->
              !engine.checkingDesign()
                  && engine.completedDesignCheck().filter(check -> !check.bound()).isPresent()
                  && !platformFinding(),
          "the failed check of the saved edit");
      assertEquals(binding, engine.elementsSnapshot().orElseThrow(), "the retained binding");
      cells.deliver();
      awaitState(
          () -> proposals(view.proposals()).review() != null && checkpointFindingCount() > 0,
          "the syntax findings for the saved file");
      var review = onEdt(() -> proposals(view.proposals()).review());
      assertEquals(invalid, review.files().getFirst().after());
      assertTrue(review.before().isPresent(), () -> review.beforeUnread().toString());
      assertTrue(review.after().isEmpty());
      assertTrue(review.design().isEmpty());
      assertFalse(onEdt(() -> afterView().isEnabled()));
      assertTrue(onEdt(() -> proposals(view.proposals()).pane().addresses().changes().isEmpty()));
    }
  }

  @Test
  void unchangedSavedFilesRegainCellsAndAddressesAfterChangingSelectedInputs() throws Exception {
    makeSiteWithCheckpointCells();
    open(null);
    openFile(design);
    var replies = new AddressReplies(engine);
    SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).addressesForTest(replies));
    saveCheckpoint();
    var saved = openReviewBeforeAddressesAreReady(replies);

    try (var originalInput = onEdt(replies::hold)) {
      SwingUtilities.invokeAndWait(() -> {
        replies.checking = false;
        view.proposals().languageChanged();
      });
      originalInput.answered().get(20, TimeUnit.SECONDS);
      engine.setContext(Change.CLEAR, Change.KEEP).get(20, TimeUnit.SECONDS);
      awaitState(
          () ->
              proposals(view.proposals()).pane().review().after().isEmpty()
                  && !afterView().isEnabled(),
          "the comparison without a world snapshot");
      assertEquals(
          saved, onEdt(() -> proposals(view.proposals()).review().files().getFirst().after()));

      try (var selectedAgain = onEdt(replies::hold)) {
        fixture.selectWorldInputs(engine);
        awaitSavedFindingsAndCells();
        selectedAgain.answered().get(20, TimeUnit.SECONDS);
        originalInput.deliver();
        assertTrue(onEdt(() -> proposals(view.proposals()).pane().addresses().changes().isEmpty()));
      }
    }
    awaitMovedArea();
    assertEquals(saved, Files.readString(fixture.site().resolve(design)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void keepStartsAnAddressReadThatBecameAvailableAfterReviewWasShown(boolean availableAtPress)
      throws Exception {
    makeSiteWithCheckpointCells();
    open(null);
    openFile(design);
    var replies = new AddressReplies(engine);
    SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).addressesForTest(replies));
    saveCheckpoint();

    openReviewBeforeAddressesAreReady(replies);

    try (var answer = onEdt(replies::hold)) {
      SwingUtilities.invokeAndWait(() -> {
        replies.checking = !availableAtPress;
        view.run(ProposalController.ACCEPT);
        replies.checking = false;
      });
      undoKeepBeforeTheAddressReply(answer);
    }
  }

  @Test
  void checkpointKeepsItsBoundAddressesWhenTheReplyArrivesAfterEditing() throws Exception {
    makeSiteWithCheckpointCells();
    open(null);
    openFile(design);
    var replies = new AddressReplies(engine);
    SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).addressesForTest(replies));
    try (var before = onEdt(replies::hold)) {
      SwingUtilities.invokeAndWait(() -> view.run(ProposalController.SAVE_CHECKPOINT));
      awaitState(() -> !proposals(view.proposals()).busy(), "the checkpoint to save");
      before.answered().get(20, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> replies.held = null);

      var original = Files.readString(fixture.site().resolve(design));
      replaceOpenDesign(movedAreaWithFinding(original));
      before.deliver();
      saveAndOpenCheckpointFromEditor();
      awaitSavedFindingsAndCells();
      awaitMovedArea();
    }
  }

  @Test
  void keepUsesTheNewCheckWhenReviewStillShowsTheEarlierCheck() throws Exception {
    makeSiteWithCheckpointCells();
    open(null);
    openFile(design);
    var replies = new AddressReplies(engine);
    SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).addressesForTest(replies));
    saveCheckpoint();
    var saved = openReviewBeforeAddressesAreReady(replies);

    try (var answer = onEdt(replies::hold)) {
      var release = new CompletableFuture<Void>();
      try {
        SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).holdWorkerForTest(release));
        replaceOpenDesign(saved + cells("extra", 3, "stone"));
        EngineWaits.await(
            engine,
            () ->
                engine.designCurrent()
                    && engine.elements().stream()
                        .anyMatch(e -> e.name().equals(elementName("extra"))),
            "the engine to check the edit");
        replaceOpenDesign(saved);
        EngineWaits.await(
            engine,
            () ->
                engine.designCurrent()
                    && engine.elements().stream()
                        .noneMatch(e -> e.name().equals(elementName("extra"))),
            "the engine to check the restored text");
        awaitState(
            () -> findingsAreStale() && !view.editorPanel().currentDirty(),
            "the restored text to have a new check while Review waits");
        SwingUtilities.invokeAndWait(() -> {
          replies.checking = false;
          view.run(ProposalController.ACCEPT);
        });
      } finally {
        release.complete(null);
      }
      undoKeepBeforeTheAddressReply(answer);
    }
  }

  private String openReviewBeforeAddressesAreReady(AddressReplies replies) throws Exception {
    var original = Files.readString(fixture.site().resolve(design));
    SwingUtilities.invokeAndWait(() -> replies.checking = true);
    var saved = movedAreaWithFinding(original);
    saveAndOpenCheckpoint(saved);
    awaitSavedFindingsAndCells();
    assertTrue(onEdt(() -> proposals(view.proposals()).addressChangesForTest().isEmpty()));
    return saved;
  }

  private static String movedAreaWithFinding(String original) {
    return moveArea(original).replace("max = [10, -56, 10]", "max = [11, -56, 10]")
        + cells("platform", 2, "stone");
  }

  private void undoKeepBeforeTheAddressReply(AddressReplies.Held answer) throws Exception {
    awaitState(
        () -> !view.proposals().isOpen() && !proposals(view.proposals()).busy(), "Keep to finish");
    answer.answered().get(20, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> view.run(ReviewTestHooks.UNDO_ACCEPT));
    awaitState(() -> proposals(view.proposals()).proposal().reopened(), "Undo to reopen Review");
    assertTrue(onEdt(() -> proposals(view.proposals()).addressChangesForTest().isEmpty()));
    answer.deliver();
    awaitMovedArea();
  }

  private void awaitMovedArea() throws Exception {
    awaitState(
        () ->
            proposals(view.proposals()).addressChangesForTest().stream()
                .anyMatch(change -> change.sentence().contains("Area 1 moved 1 block east")),
        "the Area 1 address change",
        20);
  }

  // A notice is dated by the write it tells of, so two notices of one earlier write have the same
  // time, with a change heard between them.
  @Test
  void aChangeHeardBetweenTwoNoticesOfAnEarlierWriteWithholdsTheAddresses() throws Exception {
    makeSiteWithCheckpointCells();
    open(null);
    openFile(design);
    var replies = new AddressReplies(engine);
    long number = onEdt(() -> proposals(view.proposals()).proposal().nextNumber());
    long earlier = System.nanoTime();
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals()).addressesForTest(replies);
      replies.checking = true;
      view.proposals().designFileChanged(earlier);
      view.run(ProposalController.SAVE_CHECKPOINT);
    });
    awaitState(() -> !proposals(view.proposals()).busy(), "saving while the original files bind");

    SwingUtilities.invokeAndWait(() -> {
      view.proposals().designFileChanged(System.nanoTime());
      view.proposals().designFileChanged(earlier);
      replies.checking = false;
      view.proposals().languageChanged();
      // A capture still wanted would now ask the engine and end later.
      assertTrue(proposals(view.proposals()).addressesCapturedForTest(number));
    });
  }

  @Test
  void anUnsavedDependencyRetiresAnAddressAnswerEvenAfterItsTextIsRestored() throws Exception {
    makeSiteWithCheckpointCells();
    open(null);
    openFile(auxiliary);
    openFile(design);
    var replies = new AddressReplies(engine);
    long number = onEdt(() -> proposals(view.proposals()).proposal().nextNumber());
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals()).addressesForTest(replies);
      replies.checking = true;
      view.run(ProposalController.SAVE_CHECKPOINT);
    });
    awaitState(() -> !proposals(view.proposals()).busy(), "saving while the original files bind");
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(
          proposals(view.proposals()).addressesCapturedForTest(number),
          "The original design has not finished binding");
      replies.checking = false;
      view.proposals().languageChanged();
    });
    awaitState(
        () -> proposals(view.proposals()).addressesCapturedForTest(number),
        "the original addresses");
    var saved =
        moveArea(Files.readString(fixture.site().resolve(design))) + cells("platform", 2, "stone");

    try (var earlier = onEdt(replies::hold)) {
      saveAndOpenCheckpoint(saved);
      awaitSavedFindingsAndCells();
      earlier.answered().get(20, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> assertTrue(view.editorPanel().selectPath(auxiliary)));
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().selectedEditor().area().append(cells("extra", 4, "air")));
      EngineWaits.await(
          engine,
          () ->
              engine.designCurrent()
                  && engine.elements().stream()
                      .anyMatch(e -> e.name().equals(elementName("extra"))),
          "the live check of the dependency");
      assertEquals(AUXILIARY_SAVED, Files.readString(fixture.site().resolve(auxiliary)));
      assertCheckpointEvidenceWithheld(saved);

      try (var restored = onEdt(replies::hold)) {
        undoSourceTyping();
        awaitSavedFindingsAndCells();
        restored.answered().get(20, TimeUnit.SECONDS);
        earlier.deliver();
        assertTrue(onEdt(() -> proposals(view.proposals()).pane().addresses().changes().isEmpty()));
      }
    }
    awaitCheckpointEvidence();
  }

  private void openFile(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    awaitState(
        () -> file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy(),
        "the editor to open " + file);
  }

  private static String moveArea(String text) {
    return text.replace("min = [4, -64, 4]", "min = [5, -64, 4]");
  }

  private void editWhileTheReviewWorkerWaits(String unsaved, String saved) throws Exception {
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var pane = proposals(view.proposals()).pane();
        pane.selectElementQuietly(elementName("platform"));
        assertNull(view.unavailableReason(ReviewTestHooks.REVEAL_CHANGE));
        pane.chooseView("AFTER");
        pane.findingList().setSelectedIndex(0);
        var openFinding = (AbstractButton) named(pane.component(), "reviewOpenFinding");
        assertNotNull(openFinding);
        proposals(view.proposals()).holdWorkerForTest(release);

        var editor = view.editorPanel().selectedEditor().area();
        editor.setText(unsaved);
        editor.setCaretPosition(0);
        openFinding.doClick(0);
        assertEquals(0, editor.getCaretPosition());
      });
      assertCheckpointEvidenceWithheld(saved);
    } finally {
      release.complete(null);
    }
  }

  private void captureWithheldFindings() throws Exception {
    var pane = proposals(view.proposals()).pane();
    SwingUtilities.invokeAndWait(() -> pane.tabs().setSelectedIndex(2));
    ReviewScreenshotTest.shootEveryTheme(
        "review-unsaved-findings", pane.component(), new Dimension(460, 640));
  }

  private void openSavedReview(boolean extension, String original, String saved) throws Exception {
    if (extension) {
      openExtensionReview(original, saved);
    } else {
      saveCheckpoint();
      saveAndOpenCheckpoint(saved);
    }
    EngineWaits.await(
        engine, () -> engine.designCurrent() && platformFinding(), "the saved finding");
    refresh();
  }

  private void openExtensionReview(String original, String saved) throws Exception {
    onEdt(view::extensionSession).ready().get(20, TimeUnit.SECONDS);
    var change =
        new ProposedEdits.Replace(EarthworksWorkspaceFixture.DESIGN.toString(), original, saved);
    var proposal = new ProposedEdits.Proposal("Move grading area", List.of(change));
    SwingUtilities.invokeAndWait(() -> {
      var module = view.extensionSession().loadedModules().getFirst();
      module.context().proposedEdits().review(proposal);
    });
    awaitState(
        () ->
            !proposals(view.proposals()).busy()
                && proposals(view.proposals()).proposal().namedSource().isPresent(),
        "the extension review to open",
        20);
    assertEquals(saved, Files.readString(fixture.site().resolve(design)));
  }

  private void saveCheckpoint() throws Exception {
    var number = onEdt(() -> proposals(view.proposals()).proposal().nextNumber());
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.SAVE_CHECKPOINT));
    awaitState(
        () ->
            !proposals(view.proposals()).busy()
                && proposals(view.proposals()).addressesCapturedForTest(number),
        "the checkpoint to save its addresses");
  }

  private void saveAndOpenCheckpoint(String saved) throws Exception {
    replaceOpenDesign(saved);
    saveAndOpenCheckpointFromEditor();
  }

  private void saveAndOpenCheckpointFromEditor() throws Exception {
    saveOpenDesign();
    EngineWaits.await(
        engine, () -> engine.designCurrent() && platformFinding(), "the saved design to bind");
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.REVIEW));
  }

  private void saveOpenDesign() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    awaitState(() -> !view.editorPanel().currentDirty(), "the changed design to save");
  }

  private void replaceOpenDesign(String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().setText(text));
  }

  private void undoSourceTyping() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(area, "edit.undo");
      }
    });
  }

  private boolean platformFinding() {
    return engine.diagnostics().stream()
        .anyMatch(f -> elementName("platform").equals(f.namedPart()));
  }

  private int checkpointFindingCount() {
    return proposals(view.proposals()).pane().findingList().getModel().getSize();
  }

  private AbstractButton afterView() {
    return (AbstractButton) named(view, "reviewViewAfter");
  }

  private boolean checkpointReviewIsQualified() {
    return proposals(view.proposals()).pane().review().designNote().contains("unsaved edits");
  }

  private void awaitCheckpointEvidence() throws Exception {
    awaitSavedFindingsAndCells();
    awaitState(
        () -> !proposals(view.proposals()).pane().addresses().changes().isEmpty(),
        "the saved address changes",
        20);
  }

  private void awaitSavedFindingsAndCells() throws Exception {
    awaitState(
        () ->
            cellsInReview("platform") == 2
                && proposals(view.proposals())
                    .pane()
                    .review()
                    .design()
                    .filter(design -> design.outcome() == DesignChanges.Outcome.COMPARED)
                    .isPresent()
                && afterView().isEnabled()
                && checkpointFindingCount() > 0,
        "the saved findings and cell comparison",
        20);
  }

  private void assertCheckpointEvidenceWithheld(String saved) throws Exception {
    assertEquals(saved, Files.readString(fixture.site().resolve(design)));
    onEdt(() -> {
      var pane = proposals(view.proposals()).pane();
      var review = pane.review();
      assertEquals(saved, review.files().getFirst().after());
      assertTrue(
          checkpointReviewIsQualified(),
          () ->
              "The saved diff was shown with "
                  + cellsInReview("platform")
                  + " live platform cells and "
                  + checkpointFindingCount()
                  + " findings. "
                  + review.designNote());
      assertEquals(0, checkpointFindingCount());
      assertEquals("Findings", pane.tabs().getTitleAt(2));
      assertTrue(review.design().isEmpty());
      assertTrue(review.after().isEmpty());
      assertFalse(afterView().isEnabled());
      assertTrue(review.before().isPresent());
      assertEquals("CHANGES", pane.view());
      assertTrue(pane.changeTree().selected().isEmpty());
      assertTrue(pane.addresses().changes().isEmpty());
      assertTrue(view.sceneLayers().review().boxes().isEmpty());
      assertTrue(view.sceneLayers().isDesignHidden());
      var note = (JTextComponent) named(pane.component(), "reviewDesignNote");
      assertTrue(note.isVisible());
      assertTrue(note.getText().contains("Save or undo your unsaved edits"));
      assertFalse(view.view3dPane().shownReadoutForTest().contains("unsaved edits"));
      assertNotNull(view.unavailableReason(ReviewTestHooks.REVEAL_CHANGE));
      assertNull(view.unavailableReason(ReviewTestHooks.REVIEW_FILES));
      assertNull(view.unavailableReason(ReviewTestHooks.REFRESH));
      return null;
    });
  }

  private void makeSite() throws Exception {
    fixture = EarthworksWorkspaceFixture.copySite(temporary);
    write(auxiliary, AUXILIARY_SAVED);
  }

  private void makeSiteWithCheckpointCells() throws Exception {
    makeSite();
    write(platform, cells("reference", 1, "air"));
  }

  private void open(ReviewEngineReplies replies) throws Exception {
    // The proxy that holds back a reply cannot stand in for a world's Engine session yet. Its cases
    // use a site.ae folder and the last Engine that serves one until it can. The others open a
    // world.
    if (replies != null) fixture = fixture.withOldSiteEngine();
    var model = replies == null ? fixture.world() : DemoSite.openLocal(fixture.site());
    if (replies == null) {
      design = EarthworksWorkspaceFixture.WORLD_DESIGN;
      auxiliary = Path.of("bay").resolve(auxiliary);
      platform = Path.of("bay").resolve(platform);
    }
    engine = (LanguageServerSession) model.lsp();
    if (replies != null) {
      // The proxy controls Review replies. Extension loading belongs to the normal startup path.
      var command = List.of(fixture.executable().toString(), "serve");
      engine.connect(command, fixture.site());
      model = replies.site(fixture.site(), engine);
    }
    view = fixture.open(Theme.DARK, model);
    WorkspaceTestSupport.awaitLoaded(view);
    if (replies == null) fixture.selectWorldInputs(engine);
    else fixture.selectStoredInputs(engine);
    EngineWaits.await(engine, engine::designCurrent, "the initial design check");
    awaitState(
        () -> proposals(view.proposals()).agentTurnUnavailableReason() == null,
        "agent turn admission");
  }

  private ReviewEngineReplies openProposalForManualRefresh() throws Exception {
    replies = new ReviewEngineReplies();
    makeSite();
    write(platform, cells("platform", 1, "air"));
    open(replies);
    SwingUtilities.invokeAndWait(replies::manualRefresh);
    var before = engine.elementsSnapshot().orElseThrow();
    var opened = propose(platform, cells("platform", 2, "air"));
    assertNotNull(opened);
    assertTrue(opened.before().isPresent(), "the checkpoint already has its cells");
    // The agent step clears old refreshes. Adoption still schedules one of its own even when
    // notifications are muted. Observe its publication before starting any held reads.
    awaitState(
        () -> proposals(view.proposals()).review() != opened,
        "the refresh after proposal adoption");
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && !engine.elementsSnapshot().orElseThrow().equals(before),
        "the engine to check the adopted proposal");
    var adopted = onEdt(() -> proposals(view.proposals()).review());
    refresh();
    awaitReview(
        () ->
            proposals(view.proposals()).review() != adopted
                && cellsInReview("platform") == 2
                && counts().isEmpty(),
        "the first comparison of the checked proposal");
    return replies;
  }

  private Review propose(Path file, String text) throws Exception {
    var turn = onEdt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write(file, text);
    var opened =
        onEdt(() ->
                proposals(view.proposals())
                    .finishAgentTurn(turn)
                    .thenApply(message -> proposals(view.proposals()).review()))
            .get(20, TimeUnit.SECONDS);
    awaitState(view.view3dPane()::comparisonShowing, "the proposal comparison");
    return opened;
  }

  private void refresh() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(ReviewTestHooks.REFRESH));
  }

  private String changeOverlay(String source) throws Exception {
    var previous = engine.elementsSnapshot().orElseThrow();
    if (engine.buffer(auxiliary).isPresent()) engine.changeDocument(auxiliary, source);
    else engine.openDocument(auxiliary, source);
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && !engine.elementsSnapshot().orElseThrow().equals(previous),
        "the engine to check the new version");
    return engine.elementsSnapshot().orElseThrow();
  }

  private String check() {
    return WorkspaceTestSupport.component(named(view, "agentDecision"), JTextComponent.class)
        .getText();
  }

  private String elsewhere() {
    return text("agentFindingsElsewhere").getText();
  }

  private JTextComponent text(String name) {
    return (JTextComponent) named(view, name);
  }

  private String afterNote() {
    return view.view3dPane().reviewSaysForTest(false);
  }

  private String counts() {
    return ((JLabel) named(view, "reviewCellResult")).getText();
  }

  private boolean hasVisibleFindings() {
    var section = named(view, "agentFindingSection");
    return section != null && section.isVisible();
  }

  private boolean findingsAreStale() {
    var note = named(view, "agentFindingsStanding");
    return note != null && note.isVisible();
  }

  private String elementName(String local) {
    return design.equals(EarthworksWorkspaceFixture.WORLD_DESIGN) ? "bay." + local : local;
  }

  private long cellsInReview(String element) {
    var review = proposals(view.proposals()).review();
    if (review == null) return 0;
    return review.after().stream()
        .flatMap(cells -> cells.runs().stream())
        .filter(run -> run.elements().contains(elementName(element)))
        .mapToLong(DesignCellsFile.Run::length)
        .sum();
  }

  private void write(Path file, String text) throws Exception {
    Files.writeString(fixture.site().resolve(file), text);
  }

  private static String cells(String name, int width, String block) {
    int z = name.equals("platform") ? 1 : 2;
    return """
    cells %s {
      box = { min = [0, 8, %d] max = [%d, 8, %d] }
      block = "minecraft:%s"
    }
    """
        .formatted(name, z, width - 1, z, block);
  }

  /// A single element makes an address response deliverable on demand, with no other member
  /// requests still in flight when the test releases it.
  private static final class AddressReplies implements ReviewTestHooks.AddressSource {
    record Held(CompletableFuture<String> answered, CompletableFuture<Void> release)
        implements AutoCloseable {
      void deliver() {
        release.complete(null);
      }

      @Override
      public void close() {
        deliver();
      }
    }

    private final ReviewTestHooks.AddressSource live;
    private boolean checking;
    private Held held;

    AddressReplies(LanguageServer engine) {
      live = ReviewTestHooks.AddressSource.of(engine);
    }

    Held hold() {
      held = new Held(new CompletableFuture<>(), new CompletableFuture<>());
      return held;
    }

    @Override
    public List<LanguageServer.Element> elements() {
      return live.elements().stream()
          .filter(element -> element.name().equals("bay.grade"))
          .toList();
    }

    @Override
    public Optional<String> snapshot() {
      return checking ? Optional.empty() : live.snapshot();
    }

    @Override
    public boolean ready() {
      return !checking && live.ready();
    }

    @Override
    public boolean checking() {
      return checking || live.checking();
    }

    @Override
    public CompletableFuture<WorkspaceClient.Members> members(
        LanguageServer.Element element, String snapshot) {
      var answer = live.members(element, snapshot);
      var waiting = held;
      if (waiting == null) return answer;
      return answer.thenCompose(found -> {
        var release = waiting.release().thenApply(ignored -> found);
        waiting.answered().complete(snapshot);
        return release;
      });
    }
  }
}
