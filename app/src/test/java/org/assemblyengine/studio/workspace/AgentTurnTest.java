package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import javax.swing.text.DocumentFilter;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.FakeAgent;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.agent.AgentTestHooks;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Timeout(30)
class AgentTurnTest {
  private static final String BEFORE = "# Before\nsite = {}\n";
  private static final String SAVED = "# Saved before the turn\nsite = {}\n";
  private static final String AFTER = "# Changed by the agent\nsite = {}\n";
  private static final String RECEIPT = "r-000000000001";
  private static final Path RECEIPT_FIXTURE =
      Path.of(
          "src/test/resources/contracts/receipt-store/rolled-back/receipts",
          RECEIPT,
          "receipt.json");

  @TempDir Path temporary;
  private Path site;
  private Path script;
  private StudioPreferences preferences;
  private WorkspaceView view;
  private AgentPanel pane;
  private String context;

  @BeforeEach
  void openWorkspace() throws Exception {
    temporary = temporary.toRealPath();
    site = Files.createDirectories(temporary.resolve("site"));
    Files.writeString(site.resolve("site.ae"), BEFORE);
    script = temporary.resolve("agent.jsonl");
    Files.writeString(script, "");
    preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    var argv =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            location(FakeAgent.class) + File.pathSeparator + location(Json.class),
            FakeAgent.class.getName(),
            script.toString());
    preferences.setAgentCommand(
        argv.stream().map(arg -> "\"" + arg + "\"").collect(Collectors.joining(" ")));
    openWindow(Theme.DARK);
  }

  private void openWindow(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view = WorkspaceView.of(DemoSite.openLocal(site)).preferences(preferences).build();
      pane = find(view, AgentPanel.class);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    await(() -> proposals(view.proposals()).proposal() != null);
    SwingUtilities.invokeAndWait(this::expectedContext);
  }

  private void expectedContext() {
    var camera = view.view3dPane().camera();
    context =
        new AgentContext(
                "",
                "site.ae",
                List.of(
                    camera.x(),
                    camera.y(),
                    camera.z(),
                    camera.yaw(),
                    camera.pitch(),
                    camera.distance()),
                List.of(),
                Annotations.file(site).toString())
            .text();
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void confirmedQuitCompletesWithAnAgentWaitingForItsCheckpoint() throws Exception {
    fixture(List.of());
    var checkpointStarted = new CountDownLatch(1);
    var releaseCheckpoint = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              checkpointStarted.countDown();
              releaseCheckpoint.await();
              throw new IOException("No compiled cells");
            }));
    openSession();
    send("Wait for the checkpoint\nThen inspect the site");
    try {
      assertTrue(checkpointStarted.await(5, TimeUnit.SECONDS));
      await(() -> area("agentState").getText().contains("Taking a checkpoint"));
      var completed = new CompletableFuture<Void>();
      SwingUtilities.invokeAndWait(() -> {
        var quit = new QuitCoordinator();
        quit.register(done -> view.prepareQuit(done, view::dispose));
        quit.requestQuit(
            () -> completed.complete(null),
            () ->
                completed.completeExceptionally(
                    new AssertionError("Confirmed quit was cancelled")));
      });
      completed.get(10, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(
          () -> assertEquals("This site is closed.", view.unavailableReason("agent.start")));
    } finally {
      releaseCheckpoint.countDown();
    }
  }

  @Test
  void aReconnectedAgentWaitsForTheStoppedConversationsCheckpoint() throws Exception {
    var checkpointStarted = new CountDownLatch(1);
    var releaseCheckpoint = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              checkpointStarted.countDown();
              releaseCheckpoint.await();
              throw new IOException("No compiled cells");
            }));
    fixture(
        List.of(
            prompt(4, "Inspect the replacement"),
            checkpoint(BEFORE),
            text("Replacement inspected"),
            reply(4, "end_turn")));
    openSession();
    send("Abandoned message");
    try {
      assertTrue(checkpointStarted.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> view.run("agent.stop"));
      // The new process gives Studio the same session ID while the original checkpoint is pending.
      openSession();
      SwingUtilities.invokeAndWait(() -> {
        area("agentComposer").setText("Inspect the replacement");
        assertEquals("Wait for this turn to finish.", pane.unavailableReason("agent.send"));
      });
    } finally {
      releaseCheckpoint.countDown();
    }

    await(() -> pane.unavailableReason("agent.send") == null);
    SwingUtilities.invokeAndWait(() -> assertFalse(view.proposals().isOpen()));
    send("Inspect the replacement");
    await(() -> transcript().contains("Replacement inspected"));
    settled();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(transcript().contains("Abandoned message"));
      assertFalse(view.proposals().isOpen());
    });
  }

  @Test
  void checkpointCompletionSurvivesAFailingUiObserver() throws Exception {
    var started = new AtomicReference<CompletableFuture<ProposalController.AgentTurn>>();
    var finished = new AtomicReference<CompletableFuture<String>>();
    SwingUtilities.invokeAndWait(() -> {
      view.onStateChanged(() -> {
        throw new NullPointerException("Broken Swing observer");
      });
      started.set(view.proposals().prepareAgentTurn());
    });
    try {
      var turn = started.get().get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(
          () -> finished.set(proposals(view.proposals()).finishAgentTurn(turn)));
      assertEquals(
          "No design file changes from this turn.", finished.get().get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.proposals().isOpen());
        assertFalse(proposals(view.proposals()).busy());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> view.onStateChanged(() -> {}));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void streamedTextAndCheckpointTurnsStayOnEdtAndSurviveTextViewFailure(Theme theme)
      throws Exception {
    if (theme != Theme.DARK) {
      SwingUtilities.invokeAndWait(view::dispose);
      openWindow(theme);
    }
    var messages = List.of("Turn 0", "Turn 1", "Turn 2\nRead site.ae.\nExplain the findings.");
    fixture(streamedTurns(messages));
    var probe = new StreamProbe();
    SwingUtilities.invokeAndWait(probe::start);
    try {
      openSession();
      for (int turn = 0; turn < messages.size(); turn++) {
        send(messages.get(turn));
        settled();
        int completed = turn;
        await(() -> transcript().contains("Reply for turn " + completed));
        SwingUtilities.invokeAndWait(() -> {
          assertNull(view.unavailableReason("agent.stop"));
          assertFalse(view.proposals().isOpen());
        });
      }
      await(() -> transcript().contains("Trailing stream 2/19"));
      SwingUtilities.invokeAndWait(probe::assertSessionSurvived);
      SwingUtilities.invokeAndWait(probe::stop);
      ReviewScreenshotTest.shoot("agent-display-error", theme, pane, new Dimension(440, 760));
      SwingUtilities.invokeAndWait(() -> {
        ((JButton) named(pane, "agentShowTranscript")).doClick();
        assertTrue(area("agentTranscript").isVisible());
        assertNull(view.unavailableReason("agent.stop"));
      });
    } finally {
      SwingUtilities.invokeAndWait(probe::stop);
    }
  }

  private List<Map<String, Object>> streamedTurns(List<String> messages) {
    var tail = new ArrayList<Map<String, Object>>();
    for (int turn = 0; turn < messages.size(); turn++) {
      tail.add(prompt(4 + turn, messages.get(turn)));
      tail.add(checkpoint(BEFORE));
      for (int call = 0; call < 40; call++) {
        var id = "tool-" + turn + "-" + call;
        tail.add(tool(id, "tool_call", "pending"));
        tail.add(text("Stream " + turn + "/" + call + " " + "wrapped text ".repeat(20) + "\n"));
        tail.add(tool(id, "tool_call_update", "completed"));
      }
      tail.add(text("Reply for turn " + turn + "\n"));
      tail.add(reply(4 + turn, "end_turn"));
      for (int late = 0; late < 20; late++)
        tail.add(text("Trailing stream " + turn + "/" + late + "\n"));
    }
    return tail;
  }

  private final class StreamProbe {
    private final AtomicBoolean offEdt = new AtomicBoolean();
    private final AtomicBoolean reentrant = new AtomicBoolean();
    private final AtomicBoolean viewFailure = new AtomicBoolean();
    private Timer timer;
    private int layouts;

    void start() {
      for (var name :
          List.of(
              "agentTranscript",
              "agentState",
              "agentComposer",
              "agentReceiptNotice",
              "agentDiscovery",
              "agentLocation")) observeDocumentThread(area(name), offEdt);
      observeComposerEdits();
      failTranscriptViewOnce();
      var image = new BufferedImage(440, 760, BufferedImage.TYPE_INT_RGB);
      timer = new Timer(1, event -> paintLayout(image));
      timer.start();
    }

    private void observeComposerEdits() {
      var composer = area("agentComposer");
      var notifying = new AtomicBoolean();
      ((AbstractDocument) composer.getDocument())
          .setDocumentFilter(
              new DocumentFilter() {
                @Override
                public void replace(
                    FilterBypass bypass,
                    int offset,
                    int length,
                    String text,
                    AttributeSet attributes)
                    throws BadLocationException {
                  notifying.set(true);
                  try {
                    super.replace(bypass, offset, length, text, attributes);
                  } finally {
                    notifying.set(false);
                  }
                }
              });
      composer.addPropertyChangeListener(
          "editable",
          event -> {
            if (notifying.get()) reentrant.set(true);
          });
    }

    private void failTranscriptViewOnce() {
      area("agentTranscript")
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent event) {
                  if (event.getDocument().getLength() > 12000
                      && viewFailure.compareAndSet(false, true))
                    throw new NullPointerException(
                        "Cannot invoke javax.swing.text.View.getParent() because child is null");
                }

                @Override
                public void removeUpdate(DocumentEvent event) {}

                @Override
                public void changedUpdate(DocumentEvent event) {}
              });
    }

    private void paintLayout(BufferedImage image) {
      pane.setSize(440 + layouts % 2, 760);
      layoutTextTree(pane);
      var graphics = image.createGraphics();
      try {
        pane.printAll(graphics);
      } finally {
        graphics.dispose();
      }
      layouts++;
    }

    void assertSessionSurvived() {
      assertFalse(offEdt.get(), "all text documents mutate on EDT, including checkpoint callbacks");
      assertFalse(reentrant.get(), "document notifications must not change editor UI state");
      assertTrue(viewFailure.get(), "the streamed transcript exercised a rendering exception");
      assertTrue(named(pane, "agentDisplayNotice").isVisible());
      assertTrue(layouts > 0, "wrapped views laid out while the protocol and checkpoint worked");
      assertTrue(transcript().contains("Stream 0/0"));
      assertTrue(transcript().contains("Reply for turn 2"));
      assertNull(view.unavailableReason("agent.stop"), "the original session is still open");
    }

    void stop() {
      timer.stop();
    }
  }

  private static void observeDocumentThread(JTextArea area, AtomicBoolean offEdt) {
    var listener =
        new DocumentListener() {
          private void observed() {
            if (!SwingUtilities.isEventDispatchThread()) offEdt.set(true);
          }

          public void insertUpdate(DocumentEvent event) {
            observed();
          }

          public void removeUpdate(DocumentEvent event) {
            observed();
          }

          public void changedUpdate(DocumentEvent event) {
            observed();
          }
        };
    area.getDocument().addDocumentListener(listener);
    area.addPropertyChangeListener(
        "document",
        event -> {
          if (!SwingUtilities.isEventDispatchThread()) offEdt.set(true);
          ((Document) event.getNewValue()).addDocumentListener(listener);
        });
  }

  private static void layoutTextTree(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutTextTree(child);
  }

  private static Map<String, Object> tool(String id, String kind, String status) {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/update",
            "params",
            Map.of(
                "sessionId",
                "s",
                "update",
                Map.of(
                    "sessionUpdate",
                    kind,
                    "toolCallId",
                    id,
                    "name",
                    "Bash",
                    "title",
                    "List site files",
                    "status",
                    status,
                    "rawInput",
                    Map.of("command", "ls")))));
  }

  @Test
  void savesAndCheckpointsBeforePromptThenOpensChangedDesignForReview() throws Exception {
    fixture(
        List.of(
            prompt(4, "Change design"),
            checkpoint(SAVED),
            Map.of("write", Map.of("site.ae", AFTER)),
            text("Done"),
            reply(4, "end_turn")));
    openSession();
    SwingUtilities.invokeAndWait(() -> {
      selectedArea().setText(SAVED);
      view.run("view.agent");
      assertTrue(view.proposals().agentTaskSelected());
    });
    send("Change design");
    settled();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.proposals().isOpen());
      var checkpoint = proposals(view.proposals()).proposal().checkpoint().orElseThrow();
      assertEquals(
          List.of("site.ae"),
          proposals(view.proposals()).review().files().stream().map(file -> file.path()).toList());
      var diff = proposals(view.proposals()).review().files().getFirst();
      assertEquals(SAVED, diff.before(), "Review starts from the builder’s saved edits");
      assertEquals(AFTER, diff.after(), "Review compares only what the agent wrote next");
      assertTrue(proposals(view.proposals()).pane().component().isVisible());
      assertTrue(transcript().toLowerCase(Locale.ROOT).contains("ready for review"));
      try {
        assertEquals(SAVED, Files.readString(checkpoint.stored("site.ae")));
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    });
    assertEquals(AFTER, Files.readString(site.resolve("site.ae")));
  }

  @Test
  void noChangeDropsOnlyTheUnusedCheckpointAndLeavesSiteFilesAlone() throws Exception {
    fixture(
        List.of(
            prompt(4, "Inspect"), checkpoint(BEFORE), text("No changes"), reply(4, "end_turn")));
    openSession();
    send("Inspect");
    settled();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(view.proposals().isOpen());
      assertPreviewBesideEditor();
      assertTrue(proposals(view.proposals()).proposal().checkpoint().isEmpty());
      assertNull(proposals(view.proposals()).review());
    });
    assertEquals(BEFORE, Files.readString(site.resolve("site.ae")));
    try (var files = Files.walk(preferences.checkpointsDirectory())) {
      assertFalse(files.anyMatch(file -> file.getFileName().toString().equals("manifest.json")));
    }
  }

  @Test
  void theAgentIsToldWhichFilesStudioCanNotRestore() throws Exception {
    var target = Files.writeString(temporary.resolve("elsewhere.aekit"), "elsewhere");
    var link = site.resolve("data/kits/link.aekit");
    Files.createDirectories(link.getParent());
    Files.createSymbolicLink(link, target);
    fixture(
        List.of(
            blocks(
                4,
                "Assembly Studio can’t restore these files if you change them. Leave them as they"
                    + " are:\ndata/kits/link.aekit (it is a link)",
                context,
                "Inspect"),
            text("No changes"),
            reply(4, "end_turn")));
    openSession();
    send("Inspect");
    settled();
    await(() ->
        ((JLabel) ExtensionUiFixture.named(view, "statusMessage"))
            .getText()
            .contains("Studio can’t restore data/kits/link.aekit (it is a link)."));
  }

  @Test
  void authenticationFailureWithNoChangesCreatesNoProposal() throws Exception {
    fixture(
        List.of(
            prompt(4, "Inspect"),
            checkpoint(BEFORE),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    4,
                    "error",
                    Map.of("code", -32000, "message", "Authentication required")))));
    openSession();
    send("Inspect");
    await(() -> named(pane, "agentProblemDetailsOutput") != null && !view.proposals().isOpen());
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(area("agentProblemDetailsOutput").getText().contains("Authentication required"));
      assertFalse(view.proposals().isOpen());
    });
  }

  @Test
  void changesBeforeAnErrorStillBecomeReviewable() throws Exception {
    fixture(
        List.of(
            prompt(4, "Change design"),
            Map.of("write", Map.of("site.ae", AFTER)),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    4,
                    "error",
                    Map.of("code", -32000, "message", "Tool failed")))));
    openSession();
    send("Change design");
    settled();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.proposals().isOpen());
      assertEquals(AFTER, proposals(view.proposals()).review().files().getFirst().after());
    });
  }

  @Test
  void stdoutLossLeavesReviewAndTheNextTurnWaitingForExit() throws Exception {
    var closeOutput = temporary.resolve("close-output");
    var finishWriting = temporary.resolve("finish-writing");
    var secondFile = site.resolve("second.ae");
    fixture(
        List.of(
            prompt(4, "Change two files"),
            checkpoint(BEFORE),
            Map.of("write", Map.of("site.ae", AFTER)),
            requestPermission(),
            Map.of("awaitFile", closeOutput.toString()),
            Map.of("closeStdoutUntil", finishWriting.toString()),
            Map.of("write", Map.of("second.ae", "# Second edit\n")),
            Map.of("exit", 0)));
    openSession();
    send("Change two files");
    await(() -> AgentTestHooks.waitingPermissions(pane) == 1);

    var reviewStarted = new CompletableFuture<Boolean>();
    var releaseReview = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              reviewStarted.complete(Files.exists(secondFile));
              releaseReview.await();
              throw new IOException("No compiled cells");
            }));
    try {
      Files.createFile(closeOutput);
      await(() ->
          AgentTestHooks.waitingPermissions(pane) == 0
              && named(pane, "agentProblemDetailsOutput") != null);
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view.unavailableReason("agent.stop"));
        assertEquals("No agent turn is running.", view.unavailableReason("agent.cancel"));
        assertNotNull(view.unavailableReason("agent.allow"));
        assertTrue(view.proposals().agentOwnsDisk());
        assertNull(proposals(view.proposals()).review());
      });
      assertThrows(
          TimeoutException.class,
          () -> reviewStarted.get(500, TimeUnit.MILLISECONDS),
          "Review must wait while the process can still write");

      Files.createFile(finishWriting);
      assertTrue(reviewStarted.get(5, TimeUnit.SECONDS), "The second write must precede Review");
      fixture(List.of(prompt(4, "Inspect"), text("Replacement inspected"), reply(4, "end_turn")));
      openSession();
      SwingUtilities.invokeAndWait(() -> {
        area("agentComposer").setText("Inspect");
        assertEquals("Wait for this turn to finish.", pane.unavailableReason("agent.send"));
      });
    } finally {
      releaseReview.countDown();
    }

    await(() -> pane.unavailableReason("agent.send") == null);
    SwingUtilities.invokeAndWait(() ->
        assertEquals(
            List.of("second.ae", "site.ae"),
            proposals(view.proposals()).review().files().stream()
                .map(file -> file.path())
                .sorted()
                .toList()));
    send("Inspect");
    await(() -> transcript().contains("Replacement inspected"));
    settled();
  }

  private static Map<String, Object> requestPermission() {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            11,
            "method",
            "session/request_permission",
            "params",
            Map.of(
                "sessionId",
                "s",
                "toolCall",
                Map.of("toolCallId", "tool-11", "title", "Read site files"),
                "options",
                List.of(
                    Map.of("optionId", "allow", "name", "Allow", "kind", "allow_once"),
                    Map.of("optionId", "reject", "name", "Reject", "kind", "reject_once")))));
  }

  @Test
  void cancelledTurnKeepsChangesReadyForReview() throws Exception {
    fixture(
        List.of(
            prompt(4, "Change design"),
            Map.of("write", Map.of("site.ae", AFTER)),
            text("Edit ready"),
            cancel(),
            reply(4, "cancelled")));
    openSession();
    send("Change design");
    await(() -> transcript().contains("Edit ready"));
    SwingUtilities.invokeAndWait(() -> {
      assertPreviewBesideEditor();
      view.run("agent.cancel");
    });
    settled();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.proposals().isOpen());
      assertPreviewBesideEditor();
      assertEquals(AFTER, proposals(view.proposals()).review().files().getFirst().after());
    });
  }

  private void assertPreviewBesideEditor() {
    view.setSize(1440, 900);
    layoutTextTree(view);
    var split = (JSplitPane) SwingUtilities.getAncestorOfClass(JSplitPane.class, view.view3dPane());
    assertEquals(JSplitPane.HORIZONTAL_SPLIT, split.getOrientation());
    assertTrue(SwingUtilities.isDescendingFrom(view.editorPanel(), split.getLeftComponent()));
    assertTrue(SwingUtilities.isDescendingFrom(view.view3dPane(), split.getRightComponent()));
  }

  @Test
  void sendBackBecomesTheNextPromptAndKeepsTheOriginalCheckpointAndDraft() throws Exception {
    fixture(
        List.of(
            prompt(4, "Change design"),
            checkpoint(BEFORE),
            Map.of("write", Map.of("site.ae", AFTER)),
            reply(4, "end_turn"),
            Map.of(
                "expectPrompt",
                Map.of(
                    "id",
                    5,
                    "context",
                    context,
                    "contains",
                    List.of(
                        "Review comments",
                        "\"checkpoint\":1",
                        "\"note\":\"Meet the deck\"",
                        "\"file\":\"site.ae\"",
                        "\"line\":1",
                        "\"element\":null",
                        "\"at\":null"))),
            text("Review handled"),
            reply(5, "end_turn")));
    openSession();
    send("Change design");
    settled();
    var checkpoint = new AtomicReference<Long>();
    SwingUtilities.invokeAndWait(() -> {
      checkpoint.set(proposals(view.proposals()).proposal().checkpoint().orElseThrow().id());
      area("agentComposer").setText("Keep my draft");
      proposals(view.proposals()).pane().tabs().setSelectedIndex(1);
      proposals(view.proposals()).pane().selectFile("site.ae");
      proposals(view.proposals()).pane().commentArea().setText("Meet the deck");
      view.run("proposal.send-back");
    });
    await(() -> transcript().contains("Review handled"));
    await(() -> view.unavailableReason("agent.send") == null);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          checkpoint.get().longValue(),
          proposals(view.proposals()).proposal().checkpoint().orElseThrow().id());
      assertEquals("Keep my draft", area("agentComposer").getText());
      assertTrue(view.proposals().isOpen());
    });
    assertEquals("Meet the deck", Annotations.read(site).getFirst().note());
  }

  @Test
  void sendBackWithoutASessionKeepsCommentsAndExplainsWhereTheyAre() throws Exception {
    var prepared = new AtomicReference<CompletableFuture<ProposalController.AgentTurn>>();
    SwingUtilities.invokeAndWait(() -> prepared.set(view.proposals().prepareAgentTurn()));
    var turn = prepared.get().get(20, TimeUnit.SECONDS);
    Files.writeString(site.resolve("site.ae"), AFTER);
    SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).finishAgentTurn(turn));
    await(() ->
        proposals(view.proposals()).review() != null
            && !proposals(view.proposals()).review().files().isEmpty());
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals()).pane().commentArea().setText("Explain this design");
      view.run("proposal.send-back");
    });
    await(() -> transcript().contains("saved the review comments in the annotations file"));
    assertEquals("Explain this design", Annotations.read(site).getFirst().note());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void newReceiptIsProminentWhileATurnIsStillWorking(Theme theme) throws Exception {
    if (theme != Theme.DARK) {
      SwingUtilities.invokeAndWait(view::dispose);
      openWindow(theme);
    }
    fixture(
        List.of(
            prompt(4, "Apply"),
            Map.of(
                "write",
                Map.of("receipts/" + RECEIPT + "/receipt.json", Files.readString(RECEIPT_FIXTURE))),
            text("Applied"),
            cancel(),
            reply(4, "cancelled")));
    openSession();
    send("Apply");
    await(() ->
        area("agentReceiptNotice").isVisible()
            && area("agentReceiptDetailsOutput").getText().contains(RECEIPT));
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason("agent.cancel"));
      assertTrue(
          transcript().contains("A new Apply or Roll back was recorded during the agent turn."));
      assertTrue(
          area("agentReceiptNotice")
              .getText()
              .contains("does not prove what changed in the world"));
      assertTrue(
          area("agentReceiptNotice").getText().contains("Check the world before applying again"));
    });
    ReviewScreenshotTest.shoot("agent-receipt", theme, pane, new Dimension(440, 760));
    SwingUtilities.invokeAndWait(() -> view.run("agent.cancel"));
    settled();
    SwingUtilities.invokeAndWait(() -> assertFalse(view.proposals().isOpen()));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void attachedPinIsNamedAndSentWithItsCoordinates(Theme theme) throws Exception {
    if (theme != Theme.DARK) {
      SwingUtilities.invokeAndWait(view::dispose);
      openWindow(theme);
    }
    var notes = find(view, AnnotationsPanel.class);
    var created = new AtomicReference<CompletableFuture<Annotation>>();
    SwingUtilities.invokeAndWait(() ->
        created.set(
            AnnotationsTestHooks.addAt(notes, new Annotation.Position(4, 69, 8), "Platform edge")));
    var note = created.get().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(notes, note.id());
      expectedContext();
    });
    fixture(
        List.of(
            Map.of(
                "expect",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    4,
                    "method",
                    "session/prompt",
                    "params",
                    Map.of(
                        "sessionId",
                        "s",
                        "prompt",
                        List.of(
                            Map.of("type", "text", "text", context),
                            Map.of("type", "text", "text", "4 69 8: Platform edge"),
                            Map.of("type", "text", "text", "Check this edge"))))),
            text("Reading the marked edge"),
            cancel(),
            reply(4, "cancelled")));
    openSession();
    ReviewScreenshotTest.shoot("agent-compose", theme, pane, new Dimension(320, 270));
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(notes, note.id());
      view.run("agent.attach-annotation");
      area("agentComposer").setText("Check this edge");
      assertTrue(
          ((JLabel) named(pane, "attachedAnnotation")).getText().startsWith("Note at 4, 69, 8"));
      assertTrue(
          ((JComponent) named(pane, "agentAttachment:" + note.id()))
              .getToolTipText()
              .equals("4 69 8: Platform edge"),
          "the chip shows exactly what is sent");
      view.run("agent.remove-annotation");
      assertNotNull(view.unavailableReason("agent.remove-annotation"));
      view.run("agent.attach-annotation");
    });
    ReviewScreenshotTest.shoot("agent-attachment", theme, pane, new Dimension(440, 400));
    send("Check this edge");
    await(() -> transcript().contains("Reading the marked edge"));
    ReviewScreenshotTest.shoot("agent-working", theme, pane, new Dimension(440, 500));
    SwingUtilities.invokeAndWait(() -> view.run("agent.cancel"));
    settled();
  }

  @Test
  void anotherSelectionNeverReplacesAnAttachedNoteAndAChangedNoteOffersARefresh() throws Exception {
    var notes = find(view, AnnotationsPanel.class);
    var first = addNote(notes, 4, 69, 8, "Platform edge");
    var second = addNote(notes, 9, 70, 2, "Pillar base");
    fixture(List.of());
    openSession();
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(notes, first.id());
      view.run("agent.attach-annotation");
      AnnotationsTestHooks.select(notes, second.id());
      assertNotNull(named(pane, "agentAttachment:" + first.id()), "the first note stays attached");
      assertNull(named(pane, "agentAttachment:" + second.id()), "a selection attaches nothing");
      view.run("agent.attach-annotation");
      assertNotNull(named(pane, "agentAttachment:" + first.id()));
      assertNotNull(
          named(pane, "agentAttachment:" + second.id()), "attaching adds, never replaces");
      assertEquals(
          "Every annotation is already attached.",
          view.unavailableReason("agent.attach-annotation"));
    });
    SwingUtilities.invokeAndWait(() -> {
      try {
        Annotations.edit(site, first, first.at(), "Platform edge, now with a rail");
      } catch (IOException failure) {
        throw new AssertionError(failure);
      }
      AnnotationsTestHooks.refresh(notes);
    });
    await(() -> {
      var problem = named(pane, "agentAttachmentProblem");
      return problem instanceof JTextArea said
          && said.getText().contains("changed after you attached");
    });
    SwingUtilities.invokeAndWait(() -> {
      area("agentComposer").setText("Check both");
      assertEquals(AgentTestHooks.STALE_REASON, pane.unavailableReason("agent.send"));
      assertTrue(
          ((JComponent) named(pane, "agentAttachment:" + first.id()))
              .getToolTipText()
              .equals("4 69 8: Platform edge"),
          "what would be sent is still what was attached");
      ((JButton) named(pane, "agentRefreshAttachment")).doClick();
      assertNull(pane.unavailableReason("agent.send"));
      assertTrue(
          ((JComponent) named(pane, "agentAttachment:" + first.id()))
              .getToolTipText()
              .endsWith("now with a rail"));
    });
  }

  @Test
  void leavingAndReturningFindsTheSameConversationDraftAndAttachments() throws Exception {
    var notes = find(view, AnnotationsPanel.class);
    var note = addNote(notes, 4, 69, 8, "Platform edge");
    fixture(
        List.of(prompt(4, "Say something long"), text("The reply, in full"), reply(4, "end_turn")));
    openSession();
    send("Say something long");
    await(() -> transcript().contains("The reply, in full"));
    settled();
    SwingUtilities.invokeAndWait(() -> {
      area("agentComposer").setText("A draft I have not sent");
      AnnotationsTestHooks.select(notes, note.id());
      view.run("agent.attach-annotation");
      view.run("view.agent");
    });
    SwingUtilities.invokeAndWait(() -> view.run("view.agent"));
    SwingUtilities.invokeAndWait(() -> {
      assertSame(pane, find(view, AgentPanel.class), "the same pane comes back");
      assertEquals("A draft I have not sent", area("agentComposer").getText());
      assertNotNull(named(pane, "agentAttachment:" + note.id()));
      assertTrue(transcript().contains("The reply, in full"), "the same conversation is there");
    });
  }

  @Test
  void stoppingAfterAnEditKeepsItAndOneRouteLeadsToReview() throws Exception {
    fixture(
        List.of(
            prompt(4, "Change design"),
            checkpoint(BEFORE),
            Map.of("write", Map.of("site.ae", AFTER)),
            editCall(),
            text("Edit made"),
            cancel(),
            reply(4, "cancelled")));
    openSession();
    send("Change design");
    await(() -> transcript().contains("Edit made"));
    SwingUtilities.invokeAndWait(() -> {
      assertNull(named(pane, "agentTurnNote"), "no paragraph stands in the pane while it runs");
      assertNull(view.unavailableReason("agent.cancel"));
      view.run("agent.cancel");
    });
    settled();
    await(() -> view.proposals().isOpen() && named(pane, "agentReviewEdits") != null);
    assertEquals(AFTER, Files.readString(site.resolve("site.ae")), "the edit stays in the file");
    SwingUtilities.invokeAndWait(() -> {
      var route = (JButton) named(pane, "agentReviewEdits");
      assertTrue(route.isVisible());
      assertEquals(1, countNamed(pane, "agentReviewEdits"), "there is one route to review");
      assertNotNull(named(pane, "agentTurnSummary"));
      assertEquals("Review 1 file", route.getText(), "the button counts the files it opens");
      assertNotNull(named(pane, "agentTurnCheckpoint"), "and says a checkpoint came first");
      assertNotNull(named(pane, "agentCall:edit-1"), "the edit is a step of its own above it");
      assertTrue(area("agentPendingReview").getText().contains("review"), "review's own words");
    });
  }

  private static Map<String, Object> editCall() {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/update",
            "params",
            Map.of(
                "sessionId",
                "s",
                "update",
                Map.of(
                    "sessionUpdate",
                    "tool_call",
                    "toolCallId",
                    "edit-1",
                    "name",
                    "Edit",
                    "kind",
                    "edit",
                    "title",
                    "Edit site.ae",
                    "status",
                    "completed",
                    "rawInput",
                    Map.of("file_path", "site.ae")))));
  }

  private static int countNamed(Container root, String name) {
    int count = 0;
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) count++;
      if (child instanceof Container nested) count += countNamed(nested, name);
    }
    return count;
  }

  /// The draft hears a changed note from the notes panel, not from its once-a-second comparison, so
  /// the change is said before that comparison could first run.
  @Test
  void aChangedNoteIsSaidAsSoonAsTheNotesPanelReadsIt() throws Exception {
    var notes = find(view, AnnotationsPanel.class);
    var note = addNote(notes, 4, 69, 8, "Platform edge");
    fixture(List.of());
    openSession();
    var attached = new AtomicLong();
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(notes, note.id());
      view.run("agent.attach-annotation");
      attached.set(System.nanoTime());
      try {
        Annotations.edit(site, note, note.at(), "Platform edge, now with a rail");
      } catch (IOException failure) {
        throw new AssertionError(failure);
      }
      AnnotationsTestHooks.refresh(notes);
    });
    await(() -> named(pane, "agentAttachmentProblem") instanceof JTextArea);
    long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - attached.get());
    assertTrue(elapsed < 1_000, "said after " + elapsed + " ms, as the timer would");
  }

  private Annotation addNote(AnnotationsPanel notes, int x, int y, int z, String words)
      throws Exception {
    var created = new AtomicReference<CompletableFuture<Annotation>>();
    SwingUtilities.invokeAndWait(() ->
        created.set(AnnotationsTestHooks.addAt(notes, new Annotation.Position(x, y, z), words)));
    return created.get().get(5, TimeUnit.SECONDS);
  }

  @Test
  void finalReceiptScanDoesNotDependOnThePollingTimer() throws Exception {
    fixture(
        List.of(
            prompt(4, "Apply"),
            Map.of(
                "write",
                Map.of("receipts/" + RECEIPT + "/receipt.json", Files.readString(RECEIPT_FIXTURE))),
            reply(4, "end_turn")));
    openSession();
    send("Apply");
    settled();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(area("agentReceiptDetailsOutput").getText().contains(RECEIPT));
      assertEquals(1, transcript().split("Record " + RECEIPT, -1).length - 1);
      assertFalse(view.proposals().isOpen());
    });
  }

  private void openSession() throws Exception {
    await(() -> view.unavailableReason("agent.start") == null);
    SwingUtilities.invokeAndWait(() -> view.run("agent.start"));
    await(() -> area("agentState").getText().equals("Ready"));
  }

  private void send(String message) throws Exception {
    SwingUtilities.invokeAndWait(() -> area("agentComposer").setText(message));
    await(() -> view.unavailableReason("agent.send") == null);
    SwingUtilities.invokeAndWait(() -> view.run("agent.send"));
  }

  private void settled() throws Exception {
    SwingUtilities.invokeAndWait(() -> area("agentComposer").setText("Next message"));
    await(() -> view.unavailableReason("agent.send") == null);
  }

  private void await(BooleanSupplier condition) throws Exception {
    var completed = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      var check =
          (Runnable)
              () -> {
                if (condition.getAsBoolean()) completed.complete(null);
              };
      view.onStateChanged(check);
      check.run();
    });
    try {
      completed.get(10, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      var detail = new AtomicReference<String>();
      SwingUtilities.invokeAndWait(
          () -> detail.set(area("agentState").getText() + "\n" + transcript()));
      throw new AssertionError(detail.get(), timeout);
    }
  }

  private void fixture(List<Map<String, Object>> tail) throws Exception {
    var entries = new ArrayList<Map<String, Object>>();
    entries.add(
        expect(
            1,
            "initialize",
            Map.of(
                "protocolVersion",
                1,
                "clientCapabilities",
                Map.of(
                    "fs", Map.of("readTextFile", false, "writeTextFile", false), "terminal", false),
                "clientInfo",
                Map.of("name", "assembly-studio", "title", "Assembly Studio", "version", "1"))));
    entries.add(
        Map.of("send", Map.of("jsonrpc", "2.0", "id", 1, "result", Map.of("protocolVersion", 1))));
    // The window has no engine in these tests, as the context above says.
    var policy = AgentPolicy.of(site, null, AgentPolicy.secrets(preferences));
    entries.add(
        expect(
            2,
            "session/new",
            Map.of("cwd", site.toString(), "mcpServers", List.of(), "_meta", policy.meta())));
    entries.add(
        Map.of("send", Map.of("jsonrpc", "2.0", "id", 2, "result", Map.of("sessionId", "s"))));
    entries.add(expect(3, "session/set_mode", Map.of("sessionId", "s", "modeId", "default")));
    entries.add(Map.of("send", Map.of("jsonrpc", "2.0", "id", 3, "result", Map.of())));
    entries.add(ScriptedAgent.instructions(policy));
    entries.addAll(tail);
    Files.write(script, entries.stream().map(Json::encode).toList());
  }

  private Map<String, Object> checkpoint(String text) {
    return Map.of(
        "checkpoint", Map.of("root", preferences.checkpointsDirectory().toString(), "text", text));
  }

  private Map<String, Object> prompt(int id, String message) {
    return blocks(id, context, message);
  }

  private static Map<String, Object> blocks(int id, String... blocks) {
    return expect(
        id,
        "session/prompt",
        Map.of(
            "sessionId",
            "s",
            "prompt",
            Stream.of(blocks).map(block -> Map.of("type", "text", "text", block)).toList()));
  }

  private static Map<String, Object> expect(int id, String method, Map<String, Object> params) {
    return Map.of("expect", Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
  }

  private static Map<String, Object> reply(int id, String reason) {
    return Map.of(
        "send", Map.of("jsonrpc", "2.0", "id", id, "result", Map.of("stopReason", reason)));
  }

  private static Map<String, Object> text(String text) {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/update",
            "params",
            Map.of(
                "sessionId",
                "s",
                "update",
                Map.of(
                    "sessionUpdate",
                    "agent_message_chunk",
                    "content",
                    Map.of("type", "text", "text", text)))));
  }

  private static Map<String, Object> cancel() {
    return Map.of(
        "expect",
        Map.of("jsonrpc", "2.0", "method", "session/cancel", "params", Map.of("sessionId", "s")));
  }

  private static String location(Class<?> type) {
    return Path.of(
            URI.create(type.getProtectionDomain().getCodeSource().getLocation().toExternalForm()))
        .toString();
  }

  private String transcript() {
    return area("agentTranscript").getText();
  }

  private JTextArea area(String name) {
    return (JTextArea) named(pane, name);
  }

  private RSyntaxTextArea selectedArea() {
    var tabs = find(view.editorPanel(), JTabbedPane.class);
    return find((Container) tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
