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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A review decision acts on what the builder saw when they pressed: the comparison on screen, the
/// saved bytes of its files and the editor's revision of them. When any of these moves before the
/// write is admitted, nothing is written and the builder hears what moved and what to do next.
class ReviewDecisionSubjectTest {
  private static final String PROMPT = "Move the platform and the approach one block east.";
  private static final String PLATFORM = "platform.ae";
  private static final String APPROACH = "approach.ae";
  private static final Map<String, String> BEFORE =
      Map.of(
          PLATFORM, "cells platform {\n  box = [1, 2, 3]\n}\n",
          APPROACH, "cells approach {\n  box = [4, 5, 6]\n}\n");
  private static final Map<String, String> AFTER =
      Map.of(
          PLATFORM, "cells platform {\n  box = [2, 2, 3]\n}\n",
          APPROACH, "cells approach {\n  box = [5, 5, 6]\n}\n");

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
    for (var file : List.of(PLATFORM, APPROACH))
      Files.writeString(site.resolve(file), BEFORE.get(file));
    var script = temporary.resolve("agent.jsonl");
    preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, false);
    preferences.setAgentCommand(ScriptedAgent.commandLine(script));
    openWindow();
    recordTurn(script);
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    if (view == null) return;
    // A replayed decision can still be writing its checkpoint state when the test ends.
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().writes().whenIdle(() -> idle.complete(null));
      view.dispose();
    });
    idle.get(10, TimeUnit.SECONDS);
    view = null;
  }

  @Test
  void aSavedEditBetweenDisplayAndKeepIsNotKept() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    openSource(PLATFORM);
    var edit = "# My saved note\n";
    typeAtEnd(edit);
    // The comparison on screen still shows the agent's version when Keep is pressed.
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
    try {
      save();
      run("proposal.review");
      chooseFile(PLATFORM);
      run("review.accept-change");
    } finally {
      release.complete(null);
    }

    awaitSettled();
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, AFTER.get(PLATFORM) + edit);
    assertSaved(APPROACH, AFTER.get(APPROACH));
    assertEditor(PLATFORM, AFTER.get(PLATFORM) + edit, false);
    assertUndoRemoves(PLATFORM, edit);
    assertTold(PLATFORM + " changed on disk after Review showed it. Nothing was kept.");
  }

  @Test
  void aFileChangedOnDiskWhileTheUndoConfirmationIsOpenIsNotRestored() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    var external = AFTER.get(PLATFORM) + "# Written by another program\n";
    SwingUtilities.invokeAndWait(() ->
        review.confirmationForTest((plan, unsaved) -> {
          try {
            Files.writeString(site.resolve(PLATFORM), external);
          } catch (IOException failed) {
            throw new AssertionError(failed);
          }
          return true;
        }));
    run("review.reject-change");

    awaitSettled();
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, external);
    assertSaved(APPROACH, AFTER.get(APPROACH));
    assertTold(PLATFORM + " changed on disk after Review showed it. Nothing was undone.");
  }

  @Test
  void aSecondDecisionForAFileWithAQueuedKeepIsRefusedAndTheFirstLands() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().siteIo(release::join, ignored -> {}));
    try {
      run("review.accept-change");
      SwingUtilities.invokeAndWait(() -> {
        for (var action :
            List.of("review.reject-change", "proposal.reject-file", "proposal.accept"))
          assertEquals(
              "Wait for the decision on " + PLATFORM + " to finish.",
              view.unavailableReason(action),
              action);
        view.run("review.reject-change");
      });
      assertTold("Wait for the decision on " + PLATFORM + " to finish.");
    } finally {
      release.complete(null);
    }

    awaitState(() -> !review.busy() && pendingFiles().equals(List.of(APPROACH)), "the queued keep");
    assertEquals(
        Map.of(PLATFORM, FileDecision.KEPT), onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertSaved(APPROACH, AFTER.get(APPROACH));
    assertTold("Kept " + PLATFORM + ".");
  }

  @Test
  void aDecisionChosenOnAComparisonANewerOneReplacedIsRefused() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    var keep = onEdt(() -> CommandPaletteTest.findReviewFileAction(view, "review.accept-change"));
    var newer = AFTER.get(PLATFORM) + "# The agent's second thought\n";
    Files.writeString(site.resolve(PLATFORM), newer);
    run("proposal.refresh");
    awaitState(() -> !review.busy() && selectedRow().after().equals(newer), "the newer comparison");

    SwingUtilities.invokeAndWait(keep::run);
    awaitSettled();
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, newer);
    assertTold("The selected review changed. Reopen Find action.");
  }

  @Test
  void undoAfterKeepAsksBeforeTakingLaterTypingAndRedoBringsItBack() throws Exception {
    startReview();
    run("proposal.accept");
    awaitState(() -> !review.isOpen() && !review.busy(), "the kept review to close");
    openSource(PLATFORM);
    var typing = "# Typed after keeping\n";
    typeAtEnd(typing);
    var sheets = new LinkedBlockingQueue<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().onHistoryConfirmation(sheets::add));

    run("proposal.undo-accept");
    var declined = sheets.poll(10, TimeUnit.SECONDS);
    assertNotNull(declined, "undoing the keep asks before it takes the later typing");
    SwingUtilities.invokeAndWait(declined::dismiss);
    awaitSettled();
    assertTold("Undo cancelled.");
    assertFalse(onEdt(review::isOpen));
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertEditor(PLATFORM, AFTER.get(PLATFORM) + typing, true);

    run("proposal.undo-accept");
    var accepted = sheets.poll(10, TimeUnit.SECONDS);
    assertNotNull(accepted);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Undo both", accepted.primaryButton().getText());
      accepted.primaryButton().doClick(0);
    });
    awaitState(() -> review.isOpen() && !review.busy(), "the review to open again");
    awaitSettled();
    assertTold("Keep undone. The agent’s changes are open for review again.");
    assertSaved(PLATFORM, BEFORE.get(PLATFORM));
    assertSaved(APPROACH, BEFORE.get(APPROACH));
    assertEditor(PLATFORM, BEFORE.get(PLATFORM), false);

    run("proposal.accept");
    awaitState(() -> !review.isOpen() && !review.busy(), "the keep to be redone");
    awaitSettled();
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertSaved(APPROACH, AFTER.get(APPROACH));
    assertEditor(PLATFORM, AFTER.get(PLATFORM) + typing, true);
    assertUndoRemoves(PLATFORM, typing);
  }

  @Test
  void aBulkKeepWithOneMovedFileKeepsNothing() throws Exception {
    startReview();
    chooseFile(PLATFORM);
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
    var moved = AFTER.get(APPROACH) + "# Changed by another program\n";
    try {
      run("proposal.accept");
      Files.writeString(site.resolve(APPROACH), moved);
    } finally {
      release.complete(null);
    }

    awaitSettled();
    assertTrue(onEdt(review::isOpen));
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertSaved(APPROACH, moved);
    assertTold(APPROACH + " changed on disk after Review showed it. Nothing was kept.");
  }

  @Test
  void aBulkUndoWithOneMovedFileRestoresNothing() throws Exception {
    startReview();
    var moved = AFTER.get(APPROACH) + "# Changed by another program\n";
    SwingUtilities.invokeAndWait(() ->
        review.confirmationForTest((plan, unsaved) -> {
          try {
            Files.writeString(site.resolve(APPROACH), moved);
          } catch (IOException failed) {
            throw new AssertionError(failed);
          }
          return true;
        }));
    run("proposal.reject");

    awaitSettled();
    assertTrue(onEdt(review::isOpen));
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertSaved(APPROACH, moved);
    assertTold(APPROACH + " changed on disk after Review showed it. Nothing was undone.");
  }

  @Test
  void reviewSaysWhatIsLeftAndReturnsAfterARestartWithoutTheConversation() throws Exception {
    startReview();
    assertProgress(0, 2);
    chooseFile(PLATFORM);
    run("review.accept-change");
    awaitState(() -> !review.busy() && pendingFiles().equals(List.of(APPROACH)), "one file left");
    assertProgress(1, 2);
    assertTold("Agent changes · 1 file to decide");

    closeWorkspace();
    openWindow();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("", agentText("agentTranscript").getText(), "the conversation is not restored");
      var pending = named(agent, "agentPendingReview");
      assertTrue(pending.isVisible());
      assertEquals(
          "Agent edits are ready to review.",
          WorkspaceTestSupport.component(pending, JTextComponent.class).getText());
    });
    run("proposal.review");
    awaitState(
        () ->
            review.pane().showingAgent()
                && !review.busy()
                && pendingFiles().equals(List.of(APPROACH)),
        "the pending review to come back");
    assertEquals(
        Map.of(PLATFORM, FileDecision.KEPT), onEdt(() -> review.proposal().decidedFiles()));
    assertProgress(1, 2);
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertSaved(APPROACH, AFTER.get(APPROACH));
  }

  private void assertProgress(int decided, int files) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var count =
          assertInstanceOf(JLabel.class, named(review.pane().component(), "agentDecidedCount"));
      var bar =
          assertInstanceOf(JProgressBar.class, named(review.pane().component(), "agentProgress"));
      var said = decided + " of " + files + " files decided";
      assertEquals(decided + " of " + files + " decided", count.getText());
      assertTrue(count.isVisible() && bar.isVisible());
      assertEquals(decided, bar.getValue());
      assertEquals(files, bar.getMaximum());
      assertEquals("Review progress", bar.getAccessibleContext().getAccessibleName());
      assertEquals(said, bar.getAccessibleContext().getAccessibleDescription());
    });
  }

  // ---- fixture ----

  private void openWindow() throws Exception {
    view = onEdt(this::workspace);
    review = proposals(view.proposals());
    agent = view.agentPanelForTest();
    SwingUtilities.invokeAndWait(() -> {
      // Review adopts the adapter's writes explicitly. Keep watcher delivery out of that ordering.
      view.stopWatchingSiteForTest();
      review.addressesForTest(new NoAddresses());
      review.noticeForTest(notice -> {});
      view.editorPanel().open(Path.of(PLATFORM));
    });
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(
        () ->
            Path.of(PLATFORM).equals(view.editorPanel().currentFile())
                && review.agentTurnUnavailableReason() == null,
        "the platform editor and its checkpoint controls");
  }

  private WorkspaceView workspace() throws IOException {
    StudioTheme.install(Theme.DARK);
    var runs = new MutationRuns();
    return WorkspaceView.of(DemoSite.openLocal(site))
        .preferences(preferences)
        .mutationRuns(runs)
        .engine(WorkspaceEngine.none())
        .build();
  }

  private void recordTurn(Path script) throws Exception {
    var eye = onEdt(() -> view.view3dPane().camera());
    var context =
        new AgentContext(
                "",
                PLATFORM,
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
                    site.resolve(PLATFORM).toString(), AFTER.get(PLATFORM),
                    site.resolve(APPROACH).toString(), AFTER.get(APPROACH))),
            text("I moved both."),
            reply(4, Map.of("stopReason", "end_turn"))));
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
                && !review.busy()
                && pendingFiles().size() == 2,
        "the agent’s saved edits in Review");
    assertSaved(PLATFORM, AFTER.get(PLATFORM));
    assertSaved(APPROACH, AFTER.get(APPROACH));
  }

  private void awaitSettled() throws Exception {
    awaitState(() -> !review.busy() && !view.editorPanel().writes().pending(), "Review to settle");
  }

  private List<String> pendingFiles() {
    return review.pane().files().pending().stream().map(FileDiff::path).toList();
  }

  private FileDiff selectedRow() {
    return review.pane().files().selectedRow();
  }

  private void chooseFile(String file) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      JList<?> rows =
          assertInstanceOf(JList.class, named(review.pane().component(), "proposalFiles"));
      for (int i = 0; i < rows.getModel().getSize(); i++) {
        if (((FileDiff) rows.getModel().getElementAt(i)).path().equals(file)) {
          rows.setSelectedIndex(i);
          return;
        }
      }
      throw new AssertionError("Missing review file " + file);
    });
  }

  private void openSource(String file) throws Exception {
    var path = Path.of(file);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(path, 1, 1));
    awaitState(
        () -> path.equals(view.editorPanel().currentFile()) && !view.editorPanel().comparing(),
        "the editor to open " + file);
  }

  private void typeAtEnd(String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      assertTrue(area.isEditable());
      area.setCaretPosition(area.getDocument().getLength());
      area.replaceSelection(text);
    });
  }

  private void save() throws Exception {
    var saved = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().saveCurrent(outcome -> saved.complete(null)));
    saved.get(10, TimeUnit.SECONDS);
  }

  private void assertEditor(String file, String text, boolean dirty) throws Exception {
    run("view.agent");
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(Path.of(file)));
      assertEquals(text, editor.currentText());
      assertEquals(dirty, editor.dirty());
    });
  }

  /// The builder's own typing is still the latest step in the editor's history.
  private void assertUndoRemoves(String file, String typed) throws Exception {
    run("view.agent");
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(Path.of(file)));
      var before = editor.currentText();
      assertTrue(editor.textCommands().undo());
      assertEquals(before.substring(0, before.length() - typed.length()), editor.currentText());
    });
  }

  private void assertTold(String expected) throws Exception {
    try {
      awaitState(() -> statusText().contains(expected), "the status bar to say: " + expected);
    } catch (AssertionError missing) {
      throw new AssertionError(missing.getMessage() + "\nStatus: " + onEdt(this::statusText));
    }
  }

  private String statusText() {
    var text = new StringBuilder();
    labels(view.statusBar(), text);
    return text.toString();
  }

  private static void labels(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null)
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) labels(child, text);
  }

  private void assertSaved(String file, String text) throws IOException {
    assertArrayEquals(text.getBytes(UTF_8), Files.readAllBytes(site.resolve(file)), file);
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

  /// The review needs no address evidence for these decisions.
  private static final class NoAddresses implements ReviewTestHooks.AddressSource {
    @Override
    public List<LanguageServer.Element> elements() {
      return List.of();
    }

    @Override
    public Optional<String> snapshot() {
      return Optional.of("none");
    }

    @Override
    public boolean ready() {
      return true;
    }

    @Override
    public CompletableFuture<WorkspaceClient.Members> members(
        LanguageServer.Element element, String snapshot) {
      return CompletableFuture.failedFuture(new IllegalStateException("No addresses"));
    }
  }
}
