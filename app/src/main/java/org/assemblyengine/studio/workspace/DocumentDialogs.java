package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Messages;

/// File decisions are modal. Callers must recheck the active document after the answer.
final class DocumentDialogs {
  private static final int COMPARE_CONFLICT_ANSWER = 3;

  enum Unsaved {
    SAVE,
    DISCARD,
    CANCEL;

    static Unsaved from(int choice) {
      return switch (choice) {
        case 0 -> SAVE;
        case 1 -> DISCARD;
        default -> CANCEL;
      };
    }
  }

  enum Conflict {
    OVERWRITE,
    RELOAD,
    CANCEL,
    COMPARE;

    static Conflict from(int choice) {
      return switch (choice) {
        case 0 -> OVERWRITE;
        case 1 -> RELOAD;
        case COMPARE_CONFLICT_ANSWER -> COMPARE;
        default -> CANCEL;
      };
    }
  }

  enum VerificationClose {
    RETRY,
    CLOSE_WITHOUT_PROGRESS,
    CANCEL
  }

  private final Component parent;
  private Function<String, VerificationClose> verificationCloseDecision;

  DocumentDialogs(Component parent) {
    this.parent = parent;
  }

  /// Two sites can share a folder name. Keep the entire path visible in the question.
  static String closeQuestion(Path root, List<Path> dirty, boolean kits) {
    var text = new StringBuilder("Save changes in ");
    text.append(root.getFileName()).append(" before closing it?\n").append(root);
    int count = dirty.size();
    if (count > 0) {
      text.append("\n\n")
          .append(count == 1 ? "1 file has" : count + " files have")
          .append(" unsaved changes:");
      appendFiles(text, root, dirty);
    }
    if (kits) text.append("\n\nA kit has unsaved painting.");
    return text.toString();
  }

  /// Dialogs render the safe default last. Callers use the same choice order as the editor.
  int askUnsaved(String title, String message, String saveLabel) {
    var answer = new int[] {-1};
    unsavedChoice(message, saveLabel, choice -> answer[0] = choice).showModal(parent, title);
    return answer[0] == 1 ? 0 : answer[0] == 0 ? 1 : 2;
  }

  VerificationClose askVerificationClose(
      String title, String closeLabel, Path root, OperationFollowThrough.State state) {
    String message = verificationCloseQuestion(root, OperationFollowThrough.pending(state));
    if (verificationCloseDecision != null) return verificationCloseDecision.apply(message);
    var answer = new VerificationClose[] {VerificationClose.CANCEL};
    verificationCloseChoice(message, closeLabel, decision -> answer[0] = decision)
        .showModal(parent, title);
    return answer[0];
  }

  static String verificationCloseQuestion(Path root, boolean pending) {
    String consequence =
        pending
            ? "You may lose the latest version of this check and the inputs needed to retry it."
                + " An earlier operation or an earlier stage of this check may appear when you reopen the site."
            : "An earlier operation or a check that already finished may appear as pending when you reopen the site.";
    return "Studio could not save verification progress.\n" + root + "\n\n" + consequence;
  }

  static DialogScaffold verificationCloseChoice(
      String message, String closeLabel, Consumer<VerificationClose> decide) {
    return Messages.safeChoicePanel(
        message,
        List.of(closeLabel),
        "Retry saving progress",
        choice ->
            decide.accept(
                choice == 0 ? VerificationClose.CLOSE_WITHOUT_PROGRESS : VerificationClose.RETRY));
  }

  void verificationCloseDecisionForTest(Function<String, VerificationClose> decision) {
    verificationCloseDecision = decision;
  }

  /// Asks about a kit's unsaved painting before its extension turns off: 0 saves and 1 doesn't.
  int askUnsavedKit(String message) {
    var answer = new int[] {-1};
    unsavedKitChoice(message, choice -> answer[0] = choice).showModal(parent, "Close kit");
    return answer[0];
  }

  /// The kit closes whatever the answer, so there is nothing to cancel: the question offers only
  /// Save and Don't save, and Escape or the close box leave it open until one is pressed. Save
  /// loses nothing, so it stays the default and Return saves.
  static DialogScaffold unsavedKitChoice(String message, IntConsumer choose) {
    var answered = new boolean[1];
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE) {
          @Override
          protected boolean canDismiss() {
            return answered[0];
          }
        };
    dialog.heading(message);
    dialog.closeButton().setVisible(false);
    var dontSave = Buttons.secondary("Don't save");
    dontSave.setName("messageOption0");
    dontSave.addActionListener(event -> {
      answered[0] = true;
      choose.accept(1);
      dialog.dismiss();
    });
    dialog.secondary(dontSave);
    var save = dialog.safePrimary("Save");
    save.setName("messageOption1");
    save.addActionListener(event -> {
      answered[0] = true;
      choose.accept(0);
      dialog.dismiss();
    });
    return dialog;
  }

  /// Save loses nothing, so it stays the default and Return saves; Discard changes is outlined.
  static DialogScaffold unsavedChoice(String message, String saveLabel, IntConsumer choose) {
    return Messages.safeChoicePanel(message, List.of("Discard changes"), saveLabel, choose);
  }

  /// Two open sites can share a folder name. Identify the site by path and list what remains
  /// unsaved when a batch stops at the first failed write.
  static String saveFailureText(Path root, Path failed, List<Path> unsaved) {
    var text =
        new StringBuilder("Studio couldn’t save ")
            .append(shownPath(root, failed))
            .append(" in ")
            .append(root.getFileName())
            .append(". Your edits are still open.\n")
            .append(root);
    if (!unsaved.isEmpty()) {
      text.append("\n\nStill unsaved here:");
      appendFiles(text, root, unsaved);
    }
    return text.toString();
  }

  private static void appendFiles(StringBuilder text, Path root, List<Path> files) {
    int shown = Math.min(files.size(), 8);
    for (var file : files.subList(0, shown)) text.append("\n").append(shownPath(root, file));
    if (files.size() > shown) text.append("\n").append(files.size() - shown).append(" more");
  }

  private static String shownPath(Path root, Path file) {
    var path = file.isAbsolute() && file.startsWith(root) ? root.relativize(file) : file;
    return SitePath.slashed(path);
  }

  int askConflictDecision(Path path, boolean canCompareText) {
    var answer = new int[] {-1};
    IntConsumer choose = choice -> answer[0] = choice;
    var dialog = canCompareText ? saveConflictChoice(path, choose) : conflictChoices(path, choose);
    dialog.showModal(parent, "Save file");
    return answer[0] < 0 ? 2 : answer[0];
  }

  static DialogScaffold saveConflictChoice(Path path, IntConsumer choose) {
    var dialog = conflictChoices(path, choose);
    var compare = Buttons.secondary("Compare");
    compare
        .getAccessibleContext()
        .setAccessibleName(Actions.get(EditorPanel.COMPARE_WITH_DISK).name());
    compare.putClientProperty("studio.actionId", EditorPanel.COMPARE_WITH_DISK);
    compare.addActionListener(event -> {
      choose.accept(COMPARE_CONFLICT_ANSWER);
      dialog.dismiss();
    });
    return dialog.secondary(compare);
  }

  private static DialogScaffold conflictChoices(Path path, IntConsumer choose) {
    return Messages.choicePanel(
        path + " changed on disk. Your edits are still open.",
        List.of("Overwrite disk file", "Reload from disk"),
        DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
        choose);
  }
}
