package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EmptyAgentReviewTest {
  private static final String FINISH = "review.close-unchanged";
  private static final String KEEP = "proposal.accept";
  private static final String KEEP_FILE = "proposal.accept-file";
  private static final String REJECT = "proposal.reject";
  private static final String REVIEW_FILES = "proposal.review-files";
  private static final String REFRESH = "proposal.refresh";
  private static final String GATE = "gate.ae";
  private static final String RAIL = "rail.ae";
  private static final String SHED = "shed.ae";
  private static final String DRAFT = "\n# Builder’s draft\n";

  @TempDir Path temporary;
  private final SessionOperations operations = new SessionOperations();
  private Path site;
  private WorkspaceView view;
  private ReviewTestHooks.Proposals review;
  private StudioPreferences preferences;
  private JMenuBar menuBar;

  @BeforeEach
  void openWorkspace() throws Exception {
    site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    write(GATE, 1);
    write(RAIL, 1);
    preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .mutationRuns(mutations)
              .operations(operations)
              .build();
      review = proposals(view.proposals());
      view.stopWatchingSiteForTest();
      review.cellsForTest(EmptyAgentReviewTest::noCells);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(() -> review.agentTurnUnavailableReason() == null, "agent turn admission");
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      MenuSelectionManager.defaultManager().clearSelectedPath();
      if (menuBar != null) menuBar.removeNotify();
      if (view != null) view.dispose();
    });
  }

  @Test
  void aReviewWithNoRowsCanCloseFromFindAction() throws Exception {
    openEmptyReviewAfterUndoKeep();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(review.isOpen());
      assertTrue(review.pane().showingAgent());
      assertEquals(0, fileList().getModel().getSize());
      assertNull(fileList().getSelectedValue());
      assertNotNull(view.unavailableReason(ProposalController.UNDO_KEEP));
      assertNotNull(view.unavailableReason(ProposalController.REDO_KEEP));
      assertNull(view.unavailableReason(FINISH));
      var close = closeButton();
      assertEquals("Close unchanged review", close.getText());
      assertTrue(close.isVisible() && Buttons.acts(close) && close.isFocusable());
    });
    ReviewScreenshotTest.shootEveryTheme(
        "review-no-saved-changes", review.pane().component(), new Dimension(420, 740));
    var release = new CompletableFuture<Void>();
    try {
      review.holdWorkerForTest(release);
      SwingUtilities.invokeAndWait(() -> {
        CommandPaletteTest.findReviewFileAction(view, FINISH).run();
        assertTrue(review.isOpen());
        assertTrue(review.busy());
      });
    } finally {
      release.complete(null);
    }
    awaitClosed();
    assertSaved(GATE, 1);
    assertSaved(RAIL, 1);
  }

  @Test
  void aSaveBeforeTheFinishReadLeavesTheFileToDecide() throws Exception {
    openEmptyReviewAfterUndoKeep();
    var checkpoint = review.proposal().checkpoint().orElseThrow();
    var release = new CompletableFuture<Void>();
    try {
      review.holdWorkerForTest(release);
      run(FINISH);
      write(GATE, 3);
    } finally {
      release.complete(null);
    }
    awaitPending(GATE);
    assertEquals(checkpoint, review.proposal().checkpoint().orElseThrow());
    assertNotNull(onEdt(() -> view.unavailableReason(FINISH)));
    assertSaved(GATE, 3);

    run(KEEP_FILE);
    awaitClosed();
    assertSaved(GATE, 3);
    assertSaved(RAIL, 1);
  }

  @Test
  void closingAnUnchangedReviewPreservesAnOpenDraft() throws Exception {
    openEmptyReviewAfterUndoKeep();
    var design = site.resolve(GATE);
    Files.setLastModifiedTime(design, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    var modified = Files.getLastModifiedTime(design);
    openEditor(GATE, FINISH);
    var saved = Files.readString(design);
    typeDraft();

    run(FINISH);
    awaitClosed();
    assertEquals(saved + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertEquals(List.of(Path.of(GATE)), onEdt(() -> view.editorPanel().dirtyFiles()));
    assertEquals(saved, Files.readString(design));
    assertEquals(modified, Files.getLastModifiedTime(design));
    assertFalse(Proposal.open(preferences.checkpointsDirectory(), site).isOpen());
  }

  @Test
  void aDelayedCloseFromTheAgentMenuCannotCloseTheNextEmptyReview() throws Exception {
    openEmptyReviewAfterUndoKeep();
    var earlier = onEdt(() -> openAgentItem(FINISH));
    run(FINISH);
    awaitClosed();
    openEmptyReviewAfterUndoKeep();

    SwingUtilities.invokeAndWait(() -> {
      var current = openAgentItem(FINISH);
      assertNotSame(earlier, current);
      earlier.doClick(0);
      assertRefused("The review changed. Reopen the Agent menu.");
      current.doClick(0);
    });
    awaitClosed();
  }

  @Test
  void aDisplayedFinishCannotAcceptANewPendingFile() throws Exception {
    openKeptOnlyReview();
    var finish = onEdt(() -> openAgentItem(KEEP));
    var choose = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, KEEP));
    write(RAIL, 3);
    run(REFRESH);
    awaitPending(RAIL);

    SwingUtilities.invokeAndWait(() -> {
      assertTrue(Buttons.acts(finish));
      finish.doClick(0);
      assertRefused("The review changed. Reopen the Agent menu.");
      choose.run();
      assertRefused("The review changed. Reopen Find action.");
      assertEquals(Map.of(GATE, FileDecision.KEPT), review.proposal().decidedFiles());
      openAgentItem(KEEP).doClick(0);
    });
    awaitClosed();
    assertSaved(RAIL, 3);
  }

  @Test
  void aDisplayedAcceptCannotFinishKeptFilesButTheShortcutUsesTheCurrentReview() throws Exception {
    keepGate();
    var accept = onEdt(() -> openAgentItem(KEEP));
    keepOnlyGateOnDisk();

    SwingUtilities.invokeAndWait(() -> {
      assertTrue(Buttons.acts(accept));
      accept.doClick(0);
      assertRefused("The review changed. Reopen the Agent menu.");
      MenuSelectionManager.defaultManager().clearSelectedPath();
      var shortcut = Actions.get(KEEP).keyStroke();
      var binding = view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(shortcut);
      assertEquals(KEEP, binding);
      var press =
          new KeyEvent(
              view, KeyEvent.KEY_PRESSED, 0, shortcut.getModifiers(), shortcut.getKeyCode(), '\n');
      assertTrue(
          SwingUtilities.notifyAction(
              view.getActionMap().get(binding), shortcut, press, view, press.getModifiersEx()));
    });
    awaitClosed();
    assertSaved(GATE, 2);
    assertSaved(RAIL, 1);
  }

  @Test
  void ordinaryReviewChoicesCannotMoveToAnotherProposal() throws Exception {
    openReview();
    var accept = onEdt(() -> openAgentItem(KEEP));
    var reject = onEdt(() -> openAgentItem(REJECT));
    var chooseAccept = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, KEEP));
    var chooseReject = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, REJECT));
    var resume = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, REVIEW_FILES));
    run(KEEP);
    awaitClosed();
    write(GATE, 1);
    write(RAIL, 1);
    openReview();

    SwingUtilities.invokeAndWait(() -> {
      assertTrue(Buttons.acts(accept) && Buttons.acts(reject));
      accept.doClick(0);
      assertRefused("The review changed. Reopen the Agent menu.");
      view.status("");
      reject.doClick(0);
      assertRefused("The review changed. Reopen the Agent menu.");
      for (var choose : List.of(chooseAccept, chooseReject, resume)) {
        view.status("");
        choose.run();
        assertRefused("The review changed. Reopen Find action.");
      }
      assertEquals(List.of(GATE, RAIL), pending());
    });
    assertSaved(GATE, 2);
    assertSaved(RAIL, 2);
  }

  @Test
  void ordinaryCheckpointAcceptStillRunsFromTheAgentMenu() throws Exception {
    run("checkpoint.save");
    awaitState(() -> review.proposal().manualCheckpoint() && !review.busy(), "saved checkpoint");
    write(GATE, 2);
    run("proposal.review");
    awaitState(
        () -> review.pane().showingCheckpoint() && view.unavailableReason(KEEP) == null,
        "ordinary checkpoint review");

    SwingUtilities.invokeAndWait(() -> openAgentItem(KEEP).doClick(0));
    awaitClosed();
    assertSaved(GATE, 2);
  }

  @Test
  void anOrdinaryAcceptStillRequiresTheDisplayedSavedVersions() throws Exception {
    openReview();
    var publication = review.proposal().view();
    var accept = onEdt(() -> openAgentItem(KEEP));
    write(GATE, 3);
    run(REFRESH);
    awaitState(
        () ->
            review.pane().files().pending().stream()
                .anyMatch(row -> GATE.equals(row.path()) && source(GATE, 3).equals(row.after())),
        "the new saved version of the gate");

    SwingUtilities.invokeAndWait(() -> {
      assertSame(publication, review.proposal().view());
      assertTrue(Buttons.acts(accept));
      accept.doClick(0);
      assertRefused("The review changed. Reopen the Agent menu.");
    });
    assertSaved(GATE, 3);
  }

  @Test
  void theOnlyRemainingSavedChangeCanFinishThroughKeep() throws Exception {
    openKeptOnlyReview();
    assertNotNull(onEdt(() -> view.unavailableReason(FINISH)));
    ReviewScreenshotTest.shootEveryTheme(
        "review-kept-files-ready-to-finish", review.pane().component(), new Dimension(420, 740));

    run(KEEP);
    awaitClosed();
    assertSaved(GATE, 2);
    assertSaved(RAIL, 1);
    run("edit.undo-workspace-edit");
    awaitState(
        () -> review.pane().showingAgent() && review.proposal().reopened(),
        "the already kept file to reopen from history");
    assertNotNull(onEdt(() -> view.unavailableReason(FINISH)));
    assertSaved(GATE, 1);
  }

  @Test
  void aNewSavedVersionOfAKeptFileStillNeedsApproval() throws Exception {
    openKeptOnlyReview();
    var release = new CompletableFuture<Void>();
    try {
      review.holdWorkerForTest(release);
      run(KEEP);
      write(GATE, 3);
    } finally {
      release.complete(null);
    }
    awaitPending(GATE);
    assertTrue(review.proposal().decidedFiles().isEmpty());
    assertSaved(GATE, 3);
  }

  @Test
  void evenAnUnselectedKeptFileNeedsItsCleanEditorRevisionAtFinish() throws Exception {
    openReview(SHED);
    run(KEEP_FILE);
    awaitState(
        () -> pending().equals(List.of(RAIL, SHED)) && !review.busy(),
        "the rail and shed to remain pending");
    SwingUtilities.invokeAndWait(() -> fileList().setSelectedIndex(1));
    run(KEEP_FILE);
    awaitPending(SHED);
    write(SHED, 1);
    run(REFRESH);
    awaitState(
        () -> pending().isEmpty() && fileList().getModel().getSize() == 2, "the two kept rows");
    openEditor(GATE, KEEP);
    assertEquals(RAIL, onEdt(() -> review.pane().files().selectedPath()));

    var release = new CompletableFuture<Void>();
    try {
      review.holdWorkerForTest(release);
      run(KEEP);
      typeDraft();
    } finally {
      release.complete(null);
    }
    awaitState(
        () ->
            !review.busy()
                && view.statusBar().message().contains("changed in the editor after you decided"),
        "the stale revision refusal");
    awaitState(
        () -> ReviewTestHooks.KEPT_CONFLICT.equals(view.unavailableReason(KEEP)),
        "the dirty kept file to block another attempt");
    assertTrue(review.proposal().isOpen());
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertSaved(GATE, 2);
    assertSaved(RAIL, 2);
    assertSaved(SHED, 1);
    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(source(GATE, 2), onEdt(() -> view.editorPanel().currentText()));
    assertTrue(onEdt(() -> view.editorPanel().dirtyFiles()).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void typingAfterFinishAdmissionStaysAboveTheAcceptanceInHistory(boolean openBeforeTurn)
      throws Exception {
    if (openBeforeTurn) openEditor(GATE, "checkpoint.save");
    var gate = onEdt(() -> view.editorPanel().selectedEditor());
    openKeptOnlyReview();
    if (openBeforeTurn) assertSame(gate, onEdt(() -> view.editorPanel().selectedEditor()));
    else openEditor(GATE, KEEP);

    keepWhileTyping(GATE);
    awaitClosed();
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertEquals(List.of(Path.of(GATE)), onEdt(() -> view.editorPanel().dirtyFiles()));
    assertSaved(GATE, 2);

    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(source(GATE, 2), onEdt(() -> view.editorPanel().currentText()));
    assertTrue(onEdt(() -> view.editorPanel().dirtyFiles()).isEmpty());
    assertFalse(onEdt(review::isOpen));
    assertSaved(GATE, 2);

    undoAcceptance();
    assertSaved(GATE, 1);
    assertEquals(source(GATE, 1), onEdt(() -> view.editorPanel().currentText()));
    redoAcceptance();
    assertEquals(source(GATE, 2), onEdt(() -> view.editorPanel().currentText()));
    pressSourceHistory("edit.redo", "Redo Typing");
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertEquals(List.of(Path.of(GATE)), onEdt(() -> view.editorPanel().dirtyFiles()));
    assertSaved(GATE, 2);
  }

  @Test
  void ordinaryKeepPreservesEarlierTypingAndLateDraftsAcrossBothAcceptedFiles() throws Exception {
    var earlier = "# Saved before the turn\n";
    openEditor(GATE, "checkpoint.save");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(earlier));
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().saveAll(saved::complete));
    assertNull(saved.get(10, TimeUnit.SECONDS).error());
    openEditor(RAIL, "checkpoint.save");
    openReviewWithGate(source(GATE, 2) + earlier);
    run(KEEP_FILE);
    awaitPending(RAIL);

    keepWhileTyping(GATE, RAIL);
    awaitClosed();
    for (var file : List.of(RAIL, GATE)) {
      selectEditor(file);
      var accepted = source(file, 2) + (file.equals(GATE) ? earlier : "");
      assertEquals(accepted + DRAFT, onEdt(() -> view.editorPanel().currentText()));
      pressSourceHistory("edit.undo", "Undo Typing");
      assertEquals(accepted, onEdt(() -> view.editorPanel().currentText()));
    }
    assertTrue(onEdt(() -> view.editorPanel().dirtyFiles()).isEmpty());
    undoAcceptance();
    assertSaved(RAIL, 1);
    assertEquals(source(GATE, 1) + earlier, Files.readString(site.resolve(GATE)));
    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(source(GATE, 1), onEdt(() -> view.editorPanel().currentText()));
    assertEquals(List.of(Path.of(GATE)), onEdt(() -> view.editorPanel().dirtyFiles()));
    pressSourceHistory("edit.redo", "Redo Typing");
    assertEquals(source(GATE, 1) + earlier, onEdt(() -> view.editorPanel().currentText()));
    redoAcceptance();
    for (var file : List.of(GATE, RAIL)) {
      selectEditor(file);
      pressSourceHistory("edit.redo", "Redo Typing");
      var accepted = source(file, 2) + (file.equals(GATE) ? earlier : "");
      assertEquals(accepted + DRAFT, onEdt(() -> view.editorPanel().currentText()));
      assertEquals(accepted, Files.readString(site.resolve(file)));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void earlierTypingCanUndoALineRestoredByAcceptance(boolean agent) throws Exception {
    var earlier = saveEarlierTyping();
    var name = agent ? "Keep agent changes" : "Keep changes";
    if (agent) {
      openReview();
      run(KEEP_FILE);
      awaitPending(RAIL);
    } else {
      openCheckpointReviewAfterExternalChange();
    }
    run(KEEP);
    awaitClosed();

    assertSaved(GATE, 2);
    assertEquals(source(GATE, 2), onEdt(() -> view.editorPanel().currentText()));
    pressSourceHistory("edit.undo", "Undo " + name);
    awaitState(() -> review.proposal().reopened() && !review.busy(), "acceptance to reopen Review");
    var restored = source(GATE, 1) + earlier;
    assertEquals(restored, Files.readString(site.resolve(GATE)));
    assertEquals(restored, onEdt(() -> view.editorPanel().currentText()));
    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(source(GATE, 1), onEdt(() -> view.editorPanel().currentText()));
    assertEquals(List.of(Path.of(GATE)), onEdt(() -> view.editorPanel().dirtyFiles()));
    assertEquals(restored, Files.readString(site.resolve(GATE)));
    pressSourceHistory("edit.redo", "Redo Typing");
    assertEquals(restored, onEdt(() -> view.editorPanel().currentText()));
    pressSourceHistory("edit.redo", "Redo " + name);
    awaitClosed();
    assertSaved(GATE, 2);
    assertEquals(source(GATE, 2), onEdt(() -> view.editorPanel().currentText()));
  }

  private String saveEarlierTyping() throws Exception {
    var earlier = "# Saved before the turn\n";
    openEditor(GATE, "checkpoint.save");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(earlier));
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().saveAll(saved::complete));
    assertNull(saved.get(10, TimeUnit.SECONDS).error());
    return earlier;
  }

  private void openCheckpointReviewAfterExternalChange() throws Exception {
    run("checkpoint.save");
    awaitState(() -> review.proposal().manualCheckpoint() && !review.busy(), "saved checkpoint");
    write(GATE, 2);
    SwingUtilities.invokeAndWait(view.editorPanel()::refreshOpenFilesFromDisk);
    awaitState(() -> source(GATE, 2).equals(view.editorPanel().currentText()), "external reload");
    run("proposal.review");
    awaitState(
        () -> review.pane().showingCheckpoint() && view.unavailableReason(KEEP) == null,
        "checkpoint review");
  }

  @Test
  void refusedAcceptanceUndoKeepsTheEditorHistoryAndShowsTheExternalSave() throws Exception {
    undoTypingAfterAcceptance();
    refuseAcceptanceUndo();
    followDisk();
    pressSourceHistory("edit.redo", "Redo Typing");
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertEquals(source(GATE, 3), onEdt(() -> view.editorPanel().current().buffer.diskChange()));
  }

  @Test
  void keepingTheVersionAfterRefusalSupersedesAnEarlierDiskRead() throws Exception {
    undoTypingAfterAcceptance();
    var editor = view.editorPanel();
    var staged = new CompletableFuture<Runnable>();
    write(GATE, 4);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(editor.diskObservation());
      EditorTestHooks.reloadDelivery(editor, staged::complete);
      editor.followDisk();
    });
    var publish = staged.get(10, TimeUnit.SECONDS);
    refuseAcceptanceUndo();
    run(EditorPanel.KEEP_MY_VERSION);
    awaitDiskWork(() -> {
      EditorTestHooks.reloadDelivery(editor, SwingUtilities::invokeLater);
      publish.run();
    });

    assertNull(onEdt(editor::diskObservation));
    pressSourceHistory("edit.redo", "Redo Typing");
    assertEquals(source(GATE, 2) + DRAFT, onEdt(editor::currentText));
    assertSaved(GATE, 3);
  }

  @Test
  void aRefusedAcceptanceCanStillCompareAndReloadTheFile() throws Exception {
    undoTypingAfterAcceptance();
    refuseAcceptanceUndo();
    var editor = view.editorPanel();
    run(EditorPanel.COMPARE_WITH_DISK);
    assertTrue(onEdt(editor::comparing));
    followDisk();
    assertTrue(onEdt(editor::comparing));

    write(GATE, 4);
    followDisk();
    assertFalse(onEdt(editor::comparing));
    assertEquals(source(GATE, 2), onEdt(editor::currentText));
    assertEquals(source(GATE, 4), onEdt(() -> editor.diskObservation().text()));

    run("file.reload");
    awaitState(
        () -> ("Reloaded " + GATE + ".").equals(view.statusBar().message()), "the file reload");
    assertEquals(source(GATE, 4), onEdt(editor::currentText));
    assertNull(onEdt(editor::diskObservation));
  }

  private void undoTypingAfterAcceptance() throws Exception {
    openEditor(GATE, "checkpoint.save");
    openReview();
    run(KEEP_FILE);
    awaitPending(RAIL);
    keepWhileTyping(GATE);
    awaitClosed();
    pressSourceHistory("edit.undo", "Undo Typing");
  }

  private void refuseAcceptanceUndo() throws Exception {
    write(GATE, 3);
    pressSourceHistory("edit.undo", "Undo Keep agent changes");
    awaitState(
        () ->
            (GATE + " changed since this decision. No files changed.")
                .equals(view.statusBar().message()),
        "acceptance Undo refusal");
    assertSaved(GATE, 3);
    assertEquals(source(GATE, 2), onEdt(() -> view.editorPanel().currentText()));
    assertFalse(onEdt(() -> view.editorPanel().currentDirty()));
    assertEquals(source(GATE, 3), onEdt(() -> view.editorPanel().current().buffer.diskChange()));
  }

  private void followDisk() throws Exception {
    awaitDiskWork(view.editorPanel()::followDisk);
  }

  private void awaitDiskWork(Runnable action) throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      action.run();
      operations.whenIdle(() -> idle.complete(null));
    });
    idle.get(10, TimeUnit.SECONDS);
  }

  @Test
  void lateTypingCanRedoInsideALineRestoredByAcceptance() throws Exception {
    var acceptedLine = "# Added by the agent\n";
    var accepted = source(GATE, 2) + acceptedLine;
    openEditor(GATE, "checkpoint.save");
    openReviewWithGate(accepted);
    run(KEEP_FILE);
    awaitPending(RAIL);
    keepOnlyGateOnDisk();

    keepAtAdmission(() -> {
      var area = view.editorPanel().selectedEditor().area();
      int start = area.getText().indexOf(acceptedLine);
      area.replaceRange(DRAFT, start, start + acceptedLine.length());
    });
    awaitClosed();
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(accepted, onEdt(() -> view.editorPanel().currentText()));
    undoAcceptance();
    redoAcceptance();
    pressSourceHistory("edit.redo", "Redo Typing");
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
  }

  private void keepWhileTyping(String... files) throws Exception {
    keepAtAdmission(() -> {
      for (var file : files) {
        assertTrue(view.editorPanel().selectPath(Path.of(file)));
        view.editorPanel().selectedEditor().area().append(DRAFT);
      }
    });
  }

  private void keepAtAdmission(Runnable typing) throws Exception {
    var admitted = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() ->
          EditorTestHooks.afterReviewAdmission(
              view.editorPanel(),
              () -> {
                admitted.complete(null);
                release.join();
              }));
      run(KEEP);
      admitted.get(10, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(typing);
    } finally {
      release.complete(null);
    }
  }

  private void selectEditor(String file) throws Exception {
    SwingUtilities.invokeAndWait(() -> assertTrue(view.editorPanel().selectPath(Path.of(file))));
  }

  private void pressSourceHistory(String action, String title) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      assertEquals(title, view.historyActionName(action.equals("edit.redo"), area));
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(area, action);
      }
    });
  }

  private void undoAcceptance() throws Exception {
    awaitState(() -> view.editorPanel().designHistoryReason(false) == null, "Keep to be undoable");
    pressSourceHistory("edit.undo", "Undo Keep agent changes");
    awaitState(
        () -> review.proposal().reopened() && review.pane().showingAgent() && !review.busy(),
        "the acceptance to reopen Review");
  }

  private void redoAcceptance() throws Exception {
    awaitState(() -> view.editorPanel().designHistoryReason(true) == null, "Keep to be redoable");
    pressSourceHistory("edit.redo", "Redo Keep agent changes");
    awaitClosed();
  }

  @Test
  void anUndoneRowStillAllowsCloseAndKeepsItsBackup() throws Exception {
    openReview();
    SwingUtilities.invokeAndWait(() ->
        review.confirmationForTest((plan, unsaved) -> {
          assertEquals(List.of(GATE), plan.written());
          assertTrue(unsaved.isEmpty());
          return true;
        }));
    run("proposal.reject-file");
    awaitPending(RAIL);
    assertSaved(GATE, 1);
    long backup = review.proposal().nextNumber() - 1;
    var archived = review.proposal().savedVersions(backup).resolve(GATE);
    write(RAIL, 1);
    run(REFRESH);
    awaitState(() -> view.unavailableReason(FINISH) == null, "the review with only its Undone row");
    assertEquals(1, onEdt(() -> fileList().getModel().getSize()));
    assertEquals(Map.of(GATE, FileDecision.UNDONE), review.proposal().decidedFiles());

    run(FINISH);
    awaitClosed();
    assertEquals(source(GATE, 2), Files.readString(archived));
    assertSaved(GATE, 1);
    assertSaved(RAIL, 1);
  }

  @Test
  void aFailedComparisonRequiresAFreshReadBeforeClose() throws Exception {
    openEmptyReviewAfterUndoKeep();
    Files.delete(site.resolve(GATE));
    Files.createDirectory(site.resolve(GATE));
    run(REFRESH);
    awaitState(
        () -> view.statusBar().message().contains("couldn’t refresh Review"),
        "the comparison failure");
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(view.unavailableReason(FINISH));
      BlockedButtons.assertInert(closeButton());
    });
    assertTrue(review.proposal().isOpen());

    Files.delete(site.resolve(GATE));
    write(GATE, 1);
    run(REFRESH);
    awaitState(() -> view.unavailableReason(FINISH) == null, "a new successful comparison");
    SwingUtilities.invokeAndWait(() -> closeButton().doClick(0));
    awaitClosed();
  }

  @Test
  void anAgentTurnStillOwnsAnEmptyReviewUntilItFinishes() throws Exception {
    openEmptyReviewAfterUndoKeep();
    var choose = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, FINISH));
    var turn = onEdt(review::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    assertNotNull(onEdt(() -> view.unavailableReason(FINISH)));
    onEdt(() -> review.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    assertTrue(review.proposal().isOpen());
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason(FINISH));
      choose.run();
      assertTrue(review.isOpen());
      assertFalse(review.busy());
      assertTrue(view.statusBar().message().contains("Reopen Find action"));
    });
    run(FINISH);
    awaitClosed();
  }

  private void openEmptyReviewAfterUndoKeep() throws Exception {
    keepGate();
    var reading = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() ->
          review.cellsForTest(() -> {
            if (review.proposal().decidedFiles().isEmpty() && reading.complete(null))
              release.join();
            return noCells();
          }));
      run(ProposalController.UNDO_KEEP);
      reading.get(10, TimeUnit.SECONDS);
      write(GATE, 1);
      write(RAIL, 1);
    } finally {
      release.complete(null);
    }
    awaitState(
        () -> review.pane().showingAgent() && fileList().getModel().getSize() == 0,
        "the mounted comparison with zero rows");
  }

  private void keepGate() throws Exception {
    openReview();
    run(KEEP_FILE);
    awaitState(
        () -> view.unavailableReason(ProposalController.UNDO_KEEP) == null,
        "the recorded Keep decision and fresh review");
    assertEquals(Map.of(GATE, FileDecision.KEPT), review.proposal().decidedFiles());
  }

  private void openKeptOnlyReview() throws Exception {
    keepGate();
    keepOnlyGateOnDisk();
  }

  private void keepOnlyGateOnDisk() throws Exception {
    write(RAIL, 1);
    run(REFRESH);
    awaitState(
        () -> pending().isEmpty() && view.unavailableReason(KEEP) == null,
        "the single already kept file ready to finish");
  }

  private void openReview(String... companion) throws Exception {
    openReviewWithGate(source(GATE, 2), companion);
  }

  private void openReviewWithGate(String gate, String... companion) throws Exception {
    for (var file : companion) write(file, 1);
    var turn = onEdt(review::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    Files.writeString(site.resolve(GATE), gate);
    write(RAIL, 2);
    for (var file : companion) write(file, 2);
    onEdt(() -> review.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    awaitState(
        () -> view.unavailableReason(KEEP_FILE) == null,
        "the first of two changed files ready to keep");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(2 + companion.length, pending().size());
      fileList().setSelectedIndex(0);
      assertNotNull(view.unavailableReason(FINISH));
    });
  }

  private void openEditor(String path, String readyAction) throws Exception {
    var file = Path.of(path);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    awaitState(
        () ->
            file.equals(view.editorPanel().currentFile())
                && view.unavailableReason(readyAction) == null,
        path + " ready to edit");
  }

  private void typeDraft() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(DRAFT));
  }

  private void run(String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason(action), action);
      view.run(action);
    });
  }

  private List<String> pending() {
    return review.pane().files().pending().stream().map(file -> file.path()).toList();
  }

  private void awaitPending(String file) throws Exception {
    try {
      awaitState(
          () -> pending().equals(List.of(file)) && view.unavailableReason(KEEP) == null,
          file + " ready to decide");
    } catch (AssertionError stuck) {
      throw new AssertionError(
          stuck.getMessage()
              + ". Pending: "
              + onEdt(this::pending)
              + ". Keep: "
              + onEdt(() -> view.unavailableReason(KEEP)),
          stuck);
    }
  }

  private JList<?> fileList() {
    return assertInstanceOf(JList.class, named(review.pane().component(), "proposalFiles"));
  }

  private JButton closeButton() {
    return assertInstanceOf(JButton.class, named(review.pane().component(), FINISH));
  }

  private JMenuItem openAgentItem(String action) {
    if (menuBar == null) {
      menuBar = MenuBars.build(view);
      menuBar.addNotify();
    }
    var menu =
        Arrays.stream(menuBar.getSubElements())
            .map(JMenu.class::cast)
            .filter(candidate -> candidate.getText().equals("Agent"))
            .findFirst()
            .orElseThrow();
    var selection = MenuSelectionManager.defaultManager();
    selection.clearSelectedPath();
    selection.setSelectedPath(new MenuElement[] {menuBar, menu});
    var item =
        Arrays.stream(menu.getMenuComponents())
            .filter(JMenuItem.class::isInstance)
            .map(JMenuItem.class::cast)
            .filter(candidate -> action.equals(candidate.getClientProperty("studio.actionId")))
            .findFirst()
            .orElseThrow();
    assertTrue(item.isEnabled());
    return item;
  }

  private void assertRefused(String reason) {
    assertTrue(review.isOpen());
    assertFalse(review.busy());
    assertEquals(reason, view.statusBar().message());
  }

  private void awaitClosed() throws Exception {
    awaitState(
        () -> !review.isOpen() && !review.pane().showingAgent() && !review.busy(),
        "the review to close");
    assertFalse(onEdt(() -> view.editorPanel().comparing()));
  }

  private static String noCells() throws IOException {
    throw new IOException("No cells were saved.");
  }

  private void write(String file, int x) throws IOException {
    Files.writeString(site.resolve(file), source(file, x));
  }

  private void assertSaved(String file, int x) throws IOException {
    assertEquals(source(file, x), Files.readString(site.resolve(file)));
  }

  private static String source(String file, int x) {
    return "block " + file.replace(".ae", "") + " {\n  box = [" + x + ", 2, 3]\n}\n";
  }
}
