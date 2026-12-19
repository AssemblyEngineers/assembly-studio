package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointTestHooks;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CheckpointReplayIoTest {
  private static final Path FIRST = Path.of("gate.ae");
  private static final Path SECOND = Path.of("shed.ae");
  private static final String FIRST_BEFORE = "block gate {\n  box = [1, 2, 3]\n}\n";
  private static final String SECOND_BEFORE = "block shed {\n  box = [2, 3, 4]\n}\n";
  private static final String FIRST_KEPT = FIRST_BEFORE + "# Accepted gate\n";
  private static final String SECOND_KEPT = SECOND_BEFORE + "# Accepted shed\n";
  private static final String FIRST_DRAFT = FIRST_KEPT + "# Draft café\n";
  private static final String SECOND_DRAFT = SECOND_KEPT + "# Draft shed  \n";
  private static final String SECOND_CONTINUED = SECOND_DRAFT + "# Continued café ✨\t \n";
  private static final String FAILURE = "Could not move the staged file.";

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private WorkspaceView view;
  private CheckpointStore store;
  private long before;
  private long kept;

  @BeforeEach
  void keepWithTwoDrafts() throws Exception {
    site = Files.createDirectory(temp.resolve("station")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    Files.writeString(site.resolve(FIRST), FIRST_BEFORE);
    Files.writeString(site.resolve(SECOND), SECOND_BEFORE);
    preferences = new StudioPreferences(temp.resolve("settings/preferences.properties"));
    preferences.setSiteTrust(site, false);
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .build();
        });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var review = proposals(view.proposals());
    awaitState(() -> review.agentTurnUnavailableReason() == null, "agent checkpoint controls");
    var turn = onEdt(review::prepareAgentTurn).get(5, TimeUnit.SECONDS);
    Files.writeString(site.resolve(FIRST), FIRST_KEPT);
    Files.writeString(site.resolve(SECOND), SECOND_KEPT);
    onEdt(() -> review.finishAgentTurn(turn)).get(5, TimeUnit.SECONDS);
    awaitState(() -> view.unavailableReason("proposal.accept") == null, "Keep changes");
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    awaitState(() -> !review.isOpen() && !review.busy(), "the kept proposal");

    appendDraft(FIRST, FIRST_KEPT, FIRST_DRAFT);
    appendDraft(SECOND, SECOND_KEPT, SECOND_DRAFT);
    var storeField = Proposal.class.getDeclaredField("store");
    storeField.setAccessible(true);
    store = (CheckpointStore) storeField.get(onEdt(review::proposal));
    before = store.previous().orElseThrow().id();
    kept = store.current().orElseThrow().id();
  }

  private CompletableFuture<Optional<String>> undoBoth() throws Exception {
    var sheet = new CompletableFuture<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().onHistoryConfirmation(sheet::complete));
    var undo = onEdt(view::undoDesignEdit);
    var button = sheet.get(5, TimeUnit.SECONDS).primaryButton();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Undo both", button.getText());
      button.doClick(0);
    });
    return undo;
  }

  private void undoKeepWithTwoDrafts() throws Exception {
    assertEquals(Optional.empty(), undoBoth().get(5, TimeUnit.SECONDS));
    awaitState(
        () -> view.unavailableReason("edit.redo-workspace-edit") == null, "Redo Keep changes");
    assertTab(FIRST, FIRST_BEFORE, FIRST_BEFORE);
    assertTab(SECOND, SECOND_BEFORE, SECOND_BEFORE);
  }

  @AfterEach
  void close() throws Exception {
    if (view == null) return;
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      view.dispose();
      view.editorPanel().writes().whenIdle(() -> idle.complete(null));
    });
    idle.get(5, TimeUnit.SECONDS);
    WorkspaceFrame.closeWrites(preferences.flushWrites()).completion().get(5, TimeUnit.SECONDS);
  }

  @Test
  void aRefusedRedoSaysWhyInTheStatusBarAndTheInspector() throws Exception {
    undoKeepWithTwoDrafts();
    failOneCheckedPut(SECOND);

    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));

    assertEquals(FAILURE, onEdt(() -> view.statusBar().message()));
    assertTrue(onEdt(() -> says(view.elementInspector(), FAILURE)), "The Inspector says why");
  }

  @Test
  void anUndoThatEndsAfterTheWindowClosesStillAnswersItsCaller() throws Exception {
    var sheet = new CompletableFuture<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().onHistoryConfirmation(sheet::complete));
    var undo = onEdt(view::undoDesignEdit);
    var shown = sheet.get(5, TimeUnit.SECONDS);

    SwingUtilities.invokeAndWait(() -> {
      view.dispose();
      shown.dismiss();
    });

    assertEquals(Optional.of(EditorPanel.UNDO_CANCELED), undo.get(5, TimeUnit.SECONDS));
    // The closed window's status bar was cleared, and says nothing of the late answer.
    assertEquals("", onEdt(() -> view.statusBar().message()));
  }

  private static boolean says(Component root, String text) {
    if (root instanceof JLabel label && text.equals(label.getText())) return true;
    if (root instanceof JTextComponent area && text.equals(area.getText())) return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (says(child, text)) return true;
    return false;
  }

  @ParameterizedTest(name = "Keep from Review = {0}, undone typing = {1}")
  @CsvSource({"false, false", "false, true", "true, false", "true, true"})
  void redoInterruptedOnTheSecondWriteCanRetryWithBothVisibleDrafts(
      boolean fromReview, boolean withUndoneTyping) throws Exception {
    undoKeepWithTwoDrafts();
    failOneCheckedPut(SECOND);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(problem, onEdt(() -> view.statusBar().message()));
    assertEquals(FAILURE, problem);
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
    assertPendingJournal();
    assertEquals(before, store.current().orElseThrow().id());

    if (withUndoneTyping) {
      var panel = view.editorPanel();
      SwingUtilities.invokeAndWait(() -> panel.open(SECOND));
      awaitState(
          () ->
              !panel.comparing()
                  && !panel.isBusy()
                  && SECOND.equals(panel.currentFile())
                  && panel.selectedEditor().area().isEditable(),
          "the editable source for " + SECOND);
      leaveSecondDraftTypingOnRedo(SECOND_BEFORE);
    }

    assertNull(onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));
    awaitState(() -> view.unavailableReason("proposal.accept") == null, "Keep changes from Review");
    if (fromReview) {
      SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
      awaitState(
          () -> !view.proposals().isOpen() && !proposals(view.proposals()).busy(),
          "the kept proposal");
    } else {
      assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    }
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertReplayFinished(kept);

    if (withUndoneTyping) redoSecondDraftTyping();
  }

  @Test
  void undoBothInterruptedOnTheSecondWriteCanRedoWithMoreRecentTyping() throws Exception {
    failOneCheckedPut(SECOND);

    assertEquals(Optional.of(FAILURE), undoBoth().get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertPendingJournal();
    assertEquals(kept, store.current().orElseThrow().id());

    var second = SECOND_DRAFT + "# Continued shed\t \n";
    typeAfterFailure(SECOND, SECOND_KEPT, SECOND_DRAFT, second);
    assertEquals(Optional.empty(), onEdt(view::undoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, second);
    assertReplayFinished(before);

    var outside = FIRST_BEFORE + "# Saved outside Studio\n";
    Files.writeString(site.resolve(FIRST), outside);
    var refusal = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();
    assertTrue(refusal.contains("changed since this decision. No files changed."), refusal);
    assertEquals(outside, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, second);
    assertReplayFinished(before);

    Files.writeString(site.resolve(FIRST), FIRST_BEFORE);
    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, second);
    assertReplayFinished(kept);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoAfterRedoContinuationPreservesDraftOwnership(boolean partial) throws Exception {
    undoKeepWithTwoDrafts();
    failOneCheckedPut(partial ? SECOND : FIRST);

    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertPendingJournal();
    assertEquals(
        "No design edit to undo.", onEdt(() -> view.unavailableReason("edit.undo-workspace-edit")));
    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertReplayFinished(kept);

    assertEquals(Optional.empty(), onEdt(view::undoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, partial ? FIRST_DRAFT : FIRST_BEFORE);
    assertTab(SECOND, SECOND_BEFORE, partial ? SECOND_DRAFT : SECOND_BEFORE);
    assertReplayFinished(before);
  }

  @Test
  void redoInterruptedBeforeWritingCanRetryWithBothDrafts() throws Exception {
    undoKeepWithTwoDrafts();
    failOneCheckedPut(FIRST);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(problem, onEdt(() -> view.statusBar().message()));
    assertEquals(FAILURE, problem);
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, FIRST_BEFORE);
    assertTab(SECOND, SECOND_BEFORE, SECOND_BEFORE);
    assertPendingJournal();
    assertNull(onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));

    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));

    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertReplayFinished(kept);
  }

  @ParameterizedTest(name = "Partial write = {0}, Keep from Review = {1}, undone typing = {2}")
  @CsvSource({
    "false, false, false",
    "false, false, true",
    "false, true, false",
    "false, true, true",
    "true, false, false",
    "true, false, true",
    "true, true, false",
    "true, true, true"
  })
  void undoBothRetryKeepsVisibleDraftsAndSourceRedo(
      boolean partial, boolean fromReview, boolean withUndoneTyping) throws Exception {
    failOneCheckedPut(partial ? SECOND : FIRST);

    assertEquals(Optional.of(FAILURE), undoBoth().get(5, TimeUnit.SECONDS));
    var firstSaved = partial ? FIRST_BEFORE : FIRST_KEPT;
    assertEquals(firstSaved, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, firstSaved, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertPendingJournal();
    assertEquals(kept, store.current().orElseThrow().id());

    var panel = view.editorPanel();
    if (withUndoneTyping) leaveSecondDraftTypingOnRedo(SECOND_KEPT);

    assertNull(onEdt(() -> view.unavailableReason("edit.undo-workspace-edit")));
    assertEquals(Optional.empty(), onEdt(view::undoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
    assertEquals("Redo Keep agent changes", onEdt(() -> panel.historyName(true, false)));
    assertReplayFinished(before);

    if (fromReview) {
      awaitState(
          () -> view.unavailableReason("proposal.accept") == null, "Keep changes from Review");
      SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
      awaitState(
          () -> !view.proposals().isOpen() && !proposals(view.proposals()).busy(),
          "the kept proposal");
    } else {
      assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    }
    assertArrayEquals(
        FIRST_KEPT.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(site.resolve(FIRST)));
    assertArrayEquals(
        SECOND_KEPT.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertReplayFinished(kept);

    assertEquals("Undo Keep agent changes", onEdt(() -> panel.historyName(false, false)));
    if (withUndoneTyping) {
      redoSecondDraftTyping();
      assertTrue(onEdt(panel.textCommands()::undo));
      assertEquals("Redo Typing", onEdt(() -> panel.historyName(true, false)));
      SwingUtilities.invokeAndWait(() -> panel.selectedEditor().area().append("# A new branch\n"));
      assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT + "# A new branch\n");
    }
    assertFalse(onEdt(panel.textCommands()::canRedo));
  }

  private void leaveSecondDraftTypingOnRedo(String saved) throws Exception {
    typeAfterFailure(SECOND, saved, SECOND_DRAFT, SECOND_CONTINUED);
    var panel = view.editorPanel();
    assertTrue(onEdt(panel.textCommands()::undo));
    assertTab(SECOND, saved, SECOND_DRAFT);
    assertEquals("Redo Typing", onEdt(() -> panel.historyName(true, false)));
  }

  private void redoSecondDraftTyping() throws Exception {
    var panel = view.editorPanel();
    assertEquals("Redo Typing", onEdt(() -> panel.historyName(true, false)));
    assertTrue(onEdt(panel.textCommands()::redo));
    assertTab(SECOND, SECOND_KEPT, SECOND_CONTINUED);
    assertArrayEquals(
        SECOND_KEPT.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(site.resolve(SECOND)));
  }

  @Test
  void repeatedRedoFailurePreservesTypingOnBothVisibleDrafts() throws Exception {
    interruptRedoAfterFirstWrite();
    var originalRecord = Files.readString(journal());
    var first = FIRST_DRAFT + "# Continued café ✨\n";
    var second = SECOND_DRAFT + "# Continued shed\t \n";
    typeAfterFailure(FIRST, FIRST_KEPT, FIRST_DRAFT, first);
    typeAfterFailure(SECOND, SECOND_BEFORE, SECOND_DRAFT, second);
    failOneCheckedPut(SECOND);

    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(originalRecord, Files.readString(journal()));
    assertPendingJournal();
    assertEquals(before, store.current().orElseThrow().id());
    assertTab(FIRST, FIRST_KEPT, first);
    assertTab(SECOND, SECOND_BEFORE, second);

    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, first);
    assertTab(SECOND, SECOND_KEPT, second);
    assertReplayFinished(kept);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void redoRefusesAReplacementApprovalEvenWhenItsDigestsMatchTheSite(boolean partial)
      throws Exception {
    undoKeepWithTwoDrafts();
    failOneCheckedPut(partial ? SECOND : FIRST);
    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertPendingJournal();
    var originalApproval = store.current().orElseThrow().digests().get(SECOND.toString());
    var later = SECOND_BEFORE + "# Saved outside Studio\n";
    var digest =
        MessageDigest.getInstance("SHA-256").digest(later.getBytes(StandardCharsets.UTF_8));
    var originalRecord = Files.readString(journal());
    assertTrue(originalRecord.contains(originalApproval));
    var changedRecord = originalRecord.replace(originalApproval, HexFormat.of().formatHex(digest));
    Files.writeString(journal(), changedRecord);
    Files.writeString(site.resolve(SECOND), later);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(
        "Restore stopped at shed.ae. Studio couldn’t confirm that the file still matched your review. "
            + (partial ? "Studio changed 1 file before stopping." : "No files changed."),
        problem);
    assertEquals(problem, onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));
    var firstSaved = partial ? FIRST_KEPT : FIRST_BEFORE;
    assertEquals(firstSaved, Files.readString(site.resolve(FIRST)));
    assertEquals(later, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, firstSaved, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
    assertEquals(before, store.current().orElseThrow().id());

    var reopened = CheckpointStore.open(preferences.checkpointsDirectory(), site);
    assertEquals(later, Files.readString(site.resolve(SECOND)));
    assertEquals(firstSaved, Files.readString(site.resolve(FIRST)));
    assertTrue(reopened.recovered().isEmpty());
    assertEquals(before, reopened.current().orElseThrow().id());
    var confirmed = reopened.interruptedRestore().orElseThrow().completed().written();
    assertEquals(partial ? 1 : 0, confirmed.size());
    if (partial) assertEquals(FIRST.toString(), confirmed.getFirst());

    awaitState(() -> view.unavailableReason("proposal.reject") == null, "close the held Review");
    SwingUtilities.invokeAndWait(() -> view.run("proposal.reject"));
    awaitState(
        () -> !view.proposals().isOpen() && !proposals(view.proposals()).busy(),
        "the closed Review");
    assertFalse(Files.exists(journal()));
    assertEquals(later, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, firstSaved, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
  }

  @Test
  void redoStopsWhenACompletedWriteIsSavedBackToTheApprovedVersion() throws Exception {
    interruptRedoAfterFirstWrite();
    Files.writeString(site.resolve(FIRST), FIRST_BEFORE);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(FIRST.toString(), store.interruptedRestore().orElseThrow().path());
    assertEquals(problem, onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
    assertEquals(before, store.current().orElseThrow().id());
  }

  @Test
  void redoStopsAtALaterSaveWithTheOriginalJournal() throws Exception {
    interruptRedoAfterFirstWrite();
    var later = SECOND_BEFORE + "# Saved outside Studio\n";
    Files.writeString(site.resolve(SECOND), later);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(SECOND.toString(), store.interruptedRestore().orElseThrow().path());
    assertEquals(problem, onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(later, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
    assertEquals(before, store.current().orElseThrow().id());
  }

  private void interruptRedoAfterFirstWrite() throws Exception {
    undoKeepWithTwoDrafts();
    failOneCheckedPut(SECOND);
    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertPendingJournal();
  }

  private void typeAfterFailure(Path file, String saved, String original, String draft)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(file));
      assertEquals(original, editor.currentText());
      editor.selectedEditor().area().append(draft.substring(original.length()));
    });
    assertTab(file, saved, draft);
  }

  private void appendDraft(Path file, String saved, String draft) throws Exception {
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(file));
    awaitState(() -> !editor.isBusy() && editor.selectPath(file), "the editor for " + file);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(saved, editor.currentText());
      editor.selectedEditor().area().append(draft.substring(saved.length()));
    });
    assertTab(file, saved, draft);
  }

  private void assertTab(Path file, String saved, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(file));
      assertEquals(saved, editor.current().buffer.savedText(), "saved text in " + file);
      assertEquals(text, editor.currentText(), "draft in " + file);
      assertEquals(!text.equals(saved), editor.currentDirty(), "dirty state in " + file);
    });
  }

  private void assertPendingJournal() {
    assertTrue(Files.isRegularFile(journal()));
    assertTrue(store.interruptedRestore().isEmpty());
  }

  private void assertReplayFinished(long checkpoint) {
    assertFalse(Files.exists(journal()));
    assertEquals(checkpoint, store.current().orElseThrow().id());
  }

  private Path journal() {
    return store.directory().resolve("restore.json");
  }

  private void failOneCheckedPut(Path file) throws Exception {
    var targetToFail = site.resolve(file);
    var armed = new AtomicBoolean(true);
    CheckpointTestHooks.replaceWrites(
        store,
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path target, MutationCheck check)
              throws IOException {
            FileWrites.ATOMIC.put(
                source,
                target,
                () -> {
                  check.verify();
                  // Fail after staging and validation, before the move can affect the target.
                  if (target.equals(targetToFail) && armed.getAndSet(false))
                    throw new IOException(FAILURE);
                });
          }

          @Override
          public void put(SitePath.Observation source, Path target) throws IOException {
            FileWrites.ATOMIC.put(source, target);
          }

          @Override
          public void delete(Path target) throws IOException {
            FileWrites.ATOMIC.delete(target);
          }
        });
  }

  @ParameterizedTest(name = "External replacement matches kept bytes = {0}")
  @ValueSource(booleans = {true, false})
  void openingAnAddedFileDuringPendingRedoKeepsOneEditor(boolean matching) throws Exception {
    var added = Path.of("arbor.ae");
    var bundled = Path.of("bench.ae");
    var addedText = "# Accepted arbor\n";
    var bundledText = "# Accepted bench\n";
    var bundledDraft = bundledText + "# Pending draft café\t \n";
    var panel = view.editorPanel();
    keepAddedFiles(added, addedText, bundled, bundledText);
    appendDraft(added, addedText, addedText + "# Already undone\n");
    SwingUtilities.invokeAndWait(() -> panel.selectedEditor().area().undoLastAction());
    assertTab(added, addedText, addedText);
    assertEquals("Redo Typing", onEdt(() -> panel.historyName(true, false)));
    appendDraft(bundled, bundledText, bundledDraft);
    var bundledEditor = onEdt(panel::selectedEditor);
    assertEquals(Optional.empty(), undoBoth().get(5, TimeUnit.SECONDS));
    assertFalse(Files.exists(site.resolve(added)));
    assertFalse(Files.exists(site.resolve(bundled)));
    assertEquals(0, mountedEditors(added));
    assertEquals(0, mountedEditors(bundled));

    failOneCheckedPut(added);
    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertPendingJournal();
    var approval = Files.readString(journal());
    assertFalse(Files.exists(site.resolve(added)));
    assertFalse(Files.exists(site.resolve(bundled)));

    var outside = matching ? addedText : "# Created outside Studio\n";
    Files.writeString(site.resolve(added), outside);
    SwingUtilities.invokeAndWait(() -> panel.open(added));
    awaitState(() -> !panel.isBusy() && panel.selectPath(added), "the reopened file");
    var opened = onEdt(panel::selectedEditor);
    assertTab(added, outside, outside);
    assertEquals(1, mountedEditors(added));
    assertEquals(approval, Files.readString(journal()));

    var result = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS);
    if (matching) {
      assertEquals(Optional.empty(), result);
      assertReplayFinished(kept);
      assertEquals(bundledText, Files.readString(site.resolve(bundled)));
    } else {
      assertEquals(
          "The files changed during the earlier restore. Review them again.", result.orElseThrow());
      assertEquals(before, store.current().orElseThrow().id());
      assertFalse(Files.exists(site.resolve(bundled)));
    }
    assertEquals(outside, Files.readString(site.resolve(added)));
    assertEquals(1, mountedEditors(added));
    assertTab(added, outside, outside);
    assertSame(opened, onEdt(panel::selectedEditor));
    if (matching)
      assertEquals("Undo Keep agent changes", onEdt(() -> panel.historyName(false, false)));
    assertEquals(1, mountedEditors(bundled));
    assertTab(bundled, bundledText, bundledDraft);
    assertSame(bundledEditor, onEdt(panel::selectedEditor));
  }

  @Test
  void openingABundledDraftDuringPendingRedoKeepsItsMissingBaselineUntilRetry() throws Exception {
    var first = Path.of("arbor.ae");
    var second = Path.of("bench.ae");
    var firstText = "# Accepted arbor\n";
    var secondText = "# Accepted bench\n";
    var firstDraft = firstText + "# Still parked\n";
    var secondDraft = secondText + "# Pending draft café\t \n";
    var continued = secondDraft + "# More typing\n";
    var panel = view.editorPanel();
    keepAddedFiles(first, firstText, second, secondText);
    appendDraft(first, firstText, firstDraft);
    appendDraft(second, secondText, secondDraft);
    var original = onEdt(panel::selectedEditor);
    assertEquals(Optional.empty(), undoBoth().get(5, TimeUnit.SECONDS));
    failOneCheckedPut(first);
    assertEquals(Optional.of(FAILURE), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    var approval = Files.readString(journal());
    assertFalse(Files.exists(site.resolve(first)));
    assertFalse(Files.exists(site.resolve(second)));

    Files.writeString(site.resolve(second), secondText);
    SwingUtilities.invokeAndWait(() -> panel.open(second));
    awaitState(() -> !panel.isBusy() && panel.selectPath(second), "the recovered draft");
    assertTab(second, secondText, secondDraft);
    assertSame(original, onEdt(panel::selectedEditor));
    assertEquals(secondText, onEdt(() -> panel.current().buffer.diskChange()));
    typeAfterFailure(second, secondText, secondDraft, continued);

    var save = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> panel.saveCurrent(save::complete));
    assertEquals(SaveResult.CONFLICT, save.get(5, TimeUnit.SECONDS).result());
    assertEquals(secondText, Files.readString(site.resolve(second)));
    assertEquals(approval, Files.readString(journal()));
    assertEquals(0, mountedEditors(first));
    awaitState(() -> !panel.writes().pending(), "completed save attempt");

    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));
    assertReplayFinished(kept);
    assertEquals(firstText, Files.readString(site.resolve(first)));
    assertEquals(secondText, Files.readString(site.resolve(second)));
    assertEquals(1, mountedEditors(first));
    assertEquals(1, mountedEditors(second));
    assertTab(first, firstText, firstDraft);
    assertTab(second, secondText, continued);
    assertSame(original, onEdt(panel::selectedEditor));
    assertNull(onEdt(() -> panel.current().buffer.diskChange()));
  }

  private void keepAddedFiles(Path added, String addedText, Path bundled, String bundledText)
      throws Exception {
    var panel = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.selectPath(FIRST));
      panel.selectedEditor().area().undoLastAction();
      assertTrue(panel.selectPath(SECOND));
      panel.selectedEditor().area().undoLastAction();
    });
    var review = proposals(view.proposals());
    awaitState(() -> review.agentTurnUnavailableReason() == null, "agent checkpoint controls");
    var turn = onEdt(review::prepareAgentTurn).get(5, TimeUnit.SECONDS);
    Files.writeString(site.resolve(added), addedText);
    Files.writeString(site.resolve(bundled), bundledText);
    onEdt(() -> review.finishAgentTurn(turn)).get(5, TimeUnit.SECONDS);
    awaitState(() -> view.unavailableReason("proposal.accept") == null, "Keep changes");
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    awaitState(() -> !review.isOpen() && !review.busy(), "the kept additions");
    before = store.previous().orElseThrow().id();
    kept = store.current().orElseThrow().id();
  }

  private long mountedEditors(Path file) throws Exception {
    return onEdt(() ->
        view.editorPanel().openTabs().stream()
            .filter(tab -> tab.editor.file().equals(file))
            .count());
  }
}
