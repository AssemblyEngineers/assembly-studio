package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.jspecify.annotations.Nullable;

/// What a window asks the person and waits for. In Studio every answer is null and the owner of the
/// question shows its dialog. A test without a display gives the answer in its place.
///
/// @param closeSite whether to save before the site closes: 0 saves, 1 discards, 2 cancels
/// @param reloadUnsaved whether to save a file's edits before reloading it, in the same order
/// @param saveConflict what to do with a file that changed on disk under unsaved edits
/// @param verificationClose whether to close when verification progress could not be saved
/// @param followUpRead whether to run the world reads a completed operation still owes
/// @param moveBlock where to move a block a finding names
/// @param newDesignFile the name of a new design file
/// @param newDesignFileDialog shows the dialog that creates a design file or an example
/// @param renameDialog shows the dialog that renames an element
/// @param fileDialog shows a question about the site's files, under its title
/// @param saveFailure reports a file that could not be saved
/// @param reloadFailure reports a file that could not be reloaded
/// @param loadModule whether to load an extension's Studio module, by its name and fingerprint
/// @param moduleQuestion shows the dialog that asks a module's own question
record WorkspacePrompts(
    @Nullable IntSupplier closeSite,
    @Nullable ToIntFunction<Path> reloadUnsaved,
    @Nullable ToIntFunction<Path> saveConflict,
    @Nullable Function<String, DocumentDialogs.VerificationClose> verificationClose,
    @Nullable Predicate<String> followUpRead,
    DesignFileWorkflow.@Nullable MoveAsk moveBlock,
    DesignFileWorkflow.@Nullable CreateAsk newDesignFile,
    @Nullable Consumer<DialogScaffold> newDesignFileDialog,
    @Nullable Consumer<DialogScaffold> renameDialog,
    @Nullable BiConsumer<String, DialogScaffold> fileDialog,
    @Nullable Consumer<EditorPanel.SaveOutcome> saveFailure,
    @Nullable Consumer<EditorPanel.SaveOutcome> reloadFailure,
    @Nullable BiPredicate<String, String> loadModule,
    @Nullable Consumer<DialogScaffold> moduleQuestion) {
  /// Every question is asked in a dialog.
  static final WorkspacePrompts DIALOGS =
      new WorkspacePrompts(null, null, null, null, null, null, null, null, null, null, null, null);

  /// Prompts for a window whose test loads no extension it would have to ask about, or be asked by.
  WorkspacePrompts(
      @Nullable IntSupplier closeSite,
      @Nullable ToIntFunction<Path> reloadUnsaved,
      @Nullable ToIntFunction<Path> saveConflict,
      @Nullable Function<String, DocumentDialogs.VerificationClose> verificationClose,
      @Nullable Predicate<String> followUpRead,
      DesignFileWorkflow.@Nullable MoveAsk moveBlock,
      DesignFileWorkflow.@Nullable CreateAsk newDesignFile,
      @Nullable Consumer<DialogScaffold> newDesignFileDialog,
      @Nullable Consumer<DialogScaffold> renameDialog,
      @Nullable BiConsumer<String, DialogScaffold> fileDialog,
      @Nullable Consumer<EditorPanel.SaveOutcome> saveFailure,
      @Nullable Consumer<EditorPanel.SaveOutcome> reloadFailure) {
    this(
        closeSite,
        reloadUnsaved,
        saveConflict,
        verificationClose,
        followUpRead,
        moveBlock,
        newDesignFile,
        newDesignFileDialog,
        renameDialog,
        fileDialog,
        saveFailure,
        reloadFailure,
        null,
        null);
  }
}
