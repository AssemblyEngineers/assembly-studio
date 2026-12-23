package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What happens to a kit while something else is under way: a save before an agent's turn, or a
/// restore.
class KitSaveOverlapTest {
  private static final Path OTHER = Path.of("data/kits/other.aekit");
  private static final String FORMATTED = KitSite.TEXT.replace("# a wall", "# A wall");

  @TempDir Path temporary;

  @Test
  void anAgentsTurnDoesNotStartOverCellsPaintedWhileTheKitWasSaving() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.engine.hold();
      var answer = saveForAgent(site);
      awaitState(() -> site.engine.waiting() > 0, "the kit to be saving");
      edt(() -> {
        editor.moveTo(0, 0);
        editor.paintCell();
        site.engine.release();
        return null;
      });

      assertEquals(
          Optional.of("Some kits changed while Studio was saving."),
          answer.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  void anAgentsTurnDoesNotStartOverADesignTypedInWhileAKitWasSaving() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      site.engine.hold();
      var answer = saveForAgent(site);
      awaitState(() -> site.engine.waiting() > 0, "the kit to be saving");
      edt(() -> {
        site.view.editorPanel().current().editor.area().append("# typed\n");
        site.engine.release();
        return null;
      });

      assertEquals(
          Optional.of("Some design files changed while Studio was saving."),
          answer.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  void aCheckpointIsNotRestoredOverAKitThatIsBeingSaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = changedSinceCheckpoint(site);
      var editor = site.openGrid();
      KitSite.paint(editor);
      var asked = answerYes(review);
      site.engine.hold();
      var saved = edt(() -> site.view.kitPanes().save(editor));

      run(site, "proposal.reject");
      awaitState(() -> !review.busy(), "the restore to be refused");

      assertEquals(List.of(), asked);
      assertEquals(FORMATTED, site.text());
      edt(() -> {
        site.engine.release();
        return null;
      });
      saved.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void aRestoreLeavesPaintingInAKitItDoesNotTouchAndDoesNotNameIt() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.writeString(site.root.resolve(OTHER), KitSite.TEXT);
      var review = changedSinceCheckpoint(site);
      edt(() -> site.view.kitPanes().openKit(OTHER, true)).get(10, TimeUnit.SECONDS);
      var other = site.grid();
      KitSite.paint(other);
      var asked = answerYes(review);

      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the restore");

      assertEquals(List.of(List.of()), asked);
      assertEquals(KitSite.TEXT, site.text());
      edt(() -> {
        assertTrue(other.changed());
        return null;
      });
    }
  }

  /// Saves a checkpoint, changes the wall and opens the comparison.
  private static ReviewTestHooks.Proposals changedSinceCheckpoint(KitSite site) throws Exception {
    var review = proposals(site.view.proposals());
    awaitState(() -> site.view.unavailableReason("checkpoint.save") == null, "checkpoints");
    run(site, "checkpoint.save");
    awaitState(() -> !review.busy(), "the checkpoint");
    Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED);
    run(site, "proposal.review");
    awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "the comparison");
    return review;
  }

  /// Agrees to every restore, and records the unsaved files each question names.
  private static List<List<Path>> answerYes(ReviewTestHooks.Proposals review) throws Exception {
    var asked = new ArrayList<List<Path>>();
    edt(() -> {
      review.confirmationForTest((plan, unsaved) -> {
        asked.add(List.copyOf(unsaved));
        return true;
      });
      return null;
    });
    return asked;
  }

  private static void run(KitSite site, String command) throws Exception {
    edt(() -> {
      site.view.run(command);
      return null;
    });
  }

  /// @return why the turn can't start, or empty once it may
  private static CompletableFuture<Optional<String>> saveForAgent(KitSite site) throws Exception {
    var answer = new CompletableFuture<Optional<String>>();
    edt(() -> {
      site.view
          .documentsForTest()
          .saveForAgent(
              () -> answer.complete(Optional.empty()), why -> answer.complete(Optional.of(why)));
      return null;
    });
    return answer;
  }
}
