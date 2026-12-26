package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.EditorPanel;

/// A test's answers to what one window asks, and where it runs what the window's reads publish.
///
/// A window takes its prompts and deliveries once, when it is built. A test that answers the same
/// question differently as it goes sets the answer here, and the window reads it when it asks. A
/// question nobody has answered fails the test, since no dialog can open without a display.
final class StandIns {
  /// The answers [#saveConflict] gives, numbered as the question's buttons are.
  static final int OVERWRITE = 0;

  static final int RELOAD = 1;
  static final int KEEP = 2;

  final AtomicReference<IntSupplier> closeSite = new AtomicReference<>();
  final AtomicReference<ToIntFunction<Path>> reloadUnsaved = new AtomicReference<>();
  final AtomicReference<ToIntFunction<Path>> saveConflict = new AtomicReference<>();
  final AtomicReference<Function<String, DocumentDialogs.VerificationClose>> verificationClose =
      new AtomicReference<>();
  final AtomicReference<Predicate<String>> followUpRead = new AtomicReference<>();
  final AtomicReference<DesignFileWorkflow.MoveAsk> moveBlock = new AtomicReference<>();
  final AtomicReference<DesignFileWorkflow.CreateAsk> newDesignFile = new AtomicReference<>();
  final AtomicReference<Consumer<DialogScaffold>> newDesignFileDialog = new AtomicReference<>();
  final AtomicReference<Consumer<DialogScaffold>> renameDialog = new AtomicReference<>();
  final AtomicReference<BiConsumer<String, DialogScaffold>> fileDialog = new AtomicReference<>();
  final AtomicReference<Consumer<EditorPanel.SaveOutcome>> saveFailure = new AtomicReference<>();
  final AtomicReference<Consumer<EditorPanel.SaveOutcome>> reloadFailure = new AtomicReference<>();
  final AtomicReference<BiPredicate<String, String>> loadModule = new AtomicReference<>();
  final AtomicReference<Consumer<DialogScaffold>> moduleQuestion = new AtomicReference<>();

  /// Each starts as Studio runs it, at once on the event thread.
  final AtomicReference<Consumer<Runnable>> catalog = new AtomicReference<>(Runnable::run);

  final AtomicReference<Consumer<Runnable>> detail = new AtomicReference<>(Runnable::run);
  final AtomicReference<Consumer<Runnable>> reloadAfterSave = new AtomicReference<>(Runnable::run);

  WorkspacePrompts prompts() {
    return new WorkspacePrompts(
        () -> answer(closeSite, "closing the site").getAsInt(),
        path -> answer(reloadUnsaved, "reloading " + path).applyAsInt(path),
        path -> answer(saveConflict, "saving over " + path).applyAsInt(path),
        message -> answer(verificationClose, message).apply(message),
        message -> answer(followUpRead, message).test(message),
        (request, blocked, io, mover) ->
            answer(moveBlock, "moving a block").ask(request, blocked, io, mover),
        (suggested, blocked, io, created) ->
            answer(newDesignFile, "a new design file").ask(suggested, blocked, io, created),
        dialog -> answer(newDesignFileDialog, "a new design file").accept(dialog),
        dialog -> answer(renameDialog, "renaming an element").accept(dialog),
        (title, dialog) -> answer(fileDialog, title).accept(title, dialog),
        outcome -> answer(saveFailure, "a failed save").accept(outcome),
        outcome -> answer(reloadFailure, "a failed reload").accept(outcome),
        (name, fingerprint) -> answer(loadModule, "loading " + name).test(name, fingerprint),
        dialog -> answer(moduleQuestion, "a module’s question").accept(dialog));
  }

  WorkspaceDeliveries deliveries() {
    return new WorkspaceDeliveries(
        published -> catalog.get().accept(published),
        published -> detail.get().accept(published),
        published -> reloadAfterSave.get().accept(published));
  }

  private static <T> T answer(AtomicReference<T> answer, String question) {
    var given = answer.get();
    if (given == null) throw new AssertionError("The test gives no answer about " + question);
    return given;
  }
}
