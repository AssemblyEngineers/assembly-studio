package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.contracts.SitePath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What becomes of a kit that something stands in the way of, or that stands under another name,
/// when a proposal is undone or an acceptance replayed.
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
  void undoingAnAcceptanceRestoresAKitFromUnderTheNewKitThatReplacedIt() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    proposal.replayAcceptance(accepted, false);

    assertEquals("wall\n", read(WALL));
    proposal.replayAcceptance(accepted, true);
    assertEquals("inner\n", read(INNER));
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
  void aRedoThatStoppedIsFinishedWithWhatTheUndoPutBackRemoved() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve(WALL));
    write(INNER, "inner\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptance(accepted, false);

    var stopping = Proposal.open(cache, site, new Crashing(2));
    var held = stopping.keepReopenedAcceptance().orElseThrow();
    assertThrows(Crashing.Crash.class, () -> stopping.replayAcceptance(held, true));
    var reopened = open();

    assertEquals(Optional.empty(), reopened.interruptedRestore());
    assertEquals("inner\n", read(INNER));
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
