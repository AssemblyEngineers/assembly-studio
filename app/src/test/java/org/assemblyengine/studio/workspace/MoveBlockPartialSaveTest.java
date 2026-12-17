package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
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
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A move saves the destination before the source, so at every moment one of the two files on disk
/// holds the block. Each test stops the move at one point and checks both files, both tabs and the
/// words the builder is shown.
class MoveBlockPartialSaveTest {
  private static final Path SOURCE = Path.of("site.ae");
  private static final Path DESTINATION = Path.of("platform.ae");
  private static final BlockMove.Destination EXISTING =
      new BlockMove.Destination(DESTINATION, BlockMove.DestinationKind.EXISTING);
  private static final String SITE = "site sample {}\n";
  private static final String BLOCK = "cells platform {\n}\n";
  private static final String ORIGINAL = SITE + "\n" + BLOCK;
  private static final String TARGET = "# Destination\n";
  private static final String MOVED = TARGET + "\n" + BLOCK;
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
  void openBothFiles() throws Exception {
    Files.writeString(root.resolve(SOURCE), ORIGINAL);
    Files.writeString(root.resolve(DESTINATION), TARGET);
    startStudio();
  }

  @AfterEach
  void dispose() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void destinationChangedBeforeItsSaveLeavesTheBlockInTheSource() throws Exception {
    beforeWriting(DESTINATION, () -> Files.writeString(root.resolve(DESTINATION), OUTSIDE));

    assertEquals(
        "The block is still in site.ae. Studio couldn’t save platform.ae because it changed on"
            + " disk, so the copy of the block is only in its tab. Compare platform.ae with the"
            + " disk version and save it, then move the block again.",
        partial(move()));
    assertFiles(ORIGINAL, OUTSIDE);
    assertTabs(ORIGINAL, MOVED);
  }

  @Test
  void destinationChangedBetweenTheSavesKeepsTheSourceAsItWas() throws Exception {
    var deliveries = holdSaveDelivery();
    var outcome = move();
    var destinationSaved = deliveries.poll(5, TimeUnit.SECONDS);
    assertNotNull(destinationSaved);
    assertEquals(MOVED, Files.readString(root.resolve(DESTINATION)));
    Files.writeString(root.resolve(DESTINATION), OUTSIDE);
    SwingUtilities.invokeAndWait(destinationSaved);

    assertEquals(
        "platform.ae changed on disk after Studio saved the block there, and it no longer has"
            + " the block. Studio left site.ae as it was, so the block is still there.",
        partial(outcome));
    assertFiles(ORIGINAL, OUTSIDE);
    assertTabs(ORIGINAL, MOVED);
  }

