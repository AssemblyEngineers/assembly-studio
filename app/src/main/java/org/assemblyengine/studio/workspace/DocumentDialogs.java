package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.extensions.LoadChoice;
import org.assemblyengine.studio.extensions.LoadPrompt;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.jspecify.annotations.Nullable;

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
  private final BiConsumer<String, DialogScaffold> fileDialogDisplay;
  private final @Nullable Function<String, VerificationClose> verificationClose;
  private final @Nullable IntSupplier closeSite;
  private final LoadPrompt loadModule;
  private final Consumer<DialogScaffold> moduleQuestion;

  private final boolean world;

  /// @param prompts a test's answers, where it gives them in place of a dialog
  DocumentDialogs(Component parent, WorkspacePrompts prompts) {
    this(parent, prompts, false);
  }

  DocumentDialogs(Component parent, WorkspacePrompts prompts, boolean world) {
    this.world = world;
    this.parent = parent;
    fileDialogDisplay =
        Objects.requireNonNullElse(
            prompts.fileDialog(), (title, dialog) -> dialog.showModal(parent, title));
    verificationClose = prompts.verificationClose();
    closeSite = prompts.closeSite();
    loadModule =
        prompts.loadModule() != null
            ? LoadPrompt.onReturn(prompts.loadModule())
            : (name, fingerprint, reply) ->
                ExtensionWorkspace.ask(parent, name, fingerprint, reply);
    // A card of its own, so the rest of Studio stays usable while the module waits.
    moduleQuestion =
        Objects.requireNonNullElse(
            prompts.moduleQuestion(), dialog -> dialog.showCard(parent, dialog.headingText()));
  }

  /// Shows a module's own question over the window.
  void showModuleQuestion(DialogScaffold question) {
    moduleQuestion.accept(question);
  }

  /// Whether to load an extension's Studio module, from a test's answer where it gives one.
  LoadChoice decideLoadModule(String name, String fingerprint, Consumer<LoadChoice> reply) {
    return loadModule.ask(name, fingerprint, reply);
  }

  String closeTitle() {
    return world ? "Close world" : "Close site";
  }

  /// Whether to save before the site closes, from a test's answer where it gives one.
  int decideCloseSite(String title, Path root, List<Path> dirty) {
    return closeSite != null ? closeSite.getAsInt() : askCloseSite(title, root, dirty);
  }

  int askCloseSite(String title, Path root, List<Path> dirty) {
    // The path distinguishes open sites that share the same folder name.
    var details =
        Ui.stack(
            DialogScaffold.gap(),
            pathText(world ? "World path" : "Site path", "documentSitePath", root.toString()));
    var count = dirty.size();
    appendFiles(
        details,
        root,
        dirty,
        count == 1 ? "1 file has unsaved changes" : count + " files have unsaved changes");
    return askUnsaved(
        title,
        world
            ? "Save changes before closing this world?"
            : "Save changes before closing this site?",
        "Save all",
        details);
  }

  /// Dialogs render the safe default last. Callers use the same choice order as the editor.
  int askUnsaved(String title, String message, String saveLabel) {
    return askUnsaved(title, message, saveLabel, null);
  }

  private int askUnsaved(
      String title, String message, String saveLabel, @Nullable JComponent details) {
    var answer = new int[] {-1};
    var dialog = unsavedChoice(message, saveLabel, choice -> answer[0] = choice);
    if (details != null) dialog.body(details);
    showFileDialog(title, dialog);
    return answer[0] == 1 ? 0 : answer[0] == 0 ? 1 : 2;
  }

  void showFileDialog(String title, DialogScaffold dialog) {
    fileDialogDisplay.accept(title, dialog);
  }

  boolean askDiscardParkedDrafts(String title, Path root, List<Path> drafts) {
    var paths =
        drafts.stream().map(file -> shownPath(root, file)).collect(Collectors.joining("\n"));
    var details =
        Ui.stack(
            DialogScaffold.gap(),
            pathText(world ? "World path" : "Site path", "documentSitePath", root.toString()),
            pathSection("Design files", "parkedDraftPaths", paths));
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE)
            .heading("Discard these drafts and close?")
            .intro(
                world
                    ? "You can still use Redo to restore your edits. Closing the world discards them."
                    : "You can still use Redo to restore your edits. Closing the site discards them.")
            .body(details)
            .closeLabel(world ? "Keep world open" : "Keep site open");
    var discard = new boolean[1];
    dialog
        .primary("Discard and close")
        .addActionListener(event -> {
          discard[0] = true;
          dialog.dismiss();
        });
    showFileDialog(title, dialog);
    return discard[0];
  }

  /// @param pending whether the verification has unfinished work to keep for the next time the site
  ///   opens
  VerificationClose askVerificationClose(
      String title, String closeLabel, Path root, boolean pending) {
    String message = verificationCloseQuestion(root, pending);
    if (verificationClose != null) return verificationClose.apply(message);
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
    return "Studio couldn’t save verification progress.\n" + root + "\n\n" + consequence;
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

  /// Save loses nothing, so it stays the default and Return saves; Discard changes is outlined.
  static DialogScaffold unsavedChoice(String message, String saveLabel, IntConsumer choose) {
    return Messages.safeChoicePanel(message, List.of("Discard changes"), saveLabel, choose);
  }

  static JComponent saveFailureDetails(Path root, Path failed, List<Path> unsaved) {
    var details =
        Ui.stack(
            DialogScaffold.gap(),
            pathText("File Studio couldn’t save", "failedSavePath", shownPath(root, failed)),
            pathSection("Site", "documentSitePath", root.toString()));
    appendFiles(details, root, unsaved, "Still unsaved here");
    return details;
  }

  // Preserve the captured tab order even when some paths lie below the visible part of the body.
  private static void appendFiles(JPanel details, Path root, List<Path> files, String label) {
    if (files.isEmpty()) return;
    var paths = files.stream().map(file -> shownPath(root, file)).collect(Collectors.joining("\n"));
    details.add(pathSection(label, "unsavedPaths", paths));
  }

  private static JComponent pathSection(String label, String name, String paths) {
    return Ui.stack(
        StudioTheme.px("space-4"), Ui.label(label, "text-secondary"), pathText(label, name, paths));
  }

  private static Prose pathText(String label, String name, String paths) {
    var text = Prose.mono(paths, "text-primary");
    text.setName(name);
    text.getAccessibleContext().setAccessibleName(label);
    return text;
  }

  private static String shownPath(Path root, Path file) {
    if (!file.isAbsolute()) return SitePath.slashed(file);
    return file.startsWith(root) ? SitePath.slashed(root.relativize(file)) : file.toString();
  }

  int askConflictDecision(Path path) {
    var answer = new int[] {-1};
    IntConsumer choose = choice -> answer[0] = choice;
    saveConflictChoice(path, choose).showModal(parent, "Save file");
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
