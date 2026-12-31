package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.BackupFailed;
import org.assemblyengine.studio.checkpoint.CheckpointStore.StaleReview;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoChanges;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The life of a proposal over a real checkpoint store in a temporary site: start, change files,
/// review, and the three ways to end it.
class ProposalTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path DEMO_SITE = ROOT.resolve("demo/sites/neotrains-east");
  private static final String BEFORE_CELLS = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
  private static final String AFTER_CELLS = ".ae/scene/cells/" + "bb".repeat(32) + ".json";

  @TempDir Path temp;
  private Path cache;
  private Path site;

  @BeforeEach
  void layOutASite() throws IOException {
    cache = temp.resolve("checkpoints");
    site = temp.resolve("gate");
    write("site.ae", "site gate {\n  language = 1\n}\n");
    write("gate.ae", "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [1, 1, 1]\n}\n");
    write("plots/east.ae", "road curve {\n  source = \"roads/curve.txt\"\n}\n");
    write("data/roads/curve.txt", "curve v1\n");
    copy(
        DEMO_SITE.getParent().getParent().resolve("changes/neotrains-east/before.json"),
        BEFORE_CELLS);
    copy(
        DEMO_SITE.getParent().getParent().resolve("changes/neotrains-east/after.json"),
        AFTER_CELLS);
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  private void copy(Path from, String path) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.copy(from, file);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path), StandardCharsets.UTF_8);
  }

  private Proposal open() throws IOException {
    return Proposal.open(cache, site);
  }

  private static Review.FileDiff file(Review review, String path) {
    return review.files().stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow();
  }

  @Test
  void aFailedGuardCheckpointCannotCloseTheNextAgentReview() throws IOException {
    var proposal = open();
    var state = CheckpointStore.open(cache, site).directory().resolve("state.json");
    Files.createDirectories(state);
    assertThrows(IOException.class, proposal::checkpointBeforeGuardedSolve);
    Files.delete(state);
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "new turn");
    var reopened = open();
    assertTrue(reopened.agentReview());
    assertEquals("new turn", file(reopened.review(Optional.empty(), ""), "gate.ae").after());
  }

  @Test
  void restoringGlassKeepsTheReviewedGoldAcrossReopening() throws Exception {
    String glass =
        "cells deck {\n  box = { min = [1, 70, 1] max = [2, 70, 2] }\n  block = \"minecraft:glass\"\n}\n";
    String gold = glass.replace("minecraft:glass", "minecraft:gold_block");
    write("gate.ae", glass);
    var proposal = open();
    proposal.start(Optional.empty());
    write("gate.ae", gold);
    var diff = file(proposal.review(Optional.empty(), ""), "gate.ae");
    assertEquals(glass, diff.before());
    assertEquals(gold, diff.after());
    long saved = proposal.nextNumber();
    proposal.reject();
    assertEquals(glass, read("gate.ae"));
    var reopened = open();
    assertEquals(saved, reopened.savedCheckpoints().getFirst().id());
    long before = reopened.recover(reopened.pendingRecovery(saved));
    assertEquals(gold, read("gate.ae"));
    assertTrue(before > saved);
    assertEquals(glass, Files.readString(reopened.savedVersions(before).resolve("gate.ae")));
  }

  @Test
  void failingToSaveThePreRestoreCopyLeavesGoldAndTheReviewIntact() throws Exception {
    write("gate.ae", "cells deck { block = \"minecraft:glass\" }\n");
    var proposal = open();
    proposal.start(Optional.empty());
    String gold = "cells deck { block = \"minecraft:gold_block\" }\n";
    write("gate.ae", gold);
    // A file in place of the backup folder also exercises the failure on writable test machines.
    var folder = proposal.savedVersions(proposal.nextNumber()).getParent().getParent();
    Files.createFile(folder);
    var failure = assertThrows(BackupFailed.class, proposal::reject);
    assertInstanceOf(IOException.class, failure.getCause());
    assertEquals(gold, read("gate.ae"));
    assertTrue(proposal.isOpen());
    Files.delete(folder);
    var reopened = open();
    assertTrue(reopened.isOpen());
    assertEquals(gold, file(reopened.review(Optional.empty(), ""), "gate.ae").after());
  }

  @Test
  void fileDecisionsSurviveReopenAndBulkRejectOnlyRestoresUndecidedFiles() throws Exception {
    var proposal = open();
    var first = proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "Keep me");
    write("site.ae", "Reject me");
    write("added.ae", "Remove me");
    var original = proposal.review(Optional.empty(), "");
    proposal.decide(List.of(file(original, "gate.ae")), true, false);
    long saved = proposal.nextNumber();
    proposal.decide(List.of(file(original, "site.ae")), false, false);
    assertEquals(first.text("site.ae"), read("site.ae"));
    assertEquals("Reject me", Files.readString(proposal.savedVersions(saved).resolve("site.ae")));
    proposal = open();
    var reopened = proposal.review(Optional.empty(), "");
    assertEquals("Reject me", file(reopened, "site.ae").after());
    assertEquals(Proposal.FileDecision.UNDONE, proposal.decidedFiles().get("site.ae"));
    assertEquals(Proposal.FileDecision.KEPT, proposal.decidedFiles().get("gate.ae"));
    proposal.decide(List.of(file(reopened, "added.ae")), false, true);
    assertFalse(open().isOpen());
    assertEquals("Keep me", read("gate.ae"));
    assertFalse(Files.exists(site.resolve("added.ae")));
  }

  @Test
  void comparisonsRetireKeptAndRestoredDecisionsOnlyWhenTheLedgerWriteSucceeds() throws Exception {
    var proposal = open();
    var checkpoint = proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "Keep me");
    write("site.ae", "Undo me");
    write("added.ae", "Still to review");
    var first = proposal.review(Optional.empty(), "");
    proposal.keepReviewedFiles(first, List.of(file(first, "gate.ae")), false);
    proposal.decide(List.of(file(first, "site.ae")), false, false);
    var decided =
        Map.of("gate.ae", Proposal.FileDecision.KEPT, "site.ae", Proposal.FileDecision.UNDONE);
    var comparison = proposal.compare(Optional.empty(), "");
    assertTrue(comparison.invalidations().isEmpty());
    assertEquals("Undo me", file(comparison.review(), "site.ae").after());

    write("gate.ae", checkpoint.text("gate.ae"));
    write("site.ae", "Saved after Undo");
    var changed = proposal.compare(Optional.empty(), "");
    assertEquals("Saved after Undo", file(changed.review(), "site.ae").after());
    assertEquals(changed.review().files(), proposal.compare(Optional.empty(), "").review().files());
    assertEquals(decided, proposal.decidedFiles());
    assertEquals(decided, open().decidedFiles());

    var state = checkpoint.directory().getParent().getParent().resolve("proposal.json");
    var before = Files.readString(state);
    Files.delete(state);
    Files.createDirectory(state);
    assertThrows(IOException.class, () -> proposal.applyInvalidations(changed.invalidations()));
    assertEquals(decided, proposal.decidedFiles());
    Files.delete(state);
    Files.writeString(state, before);

    proposal.applyInvalidations(changed.invalidations());
    assertTrue(proposal.decidedFiles().isEmpty());
    assertTrue(open().decidedFiles().isEmpty());
    assertTrue(proposal.compare(Optional.empty(), "").invalidations().isEmpty());
    var written = Files.readString(state);
    proposal.applyInvalidations(changed.invalidations());
    assertEquals(written, Files.readString(state));
  }

  @Test
  void anOlderComparisonCannotRemoveASubsequentKeepOfTheSameBytes() throws Exception {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "Keep me");
    write("added.ae", "Still to review");
    var first = proposal.review(Optional.empty(), "");
    var gate = List.of(file(first, "gate.ae"));
    proposal.keepReviewedFiles(first, gate, false);
    write("gate.ae", "An external save");
    var older = proposal.compare(Optional.empty(), "");
    proposal.applyInvalidations(older.invalidations());

    write("gate.ae", "Keep me");
    proposal.keepReviewedFiles(first, gate, false);
    proposal.applyInvalidations(older.invalidations());
    assertEquals(Map.of("gate.ae", Proposal.FileDecision.KEPT), open().decidedFiles());
  }

  @Test
  void firstOpenKeepsALegacyConflictReportWhenRecoveryCreatesTheLock() throws IOException {
    var proposal = open();
    var checkpoint = proposal.start(Optional.empty());
    write("gate.ae", "saved later");
    var record = CheckpointStore.open(cache, site).directory().resolve("restore.json");
    var report =
        """
        {"checkpoint":%d,"write":["gate.ae"],"delete":[],
         "conflict":{"path":"gate.ae","completed":{"write":[],"delete":[]}}}
        """
            .formatted(checkpoint.id());
    Files.writeString(record, report);
    assertFalse(Files.exists(site.resolve(SiteWriteLock.LOCK)));
    var reopened = open();
    assertTrue(reopened.isOpen());
    assertEquals("gate.ae", reopened.interruptedRestore().orElseThrow().path());
    assertEquals("saved later", read("gate.ae"));
    assertEquals(report, Files.readString(record));
    assertTrue(Files.isRegularFile(site.resolve(SiteWriteLock.LOCK)));
  }

  @Test
  void aBulkUndoRecordsCompletedFilesAndKeepsTheLaterSaveInReview() throws Exception {
    var proposal =
        Proposal.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                FileWrites.ATOMIC.put(source, target);
                if (target.getFileName().toString().equals("gate.ae"))
                  write("site.ae", "saved later");
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    var checkpoint = proposal.startAgentTurn(Optional.empty());
    write("plots/east.ae", "keep this");
    write("gate.ae", "reviewed gate");
    write("site.ae", "reviewed site");
    var shown = proposal.review(Optional.empty(), "");
    var kept = file(shown, "plots/east.ae");
    proposal.decide(List.of(kept), true, false);
    var remaining = shown.files().stream().filter(diff -> !diff.equals(kept)).toList();

    var conflict =
        assertThrows(RestoreConflict.class, () -> proposal.decide(remaining, false, true));

    assertEquals(List.of("gate.ae"), conflict.completed().written());
    assertEquals("site.ae", conflict.path());
    assertEquals(checkpoint.text("gate.ae"), read("gate.ae"));
    assertEquals("saved later", read("site.ae"));
    var decided =
        Map.of(
            "gate.ae", Proposal.FileDecision.UNDONE, "plots/east.ae", Proposal.FileDecision.KEPT);
    assertEquals(decided, proposal.decidedFiles());
    var reopened = open();
    assertTrue(reopened.isOpen());
    assertEquals(decided, reopened.decidedFiles());
    assertEquals("site.ae", reopened.interruptedRestore().orElseThrow().path());
    var refreshed = reopened.review(Optional.empty(), "");
    assertEquals("reviewed gate", file(refreshed, "gate.ae").after());
    assertEquals("saved later", file(refreshed, "site.ae").after());
    reopened.decide(List.of(file(refreshed, "site.ae")), false, true);
    assertFalse(open().isOpen());
    assertEquals("keep this", read("plots/east.ae"));
  }

  @Test
  void aSingleFileUndoChecksTheReviewedBytesAfterStagingTheCopy() throws Exception {
    var proposal =
        Proposal.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void put(SitePath.Observation source, Path target, MutationCheck check)
                  throws IOException {
                FileWrites.ATOMIC.put(
                    source,
                    target,
                    () -> {
                      write("gate.ae", "saved while staging");
                      check.verify();
                    });
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "reviewed gate");
    write("site.ae", "still to review");
    var selected = file(proposal.review(Optional.empty(), ""), "gate.ae");

    var conflict =
        assertThrows(RestoreConflict.class, () -> proposal.decide(List.of(selected), false, false));

    assertEquals("gate.ae", conflict.path());
    assertTrue(conflict.completed().empty());
    assertEquals("saved while staging", read("gate.ae"));
    assertTrue(proposal.decidedFiles().isEmpty());
    assertTrue(open().isOpen());
    assertEquals(
        "reviewed gate",
        Files.readString(
            proposal.savedVersions(conflict.backup().orElseThrow()).resolve("gate.ae")));
    try (var files = Files.list(site)) {
      assertTrue(
          files.noneMatch(
              path -> path.getFileName().toString().startsWith(FileWrites.TEMPORARY_PREFIX)));
    }
  }

  @Test
  void reopeningAfterAnInterruptedRecoveryPreservesTheManualCheckpoint() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    write("gate.ae", "proposed gate");
    write("site.ae", "proposed site");
    long proposed = proposal.nextNumber();
    proposal.reject();
    proposal.saveCheckpoint(Optional.empty());
    var recovering =
        Proposal.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                if (target.getFileName().toString().equals("site.ae"))
                  throw new IOException("interrupted");
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    assertThrows(IOException.class, () -> recovering.recover(recovering.pendingRecovery(proposed)));

    var reopened = open();

    assertTrue(reopened.recovered().isPresent());
    assertTrue(reopened.manualCheckpoint());
    assertEquals("proposed gate", read("gate.ae"));
    assertEquals("proposed site", read("site.ae"));
  }

  @Test
  void changedBytesOrANewFileAfterReviewNeverWidenTheDecision() throws Exception {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "shown");
    var shown = proposal.review(Optional.empty(), "");
    write("gate.ae", "different");
    assertThrows(IOException.class, () -> proposal.decide(shown.files(), false, false));
    assertEquals("different", read("gate.ae"));
    write("gate.ae", "shown");
    write("extra.ae", "new file");
    assertThrows(IOException.class, () -> proposal.decide(shown.files(), false, true));
    assertEquals("new file", read("extra.ae"));
  }

  @Test
  void checkedAcceptKeepsTheReviewedSourceAdditionsDeletionsAndBinaryDigests() throws Exception {
    var proposal = open();
    var source = new Proposal.NamedSource("Revise the gate", "Example");
    write("remove.ae", "remove");
    var binary = site.resolve(".ae/example/layout.bin");
    Files.createDirectories(binary.getParent());
    Files.write(binary, new byte[] {(byte) 0xff, 0});
    proposal.setCheckpointStores(List.of(".ae/example"));
    var checkpoint = proposal.startNamed(Optional.empty(), source);
    proposal.publishDraft(checkpoint.id());
    write("gate.ae", "reviewed text");
    write("add.ae", "reviewed new file");
    Files.delete(site.resolve("remove.ae"));
    var approved = new byte[] {(byte) 0xff, 1};
    Files.write(binary, approved);
    var shown = proposal.review(Optional.empty(), "");
    var shownBinary = file(shown, ".ae/example/layout.bin");
    assertFalse(shownBinary.text());
    assertEquals(Proposal.digest(approved), shownBinary.digest());

    var timestamp = Files.getLastModifiedTime(binary);
    Files.write(binary, new byte[] {(byte) 0xff, 2});
    Files.setLastModifiedTime(binary, timestamp);
    long next = proposal.nextNumber();
    assertThrows(StaleReview.class, () -> proposal.acceptForHistory(shown, Optional.empty()));
    assertEquals(next, proposal.nextNumber());
    assertFalse(Files.exists(checkpoint.directory().resolveSibling(Long.toString(next))));

    Files.write(binary, approved);
    var accepted = proposal.acceptForHistory(shown, Optional.empty());
    assertEquals(source, accepted.source());
    assertEquals(checkpoint.id(), accepted.files().before().id());
    assertEquals(
        List.of(".ae/example/layout.bin", "add.ae", "gate.ae", "remove.ae"),
        accepted.files().changes().stream().map(FileChange::path).toList());
    var captured = accepted.files().after();
    assertEquals("reviewed text", captured.text("gate.ae"));
    assertEquals("reviewed new file", captured.text("add.ae"));
    assertFalse(captured.contains("remove.ae"));
    assertArrayEquals(approved, Files.readAllBytes(captured.stored(".ae/example/layout.bin")));
  }

  @Test
  void reviewedAbsenceMustStillMatchTheSnapshot() throws Exception {
    var proposal = open();
    var before = proposal.start(Optional.empty());
    Files.delete(site.resolve("gate.ae"));
    var deleted = proposal.review(Optional.empty(), "");
    assertEquals(FileChange.Kind.DELETED, file(deleted, "gate.ae").kind());
    write("gate.ae", before.text("gate.ae"));
    assertThrows(StaleReview.class, () -> proposal.acceptForHistory(deleted, Optional.empty()));

    write("added.ae", "shown");
    var added = proposal.review(Optional.empty(), "");
    assertEquals(FileChange.Kind.ADDED, file(added, "added.ae").kind());
    Files.delete(site.resolve("added.ae"));
    assertThrows(StaleReview.class, () -> proposal.acceptForHistory(added, Optional.empty()));
    assertEquals(before.id(), proposal.checkpoint().orElseThrow().id());
    assertTrue(proposal.isOpen());
  }

  @Test
  void matchingFilesDoNotAuthorizeAReplacementCheckpoint() throws Exception {
    var proposal = open();
    var first = proposal.startAgentTurn(Optional.empty());
    var retired = proposal.review(Optional.empty(), "");
    proposal.discardUnchanged();
    var current = proposal.startAgentTurn(Optional.empty());
    assertNotEquals(first.id(), current.id());
    assertEquals(first.digests(), current.digests());
    assertThrows(StaleReview.class, () -> proposal.acceptForHistory(retired, Optional.empty()));
    assertEquals(current.id(), proposal.checkpoint().orElseThrow().id());
    assertTrue(proposal.isOpen());
  }

  @Test
  void acceptingANewReferenceNeverGivesUndoOwnershipOfAnExistingFile() throws Exception {
    String name = "data/loose.bin";
    write(name, "existing");
    var proposal = open();
    proposal.start(Optional.empty());
    write("gate.ae", "road curve { source = \"loose.bin\" }\n");
    var shown = proposal.review(Optional.empty(), "");
    write(name, "updated after review");
    assertThrows(StaleReview.class, () -> proposal.acceptForHistory(shown, Optional.empty()));

    var fresh = proposal.review(Optional.empty(), "");
    var accepted = proposal.acceptForHistory(fresh, Optional.empty());
    assertEquals("updated after review", accepted.files().after().text(name));
    assertEquals(
        List.of("gate.ae"), accepted.files().changes().stream().map(FileChange::path).toList());
    proposal.replayAcceptance(accepted, false);
    assertEquals("updated after review", read(name));
    write(name, "another edit");
    assertThrows(IOException.class, () -> proposal.replayAcceptance(accepted, true));
    assertEquals("another edit", read(name));
    write(name, "updated after review");
    proposal.replayAcceptance(accepted, true);
    assertEquals("updated after review", read(name));
  }

  @Test
  void aReviewedDataEditSurvivesTheRemovalOfItsLastReference() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    write("plots/east.ae", "# road removed\n");
    write("data/roads/curve.txt", "curve v2\n");
    var shown = proposal.review(Optional.empty(), "");

    var accepted = proposal.acceptForHistory(shown, Optional.empty());
    assertEquals("curve v2\n", accepted.files().after().text("data/roads/curve.txt"));
    proposal.replayAcceptance(accepted, false);
    assertEquals("curve v1\n", read("data/roads/curve.txt"));
    proposal.replayAcceptance(accepted, true);
    assertEquals("curve v2\n", read("data/roads/curve.txt"));
  }

  @Test
  void aKitThatOnlyARecordFieldNamesIsReviewedAndRestored() throws Exception {
    write("deck.ae", "span deck {\n  style = { kit = \"kits/wall.aekit\" }\n}\n");
    write("data/kits/wall.aekit", "first\n");
    var proposal = open();
    proposal.start(Optional.empty());
    write("data/kits/wall.aekit", "formatted\n");

    var diff = file(proposal.review(Optional.empty(), ""), "data/kits/wall.aekit");
    assertEquals("first\n", diff.before());
    assertEquals("formatted\n", diff.after());
    proposal.reject();

    assertEquals("first\n", read("data/kits/wall.aekit"));
  }

  /// A checkpoint from before Studio kept every kit holds none that a design did not name, and
  /// cannot say whether a kit made since is one of them under a new name.
  @Test
  void aReviewFromBeforeKitsWereKeptLeavesThemAloneAndCanStillBeKept() throws Exception {
    write("data/kits/old.aekit", "old\n");
    write("data/kits/edited.aekit", "before\n");
    var proposal = open();
    var taken = proposal.start(Optional.empty());
    asFormatTwo(taken, "data/kits/edited.aekit", "data/kits/old.aekit");
    var reopened = open();
    write("plots/east.ae", "# changed\n");
    write("data/kits/edited.aekit", "after\n");
    write("data/kits/new.aekit", "new\n");

    var shown = reopened.review(Optional.empty(), "");

    assertEquals(
        List.of("plots/east.ae"), shown.files().stream().map(Review.FileDiff::path).toList());
    assertEquals(
        List.of("data/kits/edited.aekit", "data/kits/new.aekit", "data/kits/old.aekit"),
        shown.compared().leftAlone().stream().map(LeftAlone::path).toList());
    assertEquals(Map.of(), shown.compared().referencedData());
    var accepted = reopened.acceptForHistory(shown, Optional.empty());
    assertTrue(accepted.files().after().contains("data/kits/old.aekit"));
    assertTrue(accepted.files().after().contains("data/kits/new.aekit"));
    assertEquals(Map.of(), accepted.files().referencedData());
    reopened.replayAcceptance(accepted, false);
    assertEquals("old\n", read("data/kits/old.aekit"));
    assertEquals("after\n", read("data/kits/edited.aekit"));
    assertEquals("new\n", read("data/kits/new.aekit"));
  }

  /// The version of a kit that no review showed is still the one the builder was looking at.
  @Test
  void aKitThatAComparisonShowedAsAnInputMustNotChangeBeforeItIsKept() throws Exception {
    write("data/kits/wall.aekit", "before\n");
    var proposal = open();
    var taken = proposal.start(Optional.empty());
    asFormatTwo(taken, "data/kits/wall.aekit");
    var reopened = open();
    write("deck.ae", "span deck {\n  source = \"kits/wall.aekit\"\n}\n");
    var shown = reopened.review(Optional.empty(), "");
    assertEquals(Set.of("data/kits/wall.aekit"), shown.compared().referencedData().keySet());
    write("data/kits/wall.aekit", "after the review\n");

    var stale =
        assertThrows(StaleReview.class, () -> reopened.acceptForHistory(shown, Optional.empty()));

    assertTrue(stale.getMessage().contains("data/kits/wall.aekit"), stale.getMessage());
  }

  @Test
  void aLinkedKitThatADesignNamesDoesNotStopTheReviewBeingKept() throws Exception {
    var target = Files.writeString(site.resolve("elsewhere.txt"), "linked\n");
    var link = site.resolve("data/kits/wall.aekit");
    Files.createDirectories(link.getParent());
    Files.createSymbolicLink(link, target);
    var proposal = open();
    proposal.start(Optional.empty());
    write("deck.ae", "span deck {\n  source = \"kits/wall.aekit\"\n}\n");
    var shown = proposal.review(Optional.empty(), "");

    proposal.acceptForHistory(shown, Optional.empty());

    assertTrue(Files.isSymbolicLink(link));
  }

  @Test
  void aHeldKitThatBecameALinkDoesNotStopTheReviewBeingKept() throws Exception {
    write("data/kits/wall.aekit", "held\n");
    var proposal = open();
    proposal.start(Optional.empty());
    var target = Files.writeString(site.resolve("elsewhere.txt"), "linked\n");
    var link = site.resolve("data/kits/wall.aekit");
    Files.delete(link);
    Files.createSymbolicLink(link, target);
    write("deck.ae", "span deck {}\n");
    var shown = proposal.review(Optional.empty(), "");

    proposal.acceptForHistory(shown, Optional.empty());

    assertTrue(Files.isSymbolicLink(link));
  }

  /// Rewrites a checkpoint as an earlier Studio wrote it, without the kits no design named.
  private static void asFormatTwo(Checkpoint taken, String... unnamed) throws IOException {
    var manifest = taken.directory().resolve("manifest.json");
    var written = Files.readString(manifest);
    for (var kit : unnamed) {
      var entry = "{\"path\":\"" + kit + "\",\"sha256\":\"" + taken.digests().get(kit) + "\"}";
      written = written.replace(entry + ",", "").replace("," + entry, "").replace(entry, "");
    }
    Files.writeString(manifest, written.replace("\"format\":3", "\"format\":2"));
  }

  @Test
  void finishingAgentReviewCannotSweepInAnUnreviewedDataFile() throws Exception {
    write("data/loose.bin", "existing outside checkpoint coverage");
    var proposal = open();
    var before = proposal.startAgentTurn(Optional.empty());
    write("added.ae", "new");
    write("gate.ae", "road curve { source = \"loose.bin\" }\n");
    var shown = proposal.review(Optional.empty(), "");
    assertEquals(
        List.of("added.ae", "gate.ae"), shown.files().stream().map(Review.FileDiff::path).toList());
    assertFalse(before.contains("data/loose.bin"));
    proposal.keepReviewedFiles(shown, List.of(file(shown, "added.ae")), false);
    var remaining = List.of(file(shown, "gate.ae"));
    assertTrue(shown.compared().referencedData().containsKey("data/loose.bin"));
    write("data/loose.bin", "changed after the first Keep");

    var stale =
        assertThrows(StaleReview.class, () -> proposal.keepReviewedFiles(shown, remaining, false));
    assertTrue(stale.getMessage().contains("data/loose.bin"));
    assertThrows(StaleReview.class, () -> proposal.keepReviewedFiles(shown, remaining, true));
    assertTrue(proposal.isOpen());
    assertEquals(before.id(), proposal.checkpoint().orElseThrow().id());
    assertEquals(Map.of("added.ae", Proposal.FileDecision.KEPT), proposal.decidedFiles());

    var fresh = proposal.review(Optional.empty(), "");
    proposal.keepReviewedFiles(fresh, remaining, true);
    assertFalse(proposal.isOpen());
    var accepted = proposal.keepAcceptedProposal();
    assertEquals("changed after the first Keep", accepted.files().after().text("data/loose.bin"));
  }

  @Test
  void aChangedKeptFileAndAnUnselectedNewFileStillNeedAgentReview() throws Exception {
    var proposal = open();
    var before = proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "initial agent version");
    write("added.ae", "one file still needs a decision");
    var shown = proposal.review(Optional.empty(), "");
    proposal.keepReviewedFiles(shown, List.of(file(shown, "gate.ae")), false);
    write("gate.ae", "different saved version");
    write("unshown.ae", "external file");

    var selected = List.of(file(shown, "added.ae"));
    assertThrows(StaleReview.class, () -> proposal.keepReviewedFiles(shown, selected, true));
    proposal.keepReviewedFiles(shown, selected, false);

    assertTrue(proposal.isOpen());
    assertEquals(before.id(), proposal.checkpoint().orElseThrow().id());
    assertEquals(Map.of("added.ae", Proposal.FileDecision.KEPT), proposal.decidedFiles());
    var current = proposal.review(Optional.empty(), "");
    assertEquals("different saved version", file(current, "gate.ae").after());
    assertEquals("external file", file(current, "unshown.ae").after());
  }

  @Test
  void reversingKeepOnADeletedFileOnlyChangesItsDecision() throws Exception {
    write("remove.ae", "remove");
    var proposal = open();
    var checkpoint = proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve("remove.ae"));
    write("gate.ae", "another agent change");
    var shown = proposal.review(Optional.empty(), "");
    var removed = file(shown, "remove.ae");
    proposal.keepReviewedFiles(shown, List.of(removed), false);
    var kept = proposal.view();

    Files.writeString(site.resolve("remove.ae"), "a new saved version");
    assertThrows(StaleReview.class, () -> proposal.undoKeep(kept, removed));
    assertEquals(Map.of("remove.ae", Proposal.FileDecision.KEPT), proposal.decidedFiles());
    Files.delete(site.resolve("remove.ae"));

    var redo = proposal.undoKeep(kept, removed);
    assertTrue(proposal.decidedFiles().isEmpty());
    assertFalse(Files.exists(site.resolve("remove.ae")));
    proposal.redoKeep(redo);

    assertFalse(Files.exists(site.resolve("remove.ae")));
    assertEquals("another agent change", read("gate.ae"));
    assertEquals(checkpoint, proposal.checkpoint().orElseThrow());
    assertEquals(Map.of("remove.ae", Proposal.FileDecision.KEPT), proposal.decidedFiles());
    assertThrows(StaleReview.class, () -> proposal.redoKeep(redo));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void changingTheSavedVersionDuringApprovalPreventsReversingKeep(boolean redo) throws Exception {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "agent version");
    write("added.ae", "another agent change");
    var shown = proposal.review(Optional.empty(), "");
    var gate = file(shown, "gate.ae");
    proposal.keepReviewedFiles(shown, List.of(gate), false);
    var change =
        redo
            ? proposal.prepareRedoKeep(proposal.undoKeep(proposal.view(), gate))
            : proposal.prepareUndoKeep(proposal.view(), gate);
    var before = proposal.view();

    assertThrows(StaleReview.class, () -> change.commit(() -> write("gate.ae", "newer version")));

    assertSame(before, proposal.view());
    assertEquals(before.decidedFiles(), open().decidedFiles());
    assertEquals("newer version", read("gate.ae"));
  }

  @Test
  void redoKeepRefusesWhenApprovalRemovesTheOnlyOtherChange() throws Exception {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "agent version");
    write("added.ae", "another agent change");
    var shown = proposal.review(Optional.empty(), "");
    var gate = file(shown, "gate.ae");
    proposal.keepReviewedFiles(shown, List.of(gate), false);
    var change = proposal.prepareRedoKeep(proposal.undoKeep(proposal.view(), gate));
    var before = proposal.view();

    var stale =
        assertThrows(
            StaleReview.class, () -> change.commit(() -> Files.delete(site.resolve("added.ae"))));

    assertEquals("Only gate.ae needs review. Use Keep to finish Review.", stale.getMessage());
    assertSame(before, proposal.view());
    assertTrue(open().decidedFiles().isEmpty());
  }

  @Test
  void aDecisionMadeDuringApprovalSurvivesAStaleRedoKeep() throws Exception {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "agent version");
    write("added.ae", "another agent change");
    write("marker.ae", "a file still needs review");
    var shown = proposal.review(Optional.empty(), "");
    var gate = file(shown, "gate.ae");
    proposal.keepReviewedFiles(shown, List.of(gate), false);
    var change = proposal.prepareRedoKeep(proposal.undoKeep(proposal.view(), gate));

    assertThrows(
        StaleReview.class,
        () ->
            change.commit(() -> {
              assertFalse(Thread.holdsLock(proposal));
              proposal.keepReviewedFiles(shown, List.of(file(shown, "added.ae")), false);
            }));

    var decisions = Map.of("added.ae", Proposal.FileDecision.KEPT);
    assertEquals(decisions, proposal.decidedFiles());
    assertEquals(decisions, open().decidedFiles());
  }

  @Test
  void keepingTheLastAgentFileRecordsOnlySelectedAndPreviouslyKeptVersions() throws Exception {
    write("remove.ae", "remove");
    var proposal = open();
    var before = proposal.startAgentTurn(Optional.empty());
    Files.delete(site.resolve("remove.ae"));
    write("gate.ae", "to undo");
    write("added.ae", "to keep");
    var shown = proposal.review(Optional.empty(), "");
    proposal.keepReviewedFiles(shown, List.of(file(shown, "remove.ae")), false);
    proposal.decide(List.of(file(shown, "gate.ae")), false, false);
    assertEquals("to undo", file(proposal.review(Optional.empty(), ""), "gate.ae").after());

    proposal.keepReviewedFiles(shown, List.of(file(shown, "added.ae")), false);

    assertFalse(proposal.isOpen());
    var accepted = proposal.keepAcceptedProposal().files();
    assertEquals(
        List.of("added.ae", "remove.ae"),
        accepted.changes().stream().map(FileChange::path).toList());
    assertEquals("to keep", accepted.after().text("added.ae"));
    assertFalse(accepted.after().contains("remove.ae"));
    assertEquals(before.text("gate.ae"), accepted.after().text("gate.ae"));
  }

  @Test
  void aNestedLegacyKitAndDesignCanBeReviewedSeparately() throws IOException {
    var proposal = open();
    var kit = "data/data/stores/sample.aekit";
    var design = "plots/data/stores/part.ae";
    write(kit, "before");
    write(design, "before");
    proposal.startAgentTurn(Optional.empty());
    write(kit, "after");
    write(design, "after");
    var review = proposal.review(Optional.empty(), "");
    assertFalse(file(review, kit).requiresWholeCheckpoint());
    assertFalse(file(review, design).requiresWholeCheckpoint());
    proposal.decide(List.of(file(review, kit)), false, false);
    assertEquals("before", read(kit));
    assertEquals("after", read(design));
  }

  @Test
  void acceptingTheWholeCheckpointLeavesAnUndoneAgentFileAtItsBaseline() throws Exception {
    var proposal = open();
    proposal.setCheckpointStores(List.of(".ae/example"));
    var before = proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "agent version");
    write("added.ae", "kept");
    var first = proposal.review(Optional.empty(), "");
    proposal.decide(List.of(file(first, "gate.ae")), false, false);
    write(".ae/example/layout.bin", "store data requires whole review");
    var shown = proposal.review(Optional.empty(), "");
    assertEquals("agent version", file(shown, "gate.ae").after());

    var accepted = proposal.acceptForHistory(shown, Optional.empty());

    assertTrue(accepted.agent());
    assertEquals(
        List.of(".ae/example/layout.bin", "added.ae"),
        accepted.files().changes().stream().map(FileChange::path).toList());
    assertEquals(before.text("gate.ae"), accepted.files().after().text("gate.ae"));
  }

  @Test
  void savingACheckpointDoesNotOpenAProposalUntilCompared() throws Exception {
    var proposal = open();
    proposal.saveCheckpoint(Optional.empty());
    assertFalse(proposal.isOpen());
    write("gate.ae", "local edits");
    proposal = open();
    proposal.compareCheckpoint();
    assertEquals("local edits", file(proposal.review(Optional.empty(), ""), "gate.ae").after());
  }

  @Test
  void aProposalIsClosedUntilOneIsStartedAndOpenAfter() throws Exception {
    var proposal = open();
    assertFalse(proposal.isOpen());
    assertFalse(proposal.canUndoAccept());
    assertEquals(Optional.empty(), proposal.checkpoint());
    assertThrows(IllegalStateException.class, () -> proposal.review(Optional.empty(), "none"));
    assertThrows(IllegalStateException.class, () -> proposal.accept(Optional.empty()));
    assertThrows(IllegalStateException.class, proposal::reject);
    assertThrows(IllegalStateException.class, proposal::undoAccept);
    assertThrows(
        IllegalStateException.class,
        () -> proposal.sendBack(List.of(Proposal.Comment.general("x"))));

    var checkpoint = proposal.start(Optional.of(BEFORE_CELLS));

    assertTrue(proposal.isOpen());
    assertEquals(Optional.of(checkpoint), proposal.checkpoint());
    assertTrue(checkpoint.hasDesignCells());
    assertThrows(IllegalStateException.class, () -> proposal.start(Optional.empty()));
  }

  @Test
  void anOpenProposalIsStillOpenWhenTheSiteIsOpenedAgain() throws Exception {
    var started = open().start(Optional.empty());

    var again = open();

    assertTrue(again.isOpen());
    assertEquals(started.id(), again.checkpoint().orElseThrow().id());
    assertTrue(again.recovered().isEmpty());
  }

  @Test
  void interruptedUndoRecoversTheNamedReviewAndKeepsTheSameCheckpoint() throws Exception {
    String before = read("gate.ae");
    String accepted = before + "# Proposed by Paths\n";
    var source = new Proposal.NamedSource("Lay out the gate", "Paths");
    var proposal = Proposal.open(cache, site, failingOn("plots/east.ae"));
    var draft = proposal.startNamed(Optional.of(BEFORE_CELLS), source);
    write("gate.ae", accepted);
    write("plots/east.ae", read("plots/east.ae") + "# Companion proposal change\n");
    proposal.publishDraft(draft.id());
    var decision =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.of(AFTER_CELLS));
    String independent = read("site.ae") + "# Later builder edit\n";
    write("site.ae", independent);

    assertThrows(IOException.class, () -> proposal.replayAcceptance(decision, false));
    assertEquals(before, read("gate.ae"), "the interruption comes after restoring the first file");
    proposal.releaseAcceptance(decision);

    var reopened = open();
    assertTrue(reopened.recovered().isPresent());
    assertTrue(reopened.reopened());
    assertFalse(reopened.agentReview());
    assertEquals(Optional.of(source), reopened.namedSource());
    var review = reopened.review(Optional.empty(), "");
    assertEquals(
        List.of("gate.ae", "plots/east.ae"),
        review.files().stream().map(Review.FileDiff::path).toList());
    assertEquals(accepted, file(review, "gate.ae").after());
    assertTrue(review.design().isPresent());

    assertEquals(decision.files().after().id(), reopened.accept(Optional.empty()).id());
    assertEquals(accepted, read("gate.ae"));
    assertEquals(independent, read("site.ae"));
    var kept = open();
    assertFalse(kept.isOpen());
    assertEquals(source, kept.keepAcceptedProposal().source());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void interruptedKeepPreservesTheAgentReviewUntilSettled(boolean laterEdit) throws Exception {
    var proposal = open();
    proposal.startAgentTurn(Optional.empty());
    String acceptedGate = read("gate.ae") + "# Accepted gate\n";
    String acceptedPlot = read("plots/east.ae") + "# Accepted plot\n";
    write("gate.ae", acceptedGate);
    write("plots/east.ae", acceptedPlot);
    var decision =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptance(decision, false);
    proposal.releaseAcceptance(decision);
    var held = Proposal.open(cache, site, failingOn("plots/east.ae"));
    assertTrue(held.agentReview());
    assertFalse(held.agentProposal());
    assertTrue(held.namedSource().isEmpty());

    assertThrows(IOException.class, () -> held.accept(Optional.empty()));
    assertEquals(acceptedGate, read("gate.ae"));
    if (laterEdit) write("plots/east.ae", "later builder edit");

    var reopened = open();
    if (!laterEdit) {
      assertTrue(reopened.recovered().isPresent());
      assertFalse(reopened.isOpen());
      assertTrue(reopened.keepAcceptedProposal().agent());
      assertEquals(acceptedPlot, read("plots/east.ae"));
      return;
    }
    assertTrue(reopened.recovered().isEmpty());
    assertTrue(reopened.reopened());
    assertTrue(reopened.agentReview());
    var review = reopened.review(Optional.empty(), "");
    assertEquals(acceptedPlot, file(review, "plots/east.ae").after());
    assertThrows(IOException.class, () -> reopened.accept(Optional.empty()));
    assertTrue(reopened.pendingReject().plan().empty());
    reopened.reject();
    assertEquals("later builder edit", read("plots/east.ae"));
    assertEquals(acceptedGate, read("gate.ae"), "letting go writes no files");
    var settled = open();
    assertFalse(settled.isOpen());
    assertTrue(settled.interruptedRestore().isEmpty());
    assertFalse(Files.exists(decision.files().after().directory()));
  }

  private static FileWrites failingOn(String path) {
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        if (target.endsWith(Path.of(path))) throw new IOException("Interrupted restore");
        FileWrites.ATOMIC.put(source, target);
      }

      @Override
      public void delete(Path target) throws IOException {
        FileWrites.ATOMIC.delete(target);
      }
    };
  }

  @Test
  void abandoningAnUnusedDraftRestoresTheOriginalSourceEvenAfterRestart() throws Exception {
    var proposal = open();
    var first = new Proposal.NamedSource("Lay out the gate", "Paths");
    var accepted = proposal.startNamed(Optional.empty(), first);
    write("gate.ae", "accepted\n");
    proposal.accept(Optional.empty());
    var unused =
        proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Move gate", "Walls"));
    var restarted = open();
    assertFalse(restarted.agentProposal());
    assertThrows(IllegalStateException.class, () -> restarted.abandonDraft(accepted.id()));
    restarted.abandonDraft(unused.id());

    var reopened = open();
    assertEquals(accepted.id(), reopened.undoAccept().id());
    assertEquals(Optional.of(first), reopened.namedSource());
    assertEquals("accepted\n", read("gate.ae"));
  }

  @Test
  void interruptedDraftPublicationAndCleanupBothRetainTheCorrectUndoSource() throws Exception {
    var proposal = open();
    var first = new Proposal.NamedSource("Lay out the gate", "Paths");
    var accepted = proposal.startNamed(Optional.empty(), first);
    write("gate.ae", "accepted\n");
    proposal.accept(Optional.empty());

    // A crash can split either pointer change from its corresponding review metadata.
    var checkpoint = CheckpointStore.open(cache, site);
    checkpoint.createTentative(Optional.empty());
    var recovered = open();
    assertTrue(recovered.canUndoAccept());
    recovered.startNamed(Optional.empty(), new Proposal.NamedSource("Move gate", "Walls"));
    CheckpointStore.open(cache, site).discardTentative();

    var reopened = open();
    assertEquals(accepted.id(), reopened.undoAccept().id());
    assertEquals(Optional.of(first), reopened.namedSource());
    assertEquals("accepted\n", read("gate.ae"));
  }

  @Test
  void aPublishedExtensionDraftCanOnlyBeClosedByReview() throws Exception {
    var proposal = open();
    proposal.saveCheckpoint(Optional.empty());
    var named = new Proposal.NamedSource("Lay out the gate", "Paths");
    var draft = proposal.startNamed(Optional.empty(), named);
    write("gate.ae", "proposed\n");
    proposal.publishDraft(draft.id());
    var restarted = open();
    assertThrows(IllegalStateException.class, () -> restarted.abandonDraft(draft.id()));
    assertEquals(Optional.of(named), restarted.namedSource());
    restarted.reject();
    assertFalse(open().manualCheckpoint());
    assertFalse(open().canUndoAccept());
  }

  @Test
  void anUnusedAgentProposalIsDroppedAndThePrecedingAcceptRemainsUndoable() throws Exception {
    var proposal = open();
    var first = proposal.start(Optional.empty());
    write("gate.ae", "accepted design\n");
    proposal.accept(Optional.empty());
    var turn = proposal.startAgentTurn(Optional.of(BEFORE_CELLS));
    assertFalse(proposal.hasChanges());
    var timestamp = Files.getLastModifiedTime(site.resolve("gate.ae"));

    var reopened = open();
    reopened.discardUnchanged();

    assertFalse(reopened.isOpen());
    assertTrue(reopened.canUndoAccept());
    assertFalse(Files.exists(turn.directory()));
    assertEquals(timestamp, Files.getLastModifiedTime(site.resolve("gate.ae")));
    assertEquals("accepted design\n", read("gate.ae"));
    var again = open();
    assertTrue(again.canUndoAccept());
    assertEquals(first.id(), again.undoAccept().id());
    assertEquals("accepted design\n", read("gate.ae"));
  }

  @Test
  void aChangedAgentProposalCannotBeDiscardedWithoutReview() throws Exception {
    var proposal = open();
    var turn = proposal.startAgentTurn(Optional.empty());
    write("data/roads/curve.txt", "agent changed data\n");

    assertTrue(proposal.hasChanges());
    assertThrows(IllegalStateException.class, proposal::discardUnchanged);
    assertTrue(proposal.isOpen());
    assertTrue(Files.exists(turn.directory()));
    assertEquals("agent changed data\n", read("data/roads/curve.txt"));
    assertTrue(open().isOpen());
  }

  @Test
  void anUnusedFirstAgentProposalLeavesNoUndoAndDeletesItsStorage() throws Exception {
    var proposal = open();
    var turn = proposal.startAgentTurn(Optional.empty());

    proposal.discardUnchanged();

    assertFalse(Files.exists(turn.directory()));
    assertFalse(proposal.isOpen());
    assertFalse(proposal.canUndoAccept());
    assertFalse(open().isOpen());
    assertFalse(open().canUndoAccept());
  }

  @Test
  void reopeningAfterDiscardCommittedButBeforeProposalWriteKeepsThePriorUndo() throws Exception {
    var proposal = open();
    var first = proposal.start(Optional.empty());
    write("gate.ae", "accepted design\n");
    proposal.accept(Optional.empty());
    proposal.startAgentTurn(Optional.empty());
    CheckpointStore.open(cache, site).discardTentative();

    var reopened = open();

    assertFalse(reopened.isOpen());
    assertTrue(reopened.canUndoAccept());
    assertEquals(first.id(), reopened.undoAccept().id());
    assertEquals("accepted design\n", read("gate.ae"));
  }

  @Test
  void aRejectedAgentProposalDoesNotResurrectThePriorUndoOnReopen() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    proposal.accept(Optional.empty());
    proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "changed\n");

    proposal.reject();

    assertFalse(open().isOpen());
    assertFalse(open().canUndoAccept());
  }

  @Test
  void acceptingAnAgentProposalKeepsItsCheckpointForUndoAndDropsOlderHistory() throws Exception {
    var proposal = open();
    var oldest = proposal.start(Optional.empty());
    proposal.accept(Optional.empty());
    var turn = proposal.startAgentTurn(Optional.empty());
    write("gate.ae", "accepted agent edit\n");

    proposal.accept(Optional.empty());

    assertFalse(Files.exists(oldest.directory()));
    var reopened = open();
    assertTrue(reopened.canUndoAccept());
    assertEquals(turn.id(), reopened.undoAccept().id());
    assertTrue(reopened.hasChanges());
  }

  @Test
  void aReviewListsTheFilesThatWereChangedAddedAndDeletedAndTheirTexts() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    write("gate.ae", "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [2, 2, 2]\n}\n");
    write("plots/west.ae", "block fence {\n  box = [9, 9, 9]\n}\n");
    Files.delete(site.resolve("plots/east.ae"));
    write("data/roads/curve.txt", "curve v2\n");

    var review = proposal.review(Optional.empty(), "No language service.");

    assertEquals(
        List.of("data/roads/curve.txt", "gate.ae", "plots/east.ae", "plots/west.ae"),
        review.files().stream().map(Review.FileDiff::path).toList());
    var gate = file(review, "gate.ae");
    assertEquals(FileChange.Kind.CHANGED, gate.kind());
    assertTrue(gate.before().contains("[1, 1, 1]"));
    assertTrue(gate.after().contains("[2, 2, 2]"));
    var west = file(review, "plots/west.ae");
    assertEquals(FileChange.Kind.ADDED, west.kind());
    assertEquals(null, west.before());
    assertTrue(west.after().contains("fence"));
    var east = file(review, "plots/east.ae");
    assertEquals(FileChange.Kind.DELETED, east.kind());
    assertTrue(east.before().contains("roads/curve.txt"));
    assertEquals(null, east.after());
    var data = file(review, "data/roads/curve.txt");
    assertTrue(data.data());
    assertEquals("curve v1\n", data.before());
    assertEquals("curve v2\n", data.after());
    assertEquals(Optional.empty(), review.design());
    assertEquals("No language service.", review.designNote());
    assertFalse(review.unchanged());
  }

  @Test
  void aSavedFileThatIsUnchangedIsNotListedAndAFreshProposalReviewsAsUnchanged() throws Exception {
    var proposal = open();
    proposal.start(Optional.of(BEFORE_CELLS));
    write("gate.ae", read("gate.ae"));

    var review = proposal.review(Optional.of(DesignCellsFile.read(site, BEFORE_CELLS)), "unused");

    assertEquals(List.of(), review.files());
    assertTrue(review.design().orElseThrow().isEmpty());
    assertTrue(review.unchanged());
  }

  @Test
  void aReviewComparesTheCheckpointsDesignCellsWithTodays() throws Exception {
    var proposal = open();
    proposal.start(Optional.of(BEFORE_CELLS));
    var today = DesignCellsFile.read(site, AFTER_CELLS);

    var review = proposal.review(Optional.of(today), "From the last compile that finished.");

    var expected = DemoChanges.changes(DEMO_SITE);
    assertEquals(expected, review.design().orElseThrow());
    assertFalse(expected.isEmpty());
    assertEquals("From the last compile that finished.", review.designNote());
    assertEquals(DesignChanges.Outcome.COMPARED, review.design().orElseThrow().outcome());
    assertTrue(review.before().isPresent());
    assertEquals(Optional.of(today), review.after());
  }

  @Test
  void aCheckpointWithNoDesignCellsSaysSoInsteadOfCallingEveryCellAdded() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());

    var review = proposal.review(Optional.of(DesignCellsFile.read(site, AFTER_CELLS)), "unused");

    assertEquals(
        DesignChanges.Outcome.NO_CHECKPOINT_CELLS, review.design().orElseThrow().outcome());
    assertTrue(review.before().isEmpty());
  }

  @Test
  void aFileThatIsNotTextIsListedWithNoTextToCompare() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    Files.write(site.resolve("data/roads/curve.txt"), new byte[] {(byte) 0xff, (byte) 0xfe, 1});

    var review = proposal.review(Optional.empty(), "none");

    var data = file(review, "data/roads/curve.txt");
    assertFalse(data.text());
    assertEquals(null, data.before());
    assertEquals(null, data.after());
  }

  @Test
  void acceptingMovesTheCheckpointForwardClosesTheProposalAndKeepsTheFiles() throws Exception {
    var proposal = open();
    var first = proposal.start(Optional.of(BEFORE_CELLS));
    write("gate.ae", "block deck {\n  box = [4, 4, 4]\n}\n");

    var second = proposal.accept(Optional.of(AFTER_CELLS));

    assertNotEquals(first.id(), second.id());
    assertFalse(proposal.isOpen());
    assertTrue(proposal.canUndoAccept());
    assertEquals(Optional.empty(), proposal.checkpoint());
    assertEquals("block deck {\n  box = [4, 4, 4]\n}\n", read("gate.ae"));
    assertEquals(
        "block deck {\n  box = [4, 4, 4]\n}\n", second.text("gate.ae"), "the new checkpoint");
    assertEquals(
        "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [1, 1, 1]\n}\n",
        first.text("gate.ae"),
        "the old one is kept");
    // The close is remembered, with the accept that can be undone.
    var reopened = open();
    assertFalse(reopened.isOpen());
    assertTrue(reopened.canUndoAccept());
  }

  @Test
  void undoingAnAcceptBringsBackTheOldCheckpointAndTheChangesSinceIt() throws Exception {
    var proposal = open();
    var first = proposal.start(Optional.empty());
    write("gate.ae", "block deck {\n  box = [4, 4, 4]\n}\n");
    proposal.accept(Optional.empty());
    assertFalse(proposal.isOpen());

    var back = proposal.undoAccept();

    assertEquals(first.id(), back.id());
    assertTrue(proposal.isOpen());
    assertFalse(proposal.canUndoAccept());
    assertEquals("block deck {\n  box = [4, 4, 4]\n}\n", read("gate.ae"), "no site file changes");
    var review = proposal.review(Optional.empty(), "x");
    assertEquals(List.of("gate.ae"), review.files().stream().map(Review.FileDiff::path).toList());
    assertThrows(IllegalStateException.class, proposal::undoAccept);
  }

  @Test
  void anAcceptCannotBeUndoneOnceAnotherProposalIsStarted() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    proposal.accept(Optional.empty());
    assertTrue(proposal.canUndoAccept());

    proposal.start(Optional.empty());

    assertFalse(proposal.canUndoAccept());
    assertFalse(open().canUndoAccept());
  }

  @Test
  void rejectingPutsTheCheckpointsFilesBackDeletesWhatWasCreatedAndClosesTheProposal()
      throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());
    var before = read("gate.ae");
    write("gate.ae", "block deck {\n  box = [9, 9, 9]\n}\n");
    write("plots/west.ae", "block fence {\n  box = [9, 9, 9]\n}\n");
    Files.delete(site.resolve("plots/east.ae"));
    write("data/roads/curve.txt", "curve v2\n");

    var pending = proposal.pendingReject();
    var done = proposal.reject(pending).restoration();

    assertEquals(pending.plan(), done, "the confirmation lists what the reject then does");
    assertEquals(List.of("gate.ae", "plots/east.ae", "data/roads/curve.txt"), done.written());
    assertEquals(List.of("plots/west.ae"), done.deleted());
    assertEquals(before, read("gate.ae"));
    assertTrue(read("plots/east.ae").contains("roads/curve.txt"));
    assertEquals("curve v1\n", read("data/roads/curve.txt"));
    assertFalse(Files.exists(site.resolve("plots/west.ae")));
    assertFalse(proposal.isOpen());
    assertFalse(proposal.canUndoAccept());
    assertFalse(open().isOpen(), "the close is remembered");

    var reopened = open();
    long proposed = reopened.savedCheckpoints().getFirst().id();
    reopened.recover(reopened.pendingRecovery(proposed));
    assertFalse(Files.exists(site.resolve("plots/east.ae")));
    assertEquals("curve v2\n", read("data/roads/curve.txt"));
  }

  @Test
  void sendingBackKeepsTheCommentsHandsThemOnAndLeavesTheProposalOpen() throws Exception {
    var proposal = open();
    var checkpoint = proposal.start(Optional.empty());
    var handed = new ArrayList<List<Annotation>>();
    var handedCheckpoints = new ArrayList<Long>();
    proposal.handoff((id, comments) -> {
      handedCheckpoints.add(id);
      handed.add(comments);
    });
    write("gate.ae", "block deck {\n  box = [4, 4, 4]\n}\n");

    var kept =
        proposal.sendBack(
            List.of(
                new Proposal.Comment(
                    Optional.of("deck"),
                    Optional.of("gate.ae"),
                    Optional.of(2),
                    "  Keep it \"low\".\n"),
                Proposal.Comment.general("Check the rail too.")));

    assertEquals(2, kept.size());
    assertEquals(List.of("a1", "a2"), kept.stream().map(Annotation::id).toList());
    assertEquals("Keep it \"low\".", kept.get(0).note());
    assertEquals(Optional.of(checkpoint.id()), kept.get(0).proposal());
    assertEquals(Optional.of("deck"), kept.get(0).element());
    assertEquals(Optional.of("gate.ae"), kept.get(0).file());
    assertEquals(Optional.of(2), kept.get(0).line());
    assertEquals(Optional.empty(), kept.get(1).element());
    assertEquals(List.of(checkpoint.id()), handedCheckpoints);
    assertEquals(List.of(kept), handed);
    assertTrue(proposal.isOpen());
    assertEquals(checkpoint, proposal.checkpoint().orElseThrow());
    assertEquals(kept, Annotations.read(site));
    assertTrue(Files.isRegularFile(site.resolve(".ae/studio/annotations.json")));
    // The next review covers everything since, and carries the comments.
    var review = proposal.review(Optional.empty(), "none");
    assertEquals(List.of("gate.ae"), review.files().stream().map(Review.FileDiff::path).toList());
    assertEquals(kept, review.annotations());
  }

  @Test
  void anEmptyCommentOrNoCommentIsNotSentBack() throws Exception {
    var proposal = open();
    proposal.start(Optional.empty());

    assertThrows(IllegalArgumentException.class, () -> proposal.sendBack(List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> proposal.sendBack(List.of(Proposal.Comment.general("   \n"))));
    assertFalse(Files.exists(site.resolve(".ae/studio/annotations.json")));
  }

  @Test
  void theAnnotationsFileKeepsIdsGrowingAndSurvivesAnyText() throws Exception {
    var tricky = "line one\nline \"two\"\t\\ end \u0001";

    var first =
        Annotations.append(site, 3, Optional.empty(), Optional.empty(), Optional.empty(), tricky);
    var second =
        Annotations.append(site, 3, Optional.of("rail"), Optional.empty(), Optional.empty(), "b");

    assertEquals("a1", first.id());
    assertEquals("a2", second.id());
    assertEquals(List.of(first, second), Annotations.read(site));
    assertEquals(tricky, Annotations.read(site).get(0).note());
    assertTrue(
        Files.readString(Annotations.file(site)).startsWith("{\"version\":1,\"annotations\":["));
  }

  @Test
  void anAnnotationsFileThatIsNotOneIsRefusedAndLeftAlone() throws Exception {
    Files.createDirectories(Annotations.file(site).getParent());
    Files.writeString(Annotations.file(site), "{\"format\":9,\"annotations\":[]}");

    assertThrows(IOException.class, () -> Annotations.read(site));
    assertThrows(
        IOException.class,
        () ->
            Annotations.append(site, 1, Optional.empty(), Optional.empty(), Optional.empty(), "x"));
    assertEquals("{\"format\":9,\"annotations\":[]}", Files.readString(Annotations.file(site)));
  }

  @Test
  void acceptingAndRejectingRemoveReviewCommentsButPreserveGeneralNotes() throws Exception {
    var proposal = open();
    write(
        ".ae/studio/annotations.json",
        """
        {"version":1,"annotations":[
          {"id":"agent-note","note":"keep this","status":"open","agent":{"ticket":42}}
        ]}
        """);
    for (boolean accept : List.of(true, false)) {
      proposal.start(Optional.empty());
      proposal.sendBack(List.of(Proposal.Comment.general("review this")));
      assertEquals(2, Annotations.read(site).size(), "send back keeps review notes");
      if (accept) proposal.accept(Optional.empty());
      else proposal.reject();
      assertEquals(
          List.of("agent-note"), Annotations.read(site).stream().map(Annotation::id).toList());
      assertTrue(Files.readString(Annotations.file(site)).contains("\"agent\":{\"ticket\":42}"));
    }
  }

  @Test
  void openingNeverPrunesDoneNotesOrCommentsFromAnEarlierProposal() throws Exception {
    var proposal = open();
    var checkpoint = proposal.start(Optional.empty());
    proposal.accept(Optional.empty());
    var comment =
        Annotations.append(
            site,
            checkpoint.id(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            "left over");
    var note =
        Annotations.appendAt(site, new Annotation.Position(1, 2, 3), "completed", Optional.empty())
            .note();
    var done = Annotations.setStatus(site, note, Annotation.Status.DONE).note();

    assertFalse(open().isOpen());
    assertEquals(List.of(comment, done), Annotations.read(site));
    var next = open();
    next.start(Optional.empty());
    assertEquals(List.of(done), next.review(Optional.empty(), "next").annotations());
  }
}