  @Test
  void destinationChangedAfterBothSavesIsAnOrdinaryOutsideChange() throws Exception {
    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move()));
    Files.writeString(root.resolve(DESTINATION), OUTSIDE);

    assertFiles(SITE, OUTSIDE);
    assertTabs(SITE, MOVED);
  }

  @Test
  void sourceChangedOnDiskDuringItsSaveKeepsTheOtherProgramsVersion() throws Exception {
    beforeWriting(SOURCE, () -> Files.writeString(root.resolve(SOURCE), OUTSIDE));

    assertEquals(
        "platform.ae now has the block. Studio couldn’t save site.ae because it changed on disk,"
            + " so site.ae on disk is as the other program left it. Its tab shows site.ae without"
            + " the block. Compare site.ae with the disk version before you save it.",
        partial(move()));
    assertFiles(OUTSIDE, MOVED);
    assertTabs(SITE, MOVED);
  }

  @Test
  void sourceChangedOnDiskBetweenTheSavesIsNotOverwritten() throws Exception {
    var deliveries = holdSaveDelivery();
    var outcome = move();
    var destinationSaved = deliveries.poll(5, TimeUnit.SECONDS);
    assertNotNull(destinationSaved);
    Files.writeString(root.resolve(SOURCE), OUTSIDE);
    SwingUtilities.invokeAndWait(destinationSaved);

    assertEquals(
        "platform.ae now has the block, but Studio couldn’t take it out of site.ae and left that"
            + " file as it is. Check site.ae: if it still has the block, move the block again to"
            + " take it out.",
        partial(outcome));
    assertFiles(OUTSIDE, MOVED);
    assertTabs(OUTSIDE, MOVED);
  }

  @Test
  void aFailedDestinationWriteLeavesTheBlockInTheSource() throws Exception {
    failWriting(DESTINATION);

    assertEquals(
        "The block is still in site.ae. Studio couldn’t save platform.ae (Disk full), so the copy"
            + " of the block is only in its tab. Save platform.ae, then move the block again.",
        partial(move()));
    assertFiles(ORIGINAL, TARGET);
    assertTabs(ORIGINAL, MOVED);
  }

  @Test
  void aFailedSourceWriteLeavesTheBlockInBothFilesOnDisk() throws Exception {
    failWriting(SOURCE);

    assertEquals(
        "platform.ae now has the block. Studio couldn’t save site.ae (Disk full), so site.ae on"
            + " disk still has its copy. Its tab shows site.ae without the block. Save site.ae to"
            + " finish the move.",
        partial(move()));
    assertFiles(ORIGINAL, MOVED);
    assertTabs(SITE, MOVED);
  }

  @Test
  void aClosedSourceIsWrittenOnlyAfterTheDestinationIsSaved() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.selectPath(SOURCE));
      panel.discardCurrent();
    });
    failWriting(DESTINATION);

    assertEquals(
        "The block is still in site.ae. Studio couldn’t save platform.ae (Disk full), so the copy"
            + " of the block is only in its tab. Save platform.ae, then move the block again.",
        partial(move()));
    assertFiles(ORIGINAL, TARGET);
    assertEquals(MOVED, openText(DESTINATION));

    SwingUtilities.invokeAndWait(() -> EditorTestHooks.saveWrite(panel, null));
    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move()));
    assertFiles(SITE, MOVED);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void movingAgainAfterRestartFinishesThePartialMoveWithoutACopy(boolean sourceFailed)
      throws Exception {
    failWriting(sourceFailed ? SOURCE : DESTINATION);
    partial(move());
    // Closing Studio discards the unsaved tabs, so only the disk carries the move over.
    SwingUtilities.invokeAndWait(panel::dispose);
    startStudio();
    assertTabs(ORIGINAL, sourceFailed ? MOVED : TARGET);

    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move()));
    assertFiles(SITE, MOVED);
    assertTabs(SITE, MOVED);
  }

  @Test
  void closingTheSourceTabAfterAFailedSaveThenMovingAgainFinishesTheMove() throws Exception {
    failWriting(SOURCE);
    partial(move());
    SwingUtilities.invokeAndWait(() -> {
      EditorTestHooks.saveWrite(panel, null);
      assertTrue(panel.selectPath(SOURCE));
      panel.discardCurrent();
    });
    assertEquals(Optional.empty(), onEdt(() -> panel.openDesignText(SOURCE)));
    open(SOURCE);
    assertEquals(ORIGINAL, openText(SOURCE));

    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move()));
    assertFiles(SITE, MOVED);
    assertTabs(SITE, MOVED);
  }

  @Test
  void aMoveThatStoppedPartwayStaysSaidAboveTheTabsUntilTheNextMove() throws Exception {
    failWriting(SOURCE);
    var said = partial(move());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Optional.of(said), panel.moveNotice());
      EditorTestHooks.saveWrite(panel, null);
      assertTrue(panel.selectPath(SOURCE));
      panel.discardCurrent();
      assertEquals(Optional.of(said), panel.moveNotice(), "closing a tab keeps the message");
    });
    open(SOURCE);
    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move()));
    SwingUtilities.invokeAndWait(() -> assertEquals(Optional.empty(), panel.moveNotice()));
  }

  @Test
  void dismissingTheMoveMessageRemovesIt() throws Exception {
    failWriting(SOURCE);
    partial(move());
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.moveNotice().isPresent());
      panel.dismissMoveNotice();
      assertEquals(Optional.empty(), panel.moveNotice());
    });
  }

  @Test
  void savingTheCopyThenMovingAgainTakesTheBlockOutOfTheSource() throws Exception {
    failWriting(DESTINATION);
    partial(move());
    SwingUtilities.invokeAndWait(() -> EditorTestHooks.saveWrite(panel, null));
    SwingUtilities.invokeAndWait(() -> assertTrue(panel.selectPath(DESTINATION)));
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> panel.saveCurrent(saved::complete));
    saved.get(5, TimeUnit.SECONDS);
    assertFiles(ORIGINAL, MOVED);

    assertInstanceOf(BlockMove.Outcome.Saved.class, completed(move()));
    assertFiles(SITE, MOVED);
    assertTabs(SITE, MOVED);
  }

  @Test
  void undoAndRedoAfterAFailedSourceWriteMoveBothTabs() throws Exception {
    failWriting(SOURCE);
    partial(move());

    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(false)).get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
    assertTabs(ORIGINAL, TARGET);
    assertFiles(ORIGINAL, MOVED);

    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
    assertTabs(SITE, MOVED);
    assertFiles(ORIGINAL, MOVED);
  }

  @Test
  void undoAfterAFailedDestinationWriteTakesTheCopyOut() throws Exception {
    failWriting(DESTINATION);
    partial(move());

    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(false)).get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
    assertTabs(ORIGINAL, TARGET);
    assertFiles(ORIGINAL, TARGET);
    assertEquals(false, onEdt(() -> panel.selectPath(DESTINATION) && panel.currentDirty()));

    assertEquals(Optional.empty(), onEdt(() -> panel.replayDesign(true)).get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
    assertTabs(ORIGINAL, MOVED);
    assertFiles(ORIGINAL, TARGET);
  }

  private void startStudio() throws Exception {
    var site = DemoSite.openLocal(root);
    panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(site, ignored -> {}, ignored -> null, operations, lsp);
        });
    open(SOURCE);
    open(DESTINATION);
  }

  private interface DiskChange {
    void run() throws IOException;
  }

  /// Changes a file on disk as another program would, just before Studio writes it.
  private void beforeWriting(Path file, DiskChange change) throws Exception {
    SwingUtilities.invokeAndWait(() ->
        EditorTestHooks.saveWrite(
            panel,
            (saving, snapshot, approved) -> {
              if (saving.equals(file)) change.run();
              return snapshot.write(approved);
            }));
  }

  private void failWriting(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() ->
        EditorTestHooks.saveWrite(
            panel,
            (saving, snapshot, approved) -> {
              if (saving.equals(file)) throw new IOException("Disk full");
              return snapshot.write(approved);
            }));
  }

  private LinkedBlockingQueue<Runnable> holdSaveDelivery() throws Exception {
    var deliveries = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> EditorTestHooks.saveDelivery(panel, deliveries::add));
    return deliveries;
  }

  private CompletableFuture<BlockMove.Outcome> move() throws Exception {
    var result = new CompletableFuture<BlockMove.Outcome>();
    SwingUtilities.invokeAndWait(() -> {
      var offer = panel.offerMove(BlockMove.Finding.seen(FINDING, lsp), DESTINATION);
      panel.moveBlock(offer, EXISTING, () -> null, result::complete);
    });
    return result;
  }

  private String partial(CompletableFuture<BlockMove.Outcome> outcome) throws Exception {
    return assertInstanceOf(BlockMove.Outcome.MovedNotSaved.class, completed(outcome)).message();
  }

  private BlockMove.Outcome completed(CompletableFuture<BlockMove.Outcome> result)
      throws Exception {
    var outcome = result.get(5, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(operations);
    return outcome;
  }

  private void open(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> panel.open(file));
    awaitState(() -> file.equals(panel.currentFile()), "the " + file + " tab");
  }

  private String openText(Path file) throws Exception {
    return onEdt(() -> panel.openDesignText(file).orElseThrow());
  }

  private void assertFiles(String source, String destination) throws IOException {
    assertEquals(source, Files.readString(root.resolve(SOURCE)), "site.ae on disk");
    assertEquals(destination, Files.readString(root.resolve(DESTINATION)), "platform.ae on disk");
  }

  private void assertTabs(String source, String destination) throws Exception {
    assertEquals(source, openText(SOURCE), "site.ae tab");
    assertEquals(destination, openText(DESTINATION), "platform.ae tab");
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
