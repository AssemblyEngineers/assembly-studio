package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.TabRevisions;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// Coordinates saves and reloads against the document for which a choice was made. A save can
/// finish after a tab switch. A modal conflict prompt can also let another event change the text
/// without switching tabs.
final class DocumentActions implements AutoCloseable {
  private final Path root;
  private final EditorPanel editor;
  private final DocumentDialogs dialogs;
  private final WorkspaceProblems problems;
  private final StatusBar status;
  private final Consumer<String> run;
  private final ToIntFunction<Path> reloadDecision;
  private final @Nullable ToIntFunction<Path> conflictDecision;
  private final BiConsumer<EditorPanel.SaveOutcome, SaveRequest> saveFailureReporter;
  private final Consumer<EditorPanel.SaveOutcome> reloadFailureReporter;
  private final Consumer<Runnable> reloadSaveContinuation;
  private boolean disposed;

  /// @param prompts a test's answers, where it gives them in place of a dialog
  /// @param reloadAfterSave continues a reload once the save it asked for has finished
  DocumentActions(
      Path root,
      EditorPanel editor,
      DocumentDialogs dialogs,
      WorkspaceProblems problems,
      StatusBar status,
      Consumer<String> run,
      WorkspacePrompts prompts,
      Consumer<Runnable> reloadAfterSave) {
    this.root = root;
    this.editor = editor;
    this.dialogs = dialogs;
    this.problems = problems;
    this.status = status;
    this.run = run;
    reloadDecision = Objects.requireNonNullElse(prompts.reloadUnsaved(), this::askReloadDecision);
    conflictDecision = prompts.saveConflict();
    var saveFailure = prompts.saveFailure();
    saveFailureReporter =
        saveFailure == null
            ? this::showSaveFailure
            : (outcome, request) -> saveFailure.accept(outcome);
    reloadFailureReporter =
        Objects.requireNonNullElse(prompts.reloadFailure(), this::showReloadFailure);
    reloadSaveContinuation = reloadAfterSave;
  }

  @Override
  public void close() {
    disposed = true;
  }

  void saveCurrent() {
    editor.saveCurrent(outcome -> saved(outcome, () -> {}));
  }

  /// Saves the tab of a kit for its grid, as Save does for the tab in front.
  ///
  /// @return empty once saved, or why it wasn't
  CompletableFuture<Optional<String>> save(EditorPanel.Tab tab) {
    var result = new CompletableFuture<Optional<String>>();
    var file = tab.editor.file();
    editor.saveTab(
        tab,
        outcome ->
            completeSave(
                outcome,
                new SaveRequest(
                    () -> result.complete(Optional.empty()),
                    () -> result.complete(Optional.of("Studio didn’t save " + file + ".")),
                    Scope.ONE,
                    null,
                    List.of())));
    return result;
  }

  /// The banner's answer that drops the edits for the file's new text, without asking again: the
  /// banner already said what changed.
  void reloadFromDisk() {
    if (disposed || editor.isBusy()) return;
    var tab = editor.current();
    var conflict = tab == null ? null : tab.buffer.conflict();
    if (conflict == null) return;
    status.clearProblem("file.reload");
    editor.discardAndReloadCurrent(
        disk -> conflict.text().equals(disk.text()), this::completeReload);
  }

  void keepMyVersion() {
    if (disposed || editor.isBusy() || !editor.currentChangedOnDisk()) return;
    var target = editor.currentFile();
    editor.keepCurrentVersion();
    status.message(
        "Kept your version of " + target + ". Saving asks before replacing the file on disk.");
  }

