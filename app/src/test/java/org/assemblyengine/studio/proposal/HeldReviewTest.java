package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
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
  /// when the kit is gone. Studio reads `data` under no other name, so each says the same.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRenamedDataFolderIsNamedAsTheReasonAndCopiesStillEndTheReview(boolean thereToo)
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
    var saved = savesAndCloses(proposal, "wall\n");
    assertEquals(List.of(WALL), saved.kits());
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
    assertFalse(proposal.canUndoAccept());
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
    Files.createDirectories(path("saved-kits"));
    lock(path("saved-kits"), "r-x------");

    var refused = assertThrows(IOException.class, proposal::saveCopiesAndClose);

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
  void aReviewNoKitHoldsIsNotClosedByCopies() throws Exception {
    write(WALL, "wall\n");
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("site.ae", "site y {\n}\n");

    assertThrows(CheckpointStore.StaleReview.class, proposal::saveCopiesAndClose);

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
    var saved = proposal.saveCopiesAndClose();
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
