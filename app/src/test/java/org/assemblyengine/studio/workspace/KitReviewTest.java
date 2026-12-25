package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Review and the saves before an agent's turn take in kit files, whether or not a design names
/// them. The site's one design file names none.
class KitReviewTest {
  private static final Path OTHER = Path.of("data/kits/other.aekit");
  private static final Path NEW = Path.of("data/kits/new.aekit");
  private static final String FORMATTED = KitSite.TEXT.replace("# a wall", "# A wall");
  private static final String PAINTED = KitSite.TEXT.replace("|s.|", "|sw|");
  private static final String ELSEWHERE = KitSite.TEXT.replace("|s.|", "|ww|");
  private static final String REFUSED =
      "Save the painting in data/kits/wall.aekit before restoring.";

  @TempDir Path temporary;

  @Test
  void aTurnThatRewritesCreatesAndDeletesKitsIsReviewedAndUndone() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      Files.writeString(site.root.resolve(OTHER), KitSite.TEXT);
      var review =
          turn(
              site,
              () -> {
                Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED);
                Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
                Files.delete(site.root.resolve(OTHER));
              });

      var files = edt(() -> review.review().files());
      assertEquals(
          List.of(NEW.toString(), OTHER.toString(), KitSite.KIT.toString()),
          files.stream().map(file -> file.path()).toList());
      assertEquals(KitSite.TEXT, files.getLast().before());
      assertEquals(FORMATTED, files.getLast().after());

      answer(review, true);
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be undone");

      assertEquals(KitSite.TEXT, site.text());
      assertEquals(KitSite.TEXT, Files.readString(site.root.resolve(OTHER)));
      assertFalse(Files.exists(site.root.resolve(NEW)));
    }
  }

  @Test
  void aKitStudioCanNotRestoreIsNamedInReviewAndInTheStatusAndTheRestAreUndone() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      var link = site.root.resolve("data/kits/link.aekit");
      Files.createSymbolicLink(link, target);
      var review = turn(site, () -> Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED));
      var left = "data/kits/link.aekit (it is a link)";

      var note = edt(() -> ((Prose) ExtensionUiFixture.named(site.view, "agentApplied")).getText());
      assertTrue(
          note.contains("Studio can’t restore these files and leaves them as they are:\n" + left),
          note);

      answer(review, true);
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be undone");

      assertTrue(
          site.status().contains("Some files were not restored: " + left + "."), site.status());
      assertEquals(KitSite.TEXT, site.text());
      assertTrue(Files.isSymbolicLink(link));
    }
  }

  @Test
  void reviewStaysOpenUntilAKitTheCheckpointHoldsIsBack() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      var kit = site.root.resolve(KitSite.KIT);
      var review =
          turn(
              site,
              () -> {
                Files.delete(kit);
                Files.createSymbolicLink(kit, target);
                Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
              });
      var left = "data/kits/wall.aekit (it is a link)";
      answer(review, true);

      run(site, "proposal.reject");
      awaitState(
          () -> !review.busy() && shownStatus(site).contains("Review stays open"), "the undo");

      assertTrue(
          site.status()
              .contains(
                  "Some files were not restored: "
                      + left
                      + ". Review stays open so you can try again once the way is clear."),
          site.status());
      assertTrue(edt(review::isOpen));
      assertFalse(Files.exists(site.root.resolve(NEW)));
      // The builder is not sent back to where Review was opened from, since it is not over.
      assertEquals("review", edt(() -> site.view.dockHost().selectedTaskPane()));
      awaitState(
          () ->
              ((Prose) ExtensionUiFixture.named(site.view, "agentDecisionHelp"))
                  .getText()
                  .contains("The checkpoint has files that Studio couldn’t put back."),
          "the advice to clear the way");
      assertTrue(edt(() -> offered(review, "proposal.reject")), "Undo changes");
      assertTrue(edt(() -> offered(review, "proposal.accept")), "Keep changes");

      // With no file left to decide, a second Undo is still about the whole checkpoint.
      awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "Undo changes");
      edt(() -> {
        ((JLabel) ExtensionUiFixture.named(site.view, "statusMessage")).setText("");
        return null;
      });
      run(site, "proposal.reject");
      awaitState(
          () -> !review.busy() && shownStatus(site).contains("Review stays open"), "the undo");
      assertTrue(edt(review::isOpen));
      // Nothing was written, so only the decision itself can show the review again.
      awaitState(() -> offered(review, "proposal.reject"), "Undo changes to stay offered");

      Files.delete(kit);
      awaitState(
          () -> site.view.unavailableReason("proposal.reject") == null, "a second Undo changes");
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the kit to be put back");

      assertEquals(KitSite.TEXT, site.text());
      assertTrue(Files.isRegularFile(kit, LinkOption.NOFOLLOW_LINKS));
    }
  }

  @Test
  void undoInAHeldReviewPutsAKitBackBeforeItCloses() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var review = keptOverALink(site, kit);
      undoTheKeep(site, review);

      run(site, "proposal.reject");
      awaitState(
          () -> !review.busy() && shownStatus(site).contains("Review stays open"), "the undo");

      assertEquals(
          "Some files were not restored: data/kits/wall.aekit (it is a link). Review stays open"
              + " so you can try again once the way is clear.",
          site.status());
      assertTrue(edt(review::isOpen));
      Files.delete(kit);
      awaitState(
          () -> site.view.unavailableReason("proposal.reject") == null, "a second Undo changes");
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the held review to close");

      assertEquals(
          "Review closed. Your current files are kept. Studio put back data/kits/wall.aekit.",
          site.status());
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void keepInAHeldReviewSaysWhichKitItLeft() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var review = keptOverALink(site, kit);
      Files.delete(kit);
      undoTheKeep(site, review);
      assertEquals(KitSite.TEXT, site.text());

      // Keep waits for the comparison that Undo changes does without, so it can be offered later.
      awaitState(() -> site.view.unavailableReason("proposal.accept") == null, "Keep");
      run(site, "proposal.accept");
      awaitState(() -> !review.isOpen() && !review.busy(), "the changes to be kept again");

      awaitState(
          () ->
              shownStatus(site)
                  .equals(
                      "Changes kept. Some files were left as they are: data/kits/wall.aekit (this"
                          + " checkpoint does not cover it)."),
          "the kit that was left to be named");
      // The status bar cuts a long list short, so Details has all of it.
      assertEquals("Details", edt(() -> status(site).actionLabel("status.details")));
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void aHeldReviewSaysWhatHoldsItUntilCopiesCloseIt() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      var review =
          turn(
              site,
              () -> {
                Files.delete(kit);
                Files.createSymbolicLink(kit, target);
              });
      answer(review, true);
      var saveCopies = "review.save-copies";

      run(site, "proposal.reject");
      awaitState(
          () -> !review.busy() && shownStatus(site).contains("Review stays open"), "the undo");
      // The next message takes the status bar, and the review still says it.
      edt(() -> {
        ((JLabel) ExtensionUiFixture.named(site.view, "statusMessage")).setText("");
        return null;
      });

      awaitState(() -> held(site, "agentHeldKits").contains("wall.aekit"), "the held kit");
      var held = edt(() -> held(site, "agentHeldKits"));
      assertTrue(held.contains("Held open. Studio can’t put back 1 kit."), held);
      assertTrue(
          held.contains(
              "data/kits/wall.aekit\nIt is a link. Remove the link, then choose Undo changes."),
          held);
      assertTrue(held.contains("in saved-kits/ in the site folder"), held);
      assertTrue(held.contains("To bring it back, choose Undo Keep agent changes."), held);
      var note = edt(() -> ((Prose) ExtensionUiFixture.named(site.view, "agentApplied")).getText());
      assertFalse(note.contains("can’t restore"), note);
      assertTrue(edt(() -> offered(review, saveCopies)), "Save copies and close");
      awaitState(() -> site.view.unavailableReason(saveCopies) == null, "Save copies and close");

      run(site, saveCopies);
      awaitState(() -> !review.isOpen() && !review.busy(), "the review to close");

      assertEquals(
          "Review closed. A copy of data/kits/wall.aekit is in saved-kits/checkpoint-1. Your files"
              + " are kept. Undo Keep agent changes brings the review back.",
          site.status());
      assertEquals(
          KitSite.TEXT,
          Files.readString(site.root.resolve("saved-kits/checkpoint-1/data/kits/wall.aekit")));
      assertTrue(Files.isSymbolicLink(kit));

      awaitState(
          () -> site.view.unavailableReason("proposal.undo-accept") == null, "the undo of Keep");
      run(site, "proposal.undo-accept");
      awaitState(
          () -> review.isOpen() && !review.busy() && !held(site, "agentHeldKits").isEmpty(),
          "the review to come back");
      // What comes back has been kept and undone, so the next close drops what that Keep held.
      var again = edt(() -> held(site, "agentHeldKits"));
      assertTrue(again.contains("The changes you kept earlier to 1 file are then lost"), again);
    }
  }

  @Test
  void aManualCheckpointReviewHeldForAKitSaysSoInItsFilesTab() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = proposals(site.view.proposals());
      awaitState(() -> site.view.unavailableReason("checkpoint.save") == null, "checkpoints");
      run(site, "checkpoint.save");
      awaitState(() -> !review.busy(), "the checkpoint");
      var kit = site.root.resolve(KitSite.KIT);
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      Files.delete(kit);
      Files.createSymbolicLink(kit, target);
      run(site, "proposal.review");
      awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "the comparison");
      answer(review, true);

      awaitState(() -> held(site, "reviewHeldKits").contains("wall.aekit"), "the held kit");
      var held = edt(() -> held(site, "reviewHeldKits"));
      assertTrue(
          held.contains("It is a link. Remove the link, then choose Restore checkpoint."), held);
      edt(() -> {
        ((JTabbedPane) ExtensionUiFixture.named(site.view, "reviewTabs")).setSelectedIndex(1);
        return null;
      });
      var shown = edt(() -> words(review.pane().component()));
      assertTrue(shown.contains("The kits named above are not back yet."), shown);
      assertFalse(shown.contains("No files changed since the checkpoint."), shown);

      awaitState(
          () -> site.view.unavailableReason("review.save-copies") == null, "Save copies and close");
      asksForSavedFiles(site);
      run(site, "review.save-copies");
      awaitState(() -> !review.isOpen() && !review.busy(), "the review to close");
      assertTrue(site.status().startsWith("Review closed. A copy of "), site.status());
      assertTrue(
          site.status().endsWith("Undo Keep changes brings the review back."), site.status());

      awaitState(
          () -> site.view.unavailableReason("proposal.undo-accept") == null, "the undo of Keep");
      run(site, "proposal.undo-accept");
      awaitState(
          () -> review.isOpen() && !review.busy() && !held(site, "reviewHeldKits").isEmpty(),
          "the review to come back");
      var again = edt(() -> held(site, "reviewHeldKits"));
      assertTrue(
          again.contains(
              "The changes you kept earlier to 1 file are then lost, apart from the kits copied to"
                  + " saved-kits/. Undo Keep changes brings back only the checkpoint’s files, not"
                  + " those changes."),
          again);
    }
  }

  @Test
  void savingCopiesIsOfferedOnlyWhileAKitHoldsTheReview() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = turn(site, () -> Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED));

      assertEquals(
          "No kit is holding this review open.",
          edt(() -> site.view.unavailableReason("review.save-copies")));
      assertFalse(edt(() -> offered(review, "review.save-copies")));
    }
  }

  @Test
  void aRefusedUndoOfOneFileSaysWhyInTheStatus() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var capital = kit.resolveSibling("Wall.aekit");
      assumeTrue(Files.exists(kit.resolveSibling("WALL.aekit")), "needs a disk that ignores case");
      var review =
          turn(
              site,
              () -> {
                var aside = kit.resolveSibling("aside");
                Files.move(kit, aside);
                Files.move(aside, capital);
                Files.writeString(capital, FORMATTED);
              });
      answer(review, true);
      // The deleted side, which undoing alone would write over the renamed file.
      edt(() -> {
        var list = (JList<?>) ExtensionUiFixture.named(site.view, "proposalFiles");
        for (int i = 0; i < list.getModel().getSize(); i++)
          if (((Review.FileDiff) list.getModel().getElementAt(i))
              .path()
              .equals("data/kits/wall.aekit")) list.setSelectedIndex(i);
        return null;
      });

      run(site, "proposal.reject-file");
      awaitState(
          () -> !review.busy() && shownStatus(site).contains("Undo both together."), "the refusal");

      assertTrue(site.status().startsWith("Studio couldn’t restore these files."), site.status());
      assertEquals(Map.of(), edt(() -> review.proposal().decidedFiles()));
    }
  }

  @Test
  void anUndoOverARenamedDataFolderSaysWhyInTheStatus() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review =
          turn(
              site,
              () -> {
                Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED);
                var aside = Files.move(site.root.resolve("data"), site.root.resolve("aside"));
                Files.move(aside, site.root.resolve("Data"));
              });
      answer(review, true);

      run(site, "proposal.reject");
      awaitState(() -> !review.busy() && shownStatus(site).contains("spelled"), "the refusal");

      assertTrue(
          site.status().contains("Data must be spelled data. Rename it, then try again."),
          site.status());
    }
  }

  @Test
  void aReviewThatClosesOnAnotherSpellingNamesTheFileAndTheSpelling() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      assumeTrue(Files.exists(kit.resolveSibling("WALL.aekit")), "needs a disk that ignores case");
      var review = keptOverALink(site, kit);
      undoTheKeep(site, review);
      Files.delete(kit);
      Files.writeString(kit.resolveSibling("Wall.aekit"), KitSite.TEXT);

      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the held review to close");

      assertEquals(
          "Review closed. Your current files are kept. On the disk, data/kits/wall.aekit is spelled"
              + " data/kits/Wall.aekit. A design finds a kit only under its exact name.",
          site.status());
    }
  }

  /// The disk says only which path it refused, for each command that reads the site.
  @Test
  void aFolderThatCannotBeReadIsNamedByEveryCommandThatStopsOnIt() throws Exception {
    var inTheWay = temporary.resolve("site").resolve(KitSite.KIT);
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      inTheWay = kit;
      var review =
          turn(
              site,
              () -> {
                Files.delete(kit);
                Files.createDirectory(kit);
                Files.writeString(kit.resolve("notes.txt"), "notes\n");
              });
      answer(review, true);
      awaitState(() -> held(site, "agentHeldKits").contains("wall.aekit"), "the held kit");
      awaitState(
          () -> site.view.unavailableReason("review.save-copies") == null, "Save copies and close");
      Files.setPosixFilePermissions(kit, PosixFilePermissions.fromString("---------"));
      assumeTrue(!Files.isReadable(kit), "permissions are not enforced");
      var said = "Studio can’t read data/kits/wall.aekit. Make it readable, then try again.";

      for (var command :
          List.of("review.save-copies", "proposal.reject", "proposal.accept", "proposal.refresh")) {
        awaitState(() -> site.view.unavailableReason(command) == null, command);
        edt(() -> {
          ((JLabel) ExtensionUiFixture.named(site.view, "statusMessage")).setText("");
          return null;
        });
        run(site, command);
        awaitState(() -> !review.busy() && shownStatus(site).contains(said), command);
        assertTrue(edt(review::isOpen), command);
      }
    } finally {
      if (Files.isDirectory(inTheWay))
        Files.setPosixFilePermissions(inTheWay, PosixFilePermissions.fromString("rwx------"));
    }
  }

  @Test
  void aReviewKeptAndUndoneSaysThatCopiesLetTheKeptChangesGo() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var design = site.root.resolve("site.ae");
      var old = Files.readString(design);
      var tower = site.root.resolve("tower.ae");
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      var review =
          turn(
              site,
              () -> {
                Files.delete(kit);
                Files.createSymbolicLink(kit, target);
                Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
                Files.writeString(design, "# wider\n" + old);
                Files.writeString(tower, "# a tower\n");
              });
      run(site, "proposal.accept");
      awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be kept");
      undoTheKeep(site, review);
      awaitState(() -> !held(site, "agentHeldKits").isEmpty(), "the held kit");

      var held = edt(() -> held(site, "agentHeldKits"));
      assertTrue(
          held.contains(
              "closes this review. The changes you kept earlier to 4 files are then lost, apart"
                  + " from the kits copied to saved-kits/. Undo Keep agent changes brings back only"
                  + " the checkpoint’s files, not those changes."),
          held);
      assertFalse(held.contains("To bring it back"), held);
      awaitState(
          () -> site.view.unavailableReason("review.save-copies") == null, "Save copies and close");
      run(site, "review.save-copies");
      awaitState(() -> !review.isOpen() && !review.busy(), "the review to close");

      assertEquals(
          "Review closed. Earlier changes to 4 files are lost, except the kits in"
              + " saved-kits/checkpoint-1. Undo Keep agent changes restores only the checkpoint.",
          site.status());

      awaitState(
          () -> site.view.unavailableReason("proposal.undo-accept") == null, "the undo of Keep");
      run(site, "proposal.undo-accept");
      awaitState(() -> review.isOpen() && !review.busy(), "the review to come back");
      awaitState(() -> site.view.unavailableReason("proposal.accept") == null, "Keep changes");
      assertEquals(
          List.of(KitSite.KIT.toString()),
          edt(() -> review.review().files().stream().map(file -> file.path()).toList()));
      run(site, "proposal.accept");
      awaitState(() -> !review.isOpen() && !review.busy(), "the changes to be kept again");

      // As the words said: the agent's designs are not brought back.
      assertEquals(old, Files.readString(design));
      assertFalse(Files.exists(tower));
      assertFalse(Files.exists(site.root.resolve(NEW)));
    }
  }

  @Test
  void savingCopiesAsksForSavedFilesAsKeepingTheCheckpointDoes() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var design = site.root.resolve("site.ae");
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      var review =
          turn(
              site,
              () -> {
                Files.delete(kit);
                Files.createSymbolicLink(kit, target);
                Files.writeString(design, "# wider\n" + Files.readString(design));
              });
      answer(review, true);
      edt(() -> {
        review.pane().selectFile("site.ae");
        return null;
      });
      awaitState(
          () -> site.view.unavailableReason("proposal.reject-file") == null, "Undo this file");
      run(site, "proposal.reject-file");
      awaitState(() -> !review.busy(), "the design to be undone");
      awaitState(
          () -> site.view.unavailableReason("review.save-copies") == null, "Save copies and close");

      asksForSavedFiles(site);
    }
  }

  /// Types in the design without saving it, checks what Keep changes and Save copies and close then
  /// say, and saves it again.
  private static void asksForSavedFiles(KitSite site) throws Exception {
    var panel = site.view.editorPanel();
    var design = Path.of("site.ae");
    edt(() -> {
      panel.open(design);
      return null;
    });
    awaitState(() -> design.equals(panel.currentFile()) && !panel.opening(), "the design");
    edt(() -> {
      panel.current().editor.area().append("# a draft\n");
      return null;
    });
    var first = "Save the open files first. A checkpoint copies the files on disk.";
    awaitState(
        () -> first.equals(site.view.unavailableReason("review.save-copies")),
        "Save copies and close to ask for saved files");
    assertEquals(first, edt(() -> site.view.unavailableReason("proposal.accept")));
    // Taking the typing back leaves nothing for a later Undo Keep to ask about.
    edt(() -> {
      panel.current().editor.area().undoLastAction();
      return null;
    });
    awaitState(
        () -> site.view.unavailableReason("review.save-copies") == null, "Save copies and close");
  }

  /// The kit's stored copy is lost after it was kept, by way of copies or as an ordinary Keep, and
  /// that is undone. Review has to show the rest, name the kit, and end by any of its commands.
  @ParameterizedTest
  @CsvSource({
    "gone, review.save-copies, link, proposal.accept",
    "gone, review.save-copies, link, proposal.reject",
    "gone, review.save-copies, link, review.save-copies",
    "gone, proposal.accept, link, proposal.accept",
    "gone, proposal.accept, deleted, proposal.accept",
    "gone, proposal.accept, deleted, proposal.reject",
    "gone, proposal.accept, deleted, review.save-copies",
    "damaged, proposal.accept, deleted, proposal.accept",
    "damaged, proposal.accept, deleted, proposal.reject"
  })
  void aReviewWithoutAKitsStoredCopyShowsTheRestAndCanBeEnded(
      String how, String keptBy, String what, String command) throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var kit = site.root.resolve(KitSite.KIT);
      var design = site.root.resolve("site.ae");
      var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
      var review =
          turn(
              site,
              () -> {
                Files.delete(kit);
                if (what.equals("link")) Files.createSymbolicLink(kit, target);
                Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
                Files.writeString(design, "# wider\n" + Files.readString(design));
              });
      answer(review, true);
      if (keptBy.equals("review.save-copies"))
        awaitState(() -> site.view.unavailableReason(keptBy) == null, "Save copies and close");
      run(site, keptBy);
      awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be kept");
      Path stored;
      try (var all = Files.walk(temporary)) {
        stored =
            all.filter(path -> path.endsWith(Path.of("1", "files").resolve(KitSite.KIT)))
                .findFirst()
                .orElseThrow();
      }
      if (how.equals("gone")) Files.delete(stored);
      else Files.writeString(stored, "not the wall\n");

      awaitState(
          () -> site.view.unavailableReason("proposal.undo-accept") == null, "the undo of Keep");
      run(site, "proposal.undo-accept");
      awaitState(
          () -> review.isOpen() && !review.busy() && held(site, "agentHeldKits").contains("wall"),
          "the review to come back");
      // The pane names the kit before it has read the stored copy.
      awaitState(
          () ->
              held(site, "agentHeldKits")
                  .contains(
                      "data/kits/wall.aekit\nStudio can’t read its own stored copy. Undo changes"
                          + " can’t put it back."),
          "why the kit is held");
      awaitState(() -> site.view.unavailableReason(command) == null, command);
      var files = edt(() -> review.review().files().stream().map(file -> file.path()).toList());
      assertTrue(files.contains(KitSite.KIT.toString()), files.toString());
      // A close by copies took the other changes as they were, so undoing it shows the kit alone.
      if (keptBy.equals("proposal.accept")) assertEquals(3, files.size(), files.toString());

      run(site, command);
      awaitState(() -> !review.isOpen() && !review.busy(), command + " to end the review");

      if (command.equals("proposal.reject"))
        assertEquals(
            "Review closed. Your current files are kept. Studio couldn’t read its own stored copy"
                + " of data/kits/wall.aekit, so that kit was not put back.",
            site.status());
      assertEquals(what.equals("link"), Files.isSymbolicLink(kit));
      assertEquals(what.equals("link"), Files.exists(kit));
    }
  }

  /// The words of the held kits the review named `name` shows, or empty while it shows none.
  private static String held(KitSite site, String name) {
    var panel = ExtensionUiFixture.named(site.view, name);
    return panel.isVisible() ? words(panel) : "";
  }

  /// The labels and texts under `component` that are not hidden, a line each.
  private static String words(Component component) {
    if (!component.isVisible()) return "";
    var text = new StringBuilder();
    if (component instanceof JLabel label) {
      var name = label.getAccessibleContext().getAccessibleName();
      if (name != null && !name.isEmpty()) text.append(name).append('\n');
    } else if (component instanceof JTextComponent prose) text.append(prose.getText()).append('\n');
    if (component instanceof Container container)
      for (var child : container.getComponents()) text.append(words(child));
    return text.toString();
  }

  /// An agent turn that puts a link where the kit was, kept.
  private ReviewTestHooks.Proposals keptOverALink(KitSite site, Path kit) throws Exception {
    var target = Files.writeString(temporary.resolve("elsewhere.aekit"), KitSite.TEXT);
    var review =
        turn(
            site,
            () -> {
              Files.delete(kit);
              Files.createSymbolicLink(kit, target);
              Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
            });
    run(site, "proposal.accept");
    awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be kept");
    return review;
  }

  private static void undoTheKeep(KitSite site, ReviewTestHooks.Proposals review) throws Exception {
    awaitState(
        () -> site.view.unavailableReason("proposal.undo-accept") == null, "the undo of Keep");
    run(site, "proposal.undo-accept");
    awaitState(
        () -> review.isOpen() && !review.busy() && !Files.exists(site.root.resolve(NEW)),
        "the Keep to be undone");
    awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "Undo changes");
  }

  @Test
  void aKitTabThatUndoParkedIsADocumentAgainWhenRedoBringsItBack() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var design = site.root.resolve("site.ae");
      var review =
          turn(
              site,
              () -> {
                Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
                Files.writeString(design, "# wider\n" + Files.readString(design));
              });
      run(site, "proposal.accept");
      awaitState(() -> !review.isOpen() && !review.busy(), "the kept changes");
      var panel = site.view.editorPanel();
      edt(() -> {
        panel.open(NEW);
        return null;
      });
      awaitState(() -> NEW.equals(panel.currentFile()), "the new kit's text");
      edt(() -> {
        panel.current().editor.area().append("# a draft\n");
        return null;
      });
      var opened = "openDocument " + NEW;
      var closed = "closeDocument " + NEW;

      // Undoing takes back the typing too, so it asks first.
      var sheet = new CompletableFuture<DialogScaffold>();
      edt(() -> {
        panel.onHistoryConfirmation(sheet::complete);
        return null;
      });
      var undone = edt(site.view::undoDesignEdit);
      var confirm = sheet.get(10, TimeUnit.SECONDS).primaryButton();
      edt(() -> {
        confirm.doClick(0);
        return null;
      });
      assertEquals(Optional.empty(), undone.get(10, TimeUnit.SECONDS), "undo");
      awaitState(() -> !panel.isBusy(), "the undo to end");
      assertEquals(List.of(opened, closed), documentsOf(site, NEW));

      assertEquals(
          Optional.empty(), edt(site.view::redoDesignEdit).get(10, TimeUnit.SECONDS), "redo");
      awaitState(() -> !panel.isBusy() && panel.selectPath(NEW), "the tab to come back");

      assertEquals(List.of(opened, closed, opened), documentsOf(site, NEW));
    }
  }

  @Test
  void aStrokeOnAKitTabThatRedoBroughtBackReachesItsFile() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var design = site.root.resolve("site.ae");
      var review =
          turn(
              site,
              () -> {
                Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
                Files.writeString(design, "# wider\n" + Files.readString(design));
              });
      run(site, "proposal.accept");
      awaitState(() -> !review.isOpen() && !review.busy(), "the kept changes");
      var panel = site.view.editorPanel();
      KitSite.paint(open(site, NEW, 1));
      awaitState(() -> textOf(panel, NEW).equals(PAINTED), "the first painted cell");

      // Undoing takes the painted cell back too, so it asks first.
      var sheet = new CompletableFuture<DialogScaffold>();
      edt(() -> {
        panel.onHistoryConfirmation(sheet::complete);
        return null;
      });
      var undone = edt(site.view::undoDesignEdit);
      var confirm = sheet.get(10, TimeUnit.SECONDS).primaryButton();
      edt(() -> {
        confirm.doClick(0);
        return null;
      });
      assertEquals(Optional.empty(), undone.get(10, TimeUnit.SECONDS), "undo");
      awaitState(() -> !panel.isBusy() && site.view.kitPanes().editors().isEmpty(), "the undo");
      assertEquals(
          Optional.empty(), edt(site.view::redoDesignEdit).get(10, TimeUnit.SECONDS), "redo");
      awaitState(() -> !panel.isBusy() && panel.tabOfFile(NEW) != null, "the tab to come back");

      var grid = open(site, NEW, 1);
      edt(() -> {
        grid.chooseFill("wood");
        grid.moveTo(0, 0);
        grid.paintCell();
        return null;
      });
      var both = KitSite.TEXT.replace("|s.|", "|ww|");
      awaitState(() -> textOf(panel, NEW).equals(both), "the second painted cell");
      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(grid)).get(10, TimeUnit.SECONDS));
      assertEquals(both, Files.readString(site.root.resolve(NEW)));
    }
  }

  private static String textOf(EditorPanel panel, Path file) {
    var tab = panel.tabOfFile(file);
    return tab == null ? "" : tab.editor.area().getText();
  }

  private static List<String> documentsOf(KitSite site, Path file) {
    return site.engine.documents().stream().filter(event -> event.endsWith(" " + file)).toList();
  }

  @Test
  void switchingBetweenAKitsGridAndTextLeavesAReviewAsItWas() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = turn(site, () -> Files.writeString(site.root.resolve(KitSite.KIT), ELSEWHERE));
      var editor = site.openGrid();
      var files = edt(() -> review.review().files());

      for (int round = 0; round < 2; round++) {
        edt(() -> {
          site.view.kitPanes().focusOwnerForTest(() -> editor);
          site.view.run("kit.switch-view");
          return null;
        });
        awaitState(
            () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
        edt(() -> {
          site.view.kitPanes().focusOwnerForTest(() -> null);
          site.view.run("kit.switch-view");
          return null;
        });
        awaitState(
            () -> !site.view.editorPanel().isBusy() && editor.text().equals(ELSEWHERE),
            "the kit's grid");
      }

      assertEquals(ELSEWHERE, site.text());
      assertEquals(ELSEWHERE, site.tabText());
      edt(() -> {
        assertFalse(site.view.editorPanel().dirty(), "nothing was edited");
        assertEquals(files, review.review().files());
        assertEquals(null, site.view.unavailableReason("proposal.accept"));
        assertEquals(null, site.view.unavailableReason("proposal.reject"));
        return null;
      });

      answer(review, true);
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be undone");

      assertEquals(KitSite.TEXT, site.text());
      awaitState(
          () -> editor.text().equals(KitSite.TEXT) && site.tab() != null, "the grid to follow");
      assertEquals(KitSite.TEXT, site.tabText());
    }
  }

  @Test
  void anAgentsKitCanNotBeUndoneWhileItIsPainted() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = turn(site, () -> Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED));
      var editor = site.openGrid();
      KitSite.paint(editor);
      var asked = answer(review, true);

      for (var command : List.of("proposal.reject", "proposal.reject-file")) {
        edt(() -> {
          review.pane().selectFile(KitSite.KIT.toString());
          return null;
        });
        run(site, command);
        awaitState(() -> !review.busy(), command + " to end");
        assertEquals(
            "Resolve the file with both your edits and the agent’s changes first.",
            site.status(),
            command);
      }

      assertEquals(List.of(), asked);
      assertEquals(FORMATTED, site.text());
      edt(() -> {
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void restoringACheckpointAsksAboutPaintedKitsAndDropsThePaintingOnlyWhenAgreed()
      throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = proposals(site.view.proposals());
      awaitState(() -> site.view.unavailableReason("checkpoint.save") == null, "checkpoints");
      run(site, "checkpoint.save");
      awaitState(() -> !review.busy(), "the checkpoint");
      Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED);
      Files.writeString(site.root.resolve(NEW), KitSite.TEXT);
      run(site, "proposal.review");
      awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "the comparison");
      var wall = site.openGrid();
      var added = open(site, NEW, 2);
      KitSite.paint(wall);
      KitSite.paint(added);

      var declined = answer(review, false);
      run(site, "proposal.reject");
      awaitState(() -> !review.busy(), "the declined restore");

      assertEquals(List.of(List.of(KitSite.KIT, NEW)), declined);
      assertEquals(FORMATTED, site.text());
      edt(() -> {
        assertTrue(wall.changed());
        assertTrue(added.changed());
        return null;
      });

      answer(review, true);
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the restore");

      assertEquals(KitSite.TEXT, site.text());
      assertFalse(Files.exists(site.root.resolve(NEW)));
      awaitState(
          () ->
              site.view.kitPanes().editors().equals(List.of(wall))
                  && !wall.changed()
                  && KitSite.TEXT.equals(wall.text()),
          "the grid to follow the restored file, and the deleted kit's to close");
      assertEquals(List.of(), edt(() -> site.view.editorPanel().dirtyFiles()));
    }
  }

  @Test
  void paintingAddedWhileARestoreAsksIsKept() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = proposals(site.view.proposals());
      awaitState(() -> site.view.unavailableReason("checkpoint.save") == null, "checkpoints");
      run(site, "checkpoint.save");
      awaitState(() -> !review.busy(), "the checkpoint");
      Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED);
      run(site, "proposal.review");
      awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "the comparison");
      var editor = site.openGrid();
      KitSite.paint(editor);
      edt(() -> {
        review.confirmationForTest((plan, unsaved) -> {
          editor.moveTo(0, 0);
          editor.paintCell();
          return true;
        });
        return null;
      });

      run(site, "proposal.reject");
      awaitState(() -> !review.busy(), "the restore to be refused");

      assertEquals(
          "The open files changed or are busy. Review them before restoring.", site.status());
      assertEquals(FORMATTED, site.text());
      edt(() -> {
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aSavedCopyIsNotRecoveredOverAPaintedKit() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = turn(site, () -> Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED));
      answer(review, true);
      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the turn to be undone");
      var editor = site.openGrid();
      KitSite.paint(editor);
      var confirmed = new AtomicInteger();
      edt(() -> {
        review.recoveryForTest(
            saved -> Optional.of(saved.getFirst().id()),
            (recovery, id) -> confirmed.incrementAndGet() > 0);
        return null;
      });

      run(site, ReviewTestHooks.RECOVER);
      awaitState(
          () -> !review.busy() && shownStatus(site).startsWith("Save or undo your edits to "),
          "the recovery to be refused");

      assertTrue(
          site.status()
              .startsWith(
                  "Save or undo your edits to data/kits/wall.aekit before recovering checkpoint "),
          site.status());
      assertEquals(KitSite.TEXT, site.text());
      assertEquals(0, confirmed.get());
    }
  }

  @Test
  void anAgentsTurnSavesThePaintedKitsAfterTheDesignFiles() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var design = site.root.resolve("site.ae");
      var text = "# edited\n" + Files.readString(design);
      edt(() -> {
        site.view.editorPanel().current().editor.area().setText(text);
        return null;
      });

      assertEquals(Optional.empty(), saveForAgent(site));

      assertEquals(text, Files.readString(design));
      assertEquals(PAINTED, site.text());
    }
  }

  @Test
  void anAgentsTurnDoesNotStartOverAKitThatChangedOutsideStudio() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var asked = new AtomicInteger();
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        site.standIns.saveConflict.set(path -> {
          asked.incrementAndGet();
          return KitEditor.OVERWRITE;
        });
        return null;
      });
      Files.writeString(site.root.resolve(KitSite.KIT), ELSEWHERE);

      assertEquals(
          Optional.of("data/kits/wall.aekit changed outside Studio. Your edits are still open."),
          saveForAgent(site));

      assertEquals(0, asked.get());
      assertEquals(ELSEWHERE, site.text());
      edt(() -> {
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void anAgentsTurnDoesNotStartWhenAKitCanNotBeSaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var folder = site.root.resolve(KitSite.KIT).getParent();
      var permissions = Files.getPosixFilePermissions(folder);
      Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
      try {
        assertEquals(
            Optional.of("Studio couldn’t save data/kits/wall.aekit. Your edits are still open."),
            saveForAgent(site));
      } finally {
        Files.setPosixFilePermissions(folder, permissions);
      }

      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void aCanceledQuestionAboutADesignFileNamesEveryFileStillUnsaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var design = site.root.resolve("site.ae");
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        site.standIns.saveConflict.set(path -> KitEditor.KEEP);
        site.view.editorPanel().current().editor.area().setText("# edited\n");
        return null;
      });
      Files.writeString(design, "# written by another program\n");

      run(site, "file.save-all");

      awaitState(
          () -> "Studio didn’t save site.ae, data/kits/wall.aekit.".equals(shownStatus(site)),
          "every unsaved file to be named");
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void aKitWhoseFolderIsGoneIsAskedAboutAndWrittenWhenAgreed() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      var asked = new AtomicInteger();
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        site.standIns.saveConflict.set(path -> {
          asked.incrementAndGet();
          return KitEditor.KEEP;
        });
        site.standIns.reloadFailure.set(outcome -> {});
        return null;
      });
      var file = site.root.resolve(KitSite.KIT);
      Files.delete(file);
      Files.delete(file.getParent());

      var kept = edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS);

      assertEquals(1, asked.get());
      assertTrue(kept.isPresent());
      assertFalse(Files.exists(file.getParent()), "keeping the painting makes no folder");

      edt(() -> {
        site.standIns.saveConflict.set(path -> KitEditor.RELOAD);
        return null;
      });
      assertEquals(
          Optional.of("Studio didn’t save data/kits/wall.aekit."),
          edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));
      edt(() -> {
        assertEquals(List.of(editor), site.view.kitPanes().editors());
        assertTrue(editor.changed());
        return null;
      });

      edt(() -> {
        site.standIns.saveConflict.set(path -> KitEditor.OVERWRITE);
        return null;
      });
      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));
      assertEquals(PAINTED, site.text());
    }
  }

  @Test
  void reloadingAKitThatCanNotBeReadKeepsItsPainting() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      KitSite.paint(editor);
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        site.standIns.saveConflict.set(path -> KitEditor.RELOAD);
        site.standIns.reloadFailure.set(outcome -> {});
        return null;
      });
      Files.write(site.root.resolve(KitSite.KIT), new byte[] {(byte) 0xff});

      assertEquals(
          Optional.of("Studio didn’t save data/kits/wall.aekit."),
          edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));

      edt(() -> {
        assertEquals(List.of(editor), site.view.kitPanes().editors());
        assertTrue(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aPaintingCanBeSavedWhenTheRestoredKitIsNotThereToRead() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var review = proposals(site.view.proposals());
      awaitState(() -> site.view.unavailableReason("checkpoint.save") == null, "checkpoints");
      run(site, "checkpoint.save");
      awaitState(() -> !review.busy(), "the checkpoint");
      Files.writeString(site.root.resolve(KitSite.KIT), FORMATTED);
      run(site, "proposal.review");
      awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "the comparison");
      var editor = site.openGrid();
      edt(() -> {
        review.confirmationForTest((plan, unsaved) -> true);
        return null;
      });
      // Painting that the restore is told it may drop.
      KitSite.paint(editor);
      site.painted();

      run(site, "proposal.reject");
      awaitState(() -> !review.isOpen() && !review.busy(), "the restore");
      awaitState(() -> KitSite.TEXT.equals(editor.text()), "the grid of the restored file");
      edt(() -> {
        site.view.stopWatchingSiteForTest();
        return null;
      });
      Files.delete(site.root.resolve(KitSite.KIT));
      KitSite.paint(editor);

      edt(() -> {
        site.standIns.saveConflict.set(path -> KitEditor.OVERWRITE);
        return null;
      });
      assertEquals(
          Optional.empty(), edt(() -> site.view.kitPanes().save(editor)).get(10, TimeUnit.SECONDS));
      assertEquals(PAINTED, site.text());
    }
  }

  @FunctionalInterface
  private interface Edits {
    void make() throws Exception;
  }

  /// An agent turn that changes files, with Review open on it.
  private static ReviewTestHooks.Proposals turn(KitSite site, Edits edits) throws Exception {
    var review = proposals(site.view.proposals());
    awaitState(() -> review.agentTurnUnavailableReason() == null, "agent checkpoint controls");
    var turn = edt(review.controller()::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    edits.make();
    edt(() -> review.controller().finishAgentTurn(turn, () -> true)).get(10, TimeUnit.SECONDS);
    awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "Undo changes");
    return review;
  }

  /// Answers the question a restore asks, and records the unsaved files each question names.
  private static List<List<Path>> answer(ReviewTestHooks.Proposals review, boolean yes)
      throws Exception {
    var asked = new ArrayList<List<Path>>();
    edt(() -> {
      review.confirmationForTest((plan, unsaved) -> {
        asked.add(List.copyOf(unsaved));
        return yes;
      });
      return null;
    });
    return asked;
  }

  /// Whether Review shows a button for `command`.
  private static boolean offered(ReviewTestHooks.Proposals review, String command) {
    return offered(review.pane().component(), command);
  }

  private static boolean offered(Component component, String command) {
    if (!component.isVisible()) return false;
    if (component instanceof AbstractButton button
        && command.equals(button.getClientProperty("studio.actionId"))) return true;
    return component instanceof Container container
        && Arrays.stream(container.getComponents()).anyMatch(child -> offered(child, command));
  }

  private static StatusBar status(KitSite site) {
    return (StatusBar)
        SwingUtilities.getAncestorOfClass(
            StatusBar.class, ExtensionUiFixture.named(site.view, "statusMessage"));
  }

  /// The status bar's words, for a condition that is checked on the event thread.
  private static String shownStatus(KitSite site) {
    return ((JLabel) ExtensionUiFixture.named(site.view, "statusMessage")).getText();
  }

  private static KitEditor open(KitSite site, Path kit, int count) throws Exception {
    edt(() -> site.view.kitPanes().openKit(kit, true)).get(10, TimeUnit.SECONDS);
    awaitState(() -> site.view.kitPanes().editors().size() == count, "the grid of " + kit);
    return edt(() -> site.view.kitPanes().editors().getLast());
  }

  private static void run(KitSite site, String command) throws Exception {
    edt(() -> {
      site.view.run(command);
      return null;
    });
  }

  /// @return why the turn can't start, or empty once it may
  private static Optional<String> saveForAgent(KitSite site) throws Exception {
    var answer = new CompletableFuture<Optional<String>>();
    edt(() -> {
      site.view
          .documentsForTest()
          .saveForAgent(
              () -> answer.complete(Optional.empty()), why -> answer.complete(Optional.of(why)));
      return null;
    });
    return answer.get(10, TimeUnit.SECONDS);
  }
}
