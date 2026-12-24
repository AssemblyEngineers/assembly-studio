package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// What becomes of a kit that something stands in the way of, or that stands under another name,
/// when a proposal is undone or an acceptance replayed, and when a review may close over it.
class HeldKitsTest {
  private static final String WALL = "data/kits/wall.aekit";
  private static final String CAPITAL = "data/kits/Wall.aekit";
  private static final String INNER = WALL + "/in.aekit";

  @TempDir Path temp;
  private Path cache;
  private Path site;

  @BeforeEach
  void layOutASite() throws IOException {
    cache = temp.resolve("checkpoints");
    site = Files.createDirectories(temp.resolve("site")).toRealPath();
    write("site.ae", "site x {\n}\n");
  }

  @Test
  void oneUndoRestoresAKitWhosePlaceHoldsAFolderOfNewKits() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(WALL + "/deeper/in.aekit", "inner\n");

    var shown = proposal.review(Optional.empty(), "");
    assertEquals(
        List.of(WALL, WALL + "/deeper/in.aekit"),
        shown.files().stream().map(Review.FileDiff::path).toList());
    var refused =
        assertThrows(
            IOException.class,
            () -> proposal.undoReviewedFiles(shown, shown.files().subList(0, 1), false));
    assertEquals(
        "Something is in the way of " + WALL + ". Undo all the changes together.",
        refused.getMessage());
    proposal.reject(proposal.pendingReject());

