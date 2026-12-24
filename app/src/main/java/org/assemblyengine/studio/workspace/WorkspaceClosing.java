package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.DocumentDialogs.VerificationClose;
import org.assemblyengine.studio.workspace.editor.DesignHistory.ParkedDraftSnapshot;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.editor.TabRevisions;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.assemblyengine.studio.workspace.worldchange.SiteOperationVerification;
import org.assemblyengine.studio.workspace.worldchange.SiteOperationVerification.Checkpoint;

/// A window can be asked to close directly or as part of a multi-window quit. Every request
/// finishes once, even if disposal interrupts a save.
final class WorkspaceClosing implements AutoCloseable {
  private record Approval(WorkspaceCloseSnapshot files, Checkpoint checkpoint) {}

  private final DocumentActions documents;
  private final DocumentDialogs dialogs;
  private final Path siteRoot;
  private final EditorPanel editor;
  private final Supplier<KitPanes> kits;
  private final SessionOperations operations;
  private final SiteOperationVerification verification;
  private final Supplier<ClosePolicy> activity;
  private final StatusBar status;
  private final Runnable worldBlocked;
  private final Runnable retryQuit;
  private boolean disposed;
  // A second close request must not interrupt a draft decision or checkpoint resolution.
  private CloseRequest exclusiveRequest;
  // Whether a request waits for painted cells. It asks its question once they are in the text, and
  // another request meanwhile would ask it again.
  private boolean awaitingPaint;
  private final List<CloseRequest> pendingCloseRequests = new ArrayList<>();

  private final class CloseRequest {
    private final Function<State, VerificationClose> decideProgress;
    private final Consumer<Approval> accepted;
    private final Runnable cancelled;
    private final ParkedDraftSnapshot parkedDrafts;
    private boolean finished;

    private CloseRequest(
        Function<State, VerificationClose> decideProgress,
        Consumer<Approval> accepted,
        Runnable cancelled,
        ParkedDraftSnapshot parkedDrafts) {
      this.decideProgress = decideProgress;
      this.accepted = accepted;
      this.cancelled = cancelled;
      this.parkedDrafts = parkedDrafts;
    }

    private void finish(Approval approval) {
      if (finished) return;
      finished = true;
      pendingCloseRequests.remove(this);
      if (exclusiveRequest == this) exclusiveRequest = null;
      if (approval == null) cancelled.run();
      else accepted.accept(approval);
    }
  }

  WorkspaceClosing(
      DocumentActions documents,
      DocumentDialogs dialogs,
      Path siteRoot,
      EditorPanel editor,
      Supplier<KitPanes> kits,
      SessionOperations operations,
      SiteOperationVerification verification,
      Supplier<ClosePolicy> activity,
      StatusBar status,
      Runnable worldBlocked,
      Runnable retryQuit) {
    this.documents = documents;
    this.dialogs = dialogs;
    this.siteRoot = siteRoot;
    this.editor = editor;
    this.kits = kits;
    this.operations = operations;
    this.verification = verification;
    this.activity = activity;
    this.status = status;
    this.worldBlocked = worldBlocked;
    this.retryQuit = retryQuit;
  }

  /// Asks to close the site, deciding unsaved files and unsaved progress with the builder.
  void requestClose(Runnable accept, Runnable cancel) {
    var title = "Close site";
    request(
        title,
        () -> decideUnsaved(title),
        progress(title, "Close without saving progress"),
        approval -> accept.run(),
        cancel);
  }

  private int decideUnsaved(String title) {
    return dialogs.decideCloseSite(title, siteRoot, editor.dirtyFiles(), unsavedKit());
  }

  private Function<State, VerificationClose> progress(String title, String withoutSaving) {
    return state ->
        dialogs.askVerificationClose(
            title, withoutSaving, siteRoot, OperationFollowThrough.pending(state));
  }

