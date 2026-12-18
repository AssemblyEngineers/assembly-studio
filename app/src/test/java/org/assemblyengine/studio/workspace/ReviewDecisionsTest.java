package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.checkpoint.RestoreInterrupted;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReviewDecisionsTest {
  private static final String CLOSE = ProposalController.CLOSE_UNCHANGED;
  private static final String KEEP = "proposal.accept";
  private static final String SITE = "site station {\n  language = 1\n}\n";
  private static final String GATE = "block gate {\n  box = [1, 2, 3]\n}\n";
  private static final String RAIL = "block rail {\n  box = [2, 2, 3]\n}\n";
  private static final String AGENT_EDIT = "# Agent edit\n";
  private static final Restoration SCOPE =
      new Restoration(List.of("gate.ae", "site.ae"), List.of());

  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aStoppedRestoreCanFinishWithoutChangingSavedFilesOrLosingTheBackup(boolean kept)
      throws Exception {
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, false);
    var checkpoints = preferences.checkpointsDirectory();
    var backup = stopRestore(checkpoints, site, kept);
    var saved = savedFiles(site);
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var workspace =
              WorkspaceView.of(DemoSite.openLocal(site))
                  .changeTheme(theme -> {})
                  .preferences(preferences)
                  .build();
          proposals(workspace.proposals()).noticeForTest(text -> {});
          return workspace;
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var review = proposals(view.proposals());
      awaitState(() -> review.isOpen() && !review.busy(), "the interrupted agent review");
      SwingUtilities.invokeAndWait(() -> view.run("proposal.review"));
      awaitState(() -> review.pane().showingAgent(), "the agent review footer");
      var finish = onEdt(() -> reviewedFinish(view, kept, backup));
      ReviewScreenshotTest.shootEveryTheme(
          kept ? "review-stopped-restore-kept" : "review-stopped-restore-unchanged",
          review.pane().component(),
          new Dimension(420, 740));
      SwingUtilities.invokeAndWait(() -> finish.doClick(0));
      awaitState(
          () -> !review.isOpen() && !review.busy() && !review.pane().showingAgent(),
          "the review to close");
      assertNull(onEdt(() -> view.unavailableReason("checkpoint.recover")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    assertEquals(saved, savedFiles(site));
    assertRecoveryRemains(checkpoints, site, backup);
    assertEquals(saved, savedFiles(site));
  }

  private static JButton reviewedFinish(WorkspaceView view, boolean kept, long backup) {
    var review = proposals(view.proposals());
    assertEquals(
        backup, review.proposal().interruptedRestore().orElseThrow().backup().orElseThrow());
    assertEquals(kept ? 1 : 0, review.review().files().size());
    assertTrue(review.pane().files().pending().isEmpty());
    var action = kept ? KEEP : CLOSE;
    assertNull(view.unavailableReason(action));
    var finish = assertInstanceOf(JButton.class, named(review.pane().component(), action));
    assertTrue(finish.isVisible() && Buttons.acts(finish));
    var other =
        assertInstanceOf(JButton.class, named(review.pane().component(), kept ? CLOSE : KEEP));
    assertFalse(other.isVisible());
    var help = assertInstanceOf(Prose.class, named(review.pane().component(), "agentDecisionHelp"));
    assertTrue(help.getText().contains("The earlier restore stopped at site.ae."));
    assertTrue(help.getText().contains("leaves your saved files as they are"));
    assertTrue(help.getText().contains("recover checkpoint " + backup));
    return finish;
  }

  private static Map<String, String> savedFiles(Path site) throws IOException {
    return Map.of(
        "gate.ae", Files.readString(site.resolve("gate.ae")),
        "rail.ae", Files.readString(site.resolve("rail.ae")),
        "site.ae", Files.readString(site.resolve("site.ae")));
  }

  private static void assertRecoveryRemains(Path checkpoints, Path site, long backup)
      throws IOException {
    var reopened = Proposal.open(checkpoints, site);
    assertFalse(reopened.isOpen());
    assertTrue(reopened.recovered().isEmpty());
    assertEquals(backup, reopened.interruptedRestore().orElseThrow().backup().orElseThrow());
    assertTrue(reopened.savedCheckpoints().stream().anyMatch(copy -> copy.id() == backup));
    var recovery = reopened.pendingRecovery(backup);
    assertEquals(SITE + AGENT_EDIT, recovery.source().text("site.ae"));
    assertTrue(recovery.plan().written().contains("site.ae"));

    reopened.startAgentTurn(Optional.empty());
    var later = Proposal.open(checkpoints, site);
    assertTrue(later.isOpen());
    assertTrue(later.interruptedRestore().isEmpty());
    var shown = ReviewTestHooks.agentFinish(later.view(), later.review(Optional.empty(), ""));
    assertEquals(List.of("UNCHANGED", ""), shown);
    var store = CheckpointStore.open(checkpoints, site);
    assertEquals(backup, store.interruptedRestore().orElseThrow().backup().orElseThrow());
  }

  private static Proposal startReview(Path checkpoints, Path site, boolean kept)
      throws IOException {
    Files.writeString(site.resolve("site.ae"), SITE);
    Files.writeString(site.resolve("gate.ae"), GATE);
    Files.writeString(site.resolve("rail.ae"), RAIL);
    var proposal = Proposal.open(checkpoints, site);
    proposal.startAgentTurn(Optional.empty());
    Files.writeString(site.resolve("site.ae"), SITE + AGENT_EDIT);
    Files.writeString(site.resolve("gate.ae"), GATE + AGENT_EDIT);
    if (kept) {
      Files.writeString(site.resolve("rail.ae"), RAIL + AGENT_EDIT);
      var reviewed = proposal.review(Optional.empty(), "");
      var selected =
          reviewed.files().stream().filter(file -> file.path().equals("rail.ae")).toList();
      proposal.keepReviewedFiles(reviewed, selected, false);
    }
    return proposal;
  }

  private static long stopRestore(Path checkpoints, Path site, boolean kept) throws IOException {
    startReview(checkpoints, site, kept);
    var siteFile = site.resolve("site.ae");
    var store =
        CheckpointStore.open(
            checkpoints,
            site,
            duringRestore("gate.ae", () -> Files.writeString(siteFile, SITE + "# Later save\n")));
    var backup = store.saveProposed(SCOPE);
    var approved = reviewedRestoreDigests(store);
    var stopped =
        assertThrows(
            RestoreConflict.class, () -> store.restoreReviewed(SCOPE, true, approved, backup));
    assertEquals(List.of("gate.ae"), stopped.completed().written());
    assertEquals("site.ae", stopped.path());
    Files.writeString(siteFile, SITE);
    return backup;
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void finishRefusesAReplayableRestoreEvenAfterTheLastFileWasWritten(boolean kept)
      throws Exception {
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    var checkpoints = temporary.resolve("checkpoints");
    var proposal = startReview(checkpoints, site, kept);
    var failure = new IOException("Stopped after the last write.");
    var store =
        CheckpointStore.open(
            checkpoints,
            site,
            duringRestore(
                "site.ae",
                () -> {
                  throw failure;
                }));
    var backup = store.saveProposed(SCOPE);
    var approved = reviewedRestoreDigests(store);
    var interrupted =
        assertThrows(
            RestoreInterrupted.class, () -> store.restoreReviewed(SCOPE, true, approved, backup));
    assertSame(failure, interrupted.getCause());
    assertEquals(new Restoration(List.of("gate.ae"), List.of()), interrupted.completed());
    var shown = proposal.view();
    var reviewed = proposal.review(Optional.empty(), "");
    var journal = store.directory().resolve("restore.json");
    var recorded = Files.readString(journal);
    var saved = savedFiles(site);
    var refused =
        assertThrows(
            IOException.class,
            () -> {
              if (kept) proposal.finishKeptReview(shown, reviewed, () -> {});
              else proposal.discardUnchanged(shown);
            });
    assertTrue(refused.getMessage().contains("An earlier restore is still pending."));
    assertSame(shown, proposal.view());
    assertEquals(recorded, Files.readString(journal));
    assertEquals(saved, savedFiles(site));
  }

  private static Map<String, String> reviewedRestoreDigests(CheckpointStore store)
      throws IOException {
    var found = store.pendingRestore().found();
    return Map.of("gate.ae", found.get("gate.ae"), "site.ae", found.get("site.ae"));
  }

  @FunctionalInterface
  private interface AfterWrite {
    void run() throws IOException;
  }

  private static FileWrites duringRestore(String after, AfterWrite action) {
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        FileWrites.ATOMIC.put(source, target);
        if (target.getFileName().toString().equals(after)) action.run();
      }

      @Override
      public void delete(Path target) throws IOException {
        FileWrites.ATOMIC.delete(target);
      }
    };
  }
}
