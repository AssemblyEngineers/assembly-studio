package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.ui.StatusBar;

/// A window can be asked to close directly or as part of a multi-window quit. Every request
/// finishes once, even if disposal interrupts a save.
final class WorkspaceClosing implements AutoCloseable {
  private final DocumentActions documents;
  private final EditorPanel editor;
  private final Supplier<KitPanes> kits;
  private final SessionOperations operations;
  private final Supplier<ClosePolicy> activity;
  private final StatusBar status;
  private final Runnable worldBlocked;
  private final Runnable retryQuit;
  private boolean disposed;
  private final List<CloseRequest> pendingCloseRequests = new ArrayList<>();

  private final class CloseRequest {
    private final Runnable accepted;
    private final Runnable cancelled;
    private boolean finished;

    private CloseRequest(Runnable accepted, Runnable cancelled) {
      this.accepted = accepted;
      this.cancelled = cancelled;
    }

    private void finish(boolean accept) {
      if (finished) return;
      finished = true;
      pendingCloseRequests.remove(this);
      (accept ? accepted : cancelled).run();
    }
  }

  WorkspaceClosing(
      DocumentActions documents,
      EditorPanel editor,
      Supplier<KitPanes> kits,
      SessionOperations operations,
      Supplier<ClosePolicy> activity,
      StatusBar status,
      Runnable worldBlocked,
      Runnable retryQuit) {
    this.documents = documents;
    this.editor = editor;
    this.kits = kits;
    this.operations = operations;
    this.activity = activity;
    this.status = status;
    this.worldBlocked = worldBlocked;
    this.retryQuit = retryQuit;
  }

  void request(IntSupplier decide, Runnable accept, Runnable cancel) {
    if (disposed) {
      cancel.run();
      return;
    }
    status.clearProblem("quit");
    if (blocked()) {
      cancel.run();
      return;
    }
    if (!editor.dirty() && !unsavedKit()) {
      accept.run();
      return;
    }
    var request = new CloseRequest(accept, cancel);
    pendingCloseRequests.add(request);
    var prompted = capture();
    var approval = TabRevisions.capture(editor.openTabs());
    var choice = DocumentDialogs.Unsaved.from(decide.getAsInt());
    if (request.finished) return;
    if (choice == DocumentDialogs.Unsaved.CANCEL || blocked()) {
      request.finish(false);
      return;
    }
    boolean save = choice == DocumentDialogs.Unsaved.SAVE;
    // A nested event loop can change either a document or a kit while the prompt is open.
    if (!prompted.equals(capture()) || (save && !approval.matchesOpenTabs(editor.openTabs()))) {
      status.message("The open files changed. Review them before closing.");
      request.finish(false);
      return;
    }
    if (save) saveForClose(request, approval);
    else request.finish(true);
  }

  boolean unsavedKit() {
    var panes = kits.get();
    return panes != null && panes.unsaved();
  }

  private boolean blocked() {
    if (disposed) return true;
    var block = activity.get().closeBlock();
    if (block == null) return false;
    switch (block) {
      case FORMAT ->
          status.message("Wait for formatting and reloading design files before closing.");
      case WORLD -> worldBlocked.run();
      case WORLD_RESULT -> status.message("Wait for Studio to record the world command result.");
      case SOLVE ->
          status.message("Finish accepting the solve before closing, or cancel in Review.");
      case DOCUMENT, KIT -> status.message("Wait for the current file operation before closing.");
      case CHANGED -> status.message("The open files changed. Review them before closing.");
    }
    return true;
  }

  private void saveForClose(CloseRequest request, TabRevisions approval) {
    if (editor.dirty()) {
      documents.saveAllForClose(approval, () -> saveKits(request), () -> request.finish(false));
    } else saveKits(request);
  }

  private void saveKits(CloseRequest request) {
    if (request.finished) return;
    if (newDesignEdits()) {
      request.finish(false);
      return;
    }
    var panes = kits.get();
    if (panes == null) finishSavedClose(request, true);
    else panes.saveAll(saved -> finishSavedClose(request, saved));
  }

  private void finishSavedClose(CloseRequest request, boolean saved) {
    if (request.finished) return;
    if (!saved) {
      request.finish(false);
      return;
    }
    // The last save can publish before its worker exits. Recheck the decision once both
    // halves have finished, since the editor stays live throughout a kit or document save.
    var savedState = capture();
    editor
        .writes()
        .whenIdle(() -> {
          if (request.finished) return;
          request.finish(
              !blocked() && !newDesignEdits() && !unsavedKit() && savedState.equals(capture()));
        });
  }

  private boolean newDesignEdits() {
    if (!editor.dirty()) return false;
    documents.newerEditsBeforeSave(null, true);
    return true;
  }

  void prepareQuit(
      IntSupplier decide, Consumer<QuitCoordinator.PreparedClose> done, Runnable commit) {
    request(
        decide,
        () -> {
          var approved = capture();
          var prepared = new QuitCoordinator.PreparedClose(() -> canCommit(approved), commit);
          operations.whenIdle(() -> done.accept(prepared));
        },
        () -> done.accept(null));
  }

  private WorkspaceCloseSnapshot capture() {
    return WorkspaceCloseSnapshot.capture(editor, kits.get());
  }

  private boolean canCommit(WorkspaceCloseSnapshot approved) {
    if (disposed) return false;
    var block = activity.get().quitBlock(approved.equals(capture()));
    if (block == null) return true;
    String reason =
        switch (block) {
          case WORLD -> "Studio can’t quit until it can confirm the world command has stopped.";
          case WORLD_RESULT ->
              "Wait for Studio to record the world command result before quitting.";
          case FORMAT, SOLVE, DOCUMENT ->
              "Studio couldn’t quit because a design file operation is in progress.";
          case KIT -> "Studio couldn’t quit because a kit is still saving.";
          case CHANGED -> "Studio couldn’t quit because the open files changed.";
        };
    status.problem("quit", reason, "status.retry", "Retry", retryQuit);
    return false;
  }

  @Override
  public void close() {
    disposed = true;
    for (var request : List.copyOf(pendingCloseRequests)) request.finish(false);
  }
}
