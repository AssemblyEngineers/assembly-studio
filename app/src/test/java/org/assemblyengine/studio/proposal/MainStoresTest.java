package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.StaleReview;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Stores written by the version of Studio before this one, which held only the kits a design
/// named. See `main-stores/README.md` for what each holds and how it was made.
class MainStoresTest {
  private static final String WALL = "data/kits/wall.aekit";
  private static final String NEW_KIT = "data/kits/new.aekit";
  private static final String DEEP = "data/a/b/c/d/e/f/g/x.aekit";
  private static final String CURVE = "data/roads/curve.txt";
  private static final String STATE = ".ae/earthworks/state.json";

  @TempDir Path temp;
  private Path cache;
  private Path site;

  /// On a disk that keeps two cases apart, the new name is another file, which no design names.
  private void assumeCaseIgnored() {
    assumeTrue(Files.exists(site.resolve("SITE.AE")), "needs a disk that ignores case");
  }

  private Proposal mainStore(String name) throws IOException {
    cache = temp.resolve("checkpoints");
    site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Path from;
    try {
      from = Path.of(MainStoresTest.class.getResource("main-stores/" + name).toURI());
    } catch (URISyntaxException impossible) {
      throw new AssertionError(impossible);
    }
    copy(from.resolve("site"), site);
    copy(from.resolve("store"), CheckpointStore.open(cache, site).directory());
    return open();
  }

  private Proposal open() throws IOException {
    var proposal = Proposal.open(cache, site);
    proposal.setCheckpointStores(List.of(".ae/earthworks"));
    return proposal;
  }

  @Test
  void aHeldReviewThatMainSavedOpensAndKeepPutsTheNewKitBack() throws Exception {
    var proposal = mainStore("held-new-kit");

    assertTrue(proposal.reopened());
    var shown = proposal.review(Optional.empty(), "");
    assertEquals(
        List.of("d.ae", NEW_KIT), shown.files().stream().map(Review.FileDiff::path).toList());
    // Keep writes it, since nothing stands there, so Review does not say it is left.
    assertEquals(List.of(), shown.compared().leftAlone());

    var held = proposal.keepReopenedAcceptance().orElseThrow();
    proposal.replayAcceptance(held, true);
    assertEquals("new\n", read(NEW_KIT));
    assertTrue(Files.exists(site.resolve("d.ae")));

    proposal.replayAcceptance(held, false);
    assertFalse(Files.exists(site.resolve("d.ae")));
    assertEquals("new\n", read(NEW_KIT), "an undo never removes this kit");
    assertTrue(open().reopened());
  }

  @Test
  void keepRefusesAnotherFileWhereTheAgentsNewKitBelongsAndUndoStillCloses() throws Exception {
    var proposal = mainStore("held-new-kit");
    write(NEW_KIT, "mine\n");
    assertEquals(
        List.of(new LeftAlone(NEW_KIT, "this checkpoint does not cover it")),
        proposal.review(Optional.empty(), "").compared().leftAlone());
    var held = proposal.keepReopenedAcceptance().orElseThrow();

    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(held, true));

