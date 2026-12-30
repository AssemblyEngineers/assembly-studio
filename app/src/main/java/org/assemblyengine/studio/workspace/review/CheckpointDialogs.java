package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.stream.Stream;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Recovery;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Saved;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.DialogScaffold.Risk;
import org.assemblyengine.studio.ui.DialogScaffold.Width;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Rejection;
import org.jspecify.annotations.Nullable;

/// Presents the controller's prepared checkpoint choices on the event dispatch thread. A dialog
/// records a choice before it dismisses. The controller applies that choice only after the modal
/// call returns and the approval is rechecked.
final class CheckpointDialogs {
  private final Component parent;

  CheckpointDialogs(Component parent) {
    this.parent = parent;
  }

  Optional<Long> chooseSavedCopy(List<Saved> saved) {
    var chosen = new Long[1];
    savedCopies(saved, id -> chosen[0] = id)
        .showModal(SwingUtilities.getWindowAncestor(parent), "Recover checkpoint");
    return Optional.ofNullable(chosen[0]);
  }

  boolean confirmRecovery(Recovery recovery, long backup) {
    var confirmed = new boolean[1];
    recovery(recovery, backup, () -> confirmed[0] = true)
        .showModal(SwingUtilities.getWindowAncestor(parent), "Recover checkpoint?");
    return confirmed[0];
  }

  /// Tells of a restore after the fact, once the event thread is free. A window with no screen
  /// shows nothing.
  void inform(String text) {
    if (GraphicsEnvironment.isHeadless()) return;
    SwingUtilities.invokeLater(() ->
        Messages.inform(SwingUtilities.getWindowAncestor(parent), "Checkpoint restore", text));
  }

  boolean confirmUndo(Rejection rejection, List<Path> unsaved) {
    var confirmed = new boolean[1];
    undo(rejection, unsaved, () -> confirmed[0] = true)
        .showModal(SwingUtilities.getWindowAncestor(parent), undoTitle(rejection));
    return confirmed[0];
  }

  void resolve(RestoreConflict conflict, Consumer<Boolean> confirm) {
    if (GraphicsEnvironment.isHeadless()) return;
    conflictDialog(conflict.paths(), confirm)
        .showModal(SwingUtilities.getWindowAncestor(parent), "Finish the restore?");
  }

  static DialogScaffold conflictDialog(List<String> paths, Consumer<Boolean> confirm) {
    var dialog =
        new DialogScaffold(Width.WIDE, Risk.LOCAL_DESTRUCTIVE)
            .heading("Files changed during the restore")
            .intro(
                "Studio will put the earlier versions back for all these files. Keep a copy"
                    + " of the changed files in a saved checkpoint, or replace them without a copy.")
            .closeLabel("Cancel")
            .cancelByDefault();
    var files = new JList<>(paths.toArray(String[]::new));
    files.setName("restoreConflictFiles");
    files.getAccessibleContext().setAccessibleName("Files changed during the restore");
    dialog.fill(new JScrollPane(files), 6);
    var keep = dialog.primary("Keep a copy and restore");
    var replace = Buttons.secondary("Put back without a copy");
    replace.setName("restoreWithoutCopy");
    dialog.secondary(replace);
    keep.addActionListener(e -> {
      dialog.dismiss();
      confirm.accept(true);
    });
    replace.addActionListener(e -> {
      dialog.dismiss();
      confirm.accept(false);
    });
    return dialog;
  }

  static DialogScaffold savedCopies(List<Saved> saved, LongConsumer choose) {
    var copies = List.copyOf(saved);
    var rows = new DefaultListModel<String>();
    for (var copy : copies)
      rows.addElement(
          "Checkpoint "
              + copy.id()
              + " · "
              + Dates.dayAndTime(copy.created())
              + " · "
              + copy.files()
              + (copy.files() == 1 ? " file" : " files"));
    var list = new JList<>(rows);
    list.setName("recoverCheckpointList");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setSelectedIndex(0);
    list.getAccessibleContext().setAccessibleName("Saved checkpoints");
    var dialog =
        new DialogScaffold(Width.COMPACT, Risk.ORDINARY)
            .heading("Recover a checkpoint")
            .intro(
                "Each saved checkpoint is a backup of files on disk."
                    + " Choose one to see what recovering it changes.")
            .closeLabel("Cancel")
            .body(new JScrollPane(list));
    dialog
        .primary("Review recovery…")
        .addActionListener(e -> {
          int at = list.getSelectedIndex();
          if (at >= 0) choose.accept(copies.get(at).id());
          dialog.dismiss();
        });
    return dialog;
  }

  static DialogScaffold recovery(Recovery recovery, long backup, Runnable confirm) {
    var dialog =
        destructive(
            "Recover checkpoint " + recovery.id() + "?",
            backupIntro(recovery.id(), backup) + " Nothing changes in the world.");
    var details = planDetails(recovery.plan(), "Files to put back", "recoverDetails");
    if (recovery.leftAlone().isEmpty()) dialog.body(details);
    else {
      var left = Prose.small(leftAsTheyAre(recovery.leftAlone()), "text-secondary");
      left.setName("recoverConsequences");
      dialog.body(Ui.column(StudioTheme.px("space-12"), details, left));
    }
    dialog
        .primary("Recover checkpoint " + recovery.id())
        .addActionListener(e -> {
          confirm.run();
          dialog.dismiss();
        });
    return dialog;
  }

