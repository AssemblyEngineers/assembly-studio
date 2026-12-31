package org.assemblyengine.studio.workspace.review;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Recovery;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Saved;
import org.assemblyengine.studio.checkpoint.FileChange.Kind;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Proposal.NamedSource;
import org.assemblyengine.studio.proposal.ProposalView;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Command;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Decision;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Target;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CheckpointDialogsTest {
  private static final Instant CREATED = Instant.parse("2026-05-18T16:30:00Z");
  private static final String LONG_FILE =
      "design/long-crossing-names/east-approach/retaining-wall/"
          + "TheNorthEntranceWithAnUnusuallyLongNameThatStillFitsInAFileSystem.ae";
  private static final Checkpoint CHECKPOINT =
      new Checkpoint(
          9,
          CREATED,
          List.of("site.ae"),
          List.of(),
          List.of(),
          List.of(),
          List.of(),
          Optional.empty(),
          Map.of(),
          false,
          Path.of("checkpoint"),
          true);

  @BeforeEach
  void installTheme() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return null;
    });
  }

  @Test
  void restoreChoiceListsEveryPathAndRequiresAnExplicitDecision() throws Exception {
    var files = List.of("bindings/front.json", "front/data/solved/arch.shape");
    var choices = new ArrayList<Boolean>();
    Supplier<DialogScaffold> prompt = () -> CheckpointDialogs.conflictDialog(files, choices::add);
    onEdt(() -> {
      var dialog = prompt.get();
      var rows = (JList<?>) ExtensionUiFixture.named(dialog, "restoreConflictFiles");
      assertEquals(2, rows.getModel().getSize());
      assertEquals(files.getFirst(), rows.getModel().getElementAt(0));
      assertEquals(files.getLast(), rows.getModel().getElementAt(1));
      assertSafeDismissal(prompt);
      assertTrue(choices.isEmpty());
      dialog.primaryButton().doClick(0);
      var replace = (JButton) ExtensionUiFixture.named(prompt.get(), "restoreWithoutCopy");
      replace.doClick(0);
      assertEquals(List.of(true, false), choices);
      return null;
    });
  }

  @Test
  void savedCopyChoiceKeepsItsRowOrderAndReturnsTheSelectedCheckpoint() throws Exception {
    var saved = List.of(new Saved(9, CREATED, 2), new Saved(4, CREATED, 1));
    var chosen = new ArrayList<Long>();
    var dialog = onEdt(() -> CheckpointDialogs.savedCopies(saved, chosen::add));
    onEdt(() -> {
      var rows = (JList<?>) ExtensionUiFixture.named(dialog, "recoverCheckpointList");
      assertEquals("Saved checkpoints", rows.getAccessibleContext().getAccessibleName());
      assertTrue(rows.isFocusable());
      assertEquals(0, rows.getSelectedIndex());
      assertTrue(rows.getModel().getElementAt(0).toString().endsWith(" · 2 files"));
      assertTrue(rows.getModel().getElementAt(1).toString().endsWith(" · 1 file"));
      assertSame(dialog.primaryButton(), dialog.defaultButton());
      assertEquals("Cancel", dialog.closeButton().getText());
      return null;
    });
    shoot("checkpoint-choose", dialog);
    onEdt(() -> {
      var rows = (JList<?>) ExtensionUiFixture.named(dialog, "recoverCheckpointList");
      rows.setSelectedIndex(1);
      dialog.primaryButton().doClick(0);
      assertTrue(dialog.dismissed());
      assertEquals(List.of(4L), chosen);
      return null;
    });
  }

  @Test
  void fileUndoNamesTheTargetAndOnlyTheRemainingUndecidedFiles() throws Exception {
    var state = view(true, Optional.empty(), Map.of("retained.ae", FileDecision.KEPT));
    var decision =
        undoDecision(
            state,
            List.of(changed("gate.ae"), changed("plots/east.ae"), changed("retained.ae")),
            Command.UNDO_FILE,
            "gate.ae");
    var rejection = decision.rejection(Review.restorationFor(decision.files()));
    var confirmed = new AtomicInteger();
    onEdt(() -> {
      var dialog = CheckpointDialogs.undo(rejection, List.of(), confirmed::incrementAndGet);
      assertEquals("Undo the agent’s changes to gate.ae?", dialog.headingText());
      assertEquals("Undo changes to gate.ae", dialog.primaryButton().getText());
      assertEquals("Files to restore (1):\n  gate.ae", text(dialog, "rejectDetails"));
      assertEquals(
          "Still to decide in Review:\nplots/east.ae\n\nNothing changes in the world.",
          text(dialog, "rejectConsequences"));
      dialog.primaryButton().doClick(0);
      assertTrue(dialog.dismissed());
      assertEquals(1, confirmed.get());
      return null;
    });
  }

  @Test
  void wholeCheckpointUndoNamesAffectedPriorDecisionsEvenWhenTheyAreOffScreen() throws Exception {
    var state =
        view(
            true,
            Optional.empty(),
            Map.of(
                "retained.ae", FileDecision.KEPT,
                "untouched.ae", FileDecision.KEPT,
                "already-undone.ae", FileDecision.UNDONE));
    var decision =
        undoDecision(state, List.of(changed(".ae/store/manifest")), Command.UNDO_CHANGES, null);
    assertEquals(Target.CHECKPOINT, decision.target());
    var plan = new Restoration(List.of("retained.ae", ".ae/store/manifest"), List.of("new.ae"));
    var dialog =
        onEdt(() ->
            CheckpointDialogs.undo(decision.rejection(plan), List.of(Path.of("new.ae")), () -> {}));
    onEdt(() -> {
      assertEquals("Restore the whole checkpoint?", dialog.headingText());
      assertEquals(
          "Studio saves the current files on disk as checkpoint 12 before restoring from"
              + " checkpoint 9. You can recover the saved copy.",
          dialog.introText().getText());
      assertEquals(
          "Files to restore (2):\n  retained.ae\n  .ae/store/manifest\n\n"
              + "Files to remove (1):\n  new.ae",
          text(dialog, "rejectDetails"));
      assertEquals(
          "Unsaved edits will be lost in:\nnew.ae\n\n"
              + "This also affects files whose changes you previously kept:\n"
              + "retained.ae\n\nNothing changes in the world.",
          text(dialog, "rejectConsequences"));
      return null;
    });
    shoot("checkpoint-undo-prior", dialog);
  }

  @Test
  void anUndoQuestionNamesTheFilesItLeavesAndWhy() throws Exception {
    var state = view(true, Optional.empty(), Map.of());
    var decision =
        undoDecision(state, List.of(changed("gate.ae")), Command.UNDO_CHANGES, null)
            .rejection(Review.restorationFor(List.of(changed("gate.ae"))))
            .leaving(List.of(new LeftAlone("data/kits/link.aekit", "it is a link")));
    onEdt(() -> {
      var dialog = CheckpointDialogs.undo(decision, List.of(), () -> {});
      assertEquals(
          "Studio leaves these files as they are:\ndata/kits/link.aekit (it is a link)\n\n"
              + "Nothing changes in the world.",
          text(dialog, "rejectConsequences"));
      return null;
    });
  }

  @Test
  void namedProposalListsTheFilesItWillRemove() throws Exception {
    var state = view(false, Optional.of(new NamedSource("Replace crossing", "Track")), Map.of());
    var decision = undoDecision(state, List.of(), Command.UNDO_CHANGES, null);
    var plan = new Restoration(List.of(), List.of("spare.ae", "plots/south.ae"));
    var dialog = onEdt(() -> CheckpointDialogs.undo(decision.rejection(plan), List.of(), () -> {}));
    onEdt(() -> {
      assertEquals("Remove the local files?", dialog.headingText());
      assertEquals("Reject all", dialog.primaryButton().getText());
      assertEquals(
          "Files to remove (2):\n  spare.ae\n  plots/south.ae", text(dialog, "rejectDetails"));
      return null;
    });
    shoot("checkpoint-remove-files", dialog);
  }

  @Test
  void longTargetWrapsInTheBodyAndKeepsTheConfirmationInBounds() throws Exception {
    var state = view(true, Optional.empty(), Map.of());
    var added = new FileDiff(LONG_FILE, Kind.ADDED, false, true, null, "new");
    var decision = undoDecision(state, List.of(added), Command.UNDO_FILE, LONG_FILE);
    var rejection = decision.rejection(Review.restorationFor(decision.files()));
    var dialog = onEdt(() -> CheckpointDialogs.undo(rejection, List.of(), () -> {}));
    shoot("checkpoint-long-target", dialog);
    onEdt(() -> {
      var action = dialog.primaryButton();
      assertEquals("Undo changes", action.getText());
      assertEquals(
          "Undo changes to " + LONG_FILE, action.getAccessibleContext().getAccessibleName());
      assertTrue(action.getX() >= 0);
      assertTrue(action.getX() + action.getWidth() <= action.getParent().getWidth());
      var details = (Prose) ExtensionUiFixture.named(dialog, "rejectDetails");
      assertEquals("Files to remove (1):\n  " + LONG_FILE, details.getText());
      var first = details.modelToView2D(details.getText().indexOf(LONG_FILE));
      var last = details.modelToView2D(details.getText().length() - 1);
      assertTrue(last.getY() > first.getY(), "the long path wraps");
      assertTrue(last.getMaxX() <= details.getWidth(), "the end of the path is visible");
      return null;
    });
  }

  @Test
  void recoveryNamesBothCheckpointsAndListsFolderChangesSeparately() throws Exception {
    var plan =
        new Restoration(
            List.of("gate.ae"), List.of("new.ae"), List.of("data/old"), List.of("data/new"));
    var recovery = new Recovery(CHECKPOINT, plan, Map.of(), List.of());
    var dialog = onEdt(() -> CheckpointDialogs.recovery(recovery, 12, () -> {}));
    onEdt(() -> {
      assertEquals("Recover checkpoint 9?", dialog.headingText());
      assertEquals("Recover checkpoint 9", dialog.primaryButton().getText());
      assertTrue(
          dialog
              .introText()
              .getText()
              .contains("checkpoint 12 before restoring from checkpoint 9"));
      assertEquals(
          "Files to put back (1):\n  gate.ae\n\nFiles to remove (1):\n  new.ae\n\n"
              + "Folders to restore (1):\n  data/old\n\nFolders to remove (1):\n  data/new",
          text(dialog, "recoverDetails"));
      return null;
    });
    shoot("checkpoint-recovery", dialog);
  }

  @Test
  void cancelEscapeAndReturnNeverConfirmAnUndoOrRecovery() throws Exception {
    var plan = new Restoration(List.of("gate.ae"), List.of());
    var recovery = new Recovery(CHECKPOINT, plan, Map.of(), List.of());
    var state = view(false, Optional.empty(), Map.of());
    var rejection = undoDecision(state, List.of(), Command.UNDO_CHANGES, null).rejection(plan);
    onEdt(() -> {
      var confirmed = new AtomicInteger();
      assertSafeDismissal(
          () -> CheckpointDialogs.undo(rejection, List.of(), confirmed::incrementAndGet));
      assertSafeDismissal(
          () -> CheckpointDialogs.recovery(recovery, 12, confirmed::incrementAndGet));
      assertEquals(0, confirmed.get());
      return null;
    });
  }

  @Test
  void aFolderOnlyCheckpointRestoreMakesNoFileCountClaim() throws Exception {
    var state = view(false, Optional.empty(), Map.of());
    var plan = new Restoration(List.of(), List.of(), List.of("data/saved"), List.of());
    var rejection = undoDecision(state, List.of(), Command.UNDO_CHANGES, null).rejection(plan);
    onEdt(() -> {
      var dialog = CheckpointDialogs.undo(rejection, List.of(), () -> {});
      assertEquals("Restore the local folder?", dialog.headingText());
      assertEquals("Restore checkpoint", dialog.primaryButton().getText());
      assertEquals("Folders to restore (1):\n  data/saved", text(dialog, "rejectDetails"));
      return null;
    });
  }

  private static void assertSafeDismissal(Supplier<DialogScaffold> prompt) {
    var cancel = prompt.get();
    assertEquals("Cancel", cancel.closeButton().getText());
    assertSame(cancel.closeButton(), cancel.defaultButton());
    assertEquals(Buttons.Role.SECONDARY, Buttons.role(cancel.primaryButton()));
    assertFalse(cancel.primaryButton().isDefaultCapable());
    cancel.closeButton().doClick(0);
    assertTrue(cancel.dismissed());

    var escape = prompt.get();
    var bound =
        escape.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke("ESCAPE"));
    assertEquals(DialogScaffold.DISMISS, bound);
    escape.getActionMap().get(bound).actionPerformed(new ActionEvent(escape, 0, "escape"));
    assertTrue(escape.dismissed());

    var enter = prompt.get();
    assertTrue(
        enter.answerReturn(
            new KeyEvent(
                enter.primaryButton(), KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n')));
    assertTrue(enter.dismissed());
  }

  private static ProposalView view(
      boolean agent, Optional<NamedSource> namedSource, Map<String, FileDecision> decided) {
    return new ProposalView(
        Optional.of(CHECKPOINT),
        agent,
        null,
        false,
        false,
        namedSource,
        Optional.empty(),
        Optional.empty(),
        decided,
        12,
        Optional.empty());
  }

  private static FileDiff changed(String path) {
    return new FileDiff(path, Kind.CHANGED, false, true, "before", "after");
  }

  private static Decision undoDecision(
      ProposalView state, List<FileDiff> files, Command command, String selected) {
    var review =
        new Review(
            CHECKPOINT.id(),
            CREATED,
            files,
            Optional.empty(),
            "",
            Optional.empty(),
            Optional.empty(),
            List.of());
    var decisions = new ReviewDecisions(state, review);
    return assertInstanceOf(Decision.class, decisions.admit(command, selected, List.of()));
  }

  private static String text(DialogScaffold dialog, String name) {
    return ((Prose) ExtensionUiFixture.named(dialog, name)).getText();
  }

  private static void shoot(String name, DialogScaffold dialog) throws Exception {
    ReviewScreenshotTest.shootEveryTheme(name, dialog, onEdt(dialog::getPreferredSize));
  }

  @Test
  void worldStoreChangesRequireAWholeCheckpointDecision() {
    var state = view(true, Optional.empty(), Map.of());
    for (var path :
        List.of(".ae-world/studio/bay/notes/manifest", "bay/data/stores/example/settings")) {
      var files =
          List.of(
              changed("bay/gate.ae"),
              new FileDiff(
                  path, Kind.CHANGED, true, true, "before", "after", "digest", false, true));
      var decision = undoDecision(state, files, Command.UNDO_CHANGES, null);
      assertEquals(ReviewDecisions.Target.CHECKPOINT, decision.target());
      assertTrue(decision.rejection(Review.restorationFor(files)).wholeCheckpoint());
    }
    var design = undoDecision(state, List.of(changed("bay/gate.ae")), Command.UNDO_CHANGES, null);
    assertEquals(ReviewDecisions.Target.FILES, design.target());
  }

  @Test
  void nestedLegacyDesignDoesNotRequireAWholeCheckpointDecision() {
    var state = view(true, Optional.empty(), Map.of());
    var files = List.of(changed("plots/data/stores/part.ae"));
    var decision = undoDecision(state, files, Command.UNDO_CHANGES, null);
    assertEquals(ReviewDecisions.Target.FILES, decision.target());
  }
}
