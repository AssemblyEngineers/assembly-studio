package org.assemblyengine.studio.workspace;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.assemblyengine.studio.workspace.ScriptedAgent.text;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.stream.Collectors;
import javax.swing.AbstractButton;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotations;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentCollaborationReviewTest {
  private static final String PROMPT = "Move both legs and the east rail one block.";
  private static final String RESPONSE = "I moved the two legs and the east rail.";
  private static final CellMove NORTHEAST = new CellMove("northeast_leg", 41, 42, 99);
  private static final DesignFile PLATFORM =
      new DesignFile("platform.ae", List.of(NORTHEAST, new CellMove("northwest_leg", 35, 34, 99)));
  private static final DesignFile RAIL =
      new DesignFile("approach.ae", List.of(new CellMove("east_rail", 39, 40, 110)));

  @TempDir Path temporary;
  private Path site;
  private WorkspaceView view;
  private ProposalController review;
  private AgentPanel agent;

  @BeforeEach
  void openWorkspace() throws Exception {
    site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    for (var file : List.of(PLATFORM, RAIL))
      Files.writeString(site.resolve(file.path()), file.source(Version.BEFORE));
    var script = temporary.resolve("agent.jsonl");
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, false);
    preferences.setAgentCommand(ScriptedAgent.commandLine(script));
    view = onEdt(() -> workspace(preferences));
    review = view.proposals();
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
    recordTurn(script, preferences);
  }

  private WorkspaceView workspace(StudioPreferences preferences) throws IOException {
    StudioTheme.install(Theme.DARK);
    var runs = new MutationRuns();
    return new WorkspaceView(
        DemoSite.openLocal(site),
        path -> {},
        StudioTheme::switchTo,
        null,
        preferences,
        runs,
        new LocalCommandRuns(runs.ownership()),
        new SessionOperations(),
        LanguageStartup::forWorkspace,
        WorkspaceEngine.none());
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
      assertTrue(resume.isEnabled());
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
    });
    assertSaved(PLATFORM, Version.BEFORE);
    assertSaved(RAIL, Version.BEFORE);

    run("edit.redo-workspace-edit");
    awaitClosed();
    assertSaved(PLATFORM, Version.AFTER);
    assertSaved(RAIL, Version.BEFORE);
    assertEquals(Map.of(), onEdt(() -> review.proposal().decidedFiles()));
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
      JList<?> rows = assertInstanceOf(JList.class, named(review.pane(), "proposalFiles"));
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
    return review.pane().proposalFiles.pending().stream().map(FileDiff::path).toList();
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
  private record Binding(Set<String> movedFiles) implements ReviewAddresses.Source {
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
