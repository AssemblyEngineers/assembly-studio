package org.assemblyengine.studio.workspace;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.assemblyengine.studio.workspace.ScriptedAgent.text;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.swing.AbstractButton;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue.BoxValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentCollaborationReviewTest {
  private static final String PROMPT = "Move both legs and the east rail one block.";
  private static final String RESPONSE = "I moved the two legs and the east rail.";
  private static final String UNDO_KEEP = "review.undo-keep";
  private static final String REDO_KEEP = "review.redo-keep";
  private static final String NEEDS_REVIEW_AGAIN = "platform.ae needs review again.";
  private static final String KEPT_AGAIN = "Kept platform.ae again.";
  private static final CellMove NORTHEAST = new CellMove("northeast_leg", 41, 42, 99);
  private static final DesignFile PLATFORM =
      new DesignFile("platform.ae", List.of(NORTHEAST, new CellMove("northwest_leg", 35, 34, 99)));
  private static final DesignFile RAIL =
      new DesignFile("approach.ae", List.of(new CellMove("east_rail", 39, 40, 110)));

  @TempDir Path temporary;
  private Path site;
  private StudioPreferences preferences;
  private WorkspaceView view;
  private ReviewTestHooks.Proposals review;
  private AgentPanel agent;

  @BeforeEach
  void openWorkspace() throws Exception {
    site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    for (var file : List.of(PLATFORM, RAIL))
      Files.writeString(site.resolve(file.path()), file.source(Version.BEFORE));
    var script = temporary.resolve("agent.jsonl");
    preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, false);
    preferences.setAgentCommand(ScriptedAgent.commandLine(script));
    openWindow();
    recordTurn(script, preferences);
  }

  private void openWindow() throws Exception {
    view = onEdt(() -> workspace(preferences));
    review = proposals(view.proposals());
    agent = view.agentPanelForTest();
    SwingUtilities.invokeAndWait(() -> {
      // Review adopts the adapter's writes explicitly. Keep watcher delivery out of that ordering.
      view.stopWatchingSiteForTest();
      review.addressesForTest(new Binding(Set.of()));
      review.noticeForTest(notice -> {});
      view.editorPanel().open(Path.of(PLATFORM.path()));
    });
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(
        () ->
            Path.of(PLATFORM.path()).equals(view.editorPanel().currentFile())
                && review.agentTurnUnavailableReason() == null,
        "the platform editor and its checkpoint controls");
  }

  private WorkspaceView workspace(StudioPreferences preferences) throws IOException {
    StudioTheme.install(Theme.DARK);
    var runs = new MutationRuns();
    return WorkspaceView.of(DemoSite.openLocal(site))
        .preferences(preferences)
        .mutationRuns(runs)
        .engine(WorkspaceEngine.none())
        .build();
  }

  private void recordTurn(Path script, StudioPreferences preferences) throws Exception {
    var eye = onEdt(() -> view.view3dPane().camera());
    var context =
        new AgentContext(
                "",
                PLATFORM.path(),
                List.of(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()),
                List.of(),
                Annotations.file(site).toString())
            .text();
    ScriptedAgent.writeScript(
        script,
        AgentPolicy.of(site, null, AgentPolicy.secrets(preferences)),
        List.of(
            expect(4, "session/prompt", ScriptedAgent.prompt(context, PROMPT)),
            Map.of(
                "write",
                Map.of(
                    site.resolve(PLATFORM.path()).toString(), PLATFORM.source(Version.AFTER),
                    site.resolve(RAIL.path()).toString(), RAIL.source(Version.AFTER))),
            text(RESPONSE),
            reply(4, Map.of("stopReason", "end_turn"))));
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void keepingThePlatformLeavesOnlyTheApproachToReviewInTheConversation() throws Exception {
    startReview();
    revealNortheastLeg();
    // The address locates the leg. Review verifies and decides the selected saved file.
    chooseFile(PLATFORM);
    run("review.accept-change");
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    reverseKeepWithReviewOpen();

    // Studio records a workspace undo only when Keep closes Review.
    assertEquals(
        "A proposal is open, so there is no accept to undo.",
        onEdt(() -> view.unavailableReason("proposal.undo-accept")));
    assertEquals(
        "No design edit to undo.", onEdt(() -> view.unavailableReason("edit.undo-workspace-edit")));
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);

    run("review.return-to-chat");
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(review.agentTaskSelected());
      assertFalse(view.editorPanel().comparing());
      assertTrue(transcript().contains("Kept platform.ae."));
      var pending = named(agent, "agentPendingReview");
      assertTrue(pending.isVisible());
      assertEquals(
          "1 file needs review.",
          WorkspaceTestSupport.component(pending, JTextComponent.class).getText());
      var resume = assertInstanceOf(AbstractButton.class, named(agent, "agentReviewEdits"));
      assertTrue(Buttons.acts(resume));
      resume.doClick();
      assertTrue(view.editorPanel().comparing());
    });
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);

    discardRail();
    awaitClosed();
    assertEquals(
        Map.of(PLATFORM.path(), FileDecision.KEPT, RAIL.path(), FileDecision.UNDONE),
        onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.BEFORE);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(review.agentTaskSelected(), "finishing Review returns to the conversation");
      assertEquals("No design edit to undo.", view.unavailableReason("edit.undo-workspace-edit"));
      assertTrue(transcript().contains(RESPONSE));
      assertTrue(transcript().contains("Undid the agent’s changes to approach.ae."));
    });
  }

  private void reverseKeepWithReviewOpen() throws Exception {
    var checkpoint = onEdt(() -> review.proposal().checkpoint().orElseThrow());
    long nextNumber = review.proposal().nextNumber();
    var keptDiff = onEdt(() -> review.pane().files().diff());
    assertKeepAction(UNDO_KEEP, "Undo keep");
    ReviewScreenshotTest.shootEveryTheme(
        "review-undo-keep", review.pane().component(), new Dimension(380, 700));

    SwingUtilities.invokeAndWait(() -> fileButton(UNDO_KEEP).doClick());
    awaitBothPending();
    assertKeepAction(REDO_KEEP, "Redo keep");
    assertReviewStanding(keptDiff, "2 files need review.");
    assertNotes(1, 0);
    ReviewScreenshotTest.shootEveryTheme(
        "review-redo-keep", review.pane().component(), new Dimension(380, 700));
    refuseOnWrongFile(REDO_KEEP);
    runUnavailable(UNDO_KEEP);

    var pendingDiff = onEdt(() -> review.pane().files().diff());
    SwingUtilities.invokeAndWait(
        () -> CommandPaletteTest.findReviewFileAction(view, REDO_KEEP).run());
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertReviewStanding(pendingDiff, "1 file needs review.");
    runUnavailable(REDO_KEEP);
    assertNotes(1, 1);
    assertEquals(checkpoint, review.proposal().checkpoint().orElseThrow());
    assertEquals(nextNumber, review.proposal().nextNumber());
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  @Test
  void aPressedUndoKeepCannotMoveToAnotherKeptRow() throws Exception {
    keepPlatform();
    Files.writeString(site.resolve("marker.ae"), "# Another file to review\n");
    run("proposal.refresh");
    awaitState(
        () -> pendingFiles().equals(List.of(RAIL.path(), "marker.ae")),
        "the additional file to review");
    chooseFile(RAIL);
    run("review.accept-change");
    awaitState(
        () -> !review.busy() && pendingFiles().equals(List.of("marker.ae")),
        "both original files to be kept");

    chooseFile(PLATFORM);
    var chooseFromPalette = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, UNDO_KEEP));
    pressFileButton(UNDO_KEEP);
    chooseFile(RAIL);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(Buttons.acts(fileButton(UNDO_KEEP)));
      releaseFileButton(UNDO_KEEP);
      chooseFromPalette.run();
      assertFalse(review.busy(), "the old palette choice cannot undo keep on the approach");
    });
    assertEquals(
        Map.of(PLATFORM.path(), FileDecision.KEPT, RAIL.path(), FileDecision.KEPT),
        review.proposal().decidedFiles());
    assertNotes(0, 0);
  }

  @Test
  void aPressedFileDecisionCannotMoveToAnotherPendingRow() throws Exception {
    startReview();
    SwingUtilities.invokeAndWait(() ->
        review.confirmationForTest((plan, unsaved) -> {
          throw new AssertionError("the old gesture cannot ask to undo the approach");
        }));
    assertPaletteRefusesMovedFile();
    for (var action : List.of("proposal.accept-file", "proposal.reject-file")) {
      chooseFile(PLATFORM);
      pressFileButton(action);
      chooseFile(RAIL);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(Buttons.acts(fileButton(action)));
        releaseFileButton(action);
      });
      pressFileButton(action);
      run("review.return-to-chat");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(review.agentTaskSelected());
        releaseFileButton(action);
      });
      run("proposal.review");
    }
    awaitBothPending();
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  private void assertPaletteRefusesMovedFile() throws Exception {
    chooseFile(PLATFORM);
    var scoped = onEdt(view::captureCommandTargets);
    var choices =
        onEdt(() ->
            List.of(
                    "proposal.accept-file",
                    "proposal.reject-file",
                    "review.accept-change",
                    "review.reject-change")
                .stream()
                .map(id -> CommandPaletteTest.findReviewFileAction(view, id))
                .toList());
    chooseFile(RAIL);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(scoped.unavailableReason("proposal.accept"));
      for (var choice : choices) {
        choice.run();
        assertFalse(review.busy(), "the old palette choice cannot decide the approach");
      }
    });
    var keep = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, "proposal.accept-file"));
    run("review.return-to-chat");
    SwingUtilities.invokeAndWait(() -> {
      keep.run();
      assertFalse(review.busy(), "the palette cannot deliver a press from the old review pane");
    });
    run("proposal.review");
  }

  private void pressFileButton(String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var button = fileButton(action);
      assertTrue(Buttons.acts(button));
      button.getModel().setArmed(true);
      button.getModel().setPressed(true);
    });
  }

  private void releaseFileButton(String action) {
    var model = fileButton(action).getModel();
    model.setPressed(false);
    model.setArmed(false);
    assertFalse(review.busy(), "the previous press cannot decide this file");
  }

  private void assertKeepAction(String id, String label) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var button = fileButton(id);
      assertTrue(button.isVisible());
      assertTrue(Buttons.acts(button));
      assertEquals(label, button.getText());
      assertEquals(label + " for platform.ae", button.getAccessibleContext().getAccessibleName());
      var action = Actions.get(id);
      assertNotNull(action.mac());
      assertNotNull(action.other());
      assertNull(action.command());
      assertEquals(label + " for platform.ae", view.paletteActionName(action));
    });
  }

  private AbstractButton fileButton(String id) {
    return assertInstanceOf(AbstractButton.class, named(review.pane().component(), id));
  }

  private void assertReviewStanding(Component diff, String pendingNotice) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertSame(diff, review.pane().files().diff());
      assertEquals(PLATFORM.path(), review.pane().files().selectedPath());
      assertTrue(view.editorPanel().comparing());
      var pending = named(agent, "agentPendingReview");
      assertEquals(
          pendingNotice, WorkspaceTestSupport.component(pending, JTextComponent.class).getText());
    });
  }

  private void refuseOnWrongFile(String action) throws Exception {
    chooseFile(RAIL);
    runUnavailable(action);
    chooseFile(PLATFORM);
  }

  private void runUnavailable(String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(view.unavailableReason(action), action);
      view.run(action);
      assertFalse(review.busy());
    });
  }

  private void assertNotes(long undone, long redone) throws Exception {
    var lines = onEdt(this::transcript).lines().toList();
    assertEquals(1, lines.stream().filter(line -> line.contains("Kept platform.ae.")).count());
    assertEquals(undone, lines.stream().filter(line -> line.contains(NEEDS_REVIEW_AGAIN)).count());
    assertEquals(redone, lines.stream().filter(line -> line.contains(KEPT_AGAIN)).count());
  }

  @Test
  void aFailedMetadataReplacementLeavesBothDirectionsAvailableForRetry() throws Exception {
    keepPlatform();
    var diff = onEdt(() -> review.pane().files().diff());
    var state = proposalState();
    blockMetadataReplacement(state, UNDO_KEEP);
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertReviewStanding(diff, "1 file needs review.");
    assertKeepAction(UNDO_KEEP, "Undo keep");
    runUnavailable(REDO_KEEP);
    assertNotes(0, 0);

    run(UNDO_KEEP);
    awaitBothPending();
    blockMetadataReplacement(state, REDO_KEEP);
    awaitBothPending();
    assertReviewStanding(diff, "2 files need review.");
    assertKeepAction(REDO_KEEP, "Redo keep");
    runUnavailable(UNDO_KEEP);
    assertNotes(1, 0);

    run(REDO_KEEP);
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertNotes(1, 1);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  @Test
  void aFailedPartialKeepLeavesTheFileAvailableForRetry() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    blockMetadataReplacement(proposalState(), "review.accept-change");
    awaitBothPending();

    run("review.accept-change");
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  private void blockMetadataReplacement(Path state, String action) throws Exception {
    var previous = state.resolveSibling("saved-proposal.json");
    var original = Files.readAllBytes(state);
    Files.move(state, previous);
    Files.createDirectory(state);
    try {
      run(action);
      awaitState(
          () -> !review.busy() && view.unavailableReason("status.details") == null,
          "the refused metadata write");
    } finally {
      Files.delete(state);
      Files.move(previous, state);
    }
    assertArrayEquals(original, Files.readAllBytes(state));
    assertEquals(
        review.proposal().decidedFiles(),
        Proposal.open(preferences.checkpointsDirectory(), site).decidedFiles());
  }

  private Path proposalState() {
    return review
        .proposal()
        .checkpoint()
        .orElseThrow()
        .directory()
        .getParent()
        .getParent()
        .resolve("proposal.json");
  }

  @Test
  void closingAfterUndoKeepsTheFilePendingAndExpiresRedo() throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();
    assertKeepAction(REDO_KEEP, "Redo keep");

    reopenReview();

    awaitBothPending();
    runUnavailable(REDO_KEEP);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  @Test
  void closingAfterRedoKeepsTheFileDecisionAndAllowsAnotherUndo() throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();
    run(REDO_KEEP);
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);

    reopenReview();

    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertKeepAction(UNDO_KEEP, "Undo keep");
    runUnavailable(REDO_KEEP);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  private void reopenReview() throws Exception {
    closeWorkspace();
    openWindow();
    run("proposal.review");
    awaitState(() -> review.pane().showingAgent() && !review.busy(), "the saved review");
    chooseFile(PLATFORM);
  }

  @Test
  void aRedoRefusesNewerFileBytesAndRetiresTheToken() throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();
    var file = site.resolve(PLATFORM.path());
    var newer = PLATFORM.source(Version.AFTER) + "\n# A later edit\n";
    Files.writeString(file, newer);

    run(REDO_KEEP);

    awaitState(
        () -> !review.busy() && newer.equals(review.pane().files().selectedRow().after()),
        "the newer version in Review");
    awaitBothPending();
    assertEquals(newer, Files.readString(file));
    Files.writeString(file, PLATFORM.source(Version.AFTER));
    run("proposal.refresh");
    awaitState(
        () -> PLATFORM.source(Version.AFTER).equals(review.pane().files().selectedRow().after()),
        "the original agent version reaching Review again");
    runUnavailable(REDO_KEEP);
    assertNotes(1, 0);
  }

  @Test
  void redoCannotAcceptTheLastFileWhenTheOtherChangeDisappearsOnDisk() throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();
    var checkpoint = review.proposal().checkpoint().orElseThrow();
    Files.writeString(site.resolve(RAIL.path()), RAIL.source(Version.BEFORE));

    run(REDO_KEEP);

    awaitState(
        () -> !review.busy() && pendingFiles().equals(List.of(PLATFORM.path())),
        "only the platform to need review");
    runUnavailable(REDO_KEEP);
    assertEquals(checkpoint, review.proposal().checkpoint().orElseThrow());
    assertTrue(review.proposal().decidedFiles().isEmpty());
    assertNotes(1, 0);
    run("review.accept-change");
    awaitClosed();
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.BEFORE);
  }

  @Test
  void undoKeepWaitsForFreshRowsBeforeEnablingReviewDecisions() throws Exception {
    keepPlatform();
    var diff = onEdt(() -> review.pane().files().diff());
    Files.writeString(site.resolve(RAIL.path()), RAIL.source(Version.BEFORE));
    var reading = new CompletableFuture<Void>();
    var firstRead = new CompletableFuture<Void>();
    var readingAgain = new CompletableFuture<Void>();
    var followUp = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        review.cellsForTest(() -> {
          if (reading.complete(null)) firstRead.join();
          else {
            readingAgain.complete(null);
            followUp.join();
          }
          throw new IOException("No cells for this comparison.");
        });
        assertNull(view.unavailableReason("proposal.refresh"));
        view.run("proposal.refresh");
      });
      reading.get(10, TimeUnit.SECONDS);
      run(UNDO_KEEP);
      firstRead.complete(null);
      readingAgain.get(10, TimeUnit.SECONDS);
      awaitUndoKeepNote();
      assertReviewWaitingForRows(diff);
    } finally {
      firstRead.complete(null);
      followUp.complete(null);
    }

    awaitState(
        () -> pendingFiles().equals(List.of(PLATFORM.path())),
        "only the platform to need review after the refresh");
    assertReviewStanding(diff, "1 file needs review.");
    runUnavailable(REDO_KEEP);
    run("review.accept-change");
    awaitClosed();
  }

  private void assertReviewWaitingForRows(Component diff) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(review.busy());
      assertTrue(review.proposal().decidedFiles().isEmpty());
      assertSame(diff, review.pane().files().diff());
      assertTrue(view.editorPanel().comparing());
      for (var action :
          List.of(
              REDO_KEEP,
              UNDO_KEEP,
              "review.accept-change",
              "review.reject-change",
              "proposal.accept-file",
              "proposal.reject-file",
              "proposal.accept",
              "proposal.reject")) assertNotNull(view.unavailableReason(action), action);
      assertEquals(List.of(RAIL.path()), pendingFiles());
    });
  }

  @Test
  void discardingTheOtherFileAfterUndoLeavesOrdinaryKeepAsTheFinalDecision() throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();

    discardRail();
    awaitPending(RAIL, FileDecision.UNDONE, PLATFORM);
    chooseFile(PLATFORM);
    runUnavailable(REDO_KEEP);
    assertNotNull(onEdt(() -> view.unavailableReason("edit.undo-workspace-edit")));
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.BEFORE);

    run("review.accept-change");
    awaitClosed();
    assertNull(onEdt(() -> view.unavailableReason("edit.undo-workspace-edit")));
  }

  @Test
  void anotherTurnOnTheSameCheckpointExpiresRedo() throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();
    var checkpoint = review.proposal().checkpoint().orElseThrow();
    var publication = review.proposal().view();
    var keep = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, "proposal.accept-file"));

    var turn = onEdt(review::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    assertFalse(turn.created());
    assertEquals(checkpoint.id(), turn.checkpoint());
    onEdt(() -> review.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);

    awaitState(() -> !review.agentOwnsDisk() && !review.busy(), "the next turn to settle");
    awaitBothPending();
    assertSame(publication, review.proposal().view());
    SwingUtilities.invokeAndWait(() -> {
      keep.run();
      assertFalse(review.busy(), "the previous turn's palette cannot decide this file");
    });
    runUnavailable(REDO_KEEP);
    assertNotes(1, 0);
  }

  @Test
  void deferredFileWorkAndCaretPlacementCannotRetargetUndoKeep() throws Exception {
    keepPlatform();
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
    try {
      run(UNDO_KEEP);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of(RAIL.path()), 3, 4));
      chooseFile(RAIL);
      awaitState(
          () ->
              Path.of(RAIL.path()).equals(view.editorPanel().currentFile())
                  && view.editorPanel().caretLine() == 3
                  && view.editorPanel().caretColumn() == 4,
          "the approach caret to be placed while the platform decision is waiting");
      run("view.agent");
      typeInOpenFile(RAIL, "# My other draft\n");
    } finally {
      release.complete(null);
    }
    awaitBothPending();
    assertEquals(RAIL.path(), onEdt(() -> review.pane().files().selectedPath()));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(review.agentTaskSelected());
      assertFalse(view.editorPanel().comparing());
      assertEquals(
          RAIL.source(Version.AFTER) + "# My other draft\n", view.editorPanel().currentText());
    });
    runUnavailable(REDO_KEEP);
    run("proposal.review");
    chooseFile(PLATFORM);
    assertKeepAction(REDO_KEEP, "Redo keep");
    assertNotes(1, 0);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void deferredKeepRefusesANewerEditorRevision(boolean undoTyping) throws Exception {
    startReview();
    chooseFile(PLATFORM);
    assertDeferredKeepRefused("review.accept-change", PLATFORM, undoTyping);
  }

  @Test
  void deferredBulkKeepChecksTheOtherPendingFile() throws Exception {
    startReview();
    openSource(RAIL);
    run("proposal.review");
    chooseFile(PLATFORM);
    assertDeferredKeepRefused("proposal.accept", RAIL, false);
  }

  @Test
  void queuedKeepChecksTheRevisionAtTheFrontOfTheEditorQueue() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().siteIo(release::join, ignored -> {}));
    var edit = "# My queued draft\n";
    try {
      run("review.accept-change");
      awaitPreparedKeep();
      run("view.agent");
      typeInOpenFile(PLATFORM, edit);
    } finally {
      release.complete(null);
    }

    awaitBothPending();
    assertDraft(PLATFORM, edit);
    assertSaved(PLATFORM, Version.AFTER);
  }

  @Test
  void closingBeforeKeepAdmissionLeavesTheSavedReviewOpen() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    var state = proposalState();
    var ledger = Files.readAllBytes(state);
    var release = new CompletableFuture<Void>();
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().siteIo(release::join, ignored -> {}));
    try {
      run("review.accept-change");
      awaitPreparedKeep();
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().writes().whenIdle(() -> idle.complete(null));
        view.dispose();
      });
    } finally {
      release.complete(null);
    }

    idle.get(10, TimeUnit.SECONDS);
    assertArrayEquals(ledger, Files.readAllBytes(state));
    assertTrue(Proposal.open(preferences.checkpointsDirectory(), site).isOpen());
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  private void awaitPreparedKeep() throws Exception {
    var queued = new CompletableFuture<Void>();
    // The proposal worker posts the prepared write before this signal reaches the EDT.
    SwingUtilities.invokeAndWait(() ->
        review.afterWorkerForTest(() -> SwingUtilities.invokeLater(() -> queued.complete(null))));
    queued.get(10, TimeUnit.SECONDS);
    assertTrue(onEdt(review::busy));
  }

  private void assertDeferredKeepRefused(String action, DesignFile file, boolean undoTyping)
      throws Exception {
    var checkpoint = review.proposal().checkpoint().orElseThrow();
    var ledger = Files.readAllBytes(proposalState());
    var notes = onEdt(this::transcript);
    var edit = "# My unsaved edit\n";
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
    try {
      run(action);
      run("view.agent");
      typeInOpenFile(file, edit);
      if (undoTyping)
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(view.editorPanel().textCommands().undo());
          assertFalse(view.editorPanel().dirty());
        });
    } finally {
      release.complete(null);
    }

    awaitState(() -> !review.busy(), "the deferred Keep to settle");
    assertEquals(Optional.of(checkpoint), review.proposal().checkpoint());
    assertArrayEquals(ledger, Files.readAllBytes(proposalState()));
    awaitBothPending();
    assertEquals(notes, onEdt(this::transcript));
    assertEquals(
        file.source(Version.AFTER) + (undoTyping ? "" : edit),
        onEdt(() -> view.editorPanel().currentText()));
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  @Test
  void deferredFileKeepAllowsTypingInAnotherPendingFile() throws Exception {
    startReview();
    openSource(RAIL);
    run("proposal.review");
    chooseFile(PLATFORM);
    var edit = "# My approach draft\n";
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
    try {
      run("review.accept-change");
      chooseFile(RAIL);
      run("view.agent");
      typeInOpenFile(RAIL, edit);
    } finally {
      release.complete(null);
    }

    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertDraft(RAIL, edit);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void typingAfterKeepAdmissionRemainsAnUnsavedDraft(boolean bulk) throws Exception {
    startReview();
    var file = bulk ? RAIL : PLATFORM;
    if (bulk) {
      openSource(RAIL);
      run("proposal.review");
    }
    chooseFile(PLATFORM);
    var admitted = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var edit = "# My later draft\n";
    SwingUtilities.invokeAndWait(() ->
        EditorTestHooks.afterReviewAdmission(
            view.editorPanel(),
            () -> {
              admitted.complete(null);
              release.join();
            }));
    try {
      run(bulk ? "proposal.accept" : "review.accept-change");
      admitted.get(10, TimeUnit.SECONDS);
      run("view.agent");
      typeInOpenFile(file, edit);
    } finally {
      release.complete(null);
    }

    if (bulk) {
      awaitClosed();
      assertNotNull(onEdt(review::lastAcceptanceForTest));
    } else awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
    assertDraft(file, edit);
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
  }

  private void assertDraft(DesignFile file, String edit) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertEquals(Path.of(file.path()), editor.currentFile());
      assertEquals(file.source(Version.AFTER) + edit, editor.currentText());
      assertTrue(editor.dirty());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void deferredRedoKeepRefusesANewerEditorRevision(boolean undoTyping) throws Exception {
    keepPlatform();
    run(UNDO_KEEP);
    awaitBothPending();
    awaitUndoKeepNote();
    var notes = onEdt(this::transcript);
    var ledger = Files.readAllBytes(proposalState());
    var edit = "# My unsaved edit\n";
    var draft = PLATFORM.source(Version.AFTER) + (undoTyping ? "" : edit);
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
    try {
      run(REDO_KEEP);
      run("view.agent");
      typeInOpenFile(PLATFORM, edit);
      if (undoTyping)
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(view.editorPanel().textCommands().undo());
          assertFalse(view.editorPanel().dirty());
          assertEquals(draft, view.editorPanel().currentText());
        });
    } finally {
      release.complete(null);
    }

    awaitState(() -> !review.busy(), "the deferred Redo keep to settle");
    assertArrayEquals(ledger, Files.readAllBytes(proposalState()));
    assertTrue(review.proposal().decidedFiles().isEmpty());
    assertEquals(notes, onEdt(this::transcript));
    assertEquals(draft, onEdt(() -> view.editorPanel().currentText()));
    assertSaved(PLATFORM, Version.AFTER);
  }

  @Test
  void undoAndRedoReplayTheKeptPlatformAfterTheApproachHasBeenDiscarded() throws Exception {
    startReview();
    discardRail();
    awaitPending(RAIL, FileDecision.UNDONE, PLATFORM);
    assertSaved(RAIL, Version.BEFORE);
    publishBinding(Set.of(PLATFORM.path()), List.of("northeast_leg", "northwest_leg"));
    chooseFile(PLATFORM);
    run("review.accept-change");
    awaitClosed();
    assertSaved(PLATFORM, Version.AFTER);

    run("edit.undo-workspace-edit");
    awaitState(
        () -> review.proposal().reopened() && review.pane().showingAgent() && !review.busy(),
        "Review to reopen the kept platform");
    SwingUtilities.invokeAndWait(() -> {
      var files = review.review().files();
      assertEquals(1, files.size());
      assertEquals(PLATFORM.path(), files.getFirst().path());
      assertEquals(PLATFORM.source(Version.BEFORE), files.getFirst().before());
      assertEquals(PLATFORM.source(Version.AFTER), files.getFirst().after());
      assertEquals(List.of("northeast_leg", "northwest_leg"), addressNames());
      assertNotNull(view.unavailableReason("review.accept-change"));
      assertNotNull(view.unavailableReason("review.reject-change"));
      assertHeldFileActionsHidden();
    });
    assertSaved(PLATFORM, Version.BEFORE);
    assertSaved(RAIL, Version.BEFORE);

    run("edit.redo-workspace-edit");
    awaitClosed();
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.BEFORE);
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
  }

  private void assertHeldFileActionsHidden() {
    for (var action :
        List.of("proposal.accept-file", "proposal.reject-file", UNDO_KEEP, REDO_KEEP)) {
      var button = fileButton(action);
      assertNotNull(view.unavailableReason(action), action);
      assertFalse(button.isVisible(), action);
      var group = button.getParent();
      assertFalse(group.isVisible(), action);
      assertEquals(0, group.getAccessibleContext().getAccessibleChildrenCount(), action);
    }
  }

  private void startReview() throws Exception {
    run("view.agent");
    awaitState(() -> view.unavailableReason("agent.start") == null, "the scripted adapter");
    run("agent.start");
    awaitState(() -> agentText("agentState").getText().equals("Ready"), "the agent session");
    SwingUtilities.invokeAndWait(() -> agentText("agentComposer").setText(PROMPT));
    run("agent.send");
    awaitState(
        () ->
            !agent.turnRunning()
                && review.pane().showingAgent()
                && !review.agentOwnsDisk()
                && !review.busy(),
        "the agent’s saved edits in Review");
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.AFTER);
    publishBinding(
        Set.of(PLATFORM.path(), RAIL.path()),
        List.of("east_rail", "northeast_leg", "northwest_leg"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(RAIL.path(), PLATFORM.path()), pendingFiles());
      assertEquals(Map.of(), review.proposal().decidedFiles());
    });
  }

  private void publishBinding(Set<String> movedFiles, List<String> changedElements)
      throws Exception {
    // The source publishes a new binding once Studio has adopted the corresponding saved files.
    SwingUtilities.invokeAndWait(() -> {
      review.addressesForTest(new Binding(movedFiles));
      review.languageChanged();
    });
    awaitState(
        () -> addressNames().equals(changedElements) && !review.busy(),
        "address changes for " + changedElements);
  }

  private List<String> addressNames() {
    return review.pane().addresses().changes().stream().map(change -> change.element()).toList();
  }

  private void revealNortheastLeg() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var addresses = review.pane().addresses();
      var change =
          addresses.changes().stream()
              .filter(row -> row.element().equals(NORTHEAST.name()))
              .findFirst()
              .orElseThrow();
      var row = addresses.row(change);
      row.dispatchEvent(
          new MouseEvent(row, MouseEvent.MOUSE_PRESSED, 0, 0, 3, 3, 1, false, MouseEvent.BUTTON1));
      assertEquals(
          new DesignAddress("northeast_leg", new ShapeId("box", -1, null)),
          view.shownAddressForTest());
      assertEquals("northeast_leg", view.selectedElementForTest());
      assertEquals(new Point(42, 62, 99), change.after().orElseThrow().min());
      assertNull(view.unavailableReason("review.reveal-change"));
      view.run("review.reveal-change");
      var preview = view.view3dPane();
      assertTrue(preview.reviewMarksForTest(false).contains(change.after().orElseThrow()));
      var camera = preview.reviewCameraForTest();
      assertEquals(42.0, camera.x());
      assertEquals(64.0, camera.y());
      assertEquals(99.5, camera.z());
      assertEquals(List.of(RAIL.path(), PLATFORM.path()), pendingFiles());
    });
  }

  private void chooseFile(DesignFile file) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      JList<?> rows =
          assertInstanceOf(JList.class, named(review.pane().component(), "proposalFiles"));
      for (int i = 0; i < rows.getModel().getSize(); i++) {
        var diff = (FileDiff) rows.getModel().getElementAt(i);
        if (diff.path().equals(file.path())) {
          rows.setSelectedIndex(i);
          return;
        }
      }
      throw new AssertionError("Missing review file " + file.path());
    });
  }

  private void discardRail() throws Exception {
    chooseFile(RAIL);
    SwingUtilities.invokeAndWait(() ->
        review.confirmationForTest((plan, unsaved) -> {
          assertEquals(List.of(RAIL.path()), plan.written());
          assertEquals(List.of(), plan.deleted());
          assertEquals(List.of(), unsaved);
          return true;
        }));
    run("review.reject-change");
  }

  private List<String> pendingFiles() {
    return review.pane().files().pending().stream().map(FileDiff::path).toList();
  }

  private void keepPlatform() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    run("review.accept-change");
    awaitPending(PLATFORM, FileDecision.KEPT, RAIL);
  }

  private void awaitBothPending() throws Exception {
    awaitState(
        () -> !review.busy() && pendingFiles().equals(List.of(RAIL.path(), PLATFORM.path())),
        "both files to need review");
    assertTrue(review.proposal().decidedFiles().isEmpty());
  }

  private void awaitPending(DesignFile decided, FileDecision decision, DesignFile pending)
      throws Exception {
    awaitState(
        () -> !review.busy() && pendingFiles().equals(List.of(pending.path())),
        "only " + pending.path() + " to remain in Review");
    assertEquals(Map.of(decided.path(), decision), onEdt(() -> review.proposal().decidedFiles()));
  }

  private void awaitClosed() throws Exception {
    awaitState(
        () -> !review.isOpen() && !review.pane().showingAgent() && !review.busy(),
        "the file decisions to settle");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(), pendingFiles());
      assertFalse(named(agent, "agentPendingReview").isVisible());
      assertFalse(view.editorPanel().comparing());
    });
  }

  private void assertSaved(DesignFile file, Version version) throws IOException {
    assertArrayEquals(
        file.source(version).getBytes(UTF_8),
        Files.readAllBytes(site.resolve(file.path())),
        file.path());
  }

  private void run(String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason(action), action);
      view.run(action);
    });
  }

  private JTextComponent agentText(String name) {
    return assertInstanceOf(JTextComponent.class, named(agent, name));
  }

  private String transcript() {
    return agentText("agentTranscript").getText();
  }

  private void awaitUndoKeepNote() throws Exception {
    awaitState(() -> transcript().contains(NEEDS_REVIEW_AGAIN), "Undo keep in the transcript");
  }

  private void typeInOpenFile(DesignFile file, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertFalse(editor.comparing());
      assertEquals(Path.of(file.path()), editor.currentFile());
      var area = editor.selectedEditor().area();
      assertTrue(area.isEditable());
      area.setCaretPosition(area.getDocument().getLength());
      area.replaceSelection(text);
      assertEquals(file.source(Version.AFTER) + text, editor.currentText());
    });
  }

  private void openSource(DesignFile file) throws Exception {
    var path = Path.of(file.path());
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(path, 3, 4));
    awaitState(
        () -> path.equals(view.editorPanel().currentFile()), "the editor to open " + file.path());
  }

  private enum Version {
    BEFORE,
    AFTER
  }

  private record CellMove(String name, long beforeX, long afterX, long z) {
    Span box(Version version) {
      long x = version == Version.BEFORE ? beforeX : afterX;
      return new Span(new Point(x, 62, z), new Point(x, 65, z));
    }

    String boxSource(Version version) {
      var box = box(version);
      var min = box.min();
      var max = box.max();
      return "{ min = [%d, %d, %d] max = [%d, %d, %d] }"
          .formatted(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
    }

    String source(Version version) {
      return """
      cells %s {
        box = %s
        block = "minecraft:stone"
      }
      """
          .formatted(name, boxSource(version));
    }
  }

  private record DesignFile(String path, List<CellMove> moves) {
    String source(Version version) {
      return moves.stream().map(move -> move.source(version)).collect(Collectors.joining("\n"));
    }
  }

  /// Both declarations and member spans come from the same fixture that produces the saved bytes.
  private record Binding(Set<String> movedFiles) implements ReviewTestHooks.AddressSource {
    @Override
    public List<LanguageServer.Element> elements() {
      var elements = new ArrayList<LanguageServer.Element>();
      for (var file : List.of(PLATFORM, RAIL)) {
        int line = 0;
        for (var move : file.moves()) {
          int end = line + (int) move.source(version(file.path())).lines().count() - 1;
          elements.add(
              new LanguageServer.Element(
                  move.name(), "cells", "kernel", file.path(), line, end, null));
          line = end + 2;
        }
      }
      return elements;
    }

    @Override
    public Optional<String> snapshot() {
      return Optional.of("moved:" + movedFiles.stream().sorted().collect(Collectors.joining(",")));
    }

    @Override
    public boolean ready() {
      return true;
    }

    @Override
    public CompletableFuture<WorkspaceClient.Members> members(
        LanguageServer.Element element, String snapshot) {
      var move =
          List.of(PLATFORM, RAIL).stream()
              .flatMap(file -> file.moves().stream())
              .filter(candidate -> candidate.name().equals(element.name()))
              .findFirst()
              .orElseThrow();
      var version = version(element.path());
      int line = element.first() + 1;
      var range =
          new Range(
              new Position(line, 8), new Position(line, 8 + move.boxSource(version).length()));
      var written = new Member.Written(new BoxValue(move.box(version)), range);
      var member =
          new Member("box", MemberType.BOX, true, List.of(), List.of(), Optional.of(written));
      return CompletableFuture.completedFuture(
          new WorkspaceClient.Members(
              null,
              new WorkspaceClient.ElementRef(element.name(), element.kind(), element.component()),
              List.of(member),
              Map.of(),
              Map.of(),
              List.of()));
    }

    private Version version(String file) {
      return movedFiles.contains(file) ? Version.AFTER : Version.BEFORE;
    }
  }
}