  void reloadCurrent() {
    if (disposed || editor.isBusy() || editor.currentFile() == null) return;
    var target = editor.currentFile();
    status.clearProblem("file.reload");
    long generation = editor.selectionGeneration();
    // The question is about the text with what was painted in it.
    // A current file has a tab.
    var asked = requireNonNull(editor.current());
    boolean waits =
        editor.whenPainted(
            asked,
            () -> {
              // Another tab may be in front by now.
              if (editor.hasOpenTab(asked) && editor.selectPath(asked.editor.file()))
                reloadCurrent();
            },
            status::message);
    if (waits) return;
    if (!editor.currentDirty()) {
      reloadSelected(target, generation, false);
      return;
    }
    var prompted = editor.currentText();
    var choice = DocumentDialogs.Unsaved.from(reloadDecision.applyAsInt(target));
    if (!reloadTargetCurrent(target, generation)
        || !Objects.equals(prompted, editor.currentText())) {
      showReloadConflict(target);
      return;
    }
    if (choice == DocumentDialogs.Unsaved.SAVE) {
      editor.saveCurrent(outcome ->
          reloadSaveContinuation.accept(() -> {
            if (!reloadTargetCurrent(target, generation)) {
              showReloadConflict(target);
              return;
            }
            saved(outcome, () -> reloadSelected(target, generation, false));
          }));
    } else if (choice == DocumentDialogs.Unsaved.DISCARD) {
      reloadSelected(target, generation, true);
    }
  }

  private int askReloadDecision(Path target) {
    return dialogs.askUnsaved(
        "Reload file", "Save changes before reloading " + target + "?", "Save");
  }

  /// Asks what to do with a local file that changed on disk under unsaved edits.
  private int decideConflict(Path path) {
    return conflictDecision == null
        ? dialogs.askConflictDecision(path)
        : conflictDecision.applyAsInt(path);
  }

  private boolean reloadTargetCurrent(Path target, long generation) {
    return !disposed
        && target.equals(editor.currentFile())
        && generation == editor.selectionGeneration();
  }

  private void reloadSelected(Path target, long generation, boolean discard) {
    if (!reloadTargetCurrent(target, generation)) return;
    if (!discard && editor.currentDirty()) {
      status.problem(
          "file.reload",
          target + " changed while Studio was saving.",
          "status.retry",
          "Reload file…",
          () -> retryFileAction("file.reload", target));
      return;
    }
    if (discard) editor.discardAndReloadCurrent(this::completeReload);
    else editor.reloadCurrent(this::completeReload);
  }

  private void completeReload(EditorPanel.SaveOutcome outcome) {
    if (disposed) return;
    if (outcome.error() != null) {
      reloadFailureReporter.accept(outcome);
    } else if (outcome.result() == StudioDocument.SaveResult.CONFLICT) {
      // A reload names its file.
      showReloadConflict(requireNonNull(outcome.path()));
    } else {
      status.clearProblem("file.reload");
      status.message("Reloaded " + outcome.path() + ".");
    }
  }

  private void retryFileAction(String id, Path target) {
    if (disposed) return;
    if (editor.isBusy() || !editor.selectPath(target)) {
      var busy = editor.busyReason();
      status.message(busy != null ? busy : target + " is no longer open.");
      return;
    }
    run.accept(id);
  }

  private void showReloadConflict(Path target) {
    String text = "Studio didn’t reload " + target + " because the file or active tab changed.";
    status.problem(
        "file.reload", text, "status.retry", "Retry", () -> retryFileAction("file.reload", target));
  }

  /// Closes the active file, or leaves a comparison.
  void closeTab() {
    if (editor.comparing()) {
      editor.closeCurrent();
      return;
    }
    closeTab(editor.current());
  }

