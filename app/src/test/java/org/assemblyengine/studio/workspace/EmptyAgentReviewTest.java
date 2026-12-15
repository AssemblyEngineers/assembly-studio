package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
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
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
  private Path site;
  private WorkspaceView view;
  private ProposalController review;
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
      view =
          new WorkspaceView(DemoSite.openLocal(site), path -> {}, theme -> {}, null, preferences);
      review = view.proposals();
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
      assertTrue(close.isVisible() && close.isEnabled() && close.isFocusable());
    });
    ReviewScreenshotTest.shootEveryTheme(
        "review-no-saved-changes", review.pane(), new Dimension(420, 740));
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
      assertTrue(finish.isEnabled());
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
      assertTrue(accept.isEnabled());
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
      assertTrue(accept.isEnabled() && reject.isEnabled());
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
            review.pane().proposalFiles.pending().stream()
                .anyMatch(row -> GATE.equals(row.path()) && source(GATE, 3).equals(row.after())),
        "the new saved version of the gate");

    SwingUtilities.invokeAndWait(() -> {
      assertSame(publication, review.proposal().view());
      assertTrue(accept.isEnabled());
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
        "review-kept-files-ready-to-finish", review.pane(), new Dimension(420, 740));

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
    assertEquals(RAIL, onEdt(() -> review.pane().proposalFiles.selectedPath()));

    var release = new CompletableFuture<Void>();
    try {
      review.holdWorkerForTest(release);
      run(KEEP);
      typeDraft();
    } finally {
      release.complete(null);
    }
    awaitState(
        () -> !review.busy() && view.statusBar().message().contains("The editor version"),
        "the stale revision refusal");
    awaitState(
        () -> ReviewDecisions.Block.KEPT_CONFLICT.reason().equals(view.unavailableReason(KEEP)),
        "the dirty kept file to block another attempt");
    assertTrue(review.proposal().isOpen());
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertSaved(GATE, 2);
    assertSaved(RAIL, 2);
    assertSaved(SHED, 1);
  }

  @Test
  void typingAfterTheKeptFilesAreAdmittedRemainsAnUnsavedDraft() throws Exception {
    openKeptOnlyReview();
    openEditor(GATE, KEEP);
    var admitted = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() ->
          view.editorPanel()
              .afterReviewAdmissionForTest(() -> {
                admitted.complete(null);
                release.join();
              }));
      run(KEEP);
      admitted.get(10, TimeUnit.SECONDS);
      typeDraft();
    } finally {
      release.complete(null);
    }
    awaitClosed();
    assertEquals(source(GATE, 2) + DRAFT, onEdt(() -> view.editorPanel().currentText()));
    assertEquals(List.of(Path.of(GATE)), onEdt(() -> view.editorPanel().dirtyFiles()));
    assertSaved(GATE, 2);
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
      assertFalse(closeButton().isEnabled());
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
    for (var file : companion) write(file, 1);
    var turn = onEdt(review::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    write(GATE, 2);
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
    return review.pane().proposalFiles.pending().stream().map(file -> file.path()).toList();
  }

  private void awaitPending(String file) throws Exception {
    awaitState(
        () -> pending().equals(List.of(file)) && view.unavailableReason(KEEP) == null,
        file + " ready to decide");
  }

  private JList<?> fileList() {
    return assertInstanceOf(JList.class, named(review.pane(), "proposalFiles"));
  }

  private JButton closeButton() {
    return assertInstanceOf(JButton.class, named(review.pane(), FINISH));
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
