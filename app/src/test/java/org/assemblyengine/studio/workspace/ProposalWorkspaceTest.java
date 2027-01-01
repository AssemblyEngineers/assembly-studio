package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointTestHooks;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.review.DesignChanges.CellChange;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.LocalFile;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shell.WorldConversionDialog;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorSearch;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.preview.SceneMarks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// A proposal in a window on a local site: starting a turn, the files and cells that changed since
/// it, the pane and the 3D view that show them, and the three ways to end the review.
class ProposalWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path CHANGES = ROOT.resolve("demo/changes/neotrains-east");
  private static final String BEFORE_CELLS = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
  private static final String AFTER_CELLS = ".ae/scene/cells/" + "bb".repeat(32) + ".json";
  private static final String GATE =
      "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [1, 1, 1]\n}\n";

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private WorkspaceView view;

  /// What the window `openWindow` last opened is told, in place of its dialogs.
  private StandIns standIns;

  private final AtomicReference<String> cellsPath = new AtomicReference<>(BEFORE_CELLS);

  @BeforeEach
  void open() throws Exception {
    site = Files.createDirectories(temp.resolve("gate")).toRealPath();
    write("site.ae", "site gate {\n  language = 1\n}\n");
    write("gate.ae", GATE);
    write("plots/east.ae", "block shed {\n  box = [5, 5, 5]\n}\n");
    Files.createDirectories(site.resolve(".ae/scene/cells"));
    Files.copy(CHANGES.resolve("before.json"), site.resolve(BEFORE_CELLS));
    Files.copy(CHANGES.resolve("after.json"), site.resolve(AFTER_CELLS));
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // A declined site is never asked and starts no service.
    preferences.setSiteTrust(site, false);
    openWindow();
  }

  private void openWindow() throws Exception {
    openWindow(() -> {});
  }

  private void openWindow(Runnable checkpointsOpened) throws Exception {
    standIns = new StandIns();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .mutationRuns(mutations)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      proposals(view.proposals()).cellsForTest(cellsPath::get);
      view.onCheckpointsOpenedForTest(checkpointsOpened);
      proposals(view.proposals()).noticeForTest(text -> {});
      view.view3dPane().setSize(800, 520);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> proposals(view.proposals()).proposal() != null);
  }

  @AfterEach
  void close() throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      view.dispose();
      view.editorPanel().writes().whenIdle(() -> idle.complete(null));
    });
    idle.get(5, TimeUnit.SECONDS);
    WorkspaceFrame.closeWrites(preferences.flushWrites()).completion().get(5, TimeUnit.SECONDS);
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path), StandardCharsets.UTF_8);
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private void until(Condition condition) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!condition.holds()) {
      SwingUtilities.invokeAndWait(() -> {});
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(5);
    }
  }

  private <T> T ui(Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private void run(String id) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(id));
  }

  private String reason(String id) throws Exception {
    return ui(() -> view.unavailableReason(id));
  }

  /// Runs a proposal command and waits for its background step to end.
  private void step(String id) throws Exception {
    run(id);
    until(() -> !ui(() -> proposals(view.proposals()).busy()));
  }

  private void startProposal() throws Exception {
    cellsPath.set(BEFORE_CELLS);
    step("checkpoint.save");
    step("proposal.review");
    assertTrue(ui(() -> view.proposals().isOpen()));
  }

  private void startAgentReview() throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", GATE + "\n# Changed by the agent\n");
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
  }

  private void reviewAfterEditing() throws Exception {
    cellsPath.set(AFTER_CELLS);
    run("proposal.review");
    // The design cells of today differ from the checkpoint's only once this review has been made.
    until(() -> {
      var review = ui(() -> proposals(view.proposals()).review());
      return review != null && review.design().map(d -> !d.isEmpty()).orElse(false);
    });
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
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }

  private static final List<String> ENDING =
      List.of(
          "proposal.review",
          "proposal.refresh",
          "proposal.accept",
          "proposal.send-back",
          "proposal.reject");

  @Test
  void withNoProposalReviewAcceptSendBackAndRejectAreUnavailableWithReasons() throws Exception {
    for (var id : ENDING) {
      var why = reason(id);
      assertNotNull(why, id);
    }
    assertEquals("There is no accept to undo.", reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));
    assertNull(reason("checkpoint.save"));
    assertNull(ui(() -> proposals(view.proposals()).review()));
  }

  @Test
  void aDemoWindowAndAWindowWithNoPreferencesSayWhyTheyHaveNoProposals() throws Exception {
    var demo = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
    var windows = new WorkspaceView[2];
    SwingUtilities.invokeAndWait(() -> {
      windows[0] = new WorkspaceView(demo);
      windows[1] = new WorkspaceView(DemoSite.openLocal(site));
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        for (var id : List.of("checkpoint.save", "proposal.review", "proposal.accept"))
          assertEquals(
              "Proposals require a local site. The demo changes no files.",
              windows[0].unavailableReason(id));
        for (var id : List.of("checkpoint.save", "proposal.review", "proposal.reject"))
          assertEquals(
              "Studio has no folder for checkpoints here.", windows[1].unavailableReason(id));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        windows[0].dispose();
        windows[1].dispose();
      });
    }
  }

  @Test
  void comparingASavedCheckpointOpensAReviewWithoutAgentControls() throws Exception {
    assertFalse(statusText().contains("Checkpoint review open"));

    startProposal();

    assertTrue(statusText().contains("Checkpoint review open"), statusText());
    var checkpoint = ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow();
    assertTrue(checkpoint.hasDesignCells(), "the cells of the moment are kept");
    assertEquals(List.of("gate.ae", "plots/east.ae", "site.ae"), checkpoint.designFiles());
    assertNull(reason("proposal.review"));
    until(() -> ui(() -> proposals(view.proposals()).review() != null));
    assertNull(reason("proposal.accept"));
    assertNull(reason("proposal.reject"));
    assertNotNull(reason("proposal.send-back"));
    assertTrue(reason("checkpoint.save").contains("already open"), reason("checkpoint.save"));
    assertNotNull(reason("proposal.undo-accept"));
    run("proposal.review-files");
    assertEquals(1, ui(() -> proposals(view.proposals()).pane().tabs().getSelectedIndex()));
  }

  @Test
  void preparingAnAgentTurnWaitsForItsCheckpointAndReservesProposalCommands() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              assertFalse(SwingUtilities.isEventDispatchThread());
              entered.countDown();
              assertTrue(release.await(20, TimeUnit.SECONDS));
              return BEFORE_CELLS;
            }));
    var prepared = ui(() -> view.proposals().prepareAgentTurn());
    try {
      assertTrue(entered.await(20, TimeUnit.SECONDS));
      assertFalse(prepared.isDone(), "the prompt cannot run before the checkpoint exists");
      for (var id :
          List.of(
              "checkpoint.save",
              "proposal.accept",
              "proposal.reject",
              "proposal.send-back",
              "proposal.undo-accept",
              "job.preview-result")) {
        var blocked = reason(id);
        assertTrue(blocked.contains("Wait for the agent to finish"), id + ": " + blocked);
        assertTrue(
            blocked.contains("keeping the files from before its changes"), id + ": " + blocked);
      }
      run("proposal.reject");
      assertNotNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    } finally {
      release.countDown();
    }
    var turn = prepared.get(20, TimeUnit.SECONDS);
    assertTrue(turn.created());
    var checkpoint = ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow();
    assertEquals(turn.checkpoint(), checkpoint.id());
    assertTrue(Files.isRegularFile(checkpoint.directory().resolve("manifest.json")));
    assertTrue(checkpoint.hasDesignCells());
    assertFalse(ui(() -> view.editorPanel().isBusy()));

    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertFalse(Files.exists(checkpoint.directory()));
    assertNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
  }

  @Test
  void statusAndTypingRespondWhileTheCheckpointCopyIsBlocked() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    openGateSource();
    var proposal = ui(() -> proposals(view.proposals()).proposal());
    var store = checkpointStore();
    var input = new CompletableFuture<String>();
    var edt = ui(Thread::currentThread);
    synchronized (store) {
      run("checkpoint.save");
      awaitStoreCall(store, "create");
      SwingUtilities.invokeLater(() -> {
        try {
          view.proposals().fillStatus(view.statusBar());
          assertNull(proposalStatus());
          assertEquals(
              "Wait for the current proposal step to finish.",
              view.unavailableReason("checkpoint.save"));
          var area = view.editorPanel().selectedEditor().area();
          area.append("# Typed during checkpoint\n");
          input.complete(area.getText());
        } catch (RuntimeException | AssertionError failure) {
          input.completeExceptionally(failure);
        }
      });
      assertTrue(awaitInputDuringCopy(input, edt).endsWith("# Typed during checkpoint\n"));
    }
    until(() -> !ui(() -> proposals(view.proposals()).busy()));
    assertTrue(ui(proposal::manualCheckpoint));
    assertEquals(GATE, read("gate.ae"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void checkpointKeepCoalescesOnlyTypingCoveredByTheDecision(boolean typeDuringCopy)
      throws Exception {
    var kept = reviewSavedGateEdit();
    var editor = view.editorPanel();
    var store = checkpointStore();
    var later = "# Typed while keeping\n";
    var edt = ui(Thread::currentThread);
    synchronized (store) {
      run("proposal.accept");
      // acceptForHistory enters the store to validate the checkpoint before acceptReviewed copies.
      awaitStoreCall(store, "current");
      if (typeDuringCopy) {
        var typed = new CompletableFuture<String>();
        SwingUtilities.invokeLater(() -> {
          editor.selectedEditor().area().append(later);
          typed.complete(editor.currentText());
        });
        assertEquals(kept + later, awaitInputDuringCopy(typed, edt));
      }
    }

    until(() -> !ui(() -> proposals(view.proposals()).busy()));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(kept, read("gate.ae"));
    if (typeDuringCopy) {
      assertEquals(kept + later, ui(editor::currentText));
      pressSourceHistory("edit.undo", "Undo Typing");
      assertEquals(kept, ui(editor::currentText));
      assertEquals(kept, read("gate.ae"));
      assertFalse(ui(editor::currentDirty));
    }
    pressSourceHistory("edit.undo", "Undo Keep changes");
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    assertEquals(GATE, read("gate.ae"));
    assertEquals(GATE, ui(editor::currentText));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void checkpointKeepRefusesAChangedEditorBeforeAdmission(boolean reopenTab) throws Exception {
    var kept = reviewSavedGateEdit();
    var editor = view.editorPanel();
    var controller = proposals(view.proposals());
    var checkpoint = ui(() -> controller.proposal().checkpoint());
    var original = ui(editor::selectedEditor);
    var later = "# Typed before admission\n";
    var release = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> controller.holdWorkerForTest(release));
    try {
      run("proposal.accept");
      assertTrue(ui(controller::busy));
      if (reopenTab) {
        run("file.close-tab");
        openGateSource();
        assertNotSame(original, ui(editor::selectedEditor));
      } else {
        SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append(later));
      }
    } finally {
      release.complete(null);
    }

    until(() -> !ui(controller::busy));
    assertTrue(ui(controller::isOpen));
    assertEquals(checkpoint, ui(() -> controller.proposal().checkpoint()));
    assertNull(ui(controller::lastAcceptanceForTest));
    assertEquals(kept, read("gate.ae"));
    assertEquals(kept + (reopenTab ? "" : later), ui(editor::currentText));
    assertEquals(
        "gate.ae changed in the editor after you decided. Nothing was kept. Review the file again.",
        ui(() -> view.statusBar().message()));
  }

  private String reviewSavedGateEdit() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    openGateSource();
    step("checkpoint.save");
    var edit = "# Saved for review\n";
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(edit));
    saveOpenFiles();
    step("proposal.review");
    awaitReviewedFiles("gate.ae");
    assertEquals(
        GATE + edit, ui(() -> proposals(view.proposals()).review().files().getFirst().after()));
    openGateSource();
    assertNull(reason("proposal.accept"));
    return GATE + edit;
  }

  private CheckpointStore checkpointStore() throws Exception {
    var proposal = ui(() -> proposals(view.proposals()).proposal());
    var storeField = Proposal.class.getDeclaredField("store");
    storeField.setAccessible(true);
    return (CheckpointStore) storeField.get(proposal);
  }

  private static void awaitStoreCall(CheckpointStore store, String method)
      throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!waitingAtStoreCall(store, method)) {
      assertTrue(System.nanoTime() < deadline, "the worker reached CheckpointStore." + method);
      Thread.sleep(5);
    }
  }

  private static boolean waitingAtStoreCall(CheckpointStore store, String method) {
    var lock = new LockInfo(store.getClass().getName(), System.identityHashCode(store));
    for (var thread : ManagementFactory.getThreadMXBean().dumpAllThreads(false, false)) {
      if (lock.toString().equals(String.valueOf(thread.getLockInfo()))) {
        var stack = thread.getStackTrace();
        if (stack.length > 0 && stack[0].getMethodName().equals(method)) return true;
      }
    }
    return false;
  }

  private static String awaitInputDuringCopy(CompletableFuture<String> input, Thread edt)
      throws Exception {
    try {
      return input.get(5, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      var blocked = ManagementFactory.getThreadMXBean().getThreadInfo(edt.threadId(), 8);
      throw new AssertionError(
          "The event thread did not process status and typing: " + blocked, timeout);
    }
  }

  @Test
  void finishingAnAgentTurnInspectsDiskAndOpensAReadyReview() throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", "agent changed the design\n");
    write("agent-added.ae", "agent added a design file\n");
    cellsPath.set(AFTER_CELLS);
    var completedOnEdt = new CompletableFuture<Boolean>();
    var finished =
        ui(() -> {
          var future = proposals(view.proposals()).finishAgentTurn(turn);
          future.thenAccept(
              message -> completedOnEdt.complete(SwingUtilities.isEventDispatchThread()));
          return future;
        });

    assertEquals("Proposal ready for review.", finished.get(20, TimeUnit.SECONDS));
    assertTrue(completedOnEdt.get(20, TimeUnit.SECONDS));
    assertEquals(
        List.of("agent-added.ae", "gate.ae"),
        ui(() -> proposals(view.proposals()).review().files()).stream()
            .map(file -> file.path())
            .toList());
    assertEquals(turn.checkpoint(), ui(() -> proposals(view.proposals()).review().checkpoint()));
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("Proposal ready for review."));
    assertNull(reason("proposal.accept"));
    assertNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
  }

  @Test
  void anUnchangedTurnReusesAndPreservesAnAlreadyOpenProposal() throws Exception {
    startAgentReview();
    var original = ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow();

    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    assertFalse(turn.created());
    assertEquals(original.id(), turn.checkpoint());
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);

    assertEquals(
        List.of("gate.ae"),
        ui(() -> proposals(view.proposals()).review().files()).stream()
            .map(file -> file.path())
            .toList());
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertTrue(Files.exists(original.directory()));
    assertEquals(
        original.id(),
        ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow().id());
    assertNull(reason("proposal.reject"));
  }

  @Test
  void normalEditorSavesDuringATurnCountAsProposalChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> ui(() -> view.editorPanel().selectPath(Path.of("gate.ae"))));
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.editorPanel().textCommands().toggleComment());
      view.editorPanel().saveAll(saved::complete);
    });
    assertNull(saved.get(20, TimeUnit.SECONDS).error());

    assertEquals(
        "Proposal ready for review.",
        ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS));
    assertEquals(
        List.of("gate.ae"),
        ui(() -> proposals(view.proposals()).review().files()).stream()
            .map(file -> file.path())
            .toList());
  }

  @Test
  void dirtyBuffersRefusePreparationAndPreparationFailuresReleaseTheReservation() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("gate.ae")));
    until(() -> ui(() -> view.editorPanel().selectPath(Path.of("gate.ae"))));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().textCommands().toggleComment());
    assertTrue(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()).contains("Save"));
    var refused = ui(() -> view.proposals().prepareAgentTurn());
    assertThrows(ExecutionException.class, () -> refused.get(20, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().textCommands().undo();
      proposals(view.proposals())
          .cellsForTest(() -> {
            throw new IllegalStateException("cells failed");
          });
    });
    var failed = ui(() -> view.proposals().prepareAgentTurn());

    var root = assertThrows(ExecutionException.class, () -> failed.get(20, TimeUnit.SECONDS));
    assertEquals("cells failed", root.getCause().getMessage());
    assertFalse(ui(() -> proposals(view.proposals()).busy()));
    assertNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    assertFalse(statusText().contains("cells failed"));
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  @Test
  void finishFailuresAreExplicitAndLeaveTheProposalAvailableForRecovery() throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", "changed before the agent failed\n");
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              throw new IllegalStateException("review cells failed");
            }));

    var finished = ui(() -> proposals(view.proposals()).finishAgentTurn(turn));

    var root = assertThrows(ExecutionException.class, () -> finished.get(20, TimeUnit.SECONDS));
    assertEquals("review cells failed", root.getCause().getMessage());
    assertFalse(statusText().contains("review cells failed"));
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertFalse(ui(() -> proposals(view.proposals()).busy()));
    assertNull(reason("proposal.reject"));
    assertNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    assertEquals("changed before the agent failed\n", read("gate.ae"));

    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .confirmationForTest((plan, unsaved) -> {
              assertEquals(new CheckpointStore.Restoration(List.of("gate.ae"), List.of()), plan);
              return true;
            }));
    step("proposal.reject");
    assertEquals(GATE, read("gate.ae"));
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  @Test
  void closingTheControllerCompletesPendingPreparationExceptionally() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              entered.countDown();
              try {
                release.await();
              } catch (InterruptedException stopped) {
                interrupted.countDown();
                throw stopped;
              }
              return BEFORE_CELLS;
            }));
    var prepared = ui(() -> view.proposals().prepareAgentTurn());
    assertTrue(entered.await(20, TimeUnit.SECONDS));
    try {
      SwingUtilities.invokeAndWait(() -> view.proposals().close());
      assertThrows(ExecutionException.class, () -> prepared.get(20, TimeUnit.SECONDS));
      assertNotNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      assertFalse(ui(() -> view.editorPanel().writes().pending()));
      assertFalse(ui(() -> view.proposals().isOpen()));
    } finally {
      release.countDown();
    }
  }

  @Test
  void closingTheControllerCompletesPendingFinishExceptionallyAndPreservesChanges()
      throws Exception {
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write("gate.ae", "changed before closing\n");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              entered.countDown();
              release.await();
              return BEFORE_CELLS;
            }));
    var finished = ui(() -> proposals(view.proposals()).finishAgentTurn(turn));
    assertTrue(entered.await(20, TimeUnit.SECONDS));
    try {
      SwingUtilities.invokeAndWait(() -> view.proposals().close());
      assertThrows(ExecutionException.class, () -> finished.get(20, TimeUnit.SECONDS));
      assertEquals("changed before closing\n", read("gate.ae"));
      assertTrue(ui(() -> view.editorPanel().writes().pending()));
    } finally {
      release.countDown();
    }
    until(() -> ui(() -> !view.editorPanel().writes().pending()));
  }

  @Test
  void checkpointsAndAgentWaitForAnEditorSave() throws Exception {
    // Assert the opening state in the same event turn, before the file read can be published.
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().open(Path.of("gate.ae"));
      assertEquals("Opening design files.", view.unavailableReason("checkpoint.save"));
    });
    until(() -> ui(() -> view.editorPanel().selectPath(Path.of("gate.ae"))));
    var delivery = new CompletableFuture<Runnable>();
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> {
      EditorTestHooks.saveDelivery(view.editorPanel(), delivery::complete);
      view.editorPanel().textCommands().toggleComment();
      view.editorPanel().saveAll(saved::complete);
    });
    var publish = delivery.get(20, TimeUnit.SECONDS);
    try {
      assertEquals(
          "Updating design files.",
          ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
      assertEquals("Updating design files.", reason("checkpoint.save"));
      var refused = ui(() -> view.proposals().prepareAgentTurn());
      assertThrows(ExecutionException.class, () -> refused.get(20, TimeUnit.SECONDS));
      assertFalse(ui(() -> view.proposals().isOpen()));
    } finally {
      SwingUtilities.invokeAndWait(publish);
    }
    assertNull(saved.get(20, TimeUnit.SECONDS).error());
    assertNull(ui(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    run("checkpoint.save");
    until(() -> ui(() -> proposals(view.proposals()).proposal().manualCheckpoint()));
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  @Test
  void aCheckpointCanBeComparedWithoutDesignCells() throws Exception {
    // The live source: no service, so no compile to ask the cells of.
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              throw new IOException("The language service has no compiled design yet.");
            }));

    step("checkpoint.save");
    step("proposal.review");

    assertTrue(ui(() -> view.proposals().isOpen()));
    assertFalse(
        ui(() -> proposals(view.proposals()).proposal().checkpoint())
            .orElseThrow()
            .hasDesignCells());
  }

  @Test
  void theReviewListsTheFilesSavedSinceAndTheCellsThatChanged() throws Exception {
    startProposal();
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]"));
    write("plots/west.ae", "block fence {\n  box = [9, 9, 9]\n}\n");
    Files.delete(site.resolve("plots/east.ae"));

    reviewAfterEditing();

    var pane = ui(() -> proposals(view.proposals()).pane());
    var files = ui(() -> pane.review().files());
    assertEquals(
        List.of("gate.ae", "plots/east.ae", "plots/west.ae"),
        files.stream().map(f -> f.path()).toList());
    assertEquals(3, ui(() -> pane.fileList().getModel().getSize()));
    var design = ui(() -> pane.review().design()).orElseThrow();
    assertFalse(design.isEmpty());
    assertTrue(design.elements().stream().anyMatch(e -> e.name().equals("platform_deck")));
    var split = ui(() -> view.dockHost().sizes());
    run("proposal.review-files");
    assertEquals(split, ui(() -> view.dockHost().sizes()));
    assertTrue(ui(() -> view.editorPanel().comparing()));
    assertNull(ui(() -> ExtensionUiFixture.named(pane.component(), "reviewDiff")));
    assertSame(ui(pane::diffView), ui(this::editorDiff));
    assertTrue(ui(() -> editorDiff().changeCount()) > 0);
  }

  @Test
  void checkpointComparisonKeysMoveFindAndPauseWithoutEditingTheWorkingFile() throws Exception {
    openGateSource();
    step("checkpoint.save");
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]") + "# Second change\n");
    step("proposal.review");
    awaitReviewedFiles("gate.ae");
    assertTrue(ui(() -> view.editorPanel().comparing()));
    run("proposal.review-files");

    SwingUtilities.invokeAndWait(this::navigateAndPauseCheckpointComparison);
    assertFalse(ui(() -> view.editorPanel().comparing()));
    assertTrue(ui(() -> reviewButton("resumeComparison").isVisible()));
    SwingUtilities.invokeAndWait(() -> reviewButton("resumeComparison").doClick());
    assertEquals(1, ui(() -> editorDiff().currentChange()));

    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick());
    until(() -> ui(() -> !view.editorPanel().comparing() && view.caretPlace().equals("gate.ae:5")));
    assertTrue(ui(() -> view.editorPanel().selectedEditor().area().isEditable()));
    assertFalse(ui(() -> view.editorPanel().dirty()));
  }

  private void navigateAndPauseCheckpointComparison() {
    var diff = editorDiff();
    var area = diffArea(diff);
    assertFalse(area.isEditable());
    assertTrue(area.getText().contains("[1, 1, 1]"));
    assertTrue(area.getText().contains("[2, 2, 2]"));
    try (var focus = new DesignEditUndoTest.Focus()) {
      focus.press(area, "diff.next-change");
      focus.press(area, "diff.next-change");
      assertEquals(2, diff.currentChange());
      focus.press(area, "diff.prev-change");
      assertEquals(1, diff.currentChange());
      var text = area.getText();
      focus.type(area, 'x');
      assertEquals(text, area.getText());
      assertEquals("This text cannot be edited.", view.unavailableReason("edit.delete"));

      view.run("edit.find");
      assertTrue(view.editorPanel().canSearch());
      pressEscape(focus, area);
      assertTrue(view.editorPanel().comparing(), "Escape closes Find first");
      pressEscape(focus, area);
    }
  }

  private static void pressEscape(DesignEditUndoTest.Focus focus, RSyntaxTextArea area) {
    focus.redispatchEvent(
        area,
        new KeyEvent(
            area, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void openSourceFollowsTheHunkAndFindMatchAndResumeKeepsTheCaret(boolean agent) throws Exception {
    openGateSource();
    var after = GATE.replace("[1, 1, 1]", "[2, 2, 2]") + "# Second change\n";
    if (agent) {
      var controller = proposals(view.proposals());
      var turn = ui(controller::prepareAgentTurn).get(10, TimeUnit.SECONDS);
      write("gate.ae", after);
      ui(() -> controller.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    } else {
      step("checkpoint.save");
      SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().setText(after));
      saveOpenFiles();
      step("proposal.review");
    }
    awaitReviewedFiles("gate.ae");
    run("proposal.review-files");
    var diff = ui(() -> mountedDiff(agent));
    assertNotNull(diff);
    int hunkCaret = ui(() -> findInComparison(diff, "# Second change", true));
    openSourceAtLine(7);
    run("proposal.review-files");
    assertSame(diff, ui(() -> mountedDiff(agent)));
    assertEquals(2, ui(diff::currentChange));
    assertEquals(hunkCaret, ui(() -> diffArea(diff).getCaretPosition()));

    int matchCaret = ui(() -> findInComparison(diff, "block rail", false));
    openSourceAtLine(4);
    run("proposal.review-files");
    assertSame(diff, ui(() -> mountedDiff(agent)));
    assertEquals(matchCaret, ui(() -> diffArea(diff).getCaretPosition()));
    assertOpeningSourcePreservesAnUnsavedCaret();
  }

  private void assertOpeningSourcePreservesAnUnsavedCaret() throws Exception {
    openSourceAtLine(4);
    SwingUtilities.invokeAndWait(() -> {
      var source = view.editorPanel().selectedEditor().area();
      source.append("# Unsaved\n");
      source.setCaretPosition(3);
    });
    run("proposal.review-files");
    assertTrue(ui(() -> view.editorPanel().comparing()));
    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick());
    assertFalse(ui(() -> view.editorPanel().comparing()));
    assertEquals(3, ui(() -> view.editorPanel().selectedEditor().area().getCaretPosition()));
    assertTrue(ui(() -> view.editorPanel().currentText().endsWith("# Unsaved\n")));
    assertFalse(read("gate.ae").endsWith("# Unsaved\n"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void keepingAfterOpeningComparisonSourceRespectsWhoMovedTheCaret(boolean moveCaret)
      throws Exception {
    var source = Path.of("site.ae");
    var changed = Path.of("gate.ae");
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(source, 2, 4));
    until(() -> ui(() -> source.equals(editor.currentFile()) && !editor.isBusy()));
    step("checkpoint.save");
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]"));
    step("proposal.review");
    awaitReviewedFiles("gate.ae");
    run("proposal.review-files");
    assertFalse(ui(() -> editor.hasTab(changed)));

    openSourceAtLine(5);
    if (moveCaret) {
      SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().setCaretPosition(2));
    }
    run("proposal.review-files");
    step("proposal.accept");

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(moveCaret ? changed : source, ui(editor::currentFile));
    assertEquals(moveCaret ? 1 : 2, ui(editor::caretLine));
    assertEquals(moveCaret ? 3 : 4, ui(editor::caretColumn));
  }

  @Test
  void openSourceInAHeldAgentReviewUsesTheWorkingCopyRatherThanAHistoricalLine() throws Exception {
    openGateSource();
    startAgentReview();
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    until(() -> reason("proposal.undo-accept") == null);
    step("proposal.undo-accept");
    until(() ->
        ui(() ->
            proposals(view.proposals()).proposal().reopened()
                && proposals(view.proposals()).pane().showingAgent()));
    run("proposal.review-files");
    var diff = ui(() -> mountedDiff(true));
    assertTrue(ui(diff::nextChange));
    assertTrue(ui(() -> diff.afterLine("gate.ae").orElseThrow()) > 1);
    openSourceAtLine(1);
    assertEquals(GATE, ui(() -> view.editorPanel().currentText()));
  }

  private int findInComparison(DiffView diff, String query, boolean moveToHunk) {
    var area = diffArea(diff);
    try (var focus = new DesignEditUndoTest.Focus()) {
      if (moveToHunk) {
        focus.press(area, "diff.next-change");
        focus.press(area, "diff.next-change");
        assertEquals(2, diff.currentChange());
      }
      view.run("edit.find");
      var search = (EditorSearch) ExtensionUiFixture.named(view.editorPanel(), "comparisonSearch");
      assertTrue(search.isVisible());
      search.setQuery(query);
      assertTrue(search.find(true));
      pressEscape(focus, area);
      assertFalse(search.isVisible());
      return area.getCaretPosition();
    }
  }

  private void openSourceAtLine(int line) throws Exception {
    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick());
    until(() ->
        ui(() -> !view.editorPanel().comparing() && view.caretPlace().equals("gate.ae:" + line)));
  }

  private DiffView mountedDiff(boolean agent) {
    return (DiffView) ExtensionUiFixture.named(view.editorPanel(), agent ? "diff" : "reviewDiff");
  }

  private DiffView editorDiff() {
    return mountedDiff(false);
  }

  private static RSyntaxTextArea diffArea(DiffView diff) {
    for (var child : diff.getComponents())
      if (child instanceof JScrollPane scroll)
        return (RSyntaxTextArea) scroll.getViewport().getView();
    throw new AssertionError("The comparison has no text viewport.");
  }

  private JButton reviewButton(String name) {
    return (JButton) ExtensionUiFixture.named(proposals(view.proposals()).pane().component(), name);
  }

  private JButton editorButton(String name) {
    return (JButton) ExtensionUiFixture.named(view.editorPanel(), name);
  }

  @Test
  void checkpointComparisonRefreshFollowsSavedFilesAndFallsBackWhenAFileNoLongerDiffers()
      throws Exception {
    openGateSource();
    step("checkpoint.save");
    var saved = GATE + "# Saved edit\n";
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().setText(saved));
    saveOpenFiles();
    write("plots/east.ae", read("plots/east.ae") + "# Other saved edit\n");
    step("proposal.review");
    awaitReviewedFiles("gate.ae", "plots/east.ae");
    run("proposal.review-files");
    var first = ui(this::editorDiff);
    assertNotNull(first);
    assertTrue(ui(first::nextChange));
    var previous =
        ui(() -> {
          var published = proposals(view.proposals()).review();
          view.run("proposal.refresh");
          return published;
        });
    until(() -> ui(() -> proposals(view.proposals()).review()) != previous);
    assertSame(first, ui(this::editorDiff));
    assertEquals(1, ui(first::currentChange));

    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick());
    until(() -> ui(() -> !view.editorPanel().comparing()));
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("# Unsaved edit\n"));
    run("proposal.review-files");
    assertSame(first, ui(this::editorDiff));
    assertFalse(ui(() -> diffArea(first).getText().contains("Unsaved edit")));
    assertEquals(ReviewTestHooks.SAVE_FIRST, reason("proposal.accept"));
    run("proposal.refresh");
    until(() -> ui(() -> checkpointNote().contains("unsaved edits")));
    SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).pane().chooseView("BEFORE"));
    assertEquals("BEFORE", ui(() -> proposals(view.proposals()).pane().view()));
    assertTrue(ui(() -> checkpointNote().contains("unsaved edits")));

    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick());
    until(() -> ui(() -> !view.editorPanel().comparing()));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().setText(GATE));
    saveOpenFiles();
    run("proposal.refresh");
    awaitReviewedFiles("plots/east.ae");
    run("proposal.review-files");
    assertEquals(
        "plots/east.ae", ui(() -> proposals(view.proposals()).pane().checkpointFile().path()));
    assertTrue(ui(() -> diffArea(editorDiff()).getText().contains("# Other saved edit")));
  }

  private String checkpointNote() {
    return ((JTextComponent)
            ExtensionUiFixture.named(
                proposals(view.proposals()).pane().component(), "reviewDesignNote"))
        .getText();
  }

  @Test
  void undoClearsTheAgentConflictAndItsSavedFileGuidance() throws Exception {
    openGateSource();
    startAgentReview();
    run("proposal.review-files");
    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick(0));
    until(() -> ui(() -> !view.editorPanel().comparing()));
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("# Unsaved edit\n"));
    run("proposal.review-files");
    run("proposal.refresh");
    until(() -> ui(() -> agentConflictNote().getParent().isVisible()));
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, new Dimension(1440, 900), () -> {});
      var note = agentConflictNote();
      assertTrue(note.getVisibleRect().height >= note.getPreferredSize().height);
      assertTrue(note.getText().contains("This comparison shows what the agent saved."));
      assertFalse(note.getText().contains("Save or undo your unsaved edits"));
    });

    SwingUtilities.invokeAndWait(() -> editorButton("openComparisonSource").doClick(0));
    pressSourceHistory("edit.undo", "Undo Typing");
    run("proposal.review-files");
    run("proposal.refresh");
    until(() -> ui(() -> !agentConflictNote().getParent().isVisible()));
    assertNull(reason("proposal.accept-file"));
    assertFalse(ui(() -> view.view3dPane().shownReadoutForTest().contains("Unsaved edits")));
  }

  private JTextComponent agentConflictNote() {
    return (JTextComponent)
        ExtensionUiFixture.named(
            proposals(view.proposals()).pane().component(), "agentEditConflict");
  }

  /// Wait for the saved comparison to publish. A refresh read does not reserve a write.
  private void awaitReviewedFiles(String... paths) throws Exception {
    until(() ->
        ui(() -> {
          var review = proposals(view.proposals()).review();
          return review != null
              && review.files().stream().map(FileDiff::path).toList().equals(List.of(paths));
        }));
  }

  @Test
  void filesOpenedWhileTheCheckpointIsReadingPresentTheComparisonWhenItArrives() throws Exception {
    step("checkpoint.save");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .cellsForTest(() -> {
              entered.countDown();
              if (!release.await(10, TimeUnit.SECONDS))
                throw new IOException("Review read stayed blocked.");
              return BEFORE_CELLS;
            }));
    try {
      write("gate.ae", GATE + "# Saved while reviewing\n");
      step("proposal.review");
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      run("proposal.review-files");
      assertEquals(1, ui(() -> proposals(view.proposals()).pane().tabs().getSelectedIndex()));
      assertFalse(ui(() -> view.editorPanel().comparing()));
    } finally {
      release.countDown();
    }
    awaitReviewedFiles("gate.ae");
    assertTrue(ui(() -> diffArea(editorDiff()).getText().contains("# Saved while reviewing")));
  }

  @Test
  void checkpointAndAgentComparisonsHandOffTheSameEditorAndKeepTheirOwnActions() throws Exception {
    run("view.annotations");
    step("checkpoint.save");
    step("proposal.review");
    awaitReviewedFiles();
    run("proposal.review-files");
    assertFalse(ui(() -> view.editorPanel().comparing()), "An empty review leaves source visible.");
    write("gate.ae", GATE + "# Checkpoint edit\n");
    run("proposal.refresh");
    awaitReviewedFiles("gate.ae");
    var human = ui(this::editorDiff);
    assertNotNull(human);
    assertNotNull(reason(ReviewTestHooks.ACCEPT_CHANGE));
    assertNotNull(reason(ReviewTestHooks.RETURN_TO_CHAT));
    run("view.agent");
    assertFalse(ui(() -> view.editorPanel().comparing()));
    run("proposal.review-files");
    assertSame(human, ui(this::editorDiff));
    step("proposal.accept");
    assertFalse(ui(() -> view.editorPanel().comparing()));
    assertEquals("annotations", ui(() -> view.dockHost().selectedTaskPane()));

    startAgentReview();
    run("proposal.review-files");
    assertTrue(ui(() -> view.editorPanel().comparing()));
    assertNull(ui(this::editorDiff), "The agent comparison owns the editor now.");
    assertNull(reason(ReviewTestHooks.RETURN_TO_CHAT));
    assertNull(reason(ReviewTestHooks.ACCEPT_CHANGE));
    step("proposal.accept");
    assertFalse(ui(() -> view.editorPanel().comparing()));

    step("checkpoint.save");
    write("gate.ae", GATE + "# Another checkpoint edit\n");
    step("proposal.review");
    awaitReviewedFiles("gate.ae");
    run("proposal.review-files");
    assertTrue(ui(() -> diffArea(editorDiff()).getText().contains("# Another checkpoint edit")));
    assertNotNull(reason(ReviewTestHooks.RETURN_TO_CHAT));
  }

  @Test
  void checkpointBinaryChangesUseTheEditorAndLeaveTextActionsUnavailable() throws Exception {
    var store = "data/stores/org.example.fixture";
    var file = Files.createDirectories(site.resolve(store)).resolve("state.bin");
    Files.write(file, new byte[] {(byte) 0xFF});
    SwingUtilities.invokeAndWait(() -> view.proposals().registerCheckpointStore(store));
    step("checkpoint.save");
    Files.write(file, new byte[] {(byte) 0xFE});
    step("proposal.review");
    awaitReviewedFiles(store + "/state.bin");
    run("proposal.review-files");

    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.comparing());
      assertNull(editorDiff());
      assertFalse(editor.canSearch());
      BlockedButtons.assertInert(editorButton("openComparisonSource"));
      var note = (JTextArea) ExtensionUiFixture.named(editor, "reviewNoDiff");
      assertNotNull(note);
      assertTrue(note.getText().startsWith(store + "/state.bin changed."));
      assertNull(
          ExtensionUiFixture.named(proposals(view.proposals()).pane().component(), "reviewNoDiff"));
    });
  }

  @Test
  void clickingAChangeMovesThe3DViewToItAndSelectsIt() throws Exception {
    startProposal();
    reviewAfterEditing();
    until(() -> !ui(() -> view.sceneLayers().review().boxes().isEmpty()));
    var pane = ui(() -> proposals(view.proposals()).pane());
    var design = ui(() -> pane.review().design()).orElseThrow();
    var element =
        design.elements().stream()
            .filter(e -> e.name().equals("platform_deck"))
            .findFirst()
            .orElseThrow();
    var cells = element.cells().getFirst();

    SwingUtilities.invokeAndWait(() -> pane.changeTree().select("platform_deck"));

    var camera = ui(() -> view.view3dPane().camera());
    assertTrue(Math.abs(camera.x() - (cells.x() + cells.length() / 2.0)) < 60, "near the deck");
    assertTrue(ui(() -> view.view3dPane().cameraMoved()), "the view moved to the change");
    // The row is the selection of the whole window.
    assertEquals("platform_deck", ui(() -> pane.changeTree().selected()).orElseThrow().element());
  }

  @Test
  void aProposalWithoutAWorldKeepsItsSelectedRowWhenTheCanvasIsClicked() throws Exception {
    startProposal();
    reviewAfterEditing();
    var pane = ui(() -> proposals(view.proposals()).pane());
    var cells =
        ui(() ->
            pane.review().design().orElseThrow().elements().stream()
                .filter(element ->
                    element.cells().size() == 1 && !element.name().equals("platform_deck"))
                .flatMap(element -> element.cells().stream())
                .findFirst()
                .orElseThrow());
    var preview = view.view3dPane();
    SwingUtilities.invokeAndWait(() -> {
      pane.changeTree().select("platform_deck");
      preview.moveTo(aimAtChange(preview.camera(), cells));
      View3dPaneTest.layoutAfresh(preview);
    });
    var review = view.sceneLayers().review();
    until(() -> !review.meshes().isEmpty());
    SwingUtilities.invokeAndWait(() -> View3dPaneTest.startHeadless(preview));
    View3dPaneTest.awaitFrame(preview);
    SwingUtilities.invokeAndWait(() -> {
      var camera = preview.camera();
      var hit = review.pick(camera.targetRay(), preview.cutRegion()).orElseThrow();
      assertNotEquals("platform_deck", hit.element());
      assertFalse(preview.canPickSceneCells(), "review overlays alone do not present a 3D scene");
      preview.click(400, 260);
      assertEquals(
          new ChangeTree.Target.OfElement("platform_deck"),
          pane.changeTree().selected().orElseThrow());
      assertEquals(camera, preview.camera());
    });
  }

  @Test
  void clickingPresentedReviewCellsSelectsTheirRowAndLeavesTheCameraAlone() throws Exception {
    startProposal();
    reviewAfterEditing();
    var pane = ui(() -> proposals(view.proposals()).pane());
    var facts = ui(pane::review);
    var alone =
        facts.design().orElseThrow().elements().stream()
            .filter(element -> element.cells().size() == 1)
            .findFirst()
            .orElseThrow();
    var cells = alone.cells().getFirst();
    var aimed = aimAtChange(Camera.initial(), cells);
    var layers = new LayeredScene(new TestScene());
    var preview = ui(() -> new View3dPane(layers, ignored -> {}, aimed));
    var marks = ui(() -> new SceneMarks(preview, layers));
    var scene = ui(() -> ReviewTestHooks.scene(preview, layers, marks));
    try {
      SwingUtilities.invokeAndWait(() -> {
        scene.onPick(target -> {
          if (!(target instanceof ChangeTree.Target.OfCells row)) return false;
          pane.selectCellsQuietly(row.element(), row.cells());
          return true;
        });
        pane.selectElementQuietly("platform_deck");
        scene.showChanges(facts);
        preview.setSize(800, 520);
        View3dPaneTest.layoutAfresh(preview);
      });
      until(() -> !layers.review().meshes().isEmpty());
      View3dPaneTest.awaitCurrentSceneFrame(preview);
      SwingUtilities.invokeAndWait(() -> {
        preview.click(400, 260);
        assertEquals(
            new ChangeTree.Target.OfCells(alone.name(), cells),
            pane.changeTree().selected().orElseThrow());
        assertEquals(aimed, preview.camera());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        scene.close();
        marks.close();
        try {
          preview.close();
        } finally {
          layers.close();
        }
      });
    }
  }

  private static Camera aimAtChange(Camera base, CellChange cells) {
    return new Camera(
        cells.x() + 0.5,
        cells.y() + 0.5,
        cells.z() + 0.5,
        base.yaw(),
        base.pitch(),
        base.distance());
  }

  @Test
  void theThreeViewsDrawTheChangesOrTheDesignAsItWasOrIs() throws Exception {
    startProposal();
    reviewAfterEditing();
    var pane = ui(() -> proposals(view.proposals()).pane());
    var layer = view.sceneLayers().review();
    until(() -> !ui(() -> layer.boxes().isEmpty()));
    var changeBoxes = ui(() -> layer.boxes().size());
    assertTrue(ui(() -> layer.boxes().stream().allMatch(b -> b.kind() != null)));
    assertFalse(ui(() -> view.sceneLayers().isDesignHidden()));

    SwingUtilities.invokeAndWait(() -> pane.chooseView("BEFORE"));
    until(
        () -> ui(() -> layer.boxes().stream().allMatch(b -> b.kind() == null && b.index() == -1)));
    var before = ui(() -> layer.boxes().size());
    assertTrue(ui(() -> view.sceneLayers().isDesignHidden()), "today's tiles give way");

    SwingUtilities.invokeAndWait(() -> pane.chooseView("AFTER"));
    until(() -> ui(() -> layer.boxes().size()) != before);
    assertTrue(ui(() -> view.sceneLayers().isDesignHidden()));

    SwingUtilities.invokeAndWait(() -> pane.chooseView("CHANGES"));
    until(() -> ui(() -> layer.boxes().size()) == changeBoxes);
    assertFalse(ui(() -> view.sceneLayers().isDesignHidden()));
  }

  @Test
  void activatingAFileOpensItInTheEditorAtItsFirstChangedLine() throws Exception {
    startProposal();
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]"));
    reviewAfterEditing();
    var pane = ui(() -> proposals(view.proposals()).pane());

    SwingUtilities.invokeAndWait(() -> {
      pane.tabs().setSelectedIndex(1);
      pane.selectFile("gate.ae");
      pane.fileList()
          .getActionMap()
          .get("activateFile")
          .actionPerformed(new ActionEvent(pane.fileList(), 0, "activateFile"));
    });

    until(() -> ui(() -> view.caretPlace()).startsWith("gate.ae:"));
    assertEquals("gate.ae:5", ui(() -> view.caretPlace()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"proposal.reject", "proposal.reject-file"})
  void undoCannotTakeAProposalsCheckpointFromAnAgentDuringConfirmation(String command)
      throws Exception {
    startAgentReview();
    var controller = proposals(view.proposals());
    var original = ui(() -> controller.proposal().checkpoint().orElseThrow().id());
    var proposed = read("gate.ae");
    var pending = new AtomicReference<ProposalController.AgentTurn>();
    SwingUtilities.invokeAndWait(() -> {
      controller.pane().selectFile("gate.ae");
      controller.confirmationForTest((plan, unsaved) -> {
        pending.set(duringConfirmation(controller.prepareAgentTurn()));
        return true;
      });
    });

    step(command);

    var turn = pending.get();
    assertNotNull(turn);
    assertEquals(original.longValue(), turn.checkpoint());
    assertEquals(proposed, read("gate.ae"));
    assertTrue(ui(controller::agentOwnsDisk));
    assertEquals(original, ui(() -> controller.proposal().checkpoint().orElseThrow().id()));
    assertTrue(statusText().contains("agent"), statusText());
    ui(() -> controller.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    assertTrue(ui(controller::isOpen));
  }

  @ParameterizedTest
  @CsvSource({
    "proposal.reject-file, true",
    "proposal.reject, true",
    "proposal.accept-file, true",
    "proposal.accept, true",
    "proposal.reject-file, false",
    "proposal.accept-file, false"
  })
  void decisionsForThePendingFileIgnoreTypingInADecidedFile(String command, boolean keepFirst)
      throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var controller = proposals(view.proposals());
    var other = "plots/east.ae";
    var original = read(other);
    var turn = ui(controller::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    write("gate.ae", GATE + "# kept\n");
    write(other, original + "# proposed\n");
    ui(() -> controller.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    until(() -> ui(() -> !controller.agentOwnsDisk()));
    SwingUtilities.invokeAndWait(() -> {
      controller.confirmationForTest((plan, dirty) -> true);
      controller.pane().selectFile("gate.ae");
    });
    step(keepFirst ? "proposal.accept-file" : "proposal.reject-file");
    until(() -> ui(() -> controller.pane().files().pending().size() == 1));

    var editor = openForDecision("gate.ae");
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append("# still typing\n"));
    openForDecision(other);
    SwingUtilities.invokeAndWait(() -> {
      selectAgentFile(other);
      editor.selectedEditor().area().append("# conflict\n");
    });
    assertTrue(reason(command).contains("both your edits"), reason(command));
    SwingUtilities.invokeAndWait(editor.textCommands()::undo);
    assertNull(reason(command));
    assertNotNull(reason("proposal.open-conflicting-file"));
    assertNull(reason("proposal.accept-file"), "Keep file covers only the selected pending file");
    assertNull(reason("proposal.accept"), "Keep changes covers only pending files");

    step(command);
    assertEquals(
        command.startsWith("proposal.accept") ? original + "# proposed\n" : original, read(other));
    var firstSaved = keepFirst ? GATE + "# kept\n" : GATE;
    assertEquals(firstSaved, read("gate.ae"));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(firstSaved + "# still typing\n", ui(editor::currentText));
    assertTrue(ui(editor::dirty));
  }

  @Test
  void undoUsesTheConfirmedFileWhenSelectionMovesToAnotherPendingFile() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var controller = proposals(view.proposals());
    var added = "plots/west.ae";
    var proposed = "# Another proposed file\n";
    var turn = ui(controller::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    write("gate.ae", GATE + "# Proposed gate\n");
    write(added, proposed);
    ui(() -> controller.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    until(() -> ui(() -> !controller.agentOwnsDisk()));
    SwingUtilities.invokeAndWait(() -> {
      selectAgentFile(added);
      controller.confirmationForTest((plan, unsaved) -> {
        assertEquals(new CheckpointStore.Restoration(List.of(), List.of(added)), plan);
        selectAgentFile("gate.ae");
        return true;
      });
    });

    step("review.reject-change");

    assertFalse(Files.exists(site.resolve(added)));
    assertEquals(GATE + "# Proposed gate\n", read("gate.ae"));
    assertTrue(ui(controller::isOpen));
    assertTrue(statusText().contains("Undid the agent’s changes to " + added), statusText());
    until(() -> ui(() -> controller.pane().files().pending().size() == 1));
    assertEquals("gate.ae", ui(() -> controller.pane().files().pending().getFirst().path()));
  }

  @Test
  void undoAsksAgainWhenAnAgentTurnPublishesNewFilesDuringConfirmation() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    startAgentReview();
    var controller = proposals(view.proposals());
    var proposed = read("gate.ae");
    var other = read("plots/east.ae") + "# Later agent turn\n";
    until(() -> ui(() -> !controller.agentOwnsDisk()));
    SwingUtilities.invokeAndWait(() ->
        controller.confirmationForTest((plan, unsaved) -> {
          var turn = duringConfirmation(controller.prepareAgentTurn());
          writeDuringConfirmation("plots/east.ae", other);
          duringConfirmation(controller.finishAgentTurn(turn));
          return true;
        }));

    step("proposal.reject-file");

    assertEquals(proposed, read("gate.ae"));
    assertEquals(other, read("plots/east.ae"));
    assertTrue(statusText().contains("The review changed."), statusText());
    assertEquals(2, ui(() -> controller.pane().files().pending().size()));
    assertTrue(ui(() -> controller.proposal().decidedFiles().isEmpty()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"proposal.reject-file", "proposal.reject"})
  void undoChecksTheSavedBytesAndBulkScopeAfterConfirmation(String command) throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    startAgentReview();
    var controller = proposals(view.proposals());
    var proposed = read("gate.ae");
    var later = "# Saved after confirmation\n";
    var file = command.equals("proposal.reject-file") ? "gate.ae" : "plots/east.ae";
    var confirmed = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    try {
      until(() -> ui(() -> !controller.agentOwnsDisk()));
      holdRestoreAfterConfirmation(confirmed, release);
      run(command);
      confirmed.get(5, TimeUnit.SECONDS);
      assertTrue(ui(controller::changingFiles));
      write(file, later);
    } finally {
      release.complete(null);
    }

    until(() -> !ui(controller::busy));
    assertEquals(later, read(file));
    if (!file.equals("gate.ae")) assertEquals(proposed, read("gate.ae"));
    assertTrue(ui(controller::isOpen));
    assertTrue(ui(() -> controller.proposal().decidedFiles().isEmpty()));
    // A file the comparison showed is named. A file outside it widens the scope the store refuses.
    var told =
        file.equals("gate.ae")
            ? "gate.ae changed on disk after Review showed it. Nothing was undone."
            : "Studio couldn’t restore these files.";
    assertTrue(statusText().contains(told), statusText());
  }

  @Test
  void checkpointUndoDoesNotRestoreNewerBytesPublishedDuringConfirmation() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    startProposal();
    var controller = proposals(view.proposals());
    var checkpoint = ui(() -> controller.proposal().checkpoint().orElseThrow());
    var shown = new CompletableFuture<CheckpointStore.Restoration>();
    var answer = new CompletableFuture<Boolean>();
    var later = GATE + "# Saved during confirmation\n";
    try {
      write("gate.ae", GATE + "# Originally proposed\n");
      run("proposal.refresh");
      awaitReviewedFiles("gate.ae");
      run("proposal.review-files");
      var compared = ui(this::editorDiff);
      assertNotNull(compared);
      SwingUtilities.invokeAndWait(() ->
          controller.confirmationForTest((plan, unsaved) -> {
            shown.complete(plan);
            return duringConfirmation(answer);
          }));
      run("proposal.reject");
      assertEquals(
          new CheckpointStore.Restoration(List.of("gate.ae"), List.of()),
          shown.get(5, TimeUnit.SECONDS));
      write("gate.ae", later);
      run("proposal.refresh");
      until(() ->
          ui(() ->
              controller.review() != null
                  && controller.review().files().size() == 1
                  && later.equals(controller.review().files().getFirst().after())));
      assertEquals(checkpoint, ui(() -> controller.proposal().checkpoint().orElseThrow()));
      assertNotSame(compared, ui(this::editorDiff));
      assertTrue(
          ui(() -> diffArea(editorDiff()).getText().contains("# Saved during confirmation")));
    } finally {
      answer.complete(true);
    }

    until(() -> statusText().contains("Review changed after you decided. Nothing was undone."));
    assertEquals(later, read("gate.ae"));
    assertTrue(ui(controller::isOpen));
    assertTrue(ui(() -> view.editorPanel().comparing()));
    assertTrue(ui(controller::proposal).savedCheckpoints().isEmpty());
  }

  private void selectAgentFile(String path) {
    var pane = proposals(view.proposals()).pane();
    var files = (JList<?>) ExtensionUiFixture.named(pane.component(), "proposalFiles");
    for (int i = 0; i < files.getModel().getSize(); i++) {
      var file = (FileDiff) files.getModel().getElementAt(i);
      if (file.path().equals(path)) {
        files.setSelectedIndex(i);
        return;
      }
    }
    throw new AssertionError("File is missing from Review: " + path);
  }

  private void writeDuringConfirmation(String path, String text) {
    try {
      write(path, text);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static <T> T duringConfirmation(CompletableFuture<T> result) {
    // A modal dialog continues dispatching events while it waits for the builder's answer.
    var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    result
        .orTimeout(10, TimeUnit.SECONDS)
        .whenComplete((ready, problem) -> SwingUtilities.invokeLater(loop::exit));
    assertTrue(loop.enter());
    return result.join();
  }

  @Test
  void rejectAsksWithTheFilesItWritesAndDeletesThenRestoresThemAndTheOpenTabs() throws Exception {
    startProposal();
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]"));
    write("plots/west.ae", "block fence {\n  box = [9, 9, 9]\n}\n");
    Files.delete(site.resolve("plots/east.ae"));
    reviewAfterEditing();
    var pane = ui(() -> proposals(view.proposals()).pane());
    var editor = view.editorPanel();
    // Both a file that will be written back and one that will be deleted are open.
    for (var path : List.of("gate.ae", "plots/west.ae")) {
      SwingUtilities.invokeAndWait(() -> {
        pane.tabs().setSelectedIndex(1);
        pane.selectFile(path);
        pane.fileList()
            .getActionMap()
            .get("activateFile")
            .actionPerformed(new ActionEvent(pane.fileList(), 0, "activateFile"));
      });
      until(() -> ui(() -> view.caretPlace()).startsWith(path));
    }
    var asked = new ArrayList<Object[]>();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .confirmationForTest((plan, unsaved) -> {
              asked.add(new Object[] {plan, unsaved});
              return true;
            }));

    run("proposal.review-files");
    assertTrue(ui(editor::comparing));
    step("proposal.reject");

    assertEquals(1, asked.size());
    var plan = (CheckpointStore.Restoration) asked.getFirst()[0];
    assertEquals(List.of("gate.ae", "plots/east.ae"), plan.written());
    assertEquals(List.of("plots/west.ae"), plan.deleted());
    assertEquals(GATE, read("gate.ae"));
    assertTrue(Files.isRegularFile(site.resolve("plots/east.ae")));
    assertFalse(Files.exists(site.resolve("plots/west.ae")));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertFalse(statusText().contains("Checkpoint review open"));
    assertTrue(statusText().contains("Checkpoint 1 restored."), statusText());
    assertTrue(
        statusText().contains("Your previous files are saved as checkpoint 2."), statusText());
    assertFalse(ui(editor::comparing));
    assertTrue(ui(() -> view.statusBar().hasAction(ReviewTestHooks.RECOVER)));
    // The open tab of the restored file reads the restored text, and the one of the deleted file is
    // closed.
    until(() ->
        GATE.equals(ui(() -> editor.selectPath(Path.of("gate.ae")) ? editor.currentText() : null)));
    assertFalse(ui(() -> editor.selectPath(Path.of("plots/west.ae"))));
    assertFalse(ui(editor::dirty), "nothing is left asking to be saved");
    assertNotNull(reason("proposal.review"));
  }

  @Test
  void failedTabReloadKeepsTheRestoreBackupAndRecoveryAction() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    startProposal();
    var proposed = GATE + "# proposed version\n";
    write("gate.ae", proposed);
    var editor = openForDecision("gate.ae");
    var gate = Path.of("gate.ae");
    var restored = temp.resolve("restored.ae");
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals()).confirmationForTest((plan, dirty) -> true);
      editor.onSiteDiskChange(change -> {
        if (!(change instanceof SiteDiskChange.Written written) || !written.paths().contains(gate))
          return;
        // The restore has committed when the editor hears about the write, before it reads the tab.
        try {
          Files.move(site.resolve(gate), restored);
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        }
      });
    });

    try {
      step("proposal.reject");
      assertEquals(GATE, Files.readString(restored));
      assertEquals(proposed, ui(editor::currentText));
      var outcome = ui(() -> view.statusBar().message());
      assertTrue(outcome.contains("Studio couldn’t reload gate.ae"), outcome);
      assertTrue(outcome.contains("Checkpoint 1 restored."), outcome);
      assertTrue(outcome.contains("Your previous files are saved as checkpoint 2."), outcome);
      assertEquals(
          "Recover checkpoint 2…", ui(() -> view.statusBar().actionLabel(ReviewTestHooks.RECOVER)));
    } finally {
      if (Files.exists(restored)) Files.move(restored, site.resolve(gate));
    }

    SwingUtilities.invokeAndWait(view::dispose);
    openWindow();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .recoveryForTest(
                saved ->
                    saved.stream().map(CheckpointStore.Saved::id).filter(id -> id == 2).findFirst(),
                (recovery, backup) -> true));
    step(ReviewTestHooks.RECOVER);
    assertEquals(proposed, read("gate.ae"));
  }

  // Plant: a step whose continuation throws leaves the commands as the step's start disabled them.
  // Preparing a whole-checkpoint reject is a step that reserves no files, so nothing but the end of
  // the step itself refreshes the pane once its continuation fails.
  @Test
  void aStepWhoseContinuationThrowsStillRefreshesTheCommandsAndFreesTheLane() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var gold = GATE.replace("deck", "gold");
    startProposal();
    write("gate.ae", gold);
    run("proposal.refresh");
    awaitReviewedFiles("gate.ae");
    var controller = proposals(view.proposals());
    var reject = ui(() -> controller.pane().button("proposal.reject"));
    var asked = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() ->
        controller.confirmationForTest((plan, unsaved) -> {
          if (!asked.isDone()) {
            asked.complete(null);
            throw new IllegalStateException("The confirmation failed.");
          }
          return false;
        }));
    assertFalse(ui(() -> Buttons.isBlocked(reject)));

    run("proposal.reject");
    asked.get(20, TimeUnit.SECONDS);

    until(() -> !controller.busy() && !Buttons.isBlocked(reject));
    assertEquals(gold, read("gate.ae"));
    assertTrue(ui(() -> view.proposals().isOpen()));
    // The lane takes the next step.
    step("proposal.reject");
    assertTrue(statusText().contains("Checkpoint restore cancelled."), statusText());
  }

  @ParameterizedTest
  @ValueSource(strings = {"proposal.reject", ReviewTestHooks.RECOVER})
  void checkpointCommandsExplainWhenTheLocalBackupCannotBeSaved(String command) throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var controller = proposals(view.proposals());
    var glass = "cells deck { block = \"minecraft:glass\" }\n";
    var gold = glass.replace("minecraft:glass", "minecraft:gold_block");
    write("gate.ae", glass);
    startProposal();
    write("gate.ae", gold);
    run("proposal.refresh");
    awaitReviewedFiles("gate.ae");
    SwingUtilities.invokeAndWait(() -> {
      controller.confirmationForTest((plan, unsaved) -> true);
      controller.recoveryForTest(
          saved -> Optional.of(saved.getFirst().id()), (recovery, backup) -> true);
    });
    boolean recovering = command.equals(ReviewTestHooks.RECOVER);
    if (recovering) step("proposal.reject");
    var proposal = ui(controller::proposal);
    var checkpoint = proposal.checkpoint();
    var destination = proposal.savedVersions(proposal.nextNumber()).getParent();
    // A regular file blocks the backup's directory move without changing permissions or the
    // earlier copy that Recover needs to read.
    Files.createDirectories(destination.getParent());
    Files.createFile(destination);

    assertNull(reason(command));
    step(command);

    assertEquals(recovering ? glass : gold, read("gate.ae"));
    assertEquals(!recovering, ui(controller::isOpen));
    assertEquals(checkpoint, proposal.checkpoint());
    if (!recovering) assertEquals(gold, ui(() -> controller.review().files().getFirst().after()));
    assertEquals(
        "Studio couldn’t save a local backup. No site files changed."
            + " Check disk space and write access to the backup folder, then try again.",
        ui(() -> view.statusBar().message()));
    assertEquals("Details", ui(() -> view.statusBar().actionLabel("status.details")));

    Files.delete(destination);
    step(command);
    assertEquals(recovering ? gold : glass, read("gate.ae"));
    assertFalse(ui(controller::isOpen));
  }

  @Test
  void rejectWarnsOfUnsavedEditsInTheFilesItWillReplaceAndKeepsTheProposalWhenDeclined()
      throws Exception {
    startProposal();
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]"));
    var editor = openForDecision("gate.ae");
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append("# still typing\n"));
    assertTrue(ui(editor::dirty));
    var asked = new ArrayList<Object[]>();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .confirmationForTest((plan, unsaved) -> {
              asked.add(new Object[] {plan, unsaved});
              return false;
            }));

    step("proposal.reject");

    assertEquals(1, asked.size());
    assertEquals(List.of(Path.of("gate.ae")), asked.getFirst()[1]);
    assertTrue(ui(editor::currentText).endsWith("# still typing\n"));
    assertTrue(ui(() -> view.proposals().isOpen()), "declined, so still open");
    assertEquals(GATE.replace("[1, 1, 1]", "[2, 2, 2]"), read("gate.ae"));
    assertTrue(statusText().contains("Checkpoint restore cancelled."), statusText());
  }

  private EditorPanel openForDecision(String file) throws Exception {
    var editor = view.editorPanel();
    var path = Path.of(file);
    SwingUtilities.invokeAndWait(() -> editor.open(path));
    until(() -> ui(() -> !editor.isBusy() && editor.selectPath(path)));
    return editor;
  }

  @ParameterizedTest
  @ValueSource(strings = {"proposal.reject", "proposal.reject-file", "checkpoint.recover"})
  void typingAfterConfirmationSurvivesTheRestore(String command) throws Exception {
    restoreWhileEditing(command, false);
  }

  @ParameterizedTest
  @ValueSource(strings = {"proposal.reject", "proposal.reject-file", "checkpoint.recover"})
  void restoreCannotAcknowledgeALaterExternalSave(String command) throws Exception {
    restoreWhileEditing(command, true);
  }

  private void restoreWhileEditing(String command, boolean saveAgain) throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var proposed = GATE + "\n# Changed by the agent\n";
    boolean recover = command.equals("checkpoint.recover");
    if (command.equals("proposal.reject-file")) {
      startAgentReview();
      SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).pane().selectFile("gate.ae"));
    } else {
      startProposal();
      write("gate.ae", proposed);
      if (recover) {
        SwingUtilities.invokeAndWait(
            () -> proposals(view.proposals()).confirmationForTest((plan, dirty) -> true));
        step("proposal.reject");
        assertEquals(GATE, read("gate.ae"));
      }
    }
    var editor = openForDecision("gate.ae");
    var before = ui(editor::currentText);
    assertEquals(recover ? GATE : proposed, before);
    var external = GATE + "# saved outside Studio after the restore\n";
    if (saveAgain)
      SwingUtilities.invokeAndWait(() ->
          editor.onSiteDiskChange(change -> {
            try {
              write("gate.ae", external);
            } catch (IOException failure) {
              throw new UncheckedIOException(failure);
            }
          }));
    var release = new CompletableFuture<Void>();
    var confirmed = new CompletableFuture<Void>();
    var addition = "# keep my new typing\n";
    try {
      holdRestoreAfterConfirmation(confirmed, release);
      assertNull(reason(command));
      run(command);
      confirmed.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append(addition));
      assertEquals(before + addition, ui(editor::currentText));
    } finally {
      release.complete(null);
    }
    until(() -> !ui(() -> proposals(view.proposals()).busy() || editor.isBusy()));
    String restored = recover ? proposed : GATE;
    assertEquals(saveAgain ? external : restored, read("gate.ae"));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(before + addition, ui(editor::currentText));
    assertEquals(restored, ui(() -> editor.current().buffer.savedText()));
    assertTrue(ui(editor::currentDirty));
    if (saveAgain) {
      assertEquals(external, ui(() -> editor.current().buffer.diskChange()));
      var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> editor.saveCurrent(saved::complete));
      assertEquals(StudioDocument.SaveResult.CONFLICT, saved.get(5, TimeUnit.SECONDS).result());
      assertEquals(external, read("gate.ae"));
    }
    SwingUtilities.invokeAndWait(editor.textCommands()::undo);
    assertEquals(before, ui(editor::currentText), "Undo still belongs to the newer typing");
  }

  // Plant: Review reserves the files before the editor agrees to the restore, so a refusal leaves
  // Review changing files that nothing will ever finish.
  @Test
  void aRestoreTheEditorRefusesLeavesTheFilesAndReviewFree() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var proposed = GATE + "\n# Changed by the agent\n";
    startProposal();
    write("gate.ae", proposed);
    SwingUtilities.invokeAndWait(
        () -> proposals(view.proposals()).confirmationForTest((plan, dirty) -> true));
    step("proposal.reject");
    assertEquals(GATE, read("gate.ae"));
    var editor = openForDecision("gate.ae");
    var addition = "# typed while the recovery was being confirmed\n";
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .recoveryForTest(
                saved -> Optional.of(saved.getFirst().id()),
                (recovery, backup) -> {
                  // The approval saw no unsaved edit to gate.ae; now there is one.
                  editor.selectedEditor().area().append(addition);
                  return true;
                }));
    step(ReviewTestHooks.RECOVER);
    until(() ->
        statusText().contains("The open files changed or are busy. Review them before restoring."));
    assertEquals(GATE, read("gate.ae"));
    assertEquals(GATE + addition, ui(editor::currentText));
    assertFalse(ui(() -> view.proposals().changingFiles()));
    assertFalse(ui(() -> proposals(view.proposals()).busy()));
    assertFalse(ui(editor::isBusy));
  }

  @Test
  void adoptingAnAgentTurnDoesNotTreatALaterSaveAsTheReviewedText() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var editor = openForDecision("gate.ae");
    String proposed = GATE + "# agent result\n";
    String external = GATE + "# outside change\n";
    var diff = new Review.FileDiff("gate.ae", FileChange.Kind.CHANGED, false, true, GATE, proposed);
    write("gate.ae", external);
    var done = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(
        () -> editor.adoptProposed(List.of(diff), () -> done.complete(null)));
    done.get(5, TimeUnit.SECONDS);
    assertEquals(GATE, ui(editor::currentText));
    assertEquals(GATE, ui(() -> editor.current().buffer.savedText()));
    assertEquals(external, ui(() -> editor.current().buffer.diskChange()));
    assertEquals(external, read("gate.ae"));
  }

  private void holdRestoreAfterConfirmation(
      CompletableFuture<Void> confirmed, CompletableFuture<Void> release) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var controller = proposals(view.proposals());
      Runnable hold =
          () -> {
            controller.holdWorkerForTest(release);
            confirmed.complete(null);
          };
      controller.confirmationForTest((plan, dirty) -> {
        hold.run();
        return true;
      });
      controller.recoveryForTest(
          saved -> Optional.of(saved.getFirst().id()),
          (recovery, backup) -> {
            hold.run();
            return true;
          });
    });
  }

  @Test
  void anApprovedRestoreBlocksCloseUntilTheOpenBuffersAreReconciled() throws Exception {
    startProposal();
    write("gate.ae", GATE + "# changed\n");
    var editor = openForDecision("gate.ae");
    var release = new CompletableFuture<Void>();
    var confirmed = new CompletableFuture<Void>();
    var closed = new CompletableFuture<Boolean>();
    try {
      holdRestoreAfterConfirmation(confirmed, release);
      run("proposal.reject");
      confirmed.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(
          () -> view.requestClose(() -> closed.complete(true), () -> closed.complete(false)));
      assertFalse(closed.get(5, TimeUnit.SECONDS));
    } finally {
      release.complete(null);
    }
    until(() -> !ui(() -> proposals(view.proposals()).busy() || editor.isBusy()));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(GATE, ui(editor::currentText));
  }

  @Test
  void restoringADeletedFileRetainsAnEditMadeAfterConfirmation() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    startProposal();
    write("west.ae", "# proposed\n");
    var editor = openForDecision("west.ae");
    var release = new CompletableFuture<Void>();
    var confirmed = new CompletableFuture<Void>();
    try {
      holdRestoreAfterConfirmation(confirmed, release);
      run("proposal.reject");
      confirmed.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append("# keep this\n"));
    } finally {
      release.complete(null);
    }

    until(() -> !ui(() -> proposals(view.proposals()).busy() || editor.isBusy()));
    assertFalse(Files.exists(site.resolve("west.ae")));
    assertTrue(ui(() -> editor.selectPath(Path.of("west.ae"))));
    assertEquals("# proposed\n# keep this\n", ui(editor::currentText));
    assertTrue(ui(editor::currentDirty));
    SwingUtilities.invokeAndWait(editor.textCommands()::undo);
    assertTrue(ui(editor::currentDirty), "The file no longer exists on disk");
  }

  @Test
  void editsInsideTheConfirmationRequireANewDecision() throws Exception {
    startProposal();
    var replacement = GATE + "# proposed\n";
    write("gate.ae", replacement);
    var editor = openForDecision("gate.ae");
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .confirmationForTest((plan, dirty) -> {
              editor.selectedEditor().area().append("# typed during confirmation\n");
              return true;
            }));

    step("proposal.reject");

    assertEquals(replacement, read("gate.ae"));
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(replacement + "# typed during confirmation\n", ui(editor::currentText));
  }

  @Test
  void keepingChangesCanBeUndoneAfterReopeningTheSite() throws Exception {
    startProposal();
    var first = ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow();
    var edited = GATE.replace("[1, 1, 1]", "[2, 2, 2]");
    write("gate.ae", edited);

    reviewAfterEditing();
    assertEquals(edited, ui(() -> proposals(view.proposals()).review().files().getFirst().after()));
    assertEquals("Keep changes", ui(() -> menuTitle("Agent", "proposal.accept")));
    assertEquals("Restore checkpoint…", ui(() -> menuTitle("Agent", "proposal.reject")));
    step("proposal.accept");

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(edited, read("gate.ae"));
    assertEquals("Changes kept.", ui(() -> view.statusBar().message()));
    assertFalse(statusText().contains("Checkpoint review open"));
    assertNull(reason("proposal.undo-accept"));
    assertEquals("Undo Keep changes", ui(this::acceptUndoTitle));
    assertNotNull(reason("proposal.accept"));
    assertNotNull(reason("proposal.reject"));
    assertNull(reason("checkpoint.save"));

    close();
    openWindow();
    assertNull(reason("proposal.undo-accept"));
    assertEquals("Undo Keep changes", ui(this::acceptUndoTitle));
    step("proposal.undo-accept");

    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(GATE, read("gate.ae"));
    assertEquals(
        first.id(),
        ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow().id());
    assertNotNull(reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));
    assertTrue(statusText().contains("Checkpoint review open"));
    until(() -> ui(() -> proposals(view.proposals()).review()) != null);
    assertEquals(
        List.of("gate.ae"),
        ui(() -> proposals(view.proposals()).review().files()).stream()
            .map(f -> f.path())
            .toList());
  }

  @ParameterizedTest
  @CsvSource({"true, Undo Keep agent changes", "false, Undo Accept proposal"})
  void undoNamesAgentAndExtensionDecisionsAfterReopeningTheSite(boolean agent, String title)
      throws Exception {
    String path = agent ? "gate.ae" : "plots/east.ae";
    var original = read(path);
    if (agent) startAgentReview();
    else startExtensionReview(path, original);
    var proposed = read(path);
    assertNotEquals(original, proposed);
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    assertNull(reason("proposal.undo-accept"));
    assertEquals(title, ui(this::acceptUndoTitle));

    close();
    openWindow();
    assertEquals(proposed, read(path));
    assertNull(reason("proposal.undo-accept"));
    assertEquals(title, ui(this::acceptUndoTitle));

    step("proposal.undo-accept");
    assertEquals(original, read(path));
    assertTrue(ui(() -> proposals(view.proposals()).proposal().reopened()));
    assertEquals(agent, ui(() -> proposals(view.proposals()).proposal().agentReview()));
    assertNotNull(reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));
  }

  private void startExtensionReview(String path, String original) throws Exception {
    var uri = site.resolve(path).toUri().toString();
    var edit =
        new WorkspaceEdit(
            List.of(
                new LocalFile(
                    uri, null, original, original, original + "# Proposed by the extension\n")));
    var source = new Proposal.NamedSource("Revise the shed", "Layout");
    var reviewed = new CompletableFuture<Optional<Refused>>();
    SwingUtilities.invokeAndWait(
        () -> view.proposals().reviewExtension(source, edit, () -> true, reviewed::complete));
    assertEquals(Optional.empty(), reviewed.get(20, TimeUnit.SECONDS));
  }

  @Test
  void anEmptyAcceptanceUsesTheRegistryUndoCaptionAfterReopeningTheSite() throws Exception {
    startProposal();
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    assertNull(reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));

    close();
    openWindow();
    assertNull(reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));
    step("proposal.undo-accept");
    assertEquals("This acceptance did not change any files.", ui(() -> view.statusBar().message()));
    assertEquals(GATE, read("gate.ae"));
  }

  @Test
  void anExistingInputNewlyCoveredByTheCheckpointDoesNotNameAnUndoableEdit() throws Exception {
    close();
    var input = "data/survey.bin";
    write(input, "saved survey");
    write("plots/east.ae", "road shed { source = \"survey.bin\" }\n");
    var checkpoints = preferences.checkpointsDirectory();
    var before = Proposal.open(checkpoints, site).start(Optional.empty());
    // Model an earlier checkpoint that knew about the input without copying it.
    var manifest = before.directory().resolve("manifest.json");
    var recorded = Json.object(Json.read(manifest));
    recorded.put("data", List.of());
    Files.writeString(manifest, Json.encode(recorded));
    Files.delete(before.stored(input));

    openWindow();
    step("proposal.review");
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    assertEquals("saved survey", read(input));
    assertNull(reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));

    close();
    var saved = CheckpointStore.open(checkpoints, site).current().orElseThrow();
    assertEquals("saved survey", saved.text(input));
    openWindow();
    assertNull(reason("proposal.undo-accept"));
    assertEquals("Undo last accepted edit", ui(this::acceptUndoTitle));
    step("proposal.undo-accept");
    assertEquals("This acceptance did not change any files.", ui(() -> view.statusBar().message()));
    assertEquals("saved survey", read(input));
  }

  @Test
  void sourceUndoAndRedoReplayAnAcceptedProposalAndKeepEarlierTyping() throws Exception {
    String baseline = GATE + "\n# builder typed this first\n";
    openGateSource();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("\n# builder typed this first\n"));
    saveOpenFiles();
    assertEquals(baseline, read("gate.ae"));
    String proposed = acceptGateEdit(baseline);

    pressSourceHistory("edit.undo", "Undo Keep changes");
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    assertEquals(baseline, read("gate.ae"));
    assertEquals(baseline, ui(() -> view.editorPanel().currentText()));
    assertEquals(
        "Restored the reviewed files from the checkpoint. The changes are open again in Review.",
        ui(() -> view.statusBar().message()));
    assertEquals("Undo Typing", ui(() -> view.editorPanel().historyName(false, false)));
    assertEquals(
        List.of("gate.ae"),
        ui(() -> proposals(view.proposals()).review().files()).stream()
            .map(fileDiff -> fileDiff.path())
            .toList());

    pressSourceHistory("edit.redo", "Redo Keep changes");
    until(() -> ui(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()));
    assertEquals(proposed, read("gate.ae"));
    assertEquals(proposed, ui(() -> view.editorPanel().currentText()));
    assertEquals("Undo Keep changes", ui(this::acceptUndoTitle));

    pressSourceHistory("edit.undo", "Undo Keep changes");
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(GATE, ui(() -> view.editorPanel().currentText()));
    assertEquals(baseline, read("gate.ae"), "native undo of typing stays in the editor");
  }

  @ParameterizedTest
  @ValueSource(ints = {8, 100})
  void partialUndoKeepPreservesTypingInsideTheRestoredFile(int offset) throws Exception {
    String second = "plots/east.ae";
    String secondBefore = read(second);
    String accepted = "# " + "Agent added this line. ".repeat(6) + "\n" + GATE;
    String outside = secondBefore + "# Saved by another editor\n";
    keepAgentFiles(Map.of("gate.ae", accepted, second, secondBefore + "# Accepted companion\n"));
    var editor = openForDecision("gate.ae");
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().insert("typed", offset));
    String draft = ui(editor::currentText);
    stopCheckpointAt(second, outside);
    openForDecision(second);

    confirmUndoKeep(() -> pressSourceHistory("edit.undo", "Undo Keep agent changes"));
    assertStoppedUndo();
    assertEquals(GATE, read("gate.ae"));
    assertEquals(outside, read(second));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(draft, ui(editor::currentText));
    assertTrue(ui(editor::currentDirty));
    assertTrue(ui(() -> editor.selectedEditor().area().isEditable()));
    pressSourceHistory("edit.undo", "Undo Keep agent changes");
    assertStoppedUndo();
    assertEquals(draft, ui(editor::currentText));
    assertEquals(GATE, read("gate.ae"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void partialUndoKeepPreservesDraftsOnBothBaselines(boolean bundled) throws Exception {
    String second = "plots/east.ae";
    String secondAccepted = read(second) + "# Accepted companion\n";
    String firstAccepted = GATE + "# Accepted change\n";
    String outside = secondAccepted + "# Saved by another editor\n";
    keepAgentFiles(Map.of("gate.ae", firstAccepted, second, secondAccepted));
    String firstDraft = appendDraft("gate.ae", "# Draft café\n");
    String secondDraft = appendDraft(second, "# Draft shed  \n");
    if (bundled) {
      undoKeepWithTyping();
      run("edit.redo-workspace-edit");
      until(() -> ui(() -> !view.proposals().isOpen() && !view.editorPanel().writes().pending()));
      assertEquals(firstDraft, ui(openForDecision("gate.ae")::currentText));
      assertEquals(secondDraft, ui(openForDecision(second)::currentText));
    }

    stopCheckpointAt(second, outside);
    if (bundled) {
      pressSourceHistory("edit.undo", "Undo Keep agent changes");
      until(() -> ui(() -> !view.editorPanel().writes().pending()));
    } else confirmUndoKeep(() -> run("edit.undo-workspace-edit"));

    assertStoppedUndo();
    assertEquals(GATE, read("gate.ae"));
    assertEquals(outside, read(second));
    assertEquals(firstDraft, ui(openForDecision("gate.ae")::currentText));
    var editor = openForDecision(second);
    assertEquals(secondDraft, ui(editor::currentText));
    assertEquals(outside, ui(() -> editor.current().buffer.diskChange()));
    if (!bundled) {
      pressSourceHistory("edit.undo", "Undo Typing");
      assertEquals(secondAccepted, ui(editor::currentText));
      pressSourceHistory("edit.redo", "Redo Typing");
      assertEquals(secondDraft, ui(editor::currentText));
    }
  }

  @Test
  void partialRedoKeepRestoresBundledDraftsOnBothBaselines() throws Exception {
    String second = "plots/east.ae";
    String secondBefore = read(second);
    String firstAccepted = GATE + "# Accepted change\n";
    String outside = secondBefore + "# Saved by another editor\n";
    keepAgentFiles(
        Map.of("gate.ae", firstAccepted, second, secondBefore + "# Accepted companion\n"));
    String firstDraft = appendDraft("gate.ae", "# Draft café\n");
    String secondDraft = appendDraft(second, "# Draft shed  \n");
    undoKeepWithTyping();
    var editor = view.editorPanel();
    assertEquals(GATE, read("gate.ae"));
    assertEquals(secondBefore, read(second));
    assertEquals(secondBefore, ui(editor::currentText));
    assertFalse(ui(editor::currentDirty));

    stopCheckpointAt(second, outside);
    pressSourceHistory("edit.redo", "Redo Keep agent changes");
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));

    var problem = ui(() -> view.statusBar().message());
    assertTrue(problem.contains("Studio changed 1 file before stopping."), problem);
    assertEquals(problem, reason("edit.redo-workspace-edit"));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(firstDraft, ui(editor::currentText));
    assertEquals(firstAccepted, ui(() -> editor.current().buffer.savedText()));
    assertTrue(ui(editor::currentDirty));

    assertTrue(ui(() -> editor.selectPath(Path.of(second))));
    assertEquals(secondDraft, ui(editor::currentText));
    assertEquals(secondBefore, ui(() -> editor.current().buffer.savedText()));
    assertEquals(outside, ui(() -> editor.current().buffer.diskChange()));
    assertTrue(ui(editor::currentDirty));
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> editor.saveCurrent(saved::complete));
    assertNotNull(saved.get(5, TimeUnit.SECONDS).conflict());
    assertEquals(firstAccepted, read("gate.ae"));
    assertEquals(outside, read(second));
    String addition = "# More typing\n";
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append(addition));
    assertEquals(secondDraft + addition, ui(editor::currentText));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(firstDraft, ui(editor::currentText));
  }

  @Test
  void redoKeepCanRetryWithItsBundledDraftsAfterRefusalBeforeWriting() throws Exception {
    String second = "plots/east.ae";
    String secondBefore = read(second);
    String firstAccepted = GATE + "# Accepted change\n";
    String secondAccepted = secondBefore + "# Accepted companion\n";
    keepAgentFiles(Map.of("gate.ae", firstAccepted, second, secondAccepted));
    String firstDraft = appendDraft("gate.ae", "# Draft for first file\n");
    String secondDraft = appendDraft(second, "# Draft for second file\n");
    undoKeepWithTyping();
    var editor = view.editorPanel();

    String outside = secondBefore + "# Saved by another editor\n";
    write(second, outside);
    run("edit.redo-workspace-edit");
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));
    assertEquals(GATE, read("gate.ae"));
    assertEquals(outside, read(second));
    assertEquals(secondBefore, ui(editor::currentText));
    assertEquals(outside, ui(() -> editor.current().buffer.diskChange()));
    assertNull(reason("edit.redo-workspace-edit"));

    write(second, secondBefore);
    run("edit.redo-workspace-edit");
    until(() -> ui(() -> !view.proposals().isOpen() && !editor.writes().pending()));
    assertEquals(firstAccepted, read("gate.ae"));
    assertEquals(secondAccepted, read(second));
    assertEquals(secondDraft, ui(editor::currentText));
    assertTrue(ui(() -> editor.selectPath(Path.of("gate.ae"))));
    assertEquals(firstDraft, ui(editor::currentText));
  }

  private void undoKeepWithTyping() throws Exception {
    confirmUndoKeep(() -> run("edit.undo-workspace-edit"));
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    until(() -> reason("edit.redo-workspace-edit") == null);
  }

  @Test
  void closingAfterUndoBothRequiresDiscardBeforeTheHeldReviewCanReopen() throws Exception {
    String first = "plots/first.ae";
    String second = "plots/second.ae";
    String third = "plots/third.ae";
    String firstAccepted = "# First file\n";
    String secondAccepted = "# Second file\n";
    String thirdAccepted = "# Third file\n";
    keepAgentFiles(Map.of(first, firstAccepted, second, secondAccepted, third, thirdAccepted));
    String firstDraft = appendDraft(first, "# Draft for the first file\n");
    String secondDraft = appendDraft(second, "# Draft for the second file\n");
    openForDecision(third);
    undoKeepWithTyping();

    var closePrompt = new AtomicReference<DialogScaffold>();
    SwingUtilities.invokeAndWait(() ->
        standIns.fileDialog.set((title, dialog) -> {
          assertEquals("Close site", title);
          assertEquals("Discard these drafts and close?", dialog.headingText());
          assertEquals(
              "You can still use Redo to restore your edits. Closing the site discards them.",
              dialog.introText().getText());
          assertSame(dialog.closeButton(), dialog.defaultButton());
          assertEquals("Keep site open", dialog.closeButton().getText());
          assertTrue(
              dialog.closeButton().getPreferredSize().width
                      + dialog.primaryButton().getPreferredSize().width
                      + StudioTheme.px("space-8")
                  <= dialog.contentWidth());
          var paths = (JTextComponent) ExtensionUiFixture.named(dialog, "parkedDraftPaths");
          assertEquals("Design files", paths.getAccessibleContext().getAccessibleName());
          assertEquals(List.of(first, second), paths.getText().lines().sorted().toList());
          closePrompt.set(dialog);
          assertTrue(
              dialog.answerReturn(
                  new KeyEvent(
                      dialog.primaryButton(),
                      KeyEvent.KEY_PRESSED,
                      0,
                      0,
                      KeyEvent.VK_ENTER,
                      '\n')));
        }));
    assertFalse(requestCloseSite(), "The normal close request must ask about parked typing.");
    var prompt = closePrompt.get();
    ReviewScreenshotTest.shootEveryTheme(
        "close-with-undone-typing", prompt, ui(prompt::getPreferredSize));
    assertFalse(Files.exists(site.resolve(first)));
    assertFalse(Files.exists(site.resolve(second)));
    pressPreviewHistory("edit.redo", "Redo Keep agent changes");
    until(() -> ui(() -> !view.proposals().isOpen() && !view.editorPanel().writes().pending()));
    assertOpenDraft(first, firstAccepted, firstDraft);
    assertOpenDraft(second, secondAccepted, secondDraft);

    run("edit.undo-workspace-edit");
    until(() -> reason("edit.redo-workspace-edit") == null);
    SwingUtilities.invokeAndWait(() ->
        standIns.fileDialog.set((_, dialog) -> {
          assertEquals("Discard and close", dialog.primaryButton().getText());
          dialog.primaryButton().doClick(0);
        }));
    assertTrue(requestCloseSite());
    assertFalse(Files.exists(site.resolve(first)));
    assertFalse(Files.exists(site.resolve(second)));
    assertFalse(Files.exists(site.resolve(third)));

    openWindow();
    assertTrue(ui(() -> view.proposals().isOpen()));
    step("proposal.review");
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(firstAccepted, read(first));
    assertEquals(secondAccepted, read(second));
    assertEquals(thirdAccepted, read(third));
    var editor = openForDecision(first);
    assertEquals(firstAccepted, ui(editor::currentText));
    assertFalse(ui(editor::currentDirty));
  }

  @Test
  void undoBothOnAnExistingFileDoesNotAddAClosePrompt() throws Exception {
    keepAgentFiles(Map.of("gate.ae", GATE + "# Accepted change\n"));
    appendDraft("gate.ae", "# Draft\n");
    undoKeepWithTyping();

    SwingUtilities.invokeAndWait(() ->
        standIns.fileDialog.set((_, _) -> {
          throw new AssertionError("Undo left no file with parked typing.");
        }));
    assertTrue(requestCloseSite());
    assertEquals(GATE, read("gate.ae"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void quitPreservesParkedTypingWhenAnotherSiteCancelsOrApprovalExpires(boolean replaceDraft)
      throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Accepted change\n";
    keepAgentFiles(Map.of(file, accepted));
    String draft = appendDraft(file, "# Draft\n");
    undoKeepWithTyping();

    var otherRoot = Files.createDirectory(temp.resolve("other"));
    String otherSource = "site other {\n  language = 1\n}\n";
    Files.writeString(otherRoot.resolve("site.ae"), otherSource);
    preferences.setSiteTrust(otherRoot, false);
    var otherStandIns = new StandIns();
    var other =
        ui(() -> {
          var mutations = new MutationRuns();
          return WorkspaceView.of(DemoSite.openLocal(otherRoot))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .mutationRuns(mutations)
              .prompts(otherStandIns.prompts())
              .deliveries(otherStandIns.deliveries())
              .build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(other);
      var otherEditor = other.editorPanel();
      SwingUtilities.invokeAndWait(() -> otherEditor.open(Path.of("site.ae")));
      until(() -> ui(() -> !otherEditor.isBusy() && otherEditor.selectedEditor() != null));
      String otherDraft = otherSource + "# Other site's draft\n";
      SwingUtilities.invokeAndWait(() -> otherEditor.selectedEditor().area().setText(otherDraft));

      var result = new CompletableFuture<Boolean>();
      var decideOther = new CompletableFuture<Runnable>();
      var committed = new ArrayList<WorkspaceView>();
      SwingUtilities.invokeAndWait(() -> {
        var quit =
            new QuitCoordinator(
                new ChildProcesses(ChildProcesses.Waits.DEFAULT),
                Runnable::run,
                Runnable::run,
                expired -> () -> {});
        standIns.fileDialog.set((title, dialog) -> {
          assertEquals("Quit Assembly Studio", title);
          dialog.primaryButton().doClick(0);
        });
        otherStandIns.closeSite.set(() -> replaceDraft ? 1 : 2);
        quit.register(done -> view.prepareQuit(done, () -> committed.add(view)));
        quit.register(done ->
            decideOther.complete(() -> other.prepareQuit(done, () -> committed.add(other))));
        quit.requestQuit(() -> result.complete(true), () -> result.complete(false));
      });

      var decide = decideOther.get(5, TimeUnit.SECONDS);
      if (replaceDraft) {
        var editor = view.editorPanel();
        var openFiles = ui(editor::closeSnapshot);
        step("proposal.accept");
        draft = appendDraft(file, "# New typing after quit approval\n");
        undoKeepWithTyping();
        assertEquals(openFiles, ui(editor::closeSnapshot));
      }
      SwingUtilities.invokeAndWait(decide);
      assertFalse(result.get(5, TimeUnit.SECONDS));
      assertTrue(ui(committed::isEmpty));
      assertEquals(otherDraft, ui(otherEditor::currentText));
      assertTrue(ui(otherEditor::currentDirty));
      assertEquals(otherSource, Files.readString(otherRoot.resolve("site.ae")));
      assertFalse(Files.exists(site.resolve(file)));
      assertNull(reason("edit.redo-workspace-edit"));
      step("proposal.accept");
      assertOpenDraft(file, accepted, draft);
    } finally {
      SwingUtilities.invokeAndWait(other::dispose);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoAndRedoKeepRestoreDraftsOfDeletedFiles(boolean keepFromReview) throws Exception {
    String first = "plots/first.ae";
    String second = "plots/second.ae";
    String firstAccepted = "# First file\n";
    String secondAccepted = "# Second file\n";
    String gateAccepted = GATE + "# Accepted change\n";
    keepAgentFiles(Map.of(first, firstAccepted, second, secondAccepted, "gate.ae", gateAccepted));
    String firstDraft = appendDraft(first, "# Draft café  \n");
    var editor = view.editorPanel();
    var firstEditor = ui(editor::selectedEditor);
    String secondDraft = appendDraft(second, "# Draft for the second file\n");
    var secondEditor = ui(editor::selectedEditor);
    openForDecision("gate.ae");

    confirmUndoKeep(() -> {
      if (keepFromReview) pressSourceHistory("edit.undo", "Undo Keep agent changes");
      else pressPreviewHistory("edit.undo", "Undo Keep agent changes");
    });
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    assertFalse(Files.exists(site.resolve(first)));
    assertFalse(Files.exists(site.resolve(second)));
    assertEquals(GATE, read("gate.ae"));
    assertFalse(ui(() -> editor.selectPath(Path.of(first))));
    assertFalse(ui(() -> editor.selectPath(Path.of(second))));
    var reviewed =
        ui(() ->
            proposals(view.proposals()).review().files().stream()
                .filter(row -> row.path().equals(first))
                .findFirst()
                .orElseThrow());
    assertEquals(first, reviewed.path());
    assertNull(reviewed.before());
    assertEquals(firstAccepted, reviewed.after());

    String action = keepFromReview ? "proposal.accept" : "edit.redo-workspace-edit";
    assertNull(reason(action));
    run(action);
    until(() -> ui(() -> !view.proposals().isOpen() && !editor.writes().pending()));
    assertEquals(firstAccepted, read(first));
    assertEquals(secondAccepted, read(second));
    assertEquals(gateAccepted, read("gate.ae"));
    assertOpenDraft(first, firstAccepted, firstDraft);
    assertSame(firstEditor, ui(editor::selectedEditor));
    assertOpenDraft(second, secondAccepted, secondDraft);
    assertSame(secondEditor, ui(editor::selectedEditor));
  }

  @Test
  void undoAndRedoKeepPreserveSourceRedoOfADeletedFile() throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Added by the agent\n";
    String gateAccepted = GATE + "# Accepted change\n";
    keepAgentFiles(Map.of(file, accepted, "gate.ae", gateAccepted));
    String gateDraft = appendDraft("gate.ae", "# Still applied\n");
    String fileDraft = appendDraft(file, "# Already undone\n");
    var editor = view.editorPanel();
    var original = ui(editor::selectedEditor);
    pressSourceHistory("edit.undo", "Undo Typing");
    assertEquals(accepted, ui(editor::currentText));
    assertFalse(ui(editor::currentDirty));

    undoKeepWithTyping();
    assertFalse(Files.exists(site.resolve(file)));
    assertFalse(ui(() -> editor.selectPath(Path.of(file))));
    assertEquals(GATE, read("gate.ae"));

    run("edit.redo-workspace-edit");
    until(() -> ui(() -> !view.proposals().isOpen() && !editor.writes().pending()));
    assertOpenDraft("gate.ae", gateAccepted, gateDraft);
    assertTrue(ui(() -> editor.selectPath(Path.of(file))));
    assertEquals(accepted, ui(editor::currentText));
    assertFalse(ui(editor::currentDirty));
    pressSourceHistory("edit.redo", "Redo Typing");
    assertSame(original, ui(editor::selectedEditor));
    assertOpenDraft(file, accepted, fileDraft);
    assertEquals(accepted, read(file));
  }

  @Test
  void retiringKeepRedoDropsTheRedoOnlyTabOfADeletedFile() throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Added by the agent\n";
    keepAgentFiles(Map.of(file, accepted, "gate.ae", GATE + "# Accepted change\n"));
    appendDraft("gate.ae", "# Still applied\n");
    appendDraft(file, "# Already undone\n");
    var editor = view.editorPanel();
    var original = ui(editor::selectedEditor);
    pressSourceHistory("edit.undo", "Undo Typing");
    undoKeepWithTyping();

    appendDraft("gate.ae", "# New branch\n");
    assertEquals("No design edit to redo.", reason("edit.redo-workspace-edit"));
    assertFalse(ui(() -> editor.selectPath(Path.of(file))));
    assertFalse(Files.exists(site.resolve(file)));

    String replacement = "# Added outside Studio\n";
    write(file, replacement);
    openForDecision(file);
    assertNotSame(original, ui(editor::selectedEditor));
    assertEquals(replacement, ui(editor::currentText));
    assertFalse(ui(editor::currentDirty));
    assertNull(ui(() -> editor.selectedEditor().historyName(true)));
  }

  @Test
  void redoCanRetryAfterAnExternalCreationAtTheMissingDraftPath() throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Added by the agent\n";
    String outside = "# Added outside Studio\n";
    keepAgentFiles(Map.of(file, accepted));
    String draft = appendDraft(file, "# My draft\n");
    undoKeepWithTyping();
    var editor = view.editorPanel();

    write(file, outside);
    run("edit.redo-workspace-edit");
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));
    assertEquals(
        file + " changed since this decision. No files changed.",
        ui(() -> view.statusBar().message()));
    assertEquals(outside, read(file));
    assertFalse(ui(() -> editor.selectPath(Path.of(file))));
    assertNull(reason("edit.redo-workspace-edit"));

    Files.delete(site.resolve(file));
    step("proposal.accept");
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(accepted, read(file));
    assertOpenDraft(file, accepted, draft);
  }

  @ParameterizedTest(name = "External replacement matches kept bytes = {0}")
  @ValueSource(booleans = {false, true})
  void openingAnExternalReplacementRecoversTheMissingDraftAsAConflict(boolean sameContent)
      throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Added by the agent\n";
    String outside = sameContent ? accepted : "# Added outside Studio\n";
    keepAgentFiles(Map.of(file, accepted));
    String draft = appendDraft(file, "# My draft\n");
    var editor = view.editorPanel();
    var original = ui(editor::selectedEditor);
    undoKeepWithTyping();

    write(file, outside);
    openForDecision(file);
    assertOpenDraft(file, accepted, draft);
    assertSame(original, ui(editor::selectedEditor));

    var prompted = new AtomicReference<Path>();
    SwingUtilities.invokeAndWait(() ->
        standIns.saveConflict.set(path -> {
          prompted.set(path);
          return -1;
        }));
    run("file.save");
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));
    assertEquals(outside, read(file));
    assertEquals(Path.of(file), prompted.get());
    assertOpenDraft(file, accepted, draft);
    assertEquals(outside, ui(() -> editor.current().buffer.diskChange()));
    assertEquals("No design edit to redo.", reason("edit.redo-workspace-edit"));
  }

  @Test
  void redoKeepsAnExternalSaveThatFollowsRecreationOfTheDraftFile() throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Added by the agent\n";
    String outside = "# Saved outside Studio after recreation\n";
    keepAgentFiles(Map.of(file, accepted));
    String draft = appendDraft(file, "# My draft\n");
    undoKeepWithTyping();
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() ->
        editor.onSiteDiskChange(change -> {
          if (!(change instanceof SiteDiskChange.Written written)
              || !written.paths().contains(Path.of(file))) return;
          try {
            assertEquals(accepted, read(file));
            write(file, outside);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        }));

    step("proposal.accept");
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(outside, read(file));
    assertOpenDraft(file, accepted, draft);
    assertEquals(outside, ui(() -> editor.current().buffer.diskChange()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void retiringRedoRecoversTheMissingDraft(boolean discardReview) throws Exception {
    String file = "plots/first.ae";
    String accepted = "# Added by the agent\n";
    keepAgentFiles(Map.of(file, accepted, "gate.ae", GATE + "# Accepted change\n"));
    String draft = appendDraft(file, "# My draft\n");
    var editor = openForDecision("gate.ae");
    undoKeepWithTyping();
    assertFalse(ui(() -> editor.selectPath(Path.of(file))));

    if (discardReview) {
      step("proposal.reject");
      assertFalse(ui(() -> view.proposals().isOpen()));
    } else {
      String branch = appendDraft("gate.ae", "# A different draft\n");
      assertEquals(GATE + "# A different draft\n", branch);
    }
    assertEquals("No design edit to redo.", reason("edit.redo-workspace-edit"));
    assertFalse(Files.exists(site.resolve(file)));
    assertOpenDraft(file, accepted, draft);
  }

  @ParameterizedTest(name = "External replacement matches kept bytes = {0}")
  @ValueSource(booleans = {false, true})
  void partialRedoRecoversDraftsForRecreatedAndStillMissingFiles(boolean sameContent)
      throws Exception {
    String first = "plots/first.ae";
    String second = "plots/second.ae";
    String firstAccepted = "# First file\n";
    String secondAccepted = "# Second file\n";
    String outside = sameContent ? secondAccepted : "# Added outside Studio\n";
    keepAgentFiles(Map.of(first, firstAccepted, second, secondAccepted));
    String firstDraft = appendDraft(first, "# Draft for the first file\n");
    String secondDraft = appendDraft(second, "# Draft for the second file\n");
    undoKeepWithTyping();
    var editor = view.editorPanel();

    stopCheckpointAt(second, outside);
    run("edit.redo-workspace-edit");
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));
    var problem = ui(() -> view.statusBar().message());
    assertTrue(problem.contains("Studio changed 1 file before stopping."), problem);
    assertEquals(problem, reason("edit.redo-workspace-edit"));
    assertEquals(firstAccepted, read(first));
    assertEquals(outside, read(second));
    assertOpenDraft(first, firstAccepted, firstDraft);
    assertOpenDraft(second, secondAccepted, secondDraft);
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> editor.saveCurrent(saved::complete));
    var outcome = saved.get(5, TimeUnit.SECONDS);
    assertEquals(outside, read(second));
    assertNotNull(outcome.conflict());
    assertOpenDraft(second, secondAccepted, secondDraft);

    assertOpenDraft(first, firstAccepted, firstDraft);
    run("file.save");
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));
    assertEquals(firstDraft, read(first));
    assertFalse(ui(editor::currentDirty));
  }

  private void assertOpenDraft(String file, String saved, String draft) throws Exception {
    var editor = view.editorPanel();
    assertTrue(ui(() -> editor.selectPath(Path.of(file))));
    assertEquals(draft, ui(editor::currentText));
    assertEquals(saved, ui(() -> editor.current().buffer.savedText()));
    assertTrue(ui(editor::currentDirty));
    assertTrue(ui(() -> editor.selectedEditor().area().isEditable()));
  }

  @Test
  void partialUndoKeepRetainsTheDraftTabOfADeletedFile() throws Exception {
    String first = "plots/first.ae";
    String second = "plots/second.ae";
    String secondAccepted = "# Second file\n";
    String outside = secondAccepted + "# Saved by another editor\n";
    keepAgentFiles(Map.of(first, "# First file\n", second, secondAccepted));
    String draft = appendDraft(first, "# Draft for the deleted file\n");
    stopCheckpointAt(second, outside);
    var editor = openForDecision(second);

    confirmUndoKeep(() -> pressSourceHistory("edit.undo", "Undo Keep agent changes"));

    assertStoppedUndo();
    assertFalse(Files.exists(site.resolve(first)));
    assertEquals(outside, read(second));
    assertTrue(ui(() -> editor.selectPath(Path.of(first))));
    assertEquals(draft, ui(editor::currentText));
    assertTrue(ui(editor::currentDirty));
  }

  private void keepAgentFiles(Map<String, String> files) throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    for (var file : files.entrySet()) write(file.getKey(), file.getValue());
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  private String appendDraft(String file, String addition) throws Exception {
    var editor = openForDecision(file);
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append(addition));
    return ui(editor::currentText);
  }

  private void assertStoppedUndo() throws Exception {
    var problem = ui(() -> view.statusBar().message());
    assertTrue(problem.contains("Studio changed 1 file before stopping."), problem);
    assertEquals(problem, reason("edit.undo-workspace-edit"));
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  @FunctionalInterface
  private interface UndoKeep {
    void run() throws Exception;
  }

  private void confirmUndoKeep(UndoKeep undo) throws Exception {
    var editor = view.editorPanel();
    var confirmation = new CompletableFuture<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> editor.onHistoryConfirmation(confirmation::complete));
    until(() -> ui(() -> editor.designHistoryReason(false) == null));
    undo.run();
    var sheet = confirmation.get(10, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Undo both", sheet.primaryButton().getText());
      assertEquals(
          "While this site stays open, Redo restores both the design edit and your typing.",
          sheet.introText().getText());
      sheet.primaryButton().doClick(0);
    });
    until(() -> ui(() -> !editor.isBusy() && !editor.writes().pending()));
  }

  private void stopCheckpointAt(String file, String outside) throws Exception {
    CheckpointTestHooks.replaceWrites(
        checkpointStore(),
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path target, MutationCheck check)
              throws IOException {
            if (site.resolve(file).equals(target)) write(file, outside);
            FileWrites.ATOMIC.put(source, target, check);
          }

          @Override
          public void put(SitePath.Observation source, Path target) throws IOException {
            FileWrites.ATOMIC.put(source, target);
          }

          @Override
          public void delete(Path target) throws IOException {
            FileWrites.ATOMIC.delete(target);
          }

          @Override
          public void delete(Path target, MutationCheck check) throws IOException {
            if (site.resolve(file).equals(target)) write(file, outside);
            FileWrites.ATOMIC.delete(target, check);
          }
        });
  }

  @Test
  void previewUndoAndRedoDescribeWhatHappenedToTheCheckpointChanges() throws Exception {
    openGateSource();
    String kept = acceptGateEdit(GATE);

    pressPreviewHistory("edit.undo", "Undo Keep changes");
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    assertEquals(GATE, read("gate.ae"));
    assertEquals(
        "Restored the reviewed files from the checkpoint. The changes are open again in Review.",
        ui(() -> view.statusBar().message()));
    var bar = view.statusBar();
    ReviewScreenshotTest.shootEveryTheme(
        "review-status-checkpoint-undo",
        bar,
        new Dimension(900, ui(() -> bar.getPreferredSize().height)));

    pressPreviewHistory("edit.redo", "Redo Keep changes");
    until(() -> ui(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()));
    assertEquals(kept, read("gate.ae"));
    assertEquals("Redid “Keep changes”.", ui(() -> view.statusBar().message()));
  }

  @Test
  void sourceUndoKeepsTheAcceptedProposalInReviewAcrossSiteReopen() throws Exception {
    openGateSource();
    String proposed = acceptGateEdit(GATE);
    pressSourceHistory("edit.undo", "Undo Keep changes");
    until(
        () -> ui(() -> view.proposals().isOpen() && proposals(view.proposals()).review() != null));
    assertEquals(GATE, read("gate.ae"));
    assertEquals(
        proposed, ui(() -> proposals(view.proposals()).review().files().getFirst().after()));

    close();
    openWindow();
    assertTrue(ui(() -> view.proposals().isOpen()));
    step("proposal.review");
    until(() -> ui(() -> proposals(view.proposals()).review() != null));

    var review = ui(() -> proposals(view.proposals()).review());
    assertEquals(List.of("gate.ae"), review.files().stream().map(file -> file.path()).toList());
    assertEquals(proposed, review.files().getFirst().after());
    assertEquals(GATE, read("gate.ae"));
    assertNull(reason("proposal.accept"));
    step("proposal.accept");
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(proposed, read("gate.ae"));
    assertNull(reason("proposal.undo-accept"));

    openGateSource();
    pressSourceHistory("edit.undo", "Undo Keep changes");
    until(() -> ui(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()));
    close();
    openWindow();
    openGateSource();
    pressSourceHistory("edit.redo", "Redo Keep changes");
    until(() -> ui(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()));
    assertEquals(proposed, read("gate.ae"));
    assertEquals(proposed, ui(() -> view.editorPanel().currentText()));
  }

  @Test
  void statusCountsPendingFilesUntilTheAcceptedChangesAreReopenedTogether() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var controller = proposals(view.proposals());
    var turn = ui(controller::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    write("gate.ae", GATE + "# Changed by the agent\n");
    write("plots/east.ae", read("plots/east.ae") + "# Changed by the agent\n");
    write("plots/west.ae", "# New design file\n");
    ui(() -> controller.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    until(() -> ui(() -> controller.pane().files().pending().size() == 3));
    assertEquals("Agent changes · 3 files to decide", ui(() -> proposalStatus().getText()));

    SwingUtilities.invokeAndWait(() -> controller.pane().selectFile("gate.ae"));
    step("proposal.accept-file");
    until(() -> ui(() -> controller.pane().files().pending().size() == 2));
    assertEquals("Agent changes · 2 files to decide", ui(() -> proposalStatus().getText()));

    step("proposal.accept");
    step("proposal.undo-accept");
    until(() -> ui(() -> controller.proposal().reopened() && controller.pane().showingAgent()));
    assertEquals(3, ui(() -> controller.review().files().size()));
    assertEquals("Saved review · Keep or undo changes", ui(() -> proposalStatus().getText()));
    assertNotNull(reason("proposal.accept-file"));
    assertNotNull(reason("proposal.reject-file"));
    assertNull(reason("proposal.accept"));
    assertNull(reason("proposal.reject"));

    run("view.agent");
    assertFalse(ui(() -> view.editorPanel().comparing()));
    SwingUtilities.invokeAndWait(() -> {
      var item = proposalStatus();
      item.dispatchEvent(
          new MouseEvent(item, MouseEvent.MOUSE_CLICKED, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
    });
    assertTrue(ui(() -> view.editorPanel().comparing()));
    var bar = view.statusBar();
    ReviewScreenshotTest.shootEveryTheme(
        "review-status-saved", bar, new Dimension(900, ui(() -> bar.getPreferredSize().height)));

    step("proposal.reject");
    assertFalse(ui(controller::isOpen));
    assertNull(ui(this::proposalStatus));
    assertEquals(GATE, read("gate.ae"));
    assertFalse(Files.exists(site.resolve("plots/west.ae")));
  }

  private JLabel proposalStatus() {
    return (JLabel) ExtensionUiFixture.named(view.statusBar(), "proposalStatus");
  }

  @Test
  void keepingAHeldAgentReviewAfterReopenPreservesTypingOutsideItsFiles() throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    startAgentReview();
    var proposed = read("gate.ae");
    until(() -> reason("proposal.accept") == null);
    step("proposal.accept");
    step("proposal.undo-accept");
    until(() -> ui(() -> proposals(view.proposals()).proposal().reopened()));
    assertEquals(GATE, read("gate.ae"));

    close();
    openWindow();
    step("proposal.review");
    until(() -> ui(() -> proposals(view.proposals()).pane().showingAgent()));
    assertEquals("Redo Keep agent changes", ui(() -> view.editorPanel().historyName(true, true)));
    var other = "plots/east.ae";
    var saved = read(other);
    var editor = openForDecision(other);
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append("# Still typing\n"));
    assertNotNull(reason("proposal.accept-file"));
    assertNotNull(reason("proposal.reject-file"));
    assertNull(reason("proposal.accept"));

    step("proposal.accept");

    assertEquals(proposed, read("gate.ae"));
    assertEquals(saved, read(other));
    assertTrue(ui(() -> editor.selectPath(Path.of(other))));
    assertEquals(saved + "# Still typing\n", ui(editor::currentText));
    assertFalse(ui(() -> view.proposals().isOpen()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void replayNamesTheKeepItRefusesToRedoOverUnsavedEdits(boolean agent) throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    if (agent) {
      startAgentReview();
      until(() -> reason("proposal.accept") == null);
      step("proposal.accept");
    } else {
      openGateSource();
      acceptGateEdit(GATE);
    }
    until(() -> reason("proposal.undo-accept") == null);
    step("proposal.undo-accept");
    openGateSource();

    String draft = GATE + "# Still editing\n";
    var result = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      editor.selectedEditor().area().append("# Still editing\n");
      var proposal = proposals(view.proposals()).proposal();
      var held = proposal.view().held();
      assertNotNull(held);
      editor.replayCheckpoint(proposal, held, true, null, result::complete);
    });

    String title = agent ? "Keep agent changes" : "Keep changes";
    assertEquals(
        "Studio can’t redo " + title + " because gate.ae has changed. Your changes are kept.",
        result.get(5, TimeUnit.SECONDS));
    assertEquals(draft, ui(() -> view.editorPanel().currentText()));
    assertEquals(GATE, read("gate.ae"));
    assertTrue(ui(() -> proposals(view.proposals()).proposal().reopened()));
  }

  @Test
  void closeDuringRefreshReleasesEditorHistoryWithoutWaitingForTheCheckpointStore()
      throws Exception {
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    openGateSource();
    String proposed = acceptGateEdit(GATE);
    pressSourceHistory("edit.undo", "Undo Keep changes");
    until(() ->
        ui(() ->
            proposals(view.proposals()).review() != null
                && !view.editorPanel().writes().pending()));

    var store = checkpointStore();
    var edt = ui(Thread::currentThread);
    var closed = new CompletableFuture<Boolean>();
    synchronized (store) {
      // Pause the read inside the proposal transaction while the history still holds its lease.
      run("proposal.refresh");
      awaitStoreCall(store, "current");
      SwingUtilities.invokeLater(() -> requestCloseSite(closed));
      try {
        assertTrue(closed.get(5, TimeUnit.SECONDS));
      } catch (TimeoutException timeout) {
        var blocked = ManagementFactory.getThreadMXBean().getThreadInfo(edt.threadId(), 16);
        throw new AssertionError("Close waited for a checkpoint read: " + blocked, timeout);
      }
    }

    openWindow();
    openGateSource();
    assertEquals(GATE, read("gate.ae"));
    pressSourceHistory("edit.redo", "Redo Keep changes");
    until(() -> ui(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()));
    assertEquals(proposed, read("gate.ae"));
  }

  private void openGateSource() throws Exception {
    Path file = Path.of("gate.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(() -> ui(() -> view.editorPanel().selectPath(file) && !view.editorPanel().isBusy()));
  }

  private String acceptGateEdit(String baseline) throws Exception {
    startProposal();
    String proposed = baseline.replace("[1, 1, 1]", "[2, 2, 2]");
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      int at = area.getText().indexOf("[1, 1, 1]");
      area.replaceRange("[2, 2, 2]", at, at + "[1, 1, 1]".length());
    });
    saveOpenFiles();
    reviewAfterEditing();
    assertEquals(
        proposed, ui(() -> proposals(view.proposals()).review().files().getFirst().after()));
    step("proposal.accept");
    assertEquals(proposed, read("gate.ae"));
    return proposed;
  }

  private void pressSourceHistory(String action, String title) throws Exception {
    if (title.endsWith("Keep changes")) awaitReplay(action);
    SwingUtilities.invokeAndWait(
        () -> pressHistory(view.editorPanel().selectedEditor().area(), action, title));
  }

  private void pressPreviewHistory(String action, String title) throws Exception {
    awaitReplay(action);
    SwingUtilities.invokeAndWait(() -> {
      var preview = view.view3dPane();
      preview.setMode(ViewMode.PLAN);
      pressHistory(preview.sliceView(), action, title);
    });
  }

  private void awaitReplay(String action) throws Exception {
    until(
        () -> ui(() -> view.editorPanel().designHistoryReason(action.equals("edit.redo")) == null));
  }

  private void pressHistory(Component target, String action, String title) {
    try (var focus = new DesignEditUndoTest.Focus()) {
      focus.focus(target);
      assertEquals(title, menuTitle("Edit", action));
      focus.press(target, action);
    }
  }

  private String menuTitle(String caption, String action) {
    var bar = MenuBars.build(view);
    for (int index = 0; index < bar.getMenuCount(); index++) {
      var menu = bar.getMenu(index);
      if (!caption.equals(menu.getText())) continue;
      for (var entry : menu.getMenuComponents()) {
        if (entry instanceof JMenuItem item
            && action.equals(item.getClientProperty("studio.actionId"))) return item.getText();
      }
    }
    throw new AssertionError("Missing menu item " + action);
  }

  private String acceptUndoTitle() {
    return view.paletteActionName(Actions.get("proposal.undo-accept"));
  }

  private void saveOpenFiles() throws Exception {
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().saveAll(saved::complete));
    assertNull(saved.get(20, TimeUnit.SECONDS).error());
    until(() -> !ui(() -> view.editorPanel().isBusy()));
  }

  @Test
  void sendingBackSavesTheCommentAsAnAnnotationAndKeepsTheProposalOpen() throws Exception {
    startAgentReview();
    var pane = ui(() -> proposals(view.proposals()).pane());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("gate.ae", pane.files().selectedFile().path());
      pane.commentArea().setText("  Keep the deck one block lower.  ");
    });

    step("proposal.send-back");

    var kept = Annotations.read(site);
    assertEquals(1, kept.size());
    assertEquals("Keep the deck one block lower.", kept.getFirst().note());
    assertEquals(Optional.of("gate.ae"), kept.getFirst().file());
    assertEquals(
        Optional.of(
            ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow().id()),
        kept.getFirst().proposal());
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals("", ui(() -> pane.commentArea().getText()), "the box is empty once saved");
    String outcome = statusText();
    assertTrue(outcome.contains("saved the review comments in the annotations file"), outcome);
    assertTrue(outcome.contains("couldn’t send them without an agent connection"), outcome);
    assertNull(reason("proposal.accept"));
  }

  @Test
  void sendBackHandsCommentsToTheNextTurnOnEdtAfterBusyIsCleared() throws Exception {
    startAgentReview();
    var nextTurn = new CompletableFuture<ProposalController.AgentTurn>();
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals())
          .handoff((checkpoint, comments) -> {
            assertTrue(SwingUtilities.isEventDispatchThread());
            assertFalse(proposals(view.proposals()).busy());
            assertNull(proposals(view.proposals()).agentTurnUnavailableReason());
            assertEquals("Please lower the deck.", comments.getFirst().note());
            assertEquals("Saved 1 comment for the agent.", view.statusBar().message());
            view.proposals()
                .prepareAgentTurn()
                .whenComplete((turn, failure) -> {
                  if (failure == null) nextTurn.complete(turn);
                  else nextTurn.completeExceptionally(failure);
                });
          });
      proposals(view.proposals()).pane().commentArea().setText("Please lower the deck.");
    });

    run("proposal.send-back");
    var turn = nextTurn.get(20, TimeUnit.SECONDS);

    assertFalse(turn.created());
    assertEquals(turn.checkpoint(), Annotations.read(site).getFirst().proposal().orElseThrow());
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    assertTrue(ui(() -> view.proposals().isOpen()));
  }

  @Test
  void sendingBackWithNoCommentAsksForOneAndWritesNothing() throws Exception {
    startAgentReview();

    step("proposal.send-back");

    assertFalse(Files.exists(Annotations.file(site)));
    assertTrue(statusText().contains("Write a comment"), statusText());
    assertTrue(ui(() -> view.proposals().isOpen()));
  }

  @Test
  void openingTheSiteKeepsDoneNotesReopenableAndPreservesAgentFields() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    write(
        ".ae/studio/annotations.json",
        """
        {"version":1,"annotations":[
          {"id":"a1","at":[72,68,33],"note":"finished","snapshot":"sha256:7d10e4","status":"done"},
          {"id":"agent-note","note":"keep working","status":"open","owner":"agent"}
        ]}
        """);
    var original = Files.readString(Annotations.file(site));

    openWindow();
    assertEquals(original, Files.readString(Annotations.file(site)));

    var notes = Annotations.read(site);
    assertEquals(List.of("a1", "agent-note"), notes.stream().map(Annotation::id).toList());
    assertEquals(Annotation.Status.DONE, notes.getFirst().status());
    run("view.annotations");
    var panel = ui(() -> WorkspaceTestSupport.component(view, AnnotationsPanel.class));
    until(() -> !ui(panel::loading));
    SwingUtilities.invokeAndWait(() -> AnnotationsTestHooks.select(panel, "a1"));
    assertNull(reason("annotations.reopen"));
    run("annotations.reopen");
    until(() -> Annotations.read(site).getFirst().status() == Annotation.Status.OPEN);
    assertTrue(Files.readString(Annotations.file(site)).contains("\"owner\":\"agent\""));
    assertEquals("*\n", Files.readString(Annotations.file(site).getParent().resolve(".gitignore")));
  }

  @Test
  void aProposalStillOpenWhenTheWindowClosedIsOpenInTheNextOne() throws Exception {
    startProposal();
    SwingUtilities.invokeAndWait(view::dispose);

    openWindow();

    assertTrue(ui(() -> view.proposals().isOpen()));
    until(() -> statusText().contains("Checkpoint review open"));
  }

  @Test
  void closingDuringRefreshLeavesTheKeptDecisionForTheReopenedReview() throws Exception {
    close();
    var state = seedKeptDecision();
    String recorded = Files.readString(state);
    openWindow();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var exited = new CompletableFuture<Void>();
    try {
      gateChangedKeptFileRefresh(entered, release);
      SwingUtilities.invokeAndWait(() -> {
        proposals(view.proposals()).afterWorkerForTest(() -> exited.complete(null));
        view.requestClose(
            view::dispose,
            () -> {
              throw new AssertionError("A refresh read must allow close.");
            });
      });
      openWindow();
      assertKeptGate();
    } finally {
      release.countDown();
    }
    exited.get(5, TimeUnit.SECONDS);
    assertEquals(recorded, Files.readString(state), "the retired refresh rewrote proposal.json");
    run("proposal.refresh");
    until(this::changedGatePending);
    assertTrue(ui(() -> proposals(view.proposals()).proposal().decidedFiles().isEmpty()));
    assertTrue(Proposal.open(preferences.checkpointsDirectory(), site).decidedFiles().isEmpty());
  }

  @Test
  void closeWaitsForTheRefreshWriteOnceAdmitted() throws Exception {
    close();
    var state = seedKeptDecision();
    String recorded = Files.readString(state);
    openWindow();
    var entered = new CountDownLatch(1);
    var releaseRead = new CountDownLatch(1);
    var releaseWrite = new CompletableFuture<Void>();
    try {
      gateChangedKeptFileRefresh(entered, releaseRead);
      // Once the read posts its result, keep the worker occupied until the EDT admits the write.
      SwingUtilities.invokeAndWait(
          () -> proposals(view.proposals()).holdWorkerForTest(releaseWrite));
      releaseRead.countDown();
      until(() -> ui(() -> view.editorPanel().writes().pending()));
      assertEquals(recorded, Files.readString(state));
      assertKeptGate();
      assertFalse(requestCloseSite());
    } finally {
      releaseRead.countDown();
      releaseWrite.complete(null);
    }
    until(this::changedGatePending);
    until(() -> ui(() -> !view.editorPanel().writes().pending()));
    assertTrue(requestCloseSite());
    openWindow();
    assertTrue(ui(() -> proposals(view.proposals()).proposal().decidedFiles().isEmpty()));
  }

  private boolean requestCloseSite() throws Exception {
    var closed = new CompletableFuture<Boolean>();
    SwingUtilities.invokeAndWait(() -> requestCloseSite(closed));
    return closed.get(5, TimeUnit.SECONDS);
  }

  private void requestCloseSite(CompletableFuture<Boolean> closed) {
    view.requestClose(
        () -> {
          view.dispose();
          closed.complete(true);
        },
        () -> closed.complete(false));
  }

  private void gateChangedKeptFileRefresh(CountDownLatch entered, CountDownLatch release)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.stopWatchingSiteForTest();
      proposals(view.proposals())
          .cellsForTest(() -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS))
              throw new IOException("Refresh stayed gated.");
            return BEFORE_CELLS;
          });
    });
    write("gate.ae", "# Changed after Keep\n");
    run("proposal.refresh");
    assertTrue(entered.await(5, TimeUnit.SECONDS));
  }

  private boolean changedGatePending() throws Exception {
    return ui(() ->
        proposals(view.proposals()).pane().files().pending().stream()
            .anyMatch(file ->
                file.path().equals("gate.ae") && "# Changed after Keep\n".equals(file.after())));
  }

  private Path seedKeptDecision() throws IOException {
    var proposal = Proposal.open(preferences.checkpointsDirectory(), site);
    var checkpoint = proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "# Kept\n");
    write("plots/east.ae", "# Still to review\n");
    var review = proposal.review(Optional.empty(), "");
    var gate = review.files().stream().filter(file -> file.path().equals("gate.ae")).toList();
    proposal.keepReviewedFiles(review, gate, false);
    return checkpoint.directory().getParent().getParent().resolve("proposal.json");
  }

  private void assertKeptGate() throws Exception {
    assertEquals(
        Map.of("gate.ae", Proposal.FileDecision.KEPT),
        ui(() -> proposals(view.proposals()).proposal().decidedFiles()));
  }

  private void interruptRestore() throws Exception {
    // A checkpoint, then a reject that crashes after writing one file and before deleting another.
    SwingUtilities.invokeAndWait(view::dispose);
    var checkpoint = CheckpointStore.open(preferences.checkpointsDirectory(), site);
    checkpoint.create(Optional.empty());
    write("gate.ae", GATE.replace("[1, 1, 1]", "[2, 2, 2]"));
    write("plots/west.ae", "block fence {\n}\n");
    var crashing =
        CheckpointStore.open(
            preferences.checkpointsDirectory(),
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                throw new IOException("crash");
              }
            });
    var crash = assertThrows(IOException.class, crashing::restore);
    assertEquals("crash", crash.getMessage());
    assertTrue(Files.exists(site.resolve("plots/west.ae")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"gate.ae", "plots/west.ae"})
  void startupRecoveryHasNoApprovalToDiscardNewTyping(String file) throws Exception {
    interruptRestore();
    var release = new CompletableFuture<Void>();
    var recovered = new CompletableFuture<Void>();
    var addition = "# typed during startup\n";
    SwingUtilities.invokeAndWait(() -> {
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .build();
      proposals(view.proposals()).holdWorkerForTest(release);
      proposals(view.proposals()).noticeForTest(message -> recovered.complete(null));
      view.stopWatchingSiteForTest();
    });
    var editor = view.editorPanel();
    var original = read(file);
    try {
      openForDecision(file);
      assertTrue(
          ui(() -> editor.writes().pending()),
          "Recovery must reserve the site before reading its journal");
      var close = new CompletableFuture<Boolean>();
      SwingUtilities.invokeAndWait(
          () -> view.requestClose(() -> close.complete(true), () -> close.complete(false)));
      assertFalse(close.get(5, TimeUnit.SECONDS), "Closing cannot interrupt checkpoint recovery");
      SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append(addition));
    } finally {
      release.complete(null);
    }
    recovered.get(5, TimeUnit.SECONDS);
    until(() -> ui(() -> !editor.writes().pending() && !editor.isBusy()));
    assertTrue(ui(() -> editor.selectPath(Path.of(file))), "The edited tab must stay open");
    assertEquals(original + addition, ui(editor::currentText));
    assertTrue(ui(editor::currentDirty));
    // Only the file the restore deleted has something to say of its tab.
    assertEquals(
        file.equals("plots/west.ae"),
        ui(() -> view.statusBar().message())
            .contains("west.ae was deleted. Your edits are still open."));
    SwingUtilities.invokeAndWait(editor.textCommands()::undo);
    assertEquals(original, ui(editor::currentText));
    assertEquals(file.equals("plots/west.ae"), ui(editor::currentDirty));
  }

  @Test
  void anotherOpenerFinishingTheRestoreKeepsWritesBlockedUntilTabPublication() throws Exception {
    interruptRestore();
    var opened = new AtomicInteger();
    var release = new CompletableFuture<Void>();
    var delivery = new CompletableFuture<Runnable>();
    try {
      var lockFile = site.resolve(".ae/solver-store-accept.lock");
      try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
          var lock = channel.lock()) {
        assertTrue(lock.isValid());
        openWindow(opened::incrementAndGet);
        SwingUtilities.invokeAndWait(() -> {
          view.stopWatchingSiteForTest();
          proposals(view.proposals()).holdWorkerForTest(release);
        });
        openGateSource();
      }
      var other = Proposal.open(preferences.checkpointsDirectory(), site);
      assertTrue(other.recovered().isPresent());
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.reloadDelivery(
            view.editorPanel(),
            publish -> {
              if (!delivery.complete(publish)) SwingUtilities.invokeLater(publish);
            });
        view.run("checkpoint.recover");
      });
      release.complete(null);
      var publish = delivery.get(10, TimeUnit.SECONDS);
      // Let the worker's exit reach the event thread while its read is still unpublished.
      SwingUtilities.invokeAndWait(() -> {});
      var waiting = ui(() -> view.proposals().restoreReason());
      assertNotNull(waiting);
      assertEquals(waiting, reason("file.save"));
      assertEquals(waiting, reason("proposal.accept"));
      assertEquals(0, opened.get());
      assertFalse(ui(() -> view.editorPanel().selectedEditor().area().isEditable()));
      assertExtensionJobsBlocked(waiting);
      SwingUtilities.invokeAndWait(publish);
      until(() -> ui(() -> view.proposals().restoreReason() == null && opened.get() == 1));
      assertTrue(ui(() -> view.editorPanel().selectedEditor().area().isEditable()));
      assertNull(reason("checkpoint.save"));
    } finally {
      release.complete(null);
      SwingUtilities.invokeAndWait(
          () -> EditorTestHooks.reloadDelivery(view.editorPanel(), SwingUtilities::invokeLater));
    }
  }

  private void assertExtensionJobsBlocked(String waiting) throws Exception {
    try (var language = DemoSite.openLocal(site).lsp()) {
      SwingUtilities.invokeAndWait(() -> {
        var jobs =
            new ExtensionJobs(
                "fixture",
                language,
                view.editorPanel(),
                view.runLog(),
                view.proposals().previews(),
                view::status,
                problem -> {},
                id -> {},
                () -> {});
        try {
          var host = view.extensionHost();
          var job = new Jobs.Request("profile", Map.of("path", "gate.ae"));
          var survey =
              new Jobs.SurveyRequest("ridge", Jobs.SurveyArea.SELECTION, Map.of(), "new.ae");
          var refused = assertThrows(ExtensionCalls.Refusal.class, () -> host.startJob(jobs, job));
          assertEquals(waiting, refused.getMessage());
          refused =
              assertThrows(ExtensionCalls.Refusal.class, () -> host.startSurvey(jobs, survey));
          assertEquals(waiting, refused.getMessage());
          assertFalse(jobs.busy());
        } finally {
          jobs.close();
        }
      });
    }
  }

  @Test
  void aLegacyTabCannotBecomeDirtyBeforeTheWorkerFindsABusyRestore() throws Exception {
    interruptRestore();
    var release = new CompletableFuture<Void>();
    var opened = new AtomicInteger();
    var lockFile = site.resolve(".ae/solver-store-accept.lock");
    try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
        var lock = channel.lock()) {
      assertTrue(lock.isValid());
      SwingUtilities.invokeAndWait(() -> {
        view = WorkspaceView.of(DemoSite.openLocal(site)).preferences(preferences).build();
        proposals(view.proposals()).holdWorkerForTest(release);
        view.onCheckpointsOpenedForTest(opened::incrementAndGet);
        view.stopWatchingSiteForTest();
      });
      var editor = openForDecision("gate.ae");
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.selectedEditor().area();
        assertFalse(area.isEditable());
        area.getActionMap()
            .get(javax.swing.text.DefaultEditorKit.defaultKeyTypedAction)
            .actionPerformed(new ActionEvent(area, ActionEvent.ACTION_PERFORMED, "x"));
        assertFalse(editor.currentDirty());
      });
      release.complete(null);
      until(() -> ui(() -> view.proposals().restoreReason() != null));
      assertFalse(ui(() -> editor.selectedEditor().area().isEditable()));
      assertEquals(0, opened.get());
    } finally {
      release.complete(null);
    }
    until(() -> ui(() -> opened.get() == 1 && view.proposals().restoreReason() == null));
    assertTrue(ui(() -> view.editorPanel().selectedEditor().area().isEditable()));
    assertFalse(Files.exists(site.resolve("plots/west.ae")));
    assertEquals(GATE, read("gate.ae"));
  }

  @Test
  void aBusyRestoreAllowsReadingAndRetriesBeforeEnablingWrites() throws Exception {
    interruptRestore();
    var opened = new AtomicInteger();
    var lockFile = site.resolve(".ae/solver-store-accept.lock");
    try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
        var lock = channel.lock()) {
      assertTrue(lock.isValid());
      openWindow(opened::incrementAndGet);
      assertEquals(0, opened.get(), "Extensions must wait for the restore");
      var waiting = ui(() -> view.proposals().restoreReason());
      assertNotNull(waiting);
      assertTrue(waiting.contains("restore is waiting"), waiting);
      assertTrue(statusText().contains("restore is waiting"), statusText());
      openGateSource();
      assertFalse(ui(() -> view.editorPanel().selectedEditor().area().isEditable()));
      assertNull(reason("file.refresh-site"));
      assertNull(reason("checkpoint.recover"));
      assertTreeCreationBlocked();
      assertConversionBlocked(waiting);
      for (var action :
          List.of(
              "file.save",
              "edit.paste",
              "inspector.addSetting",
              "solve.out-of-date",
              "solve.last-element",
              "agent.start",
              "agent.configure",
              "agent.new-conversation",
              "proposal.accept",
              "checkpoint.save")) {
        assertEquals(waiting, reason(action), action);
        SwingUtilities.invokeAndWait(() -> {
          view.run(action);
          assertEquals(waiting, view.statusBar().message(), action);
        });
      }
      assertTrue(Files.exists(site.resolve("plots/west.ae")));
      assertEquals(waiting, ui(() -> view.proposals().restoreReason()));
      assertEquals(0, opened.get());
    }
    until(() -> ui(() -> view.proposals().restoreReason() == null && opened.get() == 1));
    assertFalse(Files.exists(site.resolve("plots/west.ae")));
    assertEquals(GATE, read("gate.ae"));
    assertNull(reason("checkpoint.save"));
    assertEquals(1, opened.get());
  }

  @Test
  void aCommandNobodySortedWaitsForTheRestoreHoweverItIsRun() throws Exception {
    interruptRestore();
    var ran = new AtomicInteger();
    var action =
        SiteActions.SiteAction.of("sample.do-something", "Do something", ran::incrementAndGet);
    var lockFile = site.resolve(".ae/solver-store-accept.lock");
    try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
        var lock = channel.lock()) {
      assertTrue(lock.isValid());
      openWindow();
      var waiting = ui(() -> view.proposals().restoreReason());
      assertNotNull(waiting);
      SwingUtilities.invokeAndWait(() -> {
        view.siteActions().register(action);
        assertEquals(waiting, view.unavailableReason(action.id()));
        assertEquals(waiting, view.siteActions().unavailableReason(action.id()));
        view.run(action.id());
        assertEquals(waiting, view.statusBar().message());
        view.siteActions().run(action.id());
        assertTrue(view.siteActions().availableInvocation(action.id()).isEmpty());
        assertEquals(0, ran.get());
        // The Render view's buttons move the camera without going through a command.
        var renders = view.view3dPane().renders();
        assertEquals(waiting, renders.cameraUnavailable("render.orbit-left"));
        // Neither does an extension that asks for its tool, or a note added on the canvas.
        assertEquals(waiting, view.siteActions().heldReason("extension.sample.tool.shape"));
        var note =
            AnnotationsTestHooks.addAt(
                WorkspaceTestSupport.component(view, AnnotationsPanel.class),
                new Annotation.Position(1, 2, 3),
                "Check the edge");
        assertTrue(note.isCompletedExceptionally());
      });
    }
    until(() -> ui(() -> view.proposals().restoreReason() == null));
    assertNull(reason(action.id()));
    run(action.id());
    assertEquals(1, ran.get());
  }

  private void assertConversionBlocked(String waiting) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var conversion : List.of(WorldConversionDialog.CONVERT, WorldConversionDialog.UNDO)) {
        var action = conversion.action(() -> fail("Conversion started during a restore"));
        view.siteActions().register(action);
        assertEquals(waiting, view.unavailableReason(action.id()));
        view.run(action.id());
        assertEquals(waiting, view.statusBar().message());
      }
    });
  }

  private void assertTreeCreationBlocked() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var asked = new ArrayList<String>();
      standIns.newDesignFile.set((name, blocked, io, created) -> asked.add(name));
      var button = (JButton) ExtensionUiFixture.named(view, "siteNewDesignFile");
      var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, button);
      var row = SiteTreeTest.path(SiteTreeTest.tree(tree), "directory:plots");
      var menu = tree.menuFor(row);
      var create = (JMenuItem) menu.getComponent(0);
      assertEquals("file.new-design", create.getClientProperty("studio.actionId"));
      assertFalse(create.isEnabled());
      create.doClick(0);
      // The empty-site button calls the creation workflow directly, even without dispatch.
      button.doClick(0);
      assertTrue(asked.isEmpty());
    });
  }

  @Test
  void startupShowsTheStoppedFileAndPublishesOnlyTheCompletedRestore() throws Exception {
    interruptRestore();
    String later = "# saved outside Studio after the partial restore\n";
    write("plots/west.ae", later);
    var told = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .build();
      proposals(view.proposals()).noticeForTest(told::add);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> ui(() -> !told.isEmpty()));
    assertEquals(1, told.size(), "The builder needs to know where the restore stopped");
    assertTrue(told.getFirst().contains("plots/west.ae"), told.toString());
    assertTrue(told.getFirst().contains("1 file"), told.toString());
    assertEquals(later, read("plots/west.ae"));
    assertEquals(GATE, read("gate.ae"));
  }

  @Test
  void aRestoreACrashCutShortIsFinishedAndToldOnceWhenTheSiteOpens() throws Exception {
    interruptRestore();
    var told = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .build();
      // Before the first event runs, which opens the proposal.
      proposals(view.proposals()).noticeForTest(told::add);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> ui(() -> !told.isEmpty()));

    assertEquals(1, told.size());
    assertTrue(told.getFirst().contains("finished a restore that was cut short"), told.getFirst());
    assertFalse(Files.exists(site.resolve("plots/west.ae")));
    assertEquals(GATE, read("gate.ae"));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("Finished a restore that was cut short."), statusText());
  }

  @Test
  void theReviewPaneIsOneOfTheWindowsPanesAndItsActionOpensIt() throws Exception {
    ui(() -> {
      var bar = MenuBars.build(view);
      var viewMenu =
          IntStream.range(0, bar.getMenuCount())
              .mapToObj(bar::getMenu)
              .filter(menu -> menu.getText().equals("View"))
              .findFirst()
              .orElseThrow();
      var items =
          Arrays.stream(viewMenu.getMenuComponents())
              .filter(JMenuItem.class::isInstance)
              .map(JMenuItem.class::cast)
              .toList();
      for (var id : view.viewPaneActions()) {
        assertTrue(
            items.stream().anyMatch(item -> id.equals(item.getClientProperty("studio.actionId"))),
            id);
      }
      var review =
          items.stream().filter(item -> item.getText().equals("Review")).findFirst().orElseThrow();
      assertTrue(Buttons.acts(review), "View > Review works before a proposal is open");
      review.doClick();
      return null;
    });
    startProposal();

    run("proposal.review");

    assertNotNull(ui(() -> proposals(view.proposals()).pane()));
    until(() -> ui(() -> proposals(view.proposals()).review()) != null);
    assertEquals(
        ui(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow().id(),
        ui(() -> proposals(view.proposals()).review().checkpoint()));
  }

  @Test
  void theStatusItemOpensTheReview() throws Exception {
    startProposal();
    var item = ui(this::proposalStatus);
    assertNotNull(item);
    assertEquals("Checkpoint review open", item.getText());
    assertEquals("Review checkpoint changes", item.getToolTipText());
  }
}