    assertEquals("wall\n", read(WALL));
    assertFalse(proposal.isOpen());
  }

  @Test
  void undoingFileByFileCopesWithAFolderInAKitsPlace() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");

    var shown = proposal.review(Optional.empty(), "");
    proposal.undoReviewedFiles(shown, shown.files(), true);

    assertEquals("wall\n", read(WALL));
    assertFalse(proposal.isOpen());
  }

  @Test
  void aFolderThatKeepsSomethingLeavesTheReviewOpen() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");
    write(WALL + "/notes.txt", "not a file a checkpoint covers\n");

    proposal.reject(proposal.pendingReject());

    assertFalse(Files.exists(site.resolve(INNER)));
    assertEquals(List.of(new LeftAlone(WALL, "a folder is in its place")), proposal.unrestored());
    assertTrue(proposal.isOpen());
  }

  @Test
  void aDataFileWhereAKitsFolderBelongsIsRemovedBeforeTheKitComesBack() throws Exception {
    write("data/k2/c.aekit", "c\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve("data/k2/c.aekit"));
    Files.delete(site.resolve("data/k2"));
    write("data/k2", "a data file\n");
    write("d.ae", "span d {\n  source = \"k2\"\n}\n");

    proposal.reject(proposal.pendingReject());

    assertEquals("c\n", read("data/k2/c.aekit"));
    assertFalse(proposal.isOpen());
  }

  @Test
  void keepingAgainIsRefusedWhileTheKitTheUndoPutBackStandsWhereANewKitWas() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    proposal.replayAcceptance(accepted, false);

    assertEquals("wall\n", read(WALL));
    var held = proposal.keepReopenedAcceptance().orElseThrow();
    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(held, true));
    assertEquals(WALL + " is in the way of " + INNER + ". No files changed.", refused.getMessage());
    assertEquals("wall\n", read(WALL));
    proposal.reject();
    assertFalse(proposal.isOpen());
  }

  @Test
  void kitsUnderAFolderThatWasALinkAreNotRemoved() throws Exception {
    write("shared/a.aekit", "shared\n");
    Files.createDirectories(site.resolve("data"));
    Files.createSymbolicLink(site.resolve("data/kits"), site.resolve("shared"));
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve("data/kits"));
    write("data/kits/a.aekit", "own\n");
    write("d.ae", "span d {\n  source = \"kits/a.aekit\"\n}\n");

    var left =
        List.of(
            new LeftAlone(
                "data/kits/a.aekit", "its folder was a link that Studio doesn’t restore"));
    assertEquals(left, proposal.leftAlone());
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    assertEquals(left, accepted.files().leftAlone());
    proposal.replayAcceptance(accepted, false);
    assertEquals("own\n", read("data/kits/a.aekit"));
    proposal.reject();

    proposal.startAgentTurn(Optional.empty());
    write("site.ae", "site y {\n}\n");
    proposal.reject(proposal.pendingReject());
    assertEquals("own\n", read("data/kits/a.aekit"));
  }

  @Test
  void anUndoOfAKeepThatStoppedIsFinishedWithTheLeftKitInPlace() throws Exception {
    write("shared/a.aekit", "shared\n");
    Files.createDirectories(site.resolve("data"));
    Files.createSymbolicLink(site.resolve("data/kits"), site.resolve("shared"));
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve("data/kits"));
    write("data/kits/a.aekit", "own\n");
    write("site.ae", "site y {\n}\n");
    proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    var stopping = Proposal.open(cache, site, new Crashing(1));
    var accepted = stopping.keepAcceptedProposal();
    assertThrows(Crashing.Crash.class, () -> stopping.replayAcceptance(accepted, false));
    var reopened = open();

    assertTrue(reopened.reopened());
    assertEquals("site x {\n}\n", read("site.ae"));
    assertEquals("own\n", read("data/kits/a.aekit"));
  }

  @Test
  void aRedoThatStoppedIsFinishedWithWhatTheUndoPutBackStillThere() throws Exception {
    var accepted = keepALinkInAKitsPlace();
    Files.delete(site.resolve(WALL));
    open().replayAcceptance(accepted, false);
    assertEquals("wall\n", read(WALL));

    var stopping = Proposal.open(cache, site, new Crashing(2));
    var held = stopping.keepReopenedAcceptance().orElseThrow();
    assertThrows(Crashing.Crash.class, () -> stopping.replayAcceptance(held, true));
    var reopened = open();

    assertEquals(Optional.empty(), reopened.interruptedRestore());
    assertFalse(reopened.isOpen());
    assertEquals("wall\n", read(WALL));
    assertEquals("site y {\n}\n", read("site.ae"));
    assertEquals("block gate {\n}\n", read("gate.ae"));
  }

  /// A redo used to remove it, as the undo's own doing, although the undo had not put it there.
  @Test
  void aRedoLeavesAKitTheBuilderPutBackByHand() throws Exception {
    var accepted = keepALinkInAKitsPlace();
    var proposal = open();
    proposal.replayAcceptance(accepted, false);
    Files.delete(site.resolve(WALL));
    write(WALL, "wall\n");

    var redone = proposal.replayAcceptance(accepted, true);

    assertEquals(List.of(), redone.deleted());
    assertEquals("wall\n", read(WALL));
    assertEquals("site y {\n}\n", read("site.ae"));
  }

  @ParameterizedTest
  @CsvSource({
    "data/kits/Wall.aekit, data/kits/wall.aekit/in.aekit",
    "data/kits/Wall.aekit, data/Kits/Wall.aekit/in.aekit",
    "data/kits/w\u00e9.aekit, data/kits/we\u0301.aekit/in.aekit",
    "data/K2.aekit/c.aekit, data/k2.aekit"
  })
  void whatStandsUnderAnotherSpellingIsUndoneAndTheHeldKitComesBack(String held, String made)
      throws Exception {
    for (boolean fileByFile : new boolean[] {false, true}) {
      write(held, "the only wall\n");
      var proposal = open();
      proposal.startAgentTurn(Optional.empty());
      deleteTree(site.resolve("data"));
      write(made, "inner\n");

      if (fileByFile) {
        var shown = proposal.review(Optional.empty(), "");
        proposal.undoReviewedFiles(shown, shown.files(), true);
      } else proposal.reject(proposal.pendingReject());

      assertEquals("the only wall\n", read(held), "file by file: " + fileByFile);
      assertFalse(proposal.isOpen());
      deleteTree(site.resolve("data"));
    }
  }

  @Test
  void aCrashBetweenTheLastFileOfAFolderAndTheFolderLeavesASiteThatOpens() throws Exception {
    write(WALL, "wall\n");
    open().startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");
    var stopping = Proposal.open(cache, site, new Crashing(1));
    assertThrows(Crashing.Crash.class, () -> stopping.reject(stopping.pendingReject()));
    assertTrue(Files.isDirectory(site.resolve(WALL)), "the crash came before the folder went");

    // The restore stopped partway, which Studio reports. Opening is what used to fail.
    var reopened = open();
    reopened.reject(reopened.pendingReject());

    assertEquals("wall\n", read(WALL));
    assertFalse(reopened.isOpen());
  }

  @Test
  void anEmptyFolderInAKitsPlaceHoldsNothingAndTheKitComesBack() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    Files.createDirectories(site.resolve(WALL + "/deeper"));

    proposal.reject(proposal.pendingReject());

    assertEquals("wall\n", read(WALL));
    assertFalse(proposal.isOpen());
  }

  @Test
  void keepingAgainWritesAFileWhereOnlyAnEmptyKitsFolderStands() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    deleteTree(site.resolve("data/kits"));
    write("data/kits", "a list\n");
    write("d.ae", "span d {\n  source = \"kits\"\n}\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptance(accepted, false);
    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(accepted, true));
    assertEquals(WALL + " is in the way of data/kits. No files changed.", refused.getMessage());
    Files.delete(site.resolve(WALL));

    proposal.replayAcceptance(accepted, true);

    assertEquals("a list\n", read("data/kits"));
  }

  @Test
  void undoChangesOnAHeldReviewPutsBackTheKitTheUndoOfKeepCouldNot() throws Exception {
    var accepted = keepALinkInAKitsPlace();
    var proposal = open();
    proposal.replayAcceptance(accepted, false);
    var link = List.of(new LeftAlone(WALL, "it is a link"));

    proposal.reject(proposal.pendingReject());

    assertTrue(proposal.isOpen());
    assertEquals(link, proposal.unrestored());
    assertEquals(link, proposal.review(Optional.empty(), "").compared().unrestored());
    Files.delete(site.resolve(WALL));
    var closed = proposal.reject(proposal.pendingReject());
    assertEquals(List.of(WALL), closed.restoration().written());
    assertFalse(proposal.isOpen());
    assertEquals("wall\n", read(WALL));
  }

  @Test
  void aHeldReviewStaysWhileAnotherFileStandsWhereItsKitBelongsAndKeepGetsOut() throws Exception {
    var accepted = keepALinkInAKitsPlace();
    var proposal = open();
    proposal.replayAcceptance(accepted, false);
    Files.delete(site.resolve(WALL));
    write(WALL, "mine\n");

    proposal.reject(proposal.pendingReject());

    assertTrue(open().reopened());
    assertEquals(
        List.of(new LeftAlone(WALL, "another file is in its place")), proposal.unrestored());
    proposal.accept(Optional.empty());
    assertFalse(proposal.isOpen());
    assertEquals("mine\n", read(WALL));
  }

  /// The undo put it back, so what became of it since is the builder's doing.
  @Test
  void aKitEditedAfterTheUndoOfKeepPutItBackDoesNotHoldTheReview() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write(WALL, "the agent’s\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptance(accepted, false);
    write(WALL, "mine\n");

    proposal.reject(proposal.pendingReject());

    assertFalse(proposal.isOpen());
    assertEquals("mine\n", read(WALL));
  }

  @Test
  void aKitThatGoesWhileTheRestoreRunsKeepsTheReviewOpenForTheNextUndo() throws Exception {
    for (var meanwhile : new String[] {null, "theirs\n"}) {
      write(WALL, "wall\n");
      open().startAgentTurn(Optional.empty());
      write("site.ae", "site y {\n}\n");
      var proposal = Proposal.open(cache, site, afterTheFirstWrite(WALL, meanwhile));

      proposal.reject(proposal.pendingReject());

      assertTrue(proposal.isOpen(), "replaced with " + meanwhile);
      proposal.reject(proposal.pendingReject());
      assertFalse(proposal.isOpen());
      assertEquals("wall\n", read(WALL));
      write("site.ae", "site x {\n}\n");
    }
  }

  /// The last file's decision closes a review only over kits that are there, whatever the
  /// comparison before the restore said.
  @Test
  void aWayClearedDuringTheLastFilesUndoLeavesTheKitToBeUndone() throws Exception {
    write(WALL, "wall\n");
    open().startAgentTurn(Optional.empty());
    linkAway(WALL);
    write("site.ae", "site y {\n}\n");
    var proposal = Proposal.open(cache, site, afterTheFirstWrite(WALL, null));
    var shown = proposal.review(Optional.empty(), "");

    proposal.undoReviewedFiles(shown, shown.files(), true);

    assertTrue(proposal.isOpen());
    var left = proposal.review(Optional.empty(), "");
    assertEquals(
        List.of(WALL),
        left.files().stream()
            .filter(file -> !proposal.decidedFiles().containsKey(file.path()))
            .map(Review.FileDiff::path)
            .toList());
    proposal.undoReviewedFiles(
        left,
        left.files().stream()
            .filter(file -> !proposal.decidedFiles().containsKey(file.path()))
            .toList(),
        true);
    assertFalse(proposal.isOpen());
    assertEquals("wall\n", read(WALL));
  }

  @Test
  void aKeptRemovalNeedsNoFileForTheReviewToClose() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write("site.ae", "site y {\n}\n");
    var shown = proposal.review(Optional.empty(), "");
    assertEquals(
        List.of(WALL, "site.ae"), shown.files().stream().map(Review.FileDiff::path).toList());

    proposal.keepReviewedFiles(shown, shown.files().subList(0, 1), false);
    proposal.undoReviewedFiles(shown, shown.files().subList(1, 2), false);

    assertFalse(proposal.isOpen());
    assertFalse(Files.exists(site.resolve(WALL)));
  }

  @Test
  void aRestoreFinishedAfterACrashStaysOpenForAKitThatIsNotBackAsItWas() throws Exception {
    for (var meanwhile : new String[] {null, "theirs\n"}) {
      write(WALL, "wall\n");
      open().startAgentTurn(Optional.empty());
      write("site.ae", "site y {\n}\n");
      var stopping = Proposal.open(cache, site, new Crashing(1));
      assertThrows(Crashing.Crash.class, () -> stopping.reject(stopping.pendingReject()));
      Files.delete(site.resolve(WALL));
      if (meanwhile != null) write(WALL, meanwhile);

      var reopened = open();

      assertTrue(reopened.isOpen(), "replaced with " + meanwhile);
      reopened.reject(reopened.pendingReject());
      assertFalse(reopened.isOpen());
      assertEquals("wall\n", read(WALL));
      write("site.ae", "site x {\n}\n");
    }
  }

  /// A restore that had changed nothing is dropped as stale, which closes no review by itself.
  @Test
  void aStopBeforeTheFirstChangeDoesNotCloseAReviewOverAMissingKit() throws Exception {
    write(WALL, "wall\n");
    open().startAgentTurn(Optional.empty());
    write("site.ae", "site y {\n}\n");
    var proposal = open();
    var records = new AtomicInteger();
    var stop =
        new DurableFiles.Steps() {
          @Override
          public void forceFile(Path file) {}

          @Override
          public void forceFolder(Path folder) {}

          @Override
          public void move(Path temporary, Path target, CopyOption... options) throws IOException {
            // The second time the record is written is when the restore says it is about to start.
            if (target.endsWith("restore.json") && records.incrementAndGet() == 2)
              throw new Crashing.Crash();
            Files.move(temporary, target, options);
          }
        };
    assertThrows(
        Crashing.Crash.class,
        () ->
            ScopedValue.where(DurableFiles.STEPS, stop)
                .call(() -> proposal.reject(proposal.pendingReject())));
    write("site.ae", "site z {\n}\n");
    Files.delete(site.resolve(WALL));

    var reopened = open();

    assertTrue(reopened.isOpen());
    assertFalse(reopened.closedStaleReview());
    reopened.reject(reopened.pendingReject());
    assertEquals("wall\n", read(WALL));
  }

  @Test
  void anUndoThatStoppedAfterPuttingAKitBackOverAFolderIsFinished() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");

    var stopping = Proposal.open(cache, site, new Crashing(2));
    assertThrows(Crashing.Crash.class, () -> stopping.reject(stopping.pendingReject()));
    var reopened = open();

    assertEquals(Optional.empty(), reopened.interruptedRestore());
    assertEquals("wall\n", read(WALL));
    assertFalse(reopened.isOpen());
  }

  @Test
  void aKitThatMayBeAnUnheldOneMovedIsNotRemovedByUndoingAnAcceptance() throws Exception {
    var deep = "data/a/b/c/d/e/f/g/x.aekit";
    write(deep, "too deep to hold\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.createDirectories(site.resolve("data/kits"));
    Files.move(site.resolve(deep), site.resolve(WALL));
    write("site.ae", "site y {\n}\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    proposal.replayAcceptance(accepted, false);

    assertEquals("too deep to hold\n", read(WALL));
  }

  @Test
  void anUndoDoesNotReplaceAKitMadeUnderAnotherSpellingSinceTheDecision() throws Exception {
    assumeCaseIgnored();
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    write(CAPITAL, "the only copy\n");

    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(accepted, false));

    assertEquals(CAPITAL + " changed since this decision. No files changed.", refused.getMessage());
    assertEquals("the only copy\n", read(CAPITAL));
  }

  @Test
  void aRestoreStopsAtAKitRenamedAndChangedAfterItWasApproved() throws Exception {
    assumeCaseIgnored();
    write(WALL, "wall\n");
    open().startAgentTurn(Optional.empty());
    write(WALL, "the agent’s\n");
    write("gate.ae", "block gate {\n}\n");
    write("site.ae", "site y {\n}\n");
    var outside = new AtomicReference<>(true);
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path target) throws IOException {
            ATOMIC.put(source, target);
            if (outside.getAndSet(false)) {
              Files.move(site.resolve(WALL), site.resolve(CAPITAL), StandardCopyOption.ATOMIC_MOVE);
              Files.writeString(site.resolve(CAPITAL), "saved by another editor\n");
            }
          }

          @Override
          public void delete(Path target) throws IOException {
            ATOMIC.delete(target);
          }
        };
    var proposal = Proposal.open(cache, site, writes);
    var confirmed = proposal.pendingReject();
    // The other editor saves as the first file is written, before the kit is.
    assertEquals("site.ae", confirmed.plan().written().getFirst());

    var stopped = assertThrows(RestoreConflict.class, () -> proposal.reject(confirmed));

    assertEquals(CAPITAL, stopped.path());
    assertEquals("saved by another editor\n", read(CAPITAL));
    assertTrue(proposal.isOpen());
  }

  @Test
  void aFinishedDeletionIsNotRepeatedOnAKitMadeSinceUnderAnotherSpelling() throws Exception {
    assumeCaseIgnored();
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write(WALL, "the agent’s\n");
    var stopping = Proposal.open(cache, site, new Crashing(1));
    assertThrows(Crashing.Crash.class, () -> stopping.reject(stopping.pendingReject()));
    write(CAPITAL, "made after the crash\n");

    open();

    assertEquals("made after the crash\n", read(CAPITAL));
  }

  /// A Keep made while a link stood where the held kit was, so the accepted checkpoint left it out.
  /// The turn also changes a design file and adds one.
  private Proposal.Acceptance keepALinkInAKitsPlace() throws IOException {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    linkAway(WALL);
    write("site.ae", "site y {\n}\n");
    write("gate.ae", "block gate {\n}\n");
    return proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
  }

  private void linkAway(String path) throws IOException {
    write("data/spare.txt", "spare\n");
    Files.delete(site.resolve(path));
    Files.createSymbolicLink(site.resolve(path), site.resolve("data/spare.txt"));
  }

  /// Writes as usual, and after the first file is written puts `text` at `path`, or removes what is
  /// there when there is no text, as another program might.
  private FileWrites afterTheFirstWrite(String path, String text) {
    var first = new AtomicReference<>(true);
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        ATOMIC.put(source, target);
        if (!first.getAndSet(false)) return;
        Files.delete(site.resolve(path));
        if (text != null) Files.writeString(site.resolve(path), text);
      }

      @Override
      public void delete(Path target) throws IOException {
        ATOMIC.delete(target);
      }
    };
  }

  private static void deleteTree(Path folder) throws IOException {
    if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
      Files.deleteIfExists(folder);
      return;
    }
    try (var children = Files.newDirectoryStream(folder)) {
      for (var child : children) deleteTree(child);
    }
    Files.delete(folder);
  }

  private void assumeCaseIgnored() {
    assumeTrue(Files.exists(site.resolve("SITE.AE")), "needs a disk that ignores case");
  }

  private Proposal open() throws IOException {
    return Proposal.open(cache, site);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path));
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