  /// Only a nonempty plan reaches confirmation. Undo in a held review closes it without a restore.
  static DialogScaffold undo(Rejection rejection, List<Path> unsaved, Runnable confirm) {
    var view = rejection.view();
    var plan = rejection.plan();
    var file = view.agentReview() && rejection.wholeCheckpoint() ? null : singleFile(plan);
    var dialog =
        destructive(
            undoHeading(rejection, file),
            backupIntro(view.checkpoint().orElseThrow().id(), view.nextNumber()));
    var consequences = Prose.small(undoConsequences(rejection, unsaved), "text-secondary");
    consequences.setName("rejectConsequences");
    dialog.body(
        Ui.column(
            StudioTheme.px("space-12"),
            planDetails(plan, "Files to restore", "rejectDetails"),
            consequences));
    var label = undoAction(rejection, file);
    var action = dialog.primary(label);
    if (file != null && action.getPreferredSize().width > dialog.contentWidth()) {
      // The path is still selectable in the body and part of the button's accessible name.
      // A button wider than the compact dialog would clip itself and its focus ring.
      dialog.heading(undoHeading(rejection, null));
      action.setText(view.agentReview() ? "Undo changes" : "Reject file");
      action.getAccessibleContext().setAccessibleName(label);
    }
    action.addActionListener(e -> {
      confirm.run();
      dialog.dismiss();
    });
    return dialog;
  }

  private static DialogScaffold destructive(String heading, String intro) {
    return new DialogScaffold(Width.COMPACT, Risk.LOCAL_DESTRUCTIVE)
        .heading(heading)
        .intro(intro)
        .closeLabel("Cancel");
  }

  private static String backupIntro(long source, long backup) {
    return "Studio saves the current files on disk as checkpoint "
        + backup
        + " before restoring from checkpoint "
        + source
        + ". You can recover the saved copy.";
  }

  private static @Nullable String singleFile(Restoration plan) {
    if (plan.written().size() + plan.deleted().size() != 1
        || !plan.createFolders().isEmpty()
        || !plan.removeFolders().isEmpty()) return null;
    return (plan.written().isEmpty() ? plan.deleted() : plan.written()).getFirst();
  }

  private static String undoTitle(Rejection rejection) {
    if (rejection.view().agentReview()) return "Undo changes";
    if (rejection.checkpointComparison()) return "Restore checkpoint?";
    return singleFile(rejection.plan()) == null ? "Reject changes?" : "Reject file?";
  }

  private static String undoHeading(Rejection rejection, @Nullable String file) {
    if (rejection.view().agentReview()) {
      if (rejection.wholeCheckpoint()) return "Restore the whole checkpoint?";
      return file == null
          ? "Undo the agent’s changes?"
          : "Undo the agent’s changes to " + file + "?";
    }
    var plan = rejection.plan();
    boolean writes = !plan.written().isEmpty() || !plan.createFolders().isEmpty();
    boolean removes = !plan.deleted().isEmpty() || !plan.removeFolders().isEmpty();
    if (writes && removes) return "Restore and remove local " + localTargets(plan) + "?";
    return (writes ? "Restore the local " : "Remove the local ") + localTargets(plan) + "?";
  }

  private static String localTargets(Restoration plan) {
    int files = plan.written().size() + plan.deleted().size();
    int folders = plan.createFolders().size() + plan.removeFolders().size();
    if (files == 0) return folders == 1 ? "folder" : "folders";
    if (folders == 0) return files == 1 ? "file" : "files";
    return "files and folders";
  }

  private static String undoAction(Rejection rejection, @Nullable String file) {
    if (rejection.view().agentReview())
      return file == null ? "Undo changes" : "Undo changes to " + file;
    if (rejection.checkpointComparison()) return "Restore checkpoint";
    return file == null ? "Reject all" : "Reject " + file;
  }

  private static Prose planDetails(Restoration plan, String writeHeading, String name) {
    var sections = new ArrayList<String>();
    addPaths(sections, writeHeading, plan.written());
    addPaths(sections, "Files to remove", plan.deleted());
    addPaths(sections, "Folders to restore", plan.createFolders());
    addPaths(sections, "Folders to remove", plan.removeFolders());
    var prose = Prose.mono(String.join("\n\n", sections), "text-primary");
    prose.setName(name);
    return prose;
  }

  private static void addPaths(List<String> sections, String heading, List<String> paths) {
    if (!paths.isEmpty())
      sections.add(heading + " (" + paths.size() + "):\n  " + String.join("\n  ", paths));
  }

  private static String undoConsequences(Rejection rejection, List<Path> unsaved) {
    var notes = new ArrayList<String>();
    if (!unsaved.isEmpty())
      notes.add(
          "Unsaved edits will be lost in:\n"
              + String.join("\n", unsaved.stream().map(Path::toString).toList()));
    if (!rejection.remaining().isEmpty())
      notes.add("Still to decide in Review:\n" + String.join("\n", rejection.remaining()));
    if (rejection.includesPriorDecisions()) {
      var kept = affectedKeptFiles(rejection);
      if (!kept.isEmpty())
        notes.add(
            "This also affects files whose changes you previously kept:\n"
                + String.join("\n", kept));
    }
    if (!rejection.leftAlone().isEmpty()) notes.add(leftAsTheyAre(rejection.leftAlone()));
    notes.add("Nothing changes in the world.");
    return String.join("\n\n", notes);
  }

  private static String leftAsTheyAre(List<LeftAlone> files) {
    return "Studio leaves these files as they are:\n" + LeftAlone.list(files, 10, "\n");
  }

  private static List<String> affectedKeptFiles(Rejection rejection) {
    // A retained decision can be absent from Review, and the restore plan can also leave its
    // current file alone. Only names present in the approved plan belong in this warning.
    return Stream.concat(rejection.plan().written().stream(), rejection.plan().deleted().stream())
        .filter(path -> rejection.view().decidedFiles().get(path) == FileDecision.KEPT)
        .toList();
  }
}