  /// Closes `tab` whether or not it is active. A file with unsaved edits asks first, and Cancel
  /// leaves the strip, the active file and its caret as they were. Closing another file never makes
  /// it active, except while a disk conflict has to be shown to be resolved.
  void closeTab(EditorPanel.@Nullable Tab tab) {
    if (disposed || tab == null || !editor.hasOpenTab(tab)) return;
    var busy = editor.busyReason();
    if (busy != null) {
      status.message(busy);
      return;
    }
    if (editor.whenPainted(tab, () -> closeTab(tab), status::message)) return;
    if (!tab.buffer.dirty()) {
      editor.removeTab(tab);
      return;
    }
    var origin = editor.current();
    var file = tab.editor.file();
    var prompted = tab.editor.area().getText();
    var choice =
        DocumentDialogs.Unsaved.from(
            dialogs.askUnsaved("Close tab", "Save changes to " + file + "?", "Save"));
    if (disposed
        || !editor.hasOpenTab(tab)
        || editor.isBusy()
        || !Objects.equals(prompted, tab.editor.area().getText())) {
      return;
    }
    switch (choice) {
      case SAVE ->
          editor.saveTab(
              tab,
              outcome ->
                  completeSave(
                      outcome,
                      new SaveRequest(
                          () -> closeSaved(tab, origin),
                          () -> reselect(origin, tab),
                          Scope.ONE,
                          null,
                          List.of())));
      case DISCARD -> {
        editor.removeTab(tab);
        reselect(origin, tab);
      }
      case CANCEL -> {}
    }
  }

  private void closeSaved(EditorPanel.Tab tab, EditorPanel.@Nullable Tab origin) {
    if (editor.hasOpenTab(tab) && !tab.buffer.dirty()) editor.removeTab(tab);
    reselect(origin, tab);
  }

  /// Returns to the file that was active before a conflict prompt showed another, if it is still
  /// open and `closing` is not it.
  private void reselect(EditorPanel.@Nullable Tab origin, EditorPanel.Tab closing) {
    if (origin == null || origin == closing || !editor.hasOpenTab(origin)) return;
    if (editor.current() != origin) editor.selectPath(origin.editor.file());
  }

  void saveForAgent(Runnable ready, Consumer<String> refused) {
    if (disposed || editor.isBusy() || editor.opening()) {
      refused.accept("Studio is still updating your design files.");
      return;
    }
    editor.saveAll(outcome -> {
      if (disposed) return;
      if (outcome.completion() == EditorPanel.SaveCompletion.NOT_PAINTED) {
        // An unpainted save says why.
        refused.accept(requireNonNull(outcome.error()).getMessage());
      } else if (outcome.completion() == EditorPanel.SaveCompletion.NEWER_EDITS) {
        refused.accept("Some design files changed while Studio was saving.");
      } else if (outcome.error() != null) {
        refused.accept("Studio couldn’t save " + outcome.path() + ". Your edits are still open.");
      } else if (outcome.result() == StudioDocument.SaveResult.CONFLICT) {
        refused.accept(outcome.path() + " changed outside Studio. Your edits are still open.");
      } else ready.run();
    });
  }

  void saveAll(Runnable afterSave) {
    saveAll(afterSave, () -> {});
  }

  void saveAll(Runnable afterSave, Runnable cancelled) {
    boolean waits =
        editor.whenPainted(
            () -> saveAll(afterSave, cancelled),
            why -> {
              status.message(why);
              cancelled.run();
            });
    if (waits) return;
    // Conflict resolution can restart the batch after another tab has acquired edits.
    var dirty = editor.openTabs().stream().filter(tab -> tab.buffer.dirty()).toList();
    var approval = TabRevisions.capture(dirty);
    startBatch(new SaveRequest(afterSave, cancelled, Scope.ALL, approval, editor.dirtyFiles()));
  }

  void saveAllForClose(TabRevisions approval, Runnable afterSave, Runnable cancelled) {
    startBatch(new SaveRequest(afterSave, cancelled, Scope.ALL, approval, editor.dirtyFiles()));
  }

  private void startBatch(SaveRequest request) {
    editor.saveAll(request.approval(), outcome -> completeSave(outcome, request));
  }

  private void saved(EditorPanel.SaveOutcome outcome, Runnable afterSave) {
    completeSave(outcome, new SaveRequest(afterSave, () -> {}, Scope.ONE, null, List.of()));
  }