  private boolean refusesAnother() {
    return disposed || exclusiveRequest != null || awaitingPaint;
  }

  /// What was painted is part of the files being decided on, so a request waits for the cells on
  /// their way.
  ///
  /// @return true when it has to wait, and then `again` or `cancel` runs later
  private boolean awaitPaint(Runnable again, Runnable cancel) {
    boolean waits =
        editor.whenPainted(
            () -> {
              awaitingPaint = false;
              again.run();
            },
            why -> {
              awaitingPaint = false;
              status.message(why);
              cancel.run();
            });
    if (!waits) return false;
    awaitingPaint = true;
    status.message("Closing waits for the engine to take the painted cells.");
    return true;
  }

  private void request(
      String title,
      IntSupplier decide,
      Function<State, VerificationClose> decideProgress,
      Consumer<Approval> accept,
      Runnable cancel) {
    if (refusesAnother()) {
      cancel.run();
      return;
    }
    status.clearProblem("quit");
    if (blocked()) {
      cancel.run();
      return;
    }
    if (awaitPaint(() -> request(title, decide, decideProgress, accept, cancel), cancel)) return;
    var prompted = capture();
    var request = new CloseRequest(decideProgress, accept, cancel, prompted.parkedDrafts());
    pendingCloseRequests.add(request);
    if (!approveParkedDrafts(request, title, prompted)) return;
    if (!editor.dirty() && !unsavedKit()) {
      resolveCheckpoint(request, prompted);
      return;
    }
    var approval = TabRevisions.capture(editor.openTabs());
    var choice = DocumentDialogs.Unsaved.from(decide.getAsInt());
    if (request.finished) return;
    if (choice == DocumentDialogs.Unsaved.CANCEL || blocked()) {
      request.finish(null);
      return;
    }
    boolean save = choice == DocumentDialogs.Unsaved.SAVE;
    // A nested event loop can change either a document or a kit while the prompt is open.
    if (!prompted.equals(capture()) || (save && !approval.matchesOpenTabs(editor.openTabs()))) {
      status.message("The open files changed. Review them before closing.");
      request.finish(null);
      return;
    }
    if (save) saveForClose(request, approval);
    else resolveCheckpoint(request, prompted);
  }

