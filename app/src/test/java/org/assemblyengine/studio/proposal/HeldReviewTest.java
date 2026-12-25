package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.SavedKits;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// A review that stays open for a kit: what holds it, what Keep refuses while it does, and the one
/// command that ends it whatever stands in the way.
class HeldReviewTest {
  private static final String WALL = "data/kits/wall.aekit";
  private static final String NEW = "data/kits/new.aekit";
  private static final String COPY = "saved-kits/checkpoint-1/" + WALL;
  private static final String NAMING_THE_NEW_KIT = "span d {\n  source = \"kits/new.aekit\"\n}\n";

  @TempDir Path temp;
  private Path cache;
  private Path site;
  private final List<Path> locked = new ArrayList<>();

  @BeforeEach
  void layOutASite() throws IOException {
    cache = temp.resolve("checkpoints");
    site = Files.createDirectories(temp.resolve("site")).toRealPath();
    write("site.ae", "site x {\n}\n");
  }

  @AfterEach
  void unlock() throws IOException {
    for (var path : locked)
      if (Files.exists(path))
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
  }

  // ---- Keep does not go through over a kit of the accepted side ----

  /// A site has a kit Studio can't read. The agent moves it, adds a kit and names it in a design.
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "link       | it is a link",
        "folder     | a folder is in its place",
        "unreadable | Studio can’t read it"
      })
  void keepingAgainIsRefusedWhileSomethingStandsWhereTheNewKitBelongs(String what, String why)
      throws Exception {
    var proposal = undoneKeepOfAMovedKit();
    write("data/spare.txt", "spare\n");
    // The undone Keep leaves the new kit, which it can't tell from the moved one.
    Files.delete(path(NEW));
    switch (what) {
      case "link" -> Files.createSymbolicLink(path(NEW), path("data/spare.txt"));
      case "folder" -> write(NEW + "/notes.txt", "notes\n");
      default -> {
        write(NEW, "mine\n");
        lock(path(NEW), "---------");
      }
    }
    var before = files();
    var held = proposal.keepReopenedAcceptance().orElseThrow();

    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(held, true));

    assertEquals(NEW + " can’t be kept: " + why + ". No files changed.", refused.getMessage());
    assertEquals(before, files());
    assertTrue(proposal.reopened());

    unlock();
    deleteTree(path(NEW));
    proposal.replayAcceptance(held, true);
    assertEquals("the new kit\n", read(NEW));
  }

  @Test
  void keepingAgainIsRefusedWhileTheNewKitsFolderCannotBeWritten() throws Exception {
    var proposal = undoneKeepOfAMovedKit();
    Files.delete(path(NEW));
    lock(path("data/kits"), "r-x------");
    var before = files();
    var held = proposal.keepReopenedAcceptance().orElseThrow();

    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(held, true));

    assertEquals(
        NEW + " can’t be kept: Studio isn’t allowed to write to its folder. No files changed.",
        refused.getMessage());
    assertEquals(before, files());
  }

  @Test
  void keepingAgainIsRefusedWhileALinkStandsWhereAChangedKitBelongs() throws Exception {
    write(WALL, "wall\n");
    var proposal = undoneKeep(() -> write(WALL, "the agent’s wall\n"));
    write("data/spare.txt", "spare\n");
    Files.delete(path(WALL));
    Files.createSymbolicLink(path(WALL), path("data/spare.txt"));
    var held = proposal.keepReopenedAcceptance().orElseThrow();

    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(held, true));

    assertEquals(WALL + " can’t be kept: it is a link. No files changed.", refused.getMessage());
  }

  // ---- why a kit is held ----

  @Test
  void aKitWhoseFolderCannotBeWrittenSaysSo() throws Exception {
    var proposal = heldForALink();
    Files.delete(path(WALL));
    lock(path("data/kits"), "r-x------");

    proposal.reject();

    var held = new LeftAlone(WALL, "Studio isn’t allowed to write to its folder");
    assertEquals(List.of(held), proposal.unrestored());
    assertEquals(
        "Studio isn’t allowed to write to its folder. Allow writing to that folder, then choose"
            + " Undo changes.",
        held.advice("Undo changes"));
    // Studio knows it without having tried, as after a restart.
    assertEquals(List.of(held), open().unrestored());
    unlock();
    proposal.reject();
    assertFalse(proposal.isOpen());
    assertEquals("wall\n", read(WALL));
  }

  @Test
  void aKitThatCouldNotBeWrittenSaysWhatStoppedIt() throws Exception {
    var proposal = heldForALink();
    Files.delete(path(WALL));
    var failing =
        Proposal.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                throw new IOException("The disk is full.");
              }

              @Override
              public void delete(Path target) throws IOException {
                ATOMIC.delete(target);
              }
            });

    failing.reject();

    assertEquals(
        List.of(new LeftAlone(WALL, "writing it failed: The disk is full")), failing.unrestored());
    assertTrue(failing.isOpen());
    proposal.reject();
  }

  /// A disk that ignores case still finds the kit, and one that tells the names apart does not, as
  /// when the kit is gone. Studio reads `data` under no other name, so each says the same, and a
  /// close by copies waits for the name.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRenamedDataFolderIsNamedAsTheReasonUntilItIsNamedDataAgain(boolean thereToo)
      throws Exception {
    var proposal = heldForALink();
    Files.delete(path(WALL));
    if (thereToo) write(WALL, "wall\n");
    rename("data", "Data");

    proposal.reject();

    var held = new LeftAlone(WALL, "Data must be spelled data");
    assertEquals(List.of(held), proposal.unrestored());
    assertEquals(
        "Data must be spelled data. Rename that folder, then choose Undo changes.",
        held.advice("Undo changes"));
    assertEquals(List.of(held), open().unrestored());
    var refused =
        assertThrows(IOException.class, () -> proposal.saveCopiesAndClose(Optional.empty()));
    assertEquals("Data must be spelled data. Rename it, then try again.", refused.getMessage());
    assertTrue(proposal.isOpen());
    rename("Data", "data");
    if (thereToo) proposal.reject();
    else assertEquals(List.of(WALL), savesAndCloses(proposal, "wall\n").kits());
    assertFalse(proposal.isOpen());
  }

  @Test
  void anUndoOverARenamedDataFolderIsRefusedInWordsForTheBuilder() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write(WALL, "changed\n");
    rename("data", "Data");

    var refused =
        assertThrows(
            CheckpointStore.Refused.class, () -> proposal.reject(proposal.pendingReject()));

    assertEquals("Data must be spelled data. Rename it, then try again.", refused.getMessage());
  }

  // ---- another spelling of a kit's name ----

  @ParameterizedTest
  @CsvSource({
    // Decomposed in the checkpoint, composed after another program wrote it.
    "data/kits/wa\u0308ll.aekit, data/kits/w\u00e4ll.aekit",
    "data/kits/w\u00e4ll.aekit, data/kits/wa\u0308ll.aekit",
    "data/kits/wall.aekit, data/kits/Wall.aekit",
    "data/kits/wall.aekit, data/Kits/wall.aekit"
  })
  void aKitsBytesUnderAnotherSpellingCountAsPutBack(String held, String spelled) throws Exception {
    var proposal = heldForALink(held);
    Files.delete(path(held));
    assumeTrue(sameFile(held, spelled), "needs a disk that takes the two names for one");
    deleteTree(path("data/kits"));
    write(spelled, "wall\n");

    assertEquals(List.of(), proposal.unrestored());
    proposal.reject();

    assertFalse(proposal.isOpen());
    assertEquals("wall\n", read(spelled));
    assertEquals(Map.of(held, onDisk(spelled)), proposal.closedRespelled());
  }

  @Test
  void anotherKitUnderAnotherSpellingIsHeldAndSaved() throws Exception {
    var proposal = heldForALink(WALL);
    Files.delete(path(WALL));
    assumeTrue(sameFile(WALL, "data/kits/Wall.aekit"), "needs a disk that ignores case");
    write("data/kits/Wall.aekit", "edited\n");

    proposal.reject();

    assertEquals(
        List.of(new LeftAlone(WALL, "its name is spelled differently now")), proposal.unrestored());
    savesAndCloses(proposal, "wall\n", "edited\n");
  }

  // ---- states neither Undo changes nor Keep changes ends ----

  @Test
  void aKitEditedWhereKeepWouldWriteAFolderIsEndedByCopies() throws Exception {
    write(WALL, "wall\n");
    var proposal =
        undoneKeep(() -> {
          Files.delete(path(WALL));
          write(WALL + "/in.aekit", "inner\n");
        });
    write(WALL, "edited\n");

    assertNeitherEnds(proposal);

    var saved = savesAndCloses(proposal, "wall\n", "inner\n", "edited\n");
    assertEquals(List.of(WALL, WALL + "/in.aekit"), saved.kits());
    assertEquals("wall\n", read(COPY));
    assertEquals("inner\n", read("saved-kits/checkpoint-1/kept-changes/" + WALL + "/in.aekit"));
  }

  @Test
  void aChangedDesignFileWithABlockedKitIsEndedByCopies() throws Exception {
    var proposal = heldForALink();
    write("site.ae", "site mine {\n}\n");

    assertNeitherEnds(proposal);

    savesAndCloses(proposal, "wall\n", "site mine {\n}\n");
    assertEquals("wall\n", read(COPY));
    assertTrue(Files.isSymbolicLink(path(WALL)));
  }

  @Test
  void aFolderOfOtherFilesInAKitsPlaceIsEndedByCopies() throws Exception {
    write(WALL, "wall\n");
    var proposal = undoneKeep(() -> write(WALL, "the agent’s wall\n"));
    Files.delete(path(WALL));
    write(WALL + "/notes.txt", "notes\n");

    assertNeitherEnds(proposal);

    savesAndCloses(proposal, "wall\n", "the agent’s wall\n", "notes\n");
    assertEquals("wall\n", read(COPY));
    assertEquals("the agent’s wall\n", read("saved-kits/checkpoint-1/kept-changes/" + WALL));
  }

  /// A kit and then its folder renamed only by case, by a turn that was kept, undone and being kept
  /// again when the machine stopped.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/Wall.aekit", "data/Kits/wall.aekit"})
  void aKeepThatStoppedAfterARenameByCaseIsEndedByCopies(String renamed) throws Exception {
    assumeTrue(Files.exists(path("SITE.AE")), "needs a disk that ignores case");
    var ended = 0;
    // Which change of the second Keep the stop comes after decides what is left to undo.
    for (int after = 1; after <= 4; after++) {
      startOver("stop" + after);
      write(WALL, "wall\n");
      write("data/kits/roof.aekit", "roof\n");
      undoneKeep(() -> {
        rename(renamed.contains("Kits") ? "data/kits" : WALL, parent(renamed));
        write(renamed, "the agent’s wall\n");
        write("site.ae", "site y {\n}\n");
      });
      var stopping = Proposal.open(cache, site, new Crashing(after));
      try {
        stopping.accept(Optional.empty());
      } catch (Crashing.Crash stopped) {
        // The next open finishes what it can.
      }
      var reopened = open();
      if (!reopened.isOpen()) continue;
      reopened.reject();
      if (!reopened.isOpen() || !keepIsRefused(reopened)) continue;
      savesAndCloses(reopened, "wall\n", "the agent’s wall\n", "roof\n");
      ended++;
    }
    assertTrue(ended > 0, "no stop left a review that neither command ends");
  }

  @Test
  void copiesEndAReviewTheAgentsTurnLeftHeld() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    linkAway(WALL);
    write(NEW, "the new kit\n");

    savesAndCloses(proposal, "wall\n", "the new kit\n");

    assertEquals("wall\n", read(COPY));
    assertTrue(Files.isSymbolicLink(path(WALL)));
  }

  // ---- copies close as Keep does, so undoing that brings back every old file ----

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoingTheCloseOfAnUndecidedReviewBringsBackEveryOldFile(boolean restarted)
      throws Exception {
    var old = layOutDesigns();
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    changeDesigns();
    linkAway(WALL);

    var closed = proposal.saveCopiesAndClose(Optional.empty());

    assertEquals(Proposal.AcceptanceKind.AGENT, closed.accepted().kind());
    assertFalse(proposal.isOpen());
    undoTheClose(restarted ? open() : proposal, restarted ? null : closed.accepted(), old);
  }

  /// The disk fills while Undo changes puts the files back, so a restore is still pending.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoingTheCloseAfterAStoppedUndoBringsBackEveryOldFile(boolean restarted) throws Exception {
    var old = layOutDesigns();
    var turn = open();
    turn.startAgentTurn(Optional.empty());
    changeDesigns();
    linkAway(WALL);
    var proposal = Proposal.open(cache, site, new Full(1));
    assertThrows(IOException.class, () -> proposal.reject(proposal.pendingReject()));
    assertTrue(Files.exists(restoreRecord()), "no restore is pending");
    var stopped = files();

    var closed = proposal.saveCopiesAndClose(Optional.empty());

    assertFalse(Files.exists(restoreRecord()));
    var reopened = open();
    assertFalse(reopened.isOpen());
    assertTrue(files().entrySet().containsAll(stopped.entrySet()), "the restore was finished");
    undoTheClose(restarted ? reopened : proposal, restarted ? null : closed.accepted(), old);
  }

  /// The disk fills while a reopened review is kept again.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoingTheCloseAfterAStoppedSecondKeepBringsBackEveryOldFile(boolean restarted)
      throws Exception {
    var old = layOutDesigns();
    undoneKeep(() -> {
      changeDesigns();
      linkAway(WALL);
    });
    var proposal = Proposal.open(cache, site, new Full(1));
    var held = proposal.keepReopenedAcceptance().orElseThrow();
    assertThrows(IOException.class, () -> proposal.replayAcceptance(held, true));
    assertTrue(Files.exists(restoreRecord()), "no restore is pending");

    var closed = proposal.saveCopiesAndClose(Optional.empty());

    assertFalse(Files.exists(restoreRecord()));
    var reopened = open();
    assertFalse(reopened.isOpen());
    undoTheClose(restarted ? reopened : proposal, restarted ? null : closed.accepted(), old);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoingTheCloseOfAManualCheckpointReviewBringsBackEveryOldFile(boolean restarted)
      throws Exception {
    var old = layOutDesigns();
    var proposal = open();
    proposal.saveCheckpoint(Optional.empty());
    changeDesigns();
    linkAway(WALL);
    proposal.compareCheckpoint();

    var closed = proposal.saveCopiesAndClose(Optional.empty());

    assertEquals(Proposal.AcceptanceKind.CHECKPOINT, closed.accepted().kind());
    undoTheClose(restarted ? open() : proposal, restarted ? null : closed.accepted(), old);
  }

  @Test
  void aDataFolderSpelledOtherwiseKeepsTheReviewOpenUntilItIsRenamed() throws Exception {
    var old = layOutDesigns();
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    changeDesigns();
    linkAway(WALL);
    rename("data", "Data");

    var refused =
        assertThrows(IOException.class, () -> proposal.saveCopiesAndClose(Optional.empty()));

    assertEquals("Data must be spelled data. Rename it, then try again.", refused.getMessage());
    assertTrue(proposal.isOpen());
    assertFalse(Files.exists(path("saved-kits")));
    rename("Data", "data");
    var closed = proposal.saveCopiesAndClose(Optional.empty());
    undoTheClose(proposal, closed.accepted(), old);
  }

  /// A data file the new checkpoint left out would look changed to the undo, which would refuse.
  @Test
  void undoingTheCloseBringsBackADataFileNoDesignNamesAnyMore() throws Exception {
    var old = layOutDesigns();
    // One data file the turn rewrites and one it leaves as it was, each losing its design.
    write("e.ae", "span e {\n  other = \"roads/still.txt\"\n}\n");
    write("data/roads/still.txt", "still\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    changeDesigns();
    write("d.ae", "span d {\n}\n");
    write("e.ae", "span e {\n}\n");
    linkAway(WALL);

    var closed = proposal.saveCopiesAndClose(Optional.empty());

    undoTheClose(proposal, closed.accepted(), old);
    assertEquals("still\n", read("data/roads/still.txt"));
  }

  /// A crash, or a disk that fills, at each durable step of the command in turn.
  @ParameterizedTest
  @CsvSource({
    "undecided, true",
    "undecided, false",
    "reopened, true",
    "reopened, false",
    "stopped undo, true",
    "stopped undo, false",
    "stopped keep, true",
    "stopped keep, false"
  })
  void aStopAtAnyStepLeavesTheReviewOpenOrAnAcceptToUndo(String from, boolean crash)
      throws Exception {
    var closedOnes = 0;
    var openOnes = 0;
    for (int step = 0; ; step++) {
      startOver(from.replace(' ', '-') + step);
      var old = layOutDesigns();
      var proposal = held(from);
      var disk = new Stopping(step, crash);
      try {
        ScopedValue.where(DurableFiles.STEPS, disk)
            .call(() -> proposal.saveCopiesAndClose(Optional.empty()));
      } catch (Crashing.Crash | IOException stopped) {
        // What the next open finds is what counts.
      }
      if (!disk.stopped) break;
      var next = open();
      if (next.isOpen()) {
        openOnes++;
        assertFalse(next.unrestored().isEmpty(), "open with nothing held at step " + step);
        next.saveCopiesAndClose(Optional.empty());
        next = open();
      } else closedOnes++;
      assertTrue(next.canUndoAccept(), "closed with no accept to undo at step " + step);
      assertEquals(Proposal.AcceptanceKind.AGENT, next.keepAcceptedProposal().kind());
      undoTheClose(next, null, old);
    }
    // The next open finishes a Keep that stopped, so every stop of that one ends closed.
    assertEquals(from.equals("stopped keep"), openOnes == 0, openOnes + " open");
    assertTrue(closedOnes > 0);
  }

  /// The words of a reopened review rest on this: what was kept and then undone is in no checkpoint
  /// once copies close the review, apart from the kits copied out.
  @Test
  void closingAReopenedReviewByCopiesLetsTheKeptChangesGo() throws Exception {
    var old = layOutDesigns();
    var proposal =
        undoneKeep(() -> {
          changeDesigns();
          write("tower.ae", "span tower {\n}\n");
          linkAway(WALL);
        });
    assertEquals(5, proposal.review(Optional.empty(), "").files().size());
    var closed = proposal.saveCopiesAndClose(Optional.empty());

    proposal.replayAcceptance(closed.accepted(), false);

    assertEquals(
        List.of(WALL),
        proposal.review(Optional.empty(), "").files().stream().map(Review.FileDiff::path).toList());
    proposal.replayAcceptance(proposal.keepReopenedAcceptance().orElseThrow(), true);
    for (var file : old.entrySet())
      assertEquals(file.getValue(), read(file.getKey()), file.getKey());
    assertFalse(Files.exists(path("tower.ae")));
  }

  /// A disk that ignores case finds the file under both names, so a checkpoint that took only the
  /// old one in would record it as deleted and hold neither.
  @ParameterizedTest
  @CsvSource({
    "data/roads/Curve.txt, false",
    "data/roads/Curve.txt, true",
    "data/Roads/curve.txt, false",
    "data/Roads/curve.txt, true"
  })
  void aDataFileRenamedByCaseAloneOutlivesTheCloseItsUndoAndKeep(String renamed, boolean rewritten)
      throws Exception {
    assumeTrue(Files.exists(path("SITE.AE")), "needs a disk that ignores case");
    layOutDesigns();
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    linkAway(WALL);
    if (renamed.contains("Roads")) rename("data/roads", "data/Roads");
    else rename("data/roads/curve.txt", renamed);
    var text = rewritten ? "another curve\n" : "curve\n";
    write(renamed, text);
    var closed = proposal.saveCopiesAndClose(Optional.empty());

    proposal.replayAcceptance(closed.accepted(), false);
    assertEquals("curve\n", read("data/roads/curve.txt"));
    proposal.replayAcceptance(proposal.keepReopenedAcceptance().orElseThrow(), true);

    assertEquals(text, read(renamed));
  }

  // ---- the copies ----

  @Test
  void copiesAreWrittenUnderNamesNothingHas() throws Exception {
    var proposal = heldForALink();
    write(COPY, "an earlier copy\n");

    var saved = savesAndCloses(proposal, "wall\n", "an earlier copy\n");

    assertEquals("saved-kits/checkpoint-1-2", saved.folder());
    assertEquals("wall\n", read("saved-kits/checkpoint-1-2/" + WALL));
    assertEquals("an earlier copy\n", read(COPY));
  }

  @ParameterizedTest
  @ValueSource(strings = {"a file", "a link"})
  void copiesDoNotGoThroughWhatStandsWhereTheirFolderBelongs(String what) throws Exception {
    var proposal = heldForALink();
    if (what.equals("a file")) write("saved-kits", "not a folder\n");
    else {
      Files.createDirectories(path("data/elsewhere"));
      Files.createSymbolicLink(path("saved-kits"), path("data/elsewhere"));
    }

    var saved = savesAndCloses(proposal, "wall\n");

    assertEquals("saved-kits-2/checkpoint-1", saved.folder());
    assertEquals("wall\n", read("saved-kits-2/checkpoint-1/" + WALL));
  }

  @Test
  void aCopyThatCannotBeWrittenLeavesTheReviewOpenAndSaysWhy() throws Exception {
    var proposal = heldForALink();
    lock(site, "r-x------");

    var refused =
        assertThrows(IOException.class, () -> proposal.saveCopiesAndClose(Optional.empty()));

    assertEquals(
        "Studio couldn’t save a copy of "
            + WALL
            + " in saved-kits: Studio isn’t allowed to write to its folder.",
        refused.getMessage());
    assertTrue(proposal.reopened());
    assertTrue(open().reopened());
    unlock();
    savesAndCloses(proposal, "wall\n");
  }

  @Test
  void aSavedKitsFolderThatCannotBeWrittenIsPassedBy() throws Exception {
    var proposal = heldForALink();
    Files.createDirectories(path("saved-kits"));
    lock(path("saved-kits"), "r-x------");

    var saved = savesAndCloses(proposal, "wall\n");

    assertEquals("saved-kits-2/checkpoint-1", saved.folder());
  }

  /// A stored copy that is damaged or gone never reads again, so refusing would keep nothing.
  @ParameterizedTest
  @ValueSource(strings = {"damaged", "gone"})
  void aStoredCopyThatCannotBeReadIsNamedAndTheOthersAreSaved(String how) throws Exception {
    var roof = "data/kits/roof.aekit";
    write(WALL, "wall\n");
    write(roof, "roof\n");
    var proposal =
        undoneKeep(() -> {
          linkAway(WALL);
          linkAway(roof);
        });
    var stored = storedCopy(roof);
    if (how.equals("gone")) Files.delete(stored);
    else Files.writeString(stored, "not the roof\n");

    var saved = proposal.saveCopiesAndClose(Optional.empty()).copies();

    assertEquals(List.of(WALL), saved.kits());
    assertEquals(List.of(roof), saved.unread());
    assertEquals("wall\n", read(saved.folder() + "/" + WALL));
    assertFalse(Files.exists(path(saved.folder() + "/" + roof)));
    assertFalse(proposal.isOpen());
  }

  /// The close records an accept, and undoing it must not fail for the copy that cannot be read.
  @ParameterizedTest
  @ValueSource(strings = {"damaged", "gone"})
  void undoingTheCloseBringsBackTheRestWhenAStoredCopyCannotBeRead(String how) throws Exception {
    var roof = "data/kits/roof.aekit";
    write(roof, "roof\n");
    var old = layOutDesigns();
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    changeDesigns();
    linkAway(WALL);
    Files.delete(path(roof));
    var stored = storedCopy(roof);
    if (how.equals("gone")) Files.delete(stored);
    else Files.writeString(stored, "not the roof\n");
    var closed = proposal.saveCopiesAndClose(Optional.empty());
    assertEquals(List.of(roof), closed.copies().unread());

    proposal.replayAcceptance(closed.accepted(), false);

    assertTrue(proposal.reopened());
    for (var file : old.entrySet())
      assertEquals(file.getValue(), read(file.getKey()), file.getKey());
    assertEquals(
        List.of(roof, WALL), proposal.unrestored().stream().map(LeftAlone::path).sorted().toList());
    assertEquals(
        List.of(roof, WALL, "data/roads/curve.txt", "g.ae", "site.ae"),
        proposal.review(Optional.empty(), "").files().stream().map(Review.FileDiff::path).toList());
    var first = proposal.review(Optional.empty(), "").files().getFirst();
    assertEquals(how.equals("gone"), first.lost(), "only a missing copy leaves no text");
    var again = proposal.saveCopiesAndClose(Optional.empty()).copies();
    assertEquals(List.of(roof), again.unread());
    assertFalse(proposal.isOpen());
  }

  /// The undo leaves the kit as the Keep had it, having nothing to put there, so keeping the
  /// changes again has nothing to do for it.
  @ParameterizedTest
  @ValueSource(strings = {"damaged", "gone"})
  void aChangedKitThatTheUndoHadToLeaveIsKeptAgain(String how) throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write(WALL, "the agent’s wall\n");
    write("site.ae", "site y {\n}\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    if (how.equals("gone")) Files.delete(storedCopy(WALL));
    else Files.writeString(storedCopy(WALL), "not the wall\n");
    proposal.replayAcceptance(accepted, false);

    proposal.replayAcceptance(proposal.keepReopenedAcceptance().orElseThrow(), true);

    assertFalse(proposal.isOpen());
    assertEquals("the agent’s wall\n", read(WALL));
    assertEquals("site y {\n}\n", read("site.ae"));
  }

  /// Undo changes closes without a kit only when there is nothing left to put back from. Closing
  /// drops the copy, so one that may be read again keeps the review open.
  @Test
  void aStoredCopyThatOnlyCannotBeReadNowKeepsUndoChangesFromClosing() throws Exception {
    var proposal = heldForALink();
    Files.delete(path(WALL));
    var stored = storedCopy(WALL);
    lock(stored, "---------");

    proposal.reject();

    assertTrue(proposal.isOpen());
    unlock();
    proposal.reject();
    assertFalse(proposal.isOpen());
    assertEquals("wall\n", read(WALL));
  }

  @Test
  void noStoredCopyThatCanBeReadStillEndsTheReviewAndMakesNoFolder() throws Exception {
    var proposal = heldForALink();
    Files.delete(storedCopy(WALL));

    var saved = proposal.saveCopiesAndClose(Optional.empty()).copies();

    assertEquals(new SavedKits("", List.of(), List.of(WALL)), saved);
    assertFalse(Files.exists(path("saved-kits")));
    assertFalse(proposal.isOpen());
  }

  /// The second copy fails, or the accept after both copies does.
  @ParameterizedTest
  @ValueSource(strings = {"roof.aekit", "state.json"})
  void aPressThatFailsRemovesWhatItMadeAndNothingElse(String failing) throws Exception {
    var roof = "data/kits/roof.aekit";
    write(WALL, "wall\n");
    write(roof, "roof\n");
    write("saved-kits/mine/notes.txt", "mine\n");
    var proposal =
        undoneKeep(() -> {
          linkAway(WALL);
          linkAway(roof);
        });
    var before = files();
    var folders = folders();
    var disk = new Stopping(failing);

    assertThrows(
        IOException.class,
        () ->
            ScopedValue.where(DurableFiles.STEPS, disk)
                .call(() -> proposal.saveCopiesAndClose(Optional.empty())));

    assertTrue(disk.stopped);
    assertEquals(before, files());
    assertEquals(folders, folders());
    assertTrue(open().reopened());
  }

  /// The kit fits on the disk and a copy of it in a folder below the site does not.
  @Test
  void aCopyWhosePathIsTooLongKeepsTheReviewOpenAndNamesThePath() throws Exception {
    var deep = temp.resolve("long");
    // Deep enough that the kit's name stays within the 255 characters a name may have.
    while (deep.toString().length() < 750) deep = deep.resolve("d".repeat(100));
    site = Files.createDirectories(deep.resolve("site")).toRealPath();
    cache = temp.resolve("long-checkpoints");
    write("site.ae", "site x {\n}\n");
    int room = 1000 - path("data/kits").toString().length() - ".aekit".length();
    var kit = "data/kits/" + "k".repeat(room) + ".aekit";
    var copy = path("saved-kits/checkpoint-1").resolve(kit);
    assumeTrue(tooLong(copy), "needs a disk with a shorter limit for a path");
    var proposal = heldForALink(kit);

    var refused =
        assertThrows(IOException.class, () -> proposal.saveCopiesAndClose(Optional.empty()));

    assertEquals(
        "Studio couldn’t save a copy of "
            + kit
            + ", because the path of the copy is too long for this disk: "
            + copy
            + ".",
        refused.getMessage());
    assertTrue(proposal.reopened());
    assertFalse(Files.exists(path("saved-kits")));
  }

  @Test
  void aReviewNoKitHoldsIsNotClosedByCopies() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("site.ae", "site y {\n}\n");

    assertThrows(
        CheckpointStore.StaleReview.class, () -> proposal.saveCopiesAndClose(Optional.empty()));

    assertTrue(proposal.isOpen());
    assertFalse(Files.exists(path("saved-kits")));
  }

  // ---- a refused undo of one file ----

  @Test
  void aRefusedUndoOfOneSideOfARenameLeavesTheFileUndecided() throws Exception {
    write(WALL, "wall\n");
    assumeTrue(Files.exists(path("data/KITS")), "needs a disk that ignores case");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    rename(WALL, "data/kits/Wall.aekit");
    write("data/kits/Wall.aekit", "changed\n");
    var shown = proposal.review(Optional.empty(), "");
    var side = shown.files().stream().filter(file -> file.path().equals(WALL)).toList();

    var refused =
        assertThrows(
            CheckpointStore.Refused.class, () -> proposal.undoReviewedFiles(shown, side, false));

    assertTrue(refused.getMessage().endsWith("Undo both together."), refused.getMessage());
    assertEquals(Map.of(), proposal.decidedFiles());
    assertEquals(Map.of(), open().decidedFiles());
  }

  // ---- fixtures ----

  private static final List<String> OLD =
      List.of("site.ae", "g.ae", "d.ae", "data/roads/curve.txt");

  /// A site with designs, a data file one of them names, and the wall. Returns what each holds.
  private Map<String, String> layOutDesigns() throws IOException {
    write(WALL, "wall\n");
    write("g.ae", "span g {\n}\n");
    write("d.ae", "span d {\n  other = \"roads/curve.txt\"\n}\n");
    write("data/roads/curve.txt", "curve\n");
    var old = new TreeMap<String, String>();
    for (var path : OLD) old.put(path, read(path));
    return old;
  }

  /// A turn that changes a design and a data file and deletes a design.
  private void changeDesigns() throws IOException {
    write("site.ae", "site y {\n}\n");
    Files.delete(path("g.ae"));
    write("data/roads/curve.txt", "another curve\n");
  }

  private Proposal held(String from) throws Exception {
    Edits turn =
        () -> {
          changeDesigns();
          linkAway(WALL);
        };
    switch (from) {
      case "undecided", "stopped undo" -> {
        var started = open();
        started.startAgentTurn(Optional.empty());
        turn.make();
        if (from.equals("undecided")) return started;
        var proposal = Proposal.open(cache, site, new Full(1));
        assertThrows(IOException.class, () -> proposal.reject(proposal.pendingReject()));
        return proposal;
      }
      default -> {
        undoneKeep(turn);
        if (from.equals("reopened")) return open();
        var proposal = Proposal.open(cache, site, new Full(1));
        var accepted = proposal.keepReopenedAcceptance().orElseThrow();
        assertThrows(IOException.class, () -> proposal.replayAcceptance(accepted, true));
        return proposal;
      }
    }
  }

  /// Undoes the accept that closed the review, as a new window does when `closed` is null, and
  /// checks that each old file is back and that the wall, which a link stands in the way of, comes
  /// back once the link is gone.
  private void undoTheClose(Proposal proposal, Proposal.Acceptance closed, Map<String, String> old)
      throws IOException {
    assertTrue(proposal.canUndoAccept());
    var accepted = closed == null ? proposal.keepAcceptedProposal() : closed;

    proposal.replayAcceptance(accepted, false);

    assertTrue(proposal.reopened());
    for (var file : old.entrySet())
      assertEquals(file.getValue(), read(file.getKey()), file.getKey());
    assertEquals(List.of(WALL), proposal.unrestored().stream().map(LeftAlone::path).toList());
    Files.delete(path(WALL));
    proposal.reject();
    assertFalse(proposal.isOpen());
    assertEquals("wall\n", read(WALL));
  }

  private Path restoreRecord() throws IOException {
    try (var stores = Files.list(cache)) {
      return stores.findFirst().orElseThrow().resolve("restore.json");
    }
  }

  private Path storedCopy(String kit) throws IOException {
    try (var all = Files.walk(cache)) {
      return all.filter(path -> path.endsWith(Path.of("1", "files").resolve(kit)))
          .findFirst()
          .orElseThrow();
    }
  }

  private boolean tooLong(Path file) throws IOException {
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, "probe");
      return false;
    } catch (IOException refused) {
      return true;
    } finally {
      deleteTree(path("saved-kits"));
    }
  }

  private String onDisk(String spelled) throws IOException {
    var real = path(spelled).toRealPath();
    return site.relativize(real).toString();
  }

  private List<String> folders() throws IOException {
    try (var all = Files.walk(site)) {
      return all.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
          .map(path -> site.relativize(path).toString())
          .sorted()
          .toList();
    }
  }

  /// A disk that fills after `changes` of the site's files have been changed, once.
  private static final class Full implements FileWrites {
    private int left;

    Full(int changes) {
      left = changes;
    }

    @Override
    public void put(SitePath.Observation source, Path target) throws IOException {
      step();
      ATOMIC.put(source, target);
    }

    @Override
    public void delete(Path target) throws IOException {
      step();
      ATOMIC.delete(target);
    }

    private void step() throws IOException {
      if (left-- == 0) throw new IOException("The disk is full.");
    }
  }

  /// A crash, or a disk that fills, at one durable step: the step with that number, or the first
  /// rename onto a file of that name.
  private static final class Stopping implements DurableFiles.Steps {
    private final String name;
    private final boolean crash;
    private int left;
    boolean stopped;

    Stopping(int step, boolean crash) {
      this.name = null;
      this.left = step;
      this.crash = crash;
    }

    Stopping(String name) {
      this.name = name;
      this.crash = false;
    }

    @Override
    public void forceFile(Path file) throws IOException {
      step(file);
      DurableFiles.SYSTEM.forceFile(file);
    }

    @Override
    public void move(Path temporary, Path target, CopyOption... options) throws IOException {
      step(target);
      DurableFiles.SYSTEM.move(temporary, target, options);
    }

    @Override
    public void forceFolder(Path folder) throws IOException {
      DurableFiles.SYSTEM.forceFolder(folder);
    }

    private void step(Path path) throws IOException {
      if (stopped) return;
      var here = name == null ? left-- == 0 : path.getFileName().toString().equals(name);
      if (!here) return;
      stopped = true;
      if (crash) throw new Crashing.Crash();
      throw new IOException("The disk is full.");
    }
  }

  private interface Edits {
    void make() throws IOException;
  }

  /// An agent turn that was kept and then had its Keep undone.
  private Proposal undoneKeep(Edits turn) throws IOException {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    turn.make();
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptance(accepted, false);
    return proposal;
  }

  /// A review held for the wall, where the turn put a link.
  private Proposal heldForALink() throws IOException {
    return heldForALink(WALL);
  }

  private Proposal heldForALink(String kit) throws IOException {
    write(kit, "wall\n");
    return undoneKeep(() -> {
      linkAway(kit);
      write("site.ae", "site y {\n}\n");
    });
  }

  private Proposal undoneKeepOfAMovedKit() throws IOException {
    var old = "data/kits/old.aekit";
    write(old, "old\n");
    lock(path(old), "---------");
    return undoneKeep(() -> {
      Files.move(path(old), path("data/kits/moved.aekit"));
      write(NEW, "the new kit\n");
      write("d.ae", NAMING_THE_NEW_KIT);
    });
  }

  /// A second site, for a test that needs several histories.
  private void startOver(String name) throws IOException {
    cache = temp.resolve(name).resolve("checkpoints");
    site = Files.createDirectories(temp.resolve(name).resolve("site")).toRealPath();
    write("site.ae", "site x {\n}\n");
  }

  private boolean keepIsRefused(Proposal proposal) {
    try {
      proposal.accept(Optional.empty());
      return false;
    } catch (IOException refused) {
      return true;
    }
  }

  private void assertNeitherEnds(Proposal proposal) throws IOException {
    proposal.reject();
    assertTrue(proposal.isOpen(), "Undo changes ended the review");
    assertFalse(proposal.unrestored().isEmpty());
    assertTrue(keepIsRefused(proposal), "Keep changes ended the review");
  }

  /// Saves the copies, and checks that the review is closed for good, that no file the site had is
  /// gone or different, and that each of `contents` is in a file of the site.
  private SavedKits savesAndCloses(Proposal proposal, String... contents) throws IOException {
    var before = files();
    var saved = proposal.saveCopiesAndClose(Optional.empty()).copies();
    var after = files();
    assertTrue(after.entrySet().containsAll(before.entrySet()), before + " -> " + after);
    for (var text : contents) assertTrue(after.containsValue(text), text + " is gone: " + after);
    assertFalse(proposal.isOpen());
    assertFalse(open().isOpen());
    return saved;
  }

  /// Every file and link of the site, by path, with what it holds or where it leads.
  private Map<String, String> files() throws IOException {
    var files = new TreeMap<String, String>();
    Files.walkFileTree(
        site,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
              throws IOException {
            var name = site.relativize(file).toString();
            if (attributes.isSymbolicLink()) files.put(name, "-> " + Files.readSymbolicLink(file));
            else if (!Files.isReadable(file)) files.put(name, "(unreadable)");
            else files.put(name, Files.readString(file));
            return FileVisitResult.CONTINUE;
          }
        });
    return files;
  }

  private boolean sameFile(String held, String spelled) throws IOException {
    write(held, "probe\n");
    var same = Files.exists(path(spelled));
    Files.delete(path(held));
    return same;
  }

  private void linkAway(String kit) throws IOException {
    write("data/spare.txt", "spare\n");
    Files.delete(path(kit));
    Files.createSymbolicLink(path(kit), path("data/spare.txt"));
  }

  private void lock(Path file, String mode) throws IOException {
    locked.add(file);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
    assumeTrue(!mode.startsWith("---") || !Files.isReadable(file), "permissions are not enforced");
    assumeTrue(mode.contains("w") || !Files.isWritable(file), "permissions are not enforced");
  }

  /// Renames by way of another name, which a disk that ignores case needs.
  private void rename(String from, String to) throws IOException {
    var aside = path(from).resolveSibling("aside");
    Files.move(path(from), aside, StandardCopyOption.ATOMIC_MOVE);
    Files.move(aside, path(to), StandardCopyOption.ATOMIC_MOVE);
  }

  private static String parent(String renamed) {
    return renamed.contains("Kits") ? "data/Kits" : renamed;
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

  private Path path(String name) {
    return site.resolve(name);
  }

  private Proposal open() throws IOException {
    return Proposal.open(cache, site);
  }

  private String read(String name) throws IOException {
    return Files.readString(path(name));
  }

  private void write(String name, String text) throws IOException {
    var file = path(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