  private enum Scope {
    ONE,
    ALL,
    SINGLE_CONFLICT_IN_BATCH
  }

  /// @param unsaved the files with unsaved text when Save all began
  private record SaveRequest(
      Runnable accepted,
      Runnable cancelled,
      Scope scope,
      @Nullable TabRevisions approval,
      List<Path> unsaved) {
    boolean batch() {
      return scope != Scope.ONE;
    }

    SaveRequest resolvingConflict() {
      return scope == Scope.ALL
          ? new SaveRequest(accepted, cancelled, Scope.SINGLE_CONFLICT_IN_BATCH, approval, unsaved)
          : this;
    }

    void cancel() {
      cancelled.run();
    }
  }

  private void completeSave(EditorPanel.SaveOutcome outcome, SaveRequest request) {
    if (disposed) {
      request.cancel();
    } else if (outcome.completion() == EditorPanel.SaveCompletion.NOT_PAINTED) {
      // Only the save of one file waits here for its cells, so there is a file to name.
      showNotPainted(requireNonNull(outcome.path()), requireNonNull(outcome.error()).getMessage());
      request.cancel();
    } else if (outcome.completion() == EditorPanel.SaveCompletion.NEWER_EDITS) {
      newerEditsBeforeSave(outcome.path(), request.batch());
      request.cancel();
    } else if (outcome.error() != null) {
      saveFailureReporter.accept(outcome, request);
      request.cancel();
    } else if (outcome.result() == StudioDocument.SaveResult.CONFLICT) {
      resolveConflict(outcome, request);
    } else {
      status.clearProblem("file.save");
      resume(request);
    }
  }

  private void resume(SaveRequest request) {
    if (request.scope() == Scope.SINGLE_CONFLICT_IN_BATCH)
      startBatch(
          new SaveRequest(
              request.accepted(),
              request.cancelled(),
              Scope.ALL,
              request.approval(),
              request.unsaved()));
    else request.accepted().run();
  }

  private void resolveConflict(EditorPanel.SaveOutcome outcome, SaveRequest request) {
    // A conflict is the save of one file.
    var file = requireNonNull(outcome.path());
    if (!editor.selectPath(file)) {
      request.cancel();
      return;
    }
    if (!conflictRevisionCurrent(outcome, request)) {
      newerEditsBeforeSave(file, request.approval() != null);
      request.cancel();
      return;
    }
    // The file was just selected, so a tab holds it.
    var draft = requireNonNull(editor.current()).buffer.guardReload(editor.selectionGeneration());
    var choice = DocumentDialogs.Conflict.from(decideConflict(file));
    if (disposed
        || editor.fileOperationBlocked()
        || !editor.isCurrentDraft(draft)
        || !conflictRevisionCurrent(outcome, request)) {
      request.cancel();
      return;
    }
    // A conflicting save carries what it conflicted with.
    var conflict = requireNonNull(outcome.conflict());
    // A retry keeps the batch's original approval, including unvisited tabs.
    var remaining = request.resolvingConflict();
    switch (choice) {
      case OVERWRITE ->
          editor.overwriteCurrent(conflict, retry -> finishOverwrite(retry, remaining));
      case RELOAD ->
          editor.discardAndReloadCurrent(
              conflict::matches, retry -> finishConflictReload(retry, remaining));
      case CANCEL -> {
        request.cancel();
        if (request.batch()) reportUnsaved();
      }
      case COMPARE -> {
        editor.compareSaveConflict(conflict, draft);
        request.cancel();
      }
    }
  }

  /// A canceled question stops the run, so the files after it are unsaved too.
  private void reportUnsaved() {
    var unsaved =
        editor.dirtyFiles().stream().map(Path::toString).collect(Collectors.joining(", "));
    status.message("Studio didn’t save " + unsaved + ".");
  }