  private boolean approveParkedDrafts(
      CloseRequest request, String title, WorkspaceCloseSnapshot prompted) {
    var paths = prompted.parkedDrafts().paths();
    if (paths.isEmpty()) return true;
    exclusiveRequest = request;
    // Approval leaves drafts in history until disposal, including while other sites decide.
    if (dialogs.askDiscardParkedDrafts(title, siteRoot, paths))
      return stillApproved(request, prompted);
    request.finish(null);
    return false;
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
      documents.saveAllForClose(approval, () -> saveKits(request), () -> request.finish(null));
    } else saveKits(request);
  }

  private void saveKits(CloseRequest request) {
    if (request.finished) return;
    if (newDesignEdits()) {
      request.finish(null);
      return;
    }
    var panes = kits.get();
    if (panes == null) finishSavedClose(request, true);
    else panes.saveAll(saved -> finishSavedClose(request, saved));
  }

  private void finishSavedClose(CloseRequest request, boolean saved) {
    if (request.finished) return;
    if (!saved) {
      request.finish(null);
      return;
    }
    // The last save can publish before its worker exits. Recheck the decision once both
    // halves have finished, since the editor stays live throughout a kit or document save.
    var savedState = capture();
    editor
        .writes()
        .whenIdle(() -> {
          if (request.finished) return;
          if (blocked() || newDesignEdits() || unsavedKit() || !savedState.equals(capture()))
            request.finish(null);
          else resolveCheckpoint(request, savedState);
        });
  }

  private void resolveCheckpoint(CloseRequest request, WorkspaceCloseSnapshot files) {
    if (!stillApproved(request, files)) return;
    if (exclusiveRequest != null && exclusiveRequest != request) {
      request.finish(null);
      return;
    }
    exclusiveRequest = request;
    var checkpoint = verification.checkpoint();
    if (checkpoint == null) request.finish(new Approval(files, null));
    else if (checkpoint.pending()) checkpoint.whenFinished(() -> resolveCheckpoint(request, files));
    else if (checkpoint.failed()) decideCheckpoint(request, files, checkpoint);
    else request.finish(new Approval(files, checkpoint));
  }

  private void decideCheckpoint(
      CloseRequest request, WorkspaceCloseSnapshot files, Checkpoint checkpoint) {
    verification.showSaveFailure();
    var choice = request.decideProgress.apply(checkpoint.state());
    if (choice == VerificationClose.CANCEL) {
      request.finish(null);
      return;
    }
    if (!stillApproved(request, files)) return;
    if (verification.checkpoint() == checkpoint) {
      if (choice == VerificationClose.CLOSE_WITHOUT_PROGRESS) {
        request.finish(new Approval(files, checkpoint));
        return;
      }
      verification.retrySave(checkpoint);
    }
    // A nested event loop can start another attempt. Only a successful save of the reviewed
    // revision can finish this close once the attempt shown in the dialog is superseded.
    awaitRetry(request, files, checkpoint);
  }

  private void awaitRetry(CloseRequest request, WorkspaceCloseSnapshot files, Checkpoint reviewed) {
    if (!stillApproved(request, files)) return;
    var current = verification.checkpoint();
    if (!reviewed.sameRevision(current)) {
      showVerificationChange("Verification progress changed. Review it before closing.");
      request.finish(null);
    } else if (current.pending()) {
      current.whenFinished(() -> awaitRetry(request, files, reviewed));
    } else if (current.saved()) {
      request.finish(new Approval(files, current));
    } else {
      verification.showSaveFailure();
      request.finish(null);
    }
  }

  private boolean stillApproved(CloseRequest request, WorkspaceCloseSnapshot files) {
    if (request.finished) return false;
    if (blocked()) {
      request.finish(null);
      return false;
    }
    // Saving can replace the file snapshot, but it cannot renew approval to discard drafts.
    if (request.parkedDrafts.equals(files.parkedDrafts()) && files.equals(capture())) return true;
    status.message("The open files changed. Review them before closing.");
    request.finish(null);
    return false;
  }

  private void showVerificationChange(String message) {
    if (!verification.showSaveFailure()) status.message(message);
  }

  private boolean newDesignEdits() {
    if (!editor.dirty()) return false;
    documents.newerEditsBeforeSave(null, true);
    return true;
  }

  /// Asks to quit, as one window of a multi-window quit.
  ///
  /// @param done receives the prepared close, or null when the builder or a block cancelled it
  void prepareQuit(Consumer<QuitCoordinator.PreparedClose> done, Runnable commit) {
    var title = "Quit Assembly Studio";
    request(
        title,
        () -> decideUnsaved(title),
        progress(title, "Quit without saving progress"),
        approved -> {
          var prepared = new QuitCoordinator.PreparedClose(() -> canCommit(approved), commit);
          operations.whenIdle(() -> done.accept(prepared));
        },
        () -> done.accept(null));
  }

  private WorkspaceCloseSnapshot capture() {
    return WorkspaceCloseSnapshot.capture(editor, kits.get());
  }

  private boolean canCommit(Approval approved) {
    if (disposed) return false;
    var block = activity.get().quitBlock(approved.files().equals(capture()));
    if (block == null) {
      var current = verification.checkpoint();
      var reviewed = approved.checkpoint();
      if (current == reviewed) return true;
      if (reviewed != null && reviewed.sameRevision(current) && current.saved()) return true;
      showVerificationChange("Verification progress changed. Review it before quitting.");
      return false;
    }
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
    for (var request : List.copyOf(pendingCloseRequests)) request.finish(null);
  }
}
