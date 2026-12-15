package org.assemblyengine.studio.workspace;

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
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoveBlockUnsavedTest {
  private static final Path SOURCE = Path.of("site.ae");
  private static final Path DESTINATION = Path.of("platform.ae");
  private static final BlockMove.Destination EXISTING =
      new BlockMove.Destination(DESTINATION, BlockMove.DestinationKind.EXISTING);
  private static final BlockMove.Destination NEW =
      new BlockMove.Destination(DESTINATION, BlockMove.DestinationKind.NEW);
  private static final String SITE = "site sample {}\n";
  private static final String BLOCK = "cells platform {\n}\n";
  private static final String ORIGINAL = SITE + "\n" + BLOCK;
  private static final String TARGET = "# Destination\n";
  private static final String NEWER = "# More typing\n";
  private static final String OUTSIDE = "# Changed outside Studio\n";
  private static final LanguageServer.Diagnostic FINDING =
      new LanguageServer.Diagnostic(
          "site.ae",
          2,
          0,
          5,
          1,
          "AE2002",
          "platform",
          "not_accepted",
          "A site file cannot hold a `cells` block.",
          null);

  @TempDir Path root;

  private EditorPanel panel;
  private final SessionOperations operations = new SessionOperations();
  private final LanguageServer lsp = language();

  @BeforeEach
  void openSource() throws Exception {
    Files.writeString(root.resolve(SOURCE), ORIGINAL);
    var site = DemoSite.openLocal(root);
    panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(site, ignored -> {}, ignored -> null, operations, lsp);
        });
    open(SOURCE);
  }

  @AfterEach
  void dispose() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void typingAfterConfirmationWhileTheInputsAreQueuedDeclinesTheMove() throws Exception {
    openDestination();
    var gate = new CompletableFuture<Void>().orTimeout(10, TimeUnit.SECONDS);
    var outcome = new CompletableFuture<BlockMove.Outcome>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel.siteIo(gate::join, ignored -> {});
        var offer = offer(DESTINATION);
        panel.moveBlock(offer, EXISTING, () -> null, outcome::complete);
        panel.selectedEditor().area().append(NEWER);
      });
    } finally {
      gate.complete(null);
    }
    var declined = assertInstanceOf(BlockMove.Outcome.Declined.class, completed(outcome));
    assertTrue(declined.message().contains("The open files changed."));
    assertUnmoved(TARGET);
    assertEquals(TARGET + NEWER, openText(DESTINATION));
  }

  @Test
  void replacingTheDestinationTabWithIdenticalTextDoesNotTransferApproval() throws Exception {
    openDestination();
    var offer = onEdt(() -> offer(DESTINATION));
    SwingUtilities.invokeAndWait(panel::discardCurrent);
    open(DESTINATION);
    assertInstanceOf(BlockMove.Outcome.Declined.class, completed(move(offer)));
    assertUnmoved(TARGET);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aDestinationChangedAfterTheReadLeavesBothFilesAlone(boolean create) throws Exception {
    if (!create) Files.writeString(root.resolve(DESTINATION), TARGET);
    var gate = pauseBeforeApplying();
    var outcome = new CompletableFuture<BlockMove.Outcome>();
    try {
      SwingUtilities.invokeAndWait(() ->
          panel.moveBlock(
              offer(create ? null : DESTINATION),
              create ? NEW : EXISTING,
              () -> null,
              outcome::complete));
      gate.waiting().get(5, TimeUnit.SECONDS);
      Files.writeString(root.resolve(DESTINATION), NEWER);
    } finally {
      gate.proceed().complete(null);
    }
    var declined = assertInstanceOf(BlockMove.Outcome.Declined.class, completed(outcome));
    assertTrue(declined.message().contains("platform.ae"));
    assertUnmoved(NEWER);
    assertEquals("No design edit to undo.", onEdt(() -> panel.designHistoryReason(false)));
  }

  @Test
  void disposingTheEditorWithAReadQueuedDoesNotMoveTheBlock() throws Exception {
    var gate = new CompletableFuture<Void>().orTimeout(10, TimeUnit.SECONDS);
    var outcome = new CompletableFuture<BlockMove.Outcome>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel.siteIo(gate::join, ignored -> {});
        panel.moveBlock(offer(null), NEW, () -> null, outcome::complete);
        panel.dispose();
      });
    } finally {
      gate.complete(null);
    }
    assertInstanceOf(BlockMove.Outcome.Declined.class, completed(outcome));
    assertEquals(ORIGINAL, Files.readString(root.resolve(SOURCE)));
    assertFalse(Files.exists(root.resolve(DESTINATION)));
  }

  @Test
  void diskConflictAfterTheMoveReportsThePartialSave() throws Exception {
    openDestination();
    var firstSave = holdSaveDelivery();
    var outcome = move(onEdt(() -> offer(DESTINATION)));
    var deliver = firstSave.poll(5, TimeUnit.SECONDS);
    assertNotNull(deliver);
    Files.writeString(root.resolve(DESTINATION), "# Changed outside Studio\n");
    SwingUtilities.invokeAndWait(deliver);
    var last = firstSave.poll(5, TimeUnit.SECONDS);
    assertNotNull(last);
    SwingUtilities.invokeAndWait(last);

    var partial = assertInstanceOf(BlockMove.Outcome.MovedNotSaved.class, completed(outcome));
    assertEquals(
        "The block was moved, but Studio couldn't save platform.ae because it changed on disk."
            + " Its tab holds the move. Save it to keep the move on disk.",
        partial.message());
    assertEquals(SITE, Files.readString(root.resolve(SOURCE)));
    assertEquals("# Changed outside Studio\n", Files.readString(root.resolve(DESTINATION)));
    assertEquals(TARGET + "\n" + BLOCK, openText(DESTINATION));
  }

  @Test
  void typingInTheSecondTabDuringTheFirstSaveIsKeptUnwritten() throws Exception {
    openDestination();
    var firstSave = holdSaveDelivery();
    var outcome = move(onEdt(() -> offer(DESTINATION)));
    var deliver = firstSave.poll(5, TimeUnit.SECONDS);
    assertNotNull(deliver);
    SwingUtilities.invokeAndWait(() -> {
      panel.selectedEditor().area().append(NEWER);
      deliver.run();
    });

    var partial = assertInstanceOf(BlockMove.Outcome.MovedNotSaved.class, completed(outcome));
    assertTrue(partial.message().contains("platform.ae because its tab changed"));
    assertEquals(SITE, Files.readString(root.resolve(SOURCE)));
    assertEquals(TARGET, Files.readString(root.resolve(DESTINATION)));
    assertEquals(TARGET + "\n" + BLOCK + NEWER, openText(DESTINATION));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void typingAfterTheLastSaveSnapshotStaysInTheTabWhileTheMoveIsSaved(boolean sourceNeedsSave)
      throws Exception {
    if (!sourceNeedsSave) {
      Files.writeString(root.resolve(SOURCE), SITE);
      var reloaded = new CompletableFuture<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> panel.reloadCurrent(reloaded::complete));
      assertEquals(SaveResult.SAVED, reloaded.get(5, TimeUnit.SECONDS).result());
      assertEquals(SITE, openText(SOURCE));
      SwingUtilities.invokeAndWait(() -> panel.selectedEditor().area().append("\n" + BLOCK));
    }
    openDestination();
    var deliveries = holdSaveDelivery();
    var outcome = move(onEdt(() -> offer(DESTINATION)));
    if (sourceNeedsSave) {
      var first = deliveries.poll(5, TimeUnit.SECONDS);
      assertNotNull(first);
      SwingUtilities.invokeAndWait(first);
    }
    var last = deliveries.poll(5, TimeUnit.SECONDS);
    assertNotNull(last);
    assertEquals(TARGET + "\n" + BLOCK, Files.readString(root.resolve(DESTINATION)));
    SwingUtilities.invokeAndWait(() -> {
      panel.selectedEditor().area().append(NEWER);
      last.run();
    });

    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(outcome));
    assertEquals(SITE, Files.readString(root.resolve(SOURCE)));
    assertEquals(TARGET + "\n" + BLOCK, Files.readString(root.resolve(DESTINATION)));
    assertEquals(TARGET + "\n" + BLOCK + NEWER, openText(DESTINATION));
  }

  @Test
  void anApprovedMoveToAnOpenFileIsOneUndoAndRedoStep() throws Exception {
    openDestination();
    SwingUtilities.invokeAndWait(() -> panel.selectedEditor().area().append(NEWER));
    var offer = onEdt(() -> offer(DESTINATION));
    assertEquals(List.of(DESTINATION), offer.unsaved());
    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move(offer)));
    assertEquals(SITE, Files.readString(root.resolve(SOURCE)));
    var moved = TARGET + NEWER + "\n" + BLOCK;
    assertEquals(moved, Files.readString(root.resolve(DESTINATION)));

    assertTrue(onEdt(() -> panel.replayDesign(false)).get(5, TimeUnit.SECONDS).isEmpty());
    assertEquals(ORIGINAL, openText(SOURCE));
    assertEquals(TARGET + NEWER, openText(DESTINATION));
    assertTrue(onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS).isEmpty());
    assertEquals(SITE, openText(SOURCE));
    assertEquals(moved, openText(DESTINATION));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void redoOfMoveToNewFileRestoresItsUnsavedDraft(boolean sourceOpen) throws Exception {
    if (!sourceOpen) SwingUtilities.invokeAndWait(panel::discardCurrent);
    moveToNewFile();
    assertEquals(SITE, Files.readString(root.resolve(SOURCE)));
    assertEquals(BLOCK, Files.readString(root.resolve(DESTINATION)));

    open(DESTINATION);
    var editor = onEdt(panel::selectedEditor);
    var link = onEdt(() -> editor.linkedEdit(false));
    assertNotNull(link);
    SwingUtilities.invokeAndWait(() -> editor.area().append(NEWER));
    assertEquals(BLOCK + NEWER, openText(DESTINATION));

    undoBothFromPreview();
    assertEquals(Optional.empty(), panel.openDesignText(DESTINATION));
    assertFalse(Files.exists(root.resolve(DESTINATION)));
    assertEquals(sourceOpen ? SITE : ORIGINAL, Files.readString(root.resolve(SOURCE)));
    assertEquals(
        sourceOpen ? Optional.of(ORIGINAL) : Optional.empty(), panel.openDesignText(SOURCE));

    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS));
    assertEquals(SITE, Files.readString(root.resolve(SOURCE)));
    assertEquals(BLOCK, Files.readString(root.resolve(DESTINATION)));
    assertEquals(sourceOpen ? Optional.of(SITE) : Optional.empty(), panel.openDesignText(SOURCE));
    assertEquals(BLOCK + NEWER, openText(DESTINATION));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.selectPath(DESTINATION));
      assertSame(editor, panel.selectedEditor());
      assertSame(link, editor.linkedEdit(false));
      assertTrue(editor.area().isEditable());
      assertTrue(panel.currentDirty());
      assertEquals(BLOCK, panel.current().buffer.savedText());
    });

    assertEquals(SaveResult.SAVED, saveCurrent().result());
    assertEquals(BLOCK + NEWER, Files.readString(root.resolve(DESTINATION)));
    SwingUtilities.invokeAndWait(() -> editor.area().append(TARGET));
    Files.writeString(root.resolve(DESTINATION), OUTSIDE);
    var refused = saveCurrent();
    assertEquals(SaveResult.CONFLICT, refused.result());
    assertNotNull(refused.conflict());
    assertEquals(OUTSIDE, Files.readString(root.resolve(DESTINATION)));
    assertEquals(BLOCK + NEWER + TARGET, openText(DESTINATION));
  }

  @Test
  void outsideCreationBlocksRedoAndOpeningItRecoversTheDraft() throws Exception {
    SwingUtilities.invokeAndWait(panel::discardCurrent);
    moveToNewFile();
    open(DESTINATION);
    var editor = onEdt(panel::selectedEditor);
    SwingUtilities.invokeAndWait(() -> editor.area().append(NEWER));
    undoBothFromPreview();

    Files.writeString(root.resolve(DESTINATION), OUTSIDE);
    var refusal = onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS).orElseThrow();
    assertTrue(refusal.contains("platform.ae changed after undo"), refusal);
    assertEquals(ORIGINAL, Files.readString(root.resolve(SOURCE)));
    assertEquals(OUTSIDE, Files.readString(root.resolve(DESTINATION)));
    assertEquals(Optional.empty(), panel.openDesignText(DESTINATION));

    open(DESTINATION);
    assertEquals(BLOCK + NEWER, openText(DESTINATION));
    SwingUtilities.invokeAndWait(() -> {
      assertSame(editor, panel.selectedEditor());
      assertEquals(OUTSIDE, panel.current().buffer.diskChange());
      assertEquals("No design edit to redo.", panel.designHistoryReason(true));
      assertTrue(panel.currentDirty());
      assertTrue(editor.area().isEditable());
    });
  }

  @Test
  void refusedRedoRecoversTheDraftWithItsMissingSaveBaseline() throws Exception {
    SwingUtilities.invokeAndWait(panel::discardCurrent);
    moveToNewFile();
    assertEquals(Optional.empty(), onEdt(() -> panel.openDesignText(SOURCE)));
    open(DESTINATION);
    var destination = onEdt(panel::selectedEditor);
    SwingUtilities.invokeAndWait(() -> destination.area().append(NEWER));
    undoBothFromPreview();
    assertFalse(Files.exists(root.resolve(DESTINATION)));
    assertEquals(ORIGINAL, Files.readString(root.resolve(SOURCE)));
    open(SOURCE);

    // With no watcher, Redo's disk check reloads the source and retires the branch.
    Files.writeString(root.resolve(SOURCE), OUTSIDE);
    var refusal = onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS).orElseThrow();
    DesignEditUndoTest.awaitIdle(operations);
    assertTrue(refusal.contains("site.ae changed on disk, so Studio reloaded it."), refusal);
    assertEquals("No design edit to redo.", onEdt(() -> panel.designHistoryReason(true)));
    assertEquals(OUTSIDE, openText(SOURCE));
    assertEquals(OUTSIDE, Files.readString(root.resolve(SOURCE)));
    assertFalse(Files.exists(root.resolve(DESTINATION)));
    assertEquals(BLOCK + NEWER, openText(DESTINATION));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.selectPath(DESTINATION));
      assertSame(destination, panel.selectedEditor());
      assertTrue(panel.currentDirty());
      assertTrue(destination.area().isEditable());
    });

    Files.writeString(root.resolve(DESTINATION), BLOCK);
    var save = saveCurrent();
    assertEquals(SaveResult.CONFLICT, save.result());
    assertNotNull(save.conflict());
    assertEquals(BLOCK, Files.readString(root.resolve(DESTINATION)));
    assertEquals(BLOCK + NEWER, openText(DESTINATION));
  }

  @Test
  void redoOfMoveToNewFileRestoresSourceRedoAndTheSaveGuard() throws Exception {
    var editor = undoMoveWithSourceRedo();
    assertEquals(ORIGINAL, openText(SOURCE));

    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.selectPath(DESTINATION));
      assertSame(editor, panel.selectedEditor());
      assertTrue(editor.area().isEditable());
      assertFalse(panel.currentDirty());
      assertEquals("Redo Typing", panel.historyName(true, false));
      assertEquals("No design edit to redo.", panel.designHistoryReason(true));
      editor.area().redoLastAction();
      assertTrue(panel.currentDirty());
    });
    assertEquals(SITE, openText(SOURCE));
    assertEquals(BLOCK + NEWER, openText(DESTINATION));
    assertEquals(BLOCK, Files.readString(root.resolve(DESTINATION)));

    Files.writeString(root.resolve(DESTINATION), OUTSIDE);
    var refused = saveCurrent();
    assertEquals(SaveResult.CONFLICT, refused.result());
    assertNotNull(refused.conflict());
    assertEquals(OUTSIDE, Files.readString(root.resolve(DESTINATION)));
    assertEquals(BLOCK + NEWER, openText(DESTINATION));

    Files.writeString(root.resolve(DESTINATION), BLOCK);
    assertEquals(SaveResult.SAVED, saveCurrent().result());
    assertEquals(BLOCK + NEWER, Files.readString(root.resolve(DESTINATION)));
    assertFalse(onEdt(panel::currentDirty));
  }

  @Test
  void closeSkipsRedoOnlyTabAndStillOffersToSaveUnsavedFiles() throws Exception {
    var notes = Path.of("notes.ae");
    var notesFile = Files.writeString(root.resolve(notes), TARGET);
    var site =
        DemoSiteFixture.localWithFakeLanguage(root.toRealPath(), lsp, List.of(SOURCE, notes));
    var view =
        onEdt(() -> {
          panel.dispose();
          var runs = new MutationRuns();
          var workspace =
              new WorkspaceView(
                  site,
                  ignored -> {},
                  ignored -> {},
                  null,
                  null,
                  runs,
                  new LocalCommandRuns(runs.ownership()),
                  operations);
          workspace.stopWatchingSiteForTest();
          panel = workspace.editorPanel();
          return workspace;
        });
    try {
      awaitState(() -> SOURCE.equals(panel.currentFile()), "the workspace's source tab");
      // With no open source tab, Undo restores the source directly on disk.
      assertTrue(onEdt(panel::closeCurrent));
      var parked = undoMoveWithSourceRedo();
      assertEquals(ORIGINAL, Files.readString(root.resolve(SOURCE)));
      SwingUtilities.invokeAndWait(() ->
          view.fileDialogDisplayForTest((title, _) -> fail("Unexpected close prompt: " + title)));
      assertTrue(requestClose(view));

      open(notes);
      SwingUtilities.invokeAndWait(() -> {
        panel.selectedEditor().area().append(NEWER);
        view.fileDialogDisplayForTest((title, dialog) -> {
          assertEquals("Close site", title);
          assertEquals("Save all", dialog.primaryButton().getText());
          dialog.primaryButton().doClick(0);
        });
      });
      assertTrue(requestClose(view));
      assertEquals(TARGET + NEWER, Files.readString(notesFile));
      assertFalse(Files.exists(root.resolve(DESTINATION)));

      Files.writeString(root.resolve(DESTINATION), OUTSIDE);
      open(DESTINATION);
      SwingUtilities.invokeAndWait(() -> {
        assertNotSame(parked, panel.selectedEditor());
        assertEquals(OUTSIDE, panel.currentText());
        assertFalse(panel.currentDirty());
        assertNull(panel.selectedEditor().historyName(true));
        assertEquals("No design edit to redo.", panel.designHistoryReason(true));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private AeEditor undoMoveWithSourceRedo() throws Exception {
    moveToNewFile();
    open(DESTINATION);
    var editor = onEdt(panel::selectedEditor);
    SwingUtilities.invokeAndWait(() -> {
      editor.area().append(NEWER);
      editor.area().undoLastAction();
      assertEquals(BLOCK, panel.currentText());
      assertFalse(panel.currentDirty());
      assertEquals("Redo Typing", panel.historyName(true, false));
    });
    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(false)).get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
    assertFalse(Files.exists(root.resolve(DESTINATION)));
    assertEquals(Optional.empty(), onEdt(() -> panel.openDesignText(DESTINATION)));
    assertNull(onEdt(() -> panel.designHistoryReason(true)));
    return editor;
  }

  private static boolean requestClose(WorkspaceView view) throws Exception {
    var closed = new CompletableFuture<Boolean>();
    SwingUtilities.invokeAndWait(
        () -> view.requestClose(() -> closed.complete(true), () -> closed.complete(false)));
    return closed.get(5, TimeUnit.SECONDS);
  }

  private void moveToNewFile() throws Exception {
    var result = new CompletableFuture<BlockMove.Outcome>();
    SwingUtilities.invokeAndWait(
        () -> panel.moveBlock(offer(null), NEW, () -> null, result::complete));
    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(result));
  }

  private EditorPanel.SaveOutcome saveCurrent() throws Exception {
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> panel.saveCurrent(saved::complete));
    var outcome = saved.get(5, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(operations);
    return outcome;
  }

  private void undoBothFromPreview() throws Exception {
    var confirmation = new CompletableFuture<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> panel.onHistoryConfirmation(confirmation::complete));
    var undo = onEdt(() -> panel.replayDesign(false));
    var sheet = confirmation.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Undo both", sheet.primaryButton().getText());
      sheet.primaryButton().doClick(0);
    });
    assertEquals(Optional.empty(), undo.get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
  }

  private record WorkerGate(CompletableFuture<Void> waiting, CompletableFuture<Void> proceed) {}

  private WorkerGate pauseBeforeApplying() throws Exception {
    var waiting = new CompletableFuture<Void>();
    var proceed = new CompletableFuture<Void>().orTimeout(10, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var unsubscribe = new AtomicReference<Runnable>();
      unsubscribe.set(
          operations.onAvailabilityChanged(() -> {
            if (!operations.writing()) return;
            unsubscribe.get().run();
            // This write reservation is registered before the prepared edit enters the queue.
            panel.siteIo(
                () -> {
                  waiting.complete(null);
                  return proceed.join();
                },
                ignored -> {});
          }));
    });
    return new WorkerGate(waiting, proceed);
  }

  private void open(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> panel.open(file));
    awaitState(() -> file.equals(panel.currentFile()), "the " + file + " tab");
  }

  private void openDestination() throws Exception {
    Files.writeString(root.resolve(DESTINATION), TARGET);
    open(DESTINATION);
  }

  private EditorPanel.MoveOffer offer(Path existing) {
    return panel.offerMove(BlockMove.Finding.seen(FINDING, lsp), existing);
  }

  private CompletableFuture<BlockMove.Outcome> move(EditorPanel.MoveOffer offer) throws Exception {
    var result = new CompletableFuture<BlockMove.Outcome>();
    SwingUtilities.invokeAndWait(
        () -> panel.moveBlock(offer, EXISTING, () -> null, result::complete));
    return result;
  }

  private LinkedBlockingQueue<Runnable> holdSaveDelivery() throws Exception {
    var deliveries = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> panel.saveDeliveryForTest(deliveries::add));
    return deliveries;
  }

  private BlockMove.Outcome completed(CompletableFuture<BlockMove.Outcome> result)
      throws Exception {
    var outcome = result.get(5, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(operations);
    return outcome;
  }

  private String openText(Path file) throws Exception {
    return onEdt(() -> panel.openDesignText(file).orElseThrow());
  }

  private void assertUnmoved(String destinationText) throws Exception {
    assertEquals(ORIGINAL, Files.readString(root.resolve(SOURCE)));
    assertEquals(ORIGINAL, openText(SOURCE));
    assertEquals(destinationText, Files.readString(root.resolve(DESTINATION)));
  }

  private static LanguageServer language() {
    var offline = new UnavailableLanguageServer();
    var versions = new HashMap<String, Integer>();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "diagnostics" -> List.of(FINDING);
                  case "fileVersions" -> Map.copyOf(versions);
                  case "openDocument" -> versions.put(args[0].toString(), 1);
                  case "changeDocument" -> versions.merge(args[0].toString(), 1, Integer::sum);
                  case "closeDocument" -> versions.remove(args[0].toString());
                  default -> method.invoke(offline, args);
                });
  }
}