  private boolean conflictRevisionCurrent(EditorPanel.SaveOutcome outcome, SaveRequest request) {
    var tab = editor.current();
    return tab != null
        && requireNonNull(outcome.conflict()).belongsTo(tab.buffer.document())
        && Objects.equals(outcome.snapshot(), editor.currentText())
        && (request.approval() == null || request.approval().includes(tab));
  }

  private void finishOverwrite(EditorPanel.SaveOutcome outcome, SaveRequest request) {
    if (outcome.result() != StudioDocument.SaveResult.CONFLICT) {
      completeSave(outcome, request);
      return;
    }
    if (!disposed) {
      // A conflict is the save of one file.
      var file = requireNonNull(outcome.path());
      status.problem(
          "file.save",
          file + " changed again on disk. Your edits are still open.",
          request.batch() ? "file.save-all" : "status.retry",
          request.batch() ? "Save all" : "Save",
          request.batch()
              ? () -> run.accept("file.save-all")
              : () -> retryFileAction("file.save", file));
    }
    request.cancel();
  }

  private void finishConflictReload(EditorPanel.SaveOutcome retry, SaveRequest request) {
    if (disposed) {
      request.cancel();
    } else if (retry.error() != null) {
      reloadFailureReporter.accept(retry);
      request.cancel();
    } else if (retry.result() == StudioDocument.SaveResult.CONFLICT) {
      showReloadConflict(requireNonNull(retry.path()));
      request.cancel();
    } else {
      resume(request);
      if (!disposed) status.message("Reloaded " + retry.path() + ".");
    }
  }

  void newerEditsBeforeSave(@Nullable Path file, boolean batch) {
    if (batch) {
      status.problem(
          "file.save",
          "Some design files changed while Studio was saving.",
          "file.save-all",
          "Save all",
          () -> run.accept("file.save-all"));
    } else {
      // Only a batch has no one file to name.
      var one = requireNonNull(file);
      status.problem(
          "file.save",
          one + " changed while Studio was saving.",
          "status.retry",
          "Save",
          () -> retryFileAction("file.save", one));
    }
  }

  private void showNotPainted(Path file, @Nullable String why) {
    status.problem(
        "file.save",
        "Studio didn’t save " + file + ". " + why,
        "status.retry",
        "Save",
        () -> retryFileAction("file.save", file));
  }

  private void showSaveFailure(EditorPanel.SaveOutcome outcome, SaveRequest request) {
    var batch = request.batch();
    // Only a failed write is reported here, and it names its file.
    var error = requireNonNull(outcome.error());
    var path = requireNonNull(outcome.path());
    var title = batch ? "Save all" : "Save file";
    var headline = "Studio couldn’t save this file. Your edits are still open.";
    // A Save all that already saved a file must not say that the files are unchanged.
    var wrote = !editor.dirtyFiles().containsAll(request.unsaved());
    var said =
        wrote
            ? NewerWorld.afterWrite(error, headline, null)
            : NewerWorld.words(error, headline, null);
    var dialog =
        problems.reportDialog(
            said,
            DocumentDialogs.saveFailureDetails(root, path, batch ? editor.dirtyFiles() : List.of()),
            WorkspaceProblems.failureText(error),
            batch ? "file.save-all" : "file.save",
            batch ? "Save all" : "Save",
            batch ? () -> run.accept("file.save-all") : () -> retryFileAction("file.save", path));
    dialogs.showFileDialog(title, dialog);
  }

  private void showReloadFailure(EditorPanel.SaveOutcome outcome) {
    // A failed reload names its file and says why.
    var error = requireNonNull(outcome.error());
    var path = requireNonNull(outcome.path());
    problems.details(
        "Reload file",
        "Studio couldn’t reload " + path + ". Your edits are still open.",
        WorkspaceProblems.failureText(error),
        "status.retry",
        "Retry",
        () -> retryFileAction("file.reload", path));
  }
}
