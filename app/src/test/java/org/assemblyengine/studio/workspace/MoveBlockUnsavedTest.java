package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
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