    assertEquals(NEW_KIT + " changed since this decision. No files changed.", refused.getMessage());
    assertFalse(Files.exists(site.resolve("d.ae")));
    assertEquals("mine\n", read(NEW_KIT));
    proposal.reject();
    assertFalse(proposal.isOpen());
  }

  @Test
  void closingAHeldReviewThatMainSavedChangesNoFile() throws Exception {
    var proposal = mainStore("held-new-kit");

    proposal.reject();

    assertFalse(proposal.isOpen());
    assertFalse(Files.exists(site.resolve(NEW_KIT)));
    assertFalse(Files.exists(site.resolve("d.ae")));
  }

  @Test
  void undoingAnAcceptanceThatMainMadeLeavesTheNewKitAndSaysSo() throws Exception {
    var proposal = mainStore("accepted-new-kit");
    var accepted = proposal.keepAcceptedProposal();

    assertEquals(
        List.of(new LeftAlone(NEW_KIT, "this checkpoint does not cover it")),
        accepted.files().leftAlone());
    var restored = proposal.replayAcceptance(accepted, false);

    assertEquals(List.of("d.ae"), restored.deleted());
    assertEquals("new\n", read(NEW_KIT));
    var reopened = open();
    assertTrue(reopened.reopened());
    assertEquals(
        List.of(new LeftAlone(NEW_KIT, "this checkpoint does not cover it")),
        reopened.review(Optional.empty(), "").compared().leftAlone());
  }

  @Test
  void anUndoThatMainDidNotFinishIsFinishedAndItsKitKept() throws Exception {
    var proposal = mainStore("stopped-undo");
    assertTrue(proposal.reopened());
    assertFalse(Files.exists(site.resolve(NEW_KIT)), "main had deleted it");
    proposal.accept(Optional.empty());
    assertEquals("new\n", read(NEW_KIT));
  }

  @Test
  void undoKeepsTheReviewOpenWhileALinkStandsWhereAHeldKitWas() throws Exception {
    var proposal = mainStore("open-turn");
    linkAway(WALL);
    write("site.ae", "site changed {\n}\n");

    proposal.reject(proposal.pendingReject());

    assertEquals("site yard {\n}\n", read("site.ae"), "the rest is restored");
    var link = List.of(new LeftAlone(WALL, "it is a link"));
    assertTrue(proposal.isOpen());
    assertEquals(link, proposal.unrestored());
    var reopened = open();
    assertTrue(reopened.isOpen());
    assertEquals(link, reopened.unrestored());
    assertEquals(link, reopened.review(Optional.empty(), "").compared().unrestored());
    assertThrows(IllegalStateException.class, reopened::discardUnchanged);
    reopened.reject(reopened.pendingReject());
    assertTrue(reopened.isOpen(), "the way is still not clear");

    Files.delete(site.resolve(WALL));
    var again = open();
    again.reject(again.pendingReject());

    assertEquals("wall\n", read(WALL));
    assertFalse(again.isOpen());
    assertFalse(open().isOpen());
  }

  @Test
  void keepStillClosesAReviewThatUndoHeldOpen() throws Exception {
    var proposal = mainStore("open-turn");
    linkAway(WALL);
    write("site.ae", "site changed {\n}\n");
    proposal.reject(proposal.pendingReject());

    proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    assertFalse(proposal.isOpen());
    assertTrue(Files.isSymbolicLink(site.resolve(WALL)));
  }

  @Test
  void undoClosesOverAKitTheCheckpointNeverHeld() throws Exception {
    var proposal = mainStore("open-turn");
    linkAway("data/kits/spare.aekit");
    write("site.ae", "site changed {\n}\n");

    proposal.reject(proposal.pendingReject());

    assertFalse(proposal.isOpen());
  }

  @Test
  void undoingEveryFileKeepsTheReviewOpenForAHeldKit() throws Exception {
    var proposal = mainStore("open-turn");
    linkAway(WALL);
    write("site.ae", "site changed {\n}\n");
    var shown = proposal.review(Optional.empty(), "");

    proposal.undoReviewedFiles(shown, shown.files(), true);

    assertTrue(proposal.isOpen());
    assertEquals("site yard {\n}\n", read("site.ae"));
    Files.delete(site.resolve(WALL));
    var next = open().review(Optional.empty(), "");
    assertTrue(next.files().stream().anyMatch(file -> file.path().equals(WALL)), next.toString());
  }

  @Test
  void anUndoFinishedAfterACrashStaysOpenForAHeldKit() throws Exception {
    var proposal = mainStore("open-turn");
    linkAway(WALL);
    write("site.ae", "site changed {\n}\n");
    var stopping = Proposal.open(cache, site, new Crashing(1));
    assertThrows(Crashing.Crash.class, () -> stopping.reject(stopping.pendingReject()));

    var reopened = open();

    assertEquals("site yard {\n}\n", read("site.ae"));
    assertTrue(reopened.isOpen());
    assertEquals(List.of(new LeftAlone(WALL, "it is a link")), reopened.unrestored());
    assertEquals(proposal.checkpoint(), reopened.checkpoint());
  }

  @Test
  void aDeepKitStaysHeldWhenTheDesignStopsNamingIt() throws Exception {
    var proposal = mainStore("open-turn");
    write("d.ae", "span deck {\n}\n");
    write(DEEP, "changed\n");

    proposal.reject(proposal.pendingReject());

    assertEquals("deep\n", read(DEEP));
    assertFalse(proposal.isOpen());
  }

  @Test
  void aDeepKitTheDesignStopsNamingCanBeKept() throws Exception {
    var proposal = mainStore("open-turn");
    write("d.ae", "span deck {\n}\n");

    proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.startAgentTurn(Optional.empty());

    assertTrue(proposal.checkpoint().orElseThrow().contains(DEEP), "and stays held");
  }

  @Test
  void aKitRenamedToCapitalsInItsEndingCanBeKept() throws Exception {
    var proposal = mainStore("open-turn");
    assumeCaseIgnored();
    move(WALL, "data/kits/wall.AEKIT");

    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    assertFalse(proposal.isOpen());
    assertTrue(accepted.files().after().contains("data/kits/wall.AEKIT"));
  }

  @Test
  void aDataFileRenamedInCaseAloneCanBeKeptAndUndone() throws Exception {
    var proposal = mainStore("open-turn");
    assumeCaseIgnored();
    move(CURVE, "data/roads/Curve.txt");

    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptance(accepted, false);

    assertEquals("curve\n", read(CURVE));
    try (var files = Files.list(site.resolve("data/roads"))) {
      assertEquals(List.of("curve.txt"), files.map(f -> f.getFileName().toString()).toList());
    }
  }

  @Test
  void aNamedKitRenamedInCaseIsUndoneUnderItsName() throws Exception {
    var proposal = mainStore("open-turn");
    assumeCaseIgnored();
    move(WALL, "data/kits/Wall.aekit");
    write("data/kits/Wall.aekit", "changed\n");

    proposal.reject(proposal.pendingReject());

    assertEquals("wall\n", read(WALL));
    try (var files = Files.list(site.resolve("data/kits"))) {
      assertEquals(
          List.of("spare.aekit", "wall.aekit"),
          files.map(f -> f.getFileName().toString()).sorted().toList());
    }
    assertFalse(proposal.isOpen());
  }

  @Test
  void aStoreFileRenamedInCaseIsRestoredUnderItsName() throws Exception {
    var proposal = mainStore("open-turn");
    move(STATE, ".ae/earthworks/State.json");

    proposal.reject(proposal.pendingReject());

    assertEquals("{\"level\": 1}\n", read(STATE));
    try (var files = Files.list(site.resolve(".ae/earthworks"))) {
      assertEquals(List.of("state.json"), files.map(f -> f.getFileName().toString()).toList());
    }
  }

  @Test
  void aKitThatBecomesALinkAfterTheComparisonIsNotAccepted() throws Exception {
    var proposal = mainStore("open-turn");
    write("site.ae", "site changed {\n}\n");
    var shown = proposal.review(Optional.empty(), "");
    linkAway(WALL);

    var refused =
        assertThrows(StaleReview.class, () -> proposal.acceptForHistory(shown, Optional.empty()));

    assertTrue(refused.getMessage().contains(WALL), refused.getMessage());
    proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    assertFalse(proposal.isOpen(), "once the comparison says so, it can be kept");
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path));
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private void move(String from, String to) throws IOException {
    Files.move(site.resolve(from), site.resolve(to), StandardCopyOption.ATOMIC_MOVE);
  }

  private void linkAway(String path) throws IOException {
    write("notes.txt", "not a kit\n");
    Files.delete(site.resolve(path));
    Files.createSymbolicLink(site.resolve(path), site.resolve("notes.txt"));
  }

  private static void copy(Path from, Path to) throws IOException {
    try (var walk = Files.walk(from)) {
      for (var path : walk.sorted(Comparator.naturalOrder()).toList()) {
        var target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }
}
