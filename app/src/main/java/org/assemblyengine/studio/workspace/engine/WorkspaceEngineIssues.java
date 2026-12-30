package org.assemblyengine.studio.workspace.engine;

import java.util.Objects;
import java.util.function.Consumer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.workspace.command.SavedInputFailure;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine.Problem;
import org.jspecify.annotations.Nullable;

/// Owns toolbar selections and the Engine problem shown by the workspace, on the event thread. An
/// unanswered selection belongs to its connection. A reported rejection remains useful across a
/// reconnect until another toolbar choice settles or the Engine accepts that snapshot.
public final class WorkspaceEngineIssues {
  private enum Source {
    STOPPED,
    SAVED_INPUTS,
    SNAPSHOT,
    STARTUP,
    ENGINE,
    NOTICE
  }

  public record SnapshotRequest(StoredInputs.Stored file, long connection) {}

  private record Rejection(SnapshotRequest request, Problem problem) {
    static Rejection from(SnapshotRequest request, Throwable failure) {
      var problem = SavedInputFailure.decode(failure);
      var action =
          problem.input() == null
              ? SavedInputFailure.RETRY_SELECTION
              : SavedInputFailure.changeAction(LanguageServer.SavedInput.SNAPSHOT);
      return new Rejection(
          request,
          new Problem(
              problem.description(),
              null,
              problem.details(),
              action,
              problem.input() == null ? problem.recoveryLabel() : Actions.get(action).name()));
    }
  }

  record Issue<T>(Source source, long connection, @Nullable T evidence, Problem problem) {
    private boolean matches(@Nullable Issue<?> other) {
      return other != null
          && connection == other.connection
          && source == other.source
          && evidence == other.evidence;
    }
  }

  private final LanguageServer language;
  private final @Nullable LanguageServerSession session;
  private final @Nullable LanguageStartup startup;
  private final WorkspaceEngine engines;
  private final boolean demo;
  private @Nullable SnapshotRequest pending;
  private @Nullable Rejection rejected;
  private boolean closed;

  public WorkspaceEngineIssues(
      LanguageServer language,
      @Nullable LanguageStartup startup,
      WorkspaceEngine engines,
      boolean demo) {
    this.language = language;
    session = language instanceof LanguageServerSession live ? live : null;
    this.startup = startup;
    this.engines = engines;
    this.demo = demo;
  }

  public @Nullable String acceptedSnapshotSelector() {
    return language
        .context()
        .map(LanguageContext::snapshot)
        .map(LanguageContext.Input::selector)
        .orElse(null);
  }

  public @Nullable SnapshotRequest beginSnapshot(StoredInputs.Stored file) {
    long connection = language.connectionGeneration();
    reconcile(connection);
    if (!canSelectSnapshot()) return null;
    pending = new SnapshotRequest(file, connection);
    return pending;
  }

  public boolean finishSnapshot(SnapshotRequest request, @Nullable Throwable failure) {
    if (pending != request) return false;
    pending = null;
    var accepted = acceptedSnapshotSelector();
    if (request.connection() != language.connectionGeneration()) return false;
    rejected =
        failure == null || request.file().digest().equals(accepted)
            ? null
            : Rejection.from(request, failure);
    return true;
  }

  private void reconcile(long connection) {
    if (pending != null && pending.connection() != connection) pending = null;
    if (rejected != null && rejected.request().file().digest().equals(acceptedSnapshotSelector()))
      rejected = null;
  }

  private boolean canSelectSnapshot() {
    return !closed && !demo && pending == null && EngineReadiness.accepts(language.state());
  }

  StoredInputs.@Nullable Stored retrySnapshot() {
    reconcile(language.connectionGeneration());
    return rejected != null
            && SavedInputFailure.RETRY_SELECTION.equals(rejected.problem().actionId())
            && canSelectSnapshot()
        ? rejected.request().file()
        : null;
  }

  @Nullable Issue<?> current() {
    if (closed || demo) return null;
    long connection = language.connectionGeneration();
    reconcile(connection);
    var issue = current(connection);
    return connection == language.connectionGeneration() ? issue : null;
  }

  private @Nullable Issue<?> current(long connection) {
    if (session != null
        && language.state() == LanguageServer.State.STOPPED
        && session.connected()) {
      var headline = session.notice().orElse("The engine stopped.");
      var action = "language.restart";
      return new Issue<>(
          Source.STOPPED,
          connection,
          session.exit().orElse(null),
          new Problem(headline, null, null, action, Actions.get(action).name()));
    }
    var saved = language.savedInputFailure().orElse(null);
    if (saved != null) {
      var problem = SavedInputFailure.decode(saved);
      return new Issue<>(
          Source.SAVED_INPUTS,
          connection,
          saved,
          new Problem(
              problem.savedHeadline(),
              null,
              problem.details(),
              problem.recoveryAction(SavedInputFailure.RETRY_SAVED),
              problem.recoveryLabel()));
    }
    if (rejected != null)
      return new Issue<>(Source.SNAPSHOT, connection, rejected, rejected.problem());
    var starting = startup == null ? null : startup.problem();
    if (starting != null) return new Issue<>(Source.STARTUP, connection, starting, starting);
    var engine = engines.problem();
    if (engine != null) return new Issue<>(Source.ENGINE, connection, engine, engine);
    return notice(connection);
  }

  private @Nullable Issue<?> notice(long connection) {
    var notice = session == null ? null : session.problemNotice().orElse(null);
    if (notice == null || notice.details() == null) return null;
    var retry = notice.retry() ? "language.retry-design-checks" : null;
    return new Issue<>(
        Source.NOTICE,
        connection,
        notice,
        new Problem(
            notice.headline(), null, notice.details(), retry, retry == null ? null : "Retry"));
  }

  /// A details button is a promise about the issue that supplied its text. Resolve the same issue
  /// and its recovery again after the modal dialog has yielded to Engine updates.
  @Nullable Runnable recovery(
      Issue<?> shown, ActionContext actions, Consumer<StoredInputs.Stored> chooseSnapshot) {
    if (availableRecovery(shown, actions, chooseSnapshot) == null) return null;
    var inputs = shown.source() == Source.SNAPSHOT ? language.context().orElse(null) : null;
    return () -> {
      // Another chooser can change the inputs while this rejection is still worth reporting.
      if (shown.source() == Source.SNAPSHOT
          && !Objects.equals(inputs, language.context().orElse(null))) return;
      var recover = availableRecovery(shown, actions, chooseSnapshot);
      if (recover != null) recover.run();
    };
  }

  private @Nullable Runnable availableRecovery(
      Issue<?> shown, ActionContext actions, Consumer<StoredInputs.Stored> chooseSnapshot) {
    if (!shown.matches(current())) return null;
    var action = shown.problem().actionId();
    if (action == null) return null;
    if (shown.source() == Source.SNAPSHOT && !canSelectSnapshot()) return null;
    if (SavedInputFailure.RETRY_SELECTION.equals(action)) {
      // The named command can prefer an open connection panel. The problem names a toolbar file.
      var file = retrySnapshot();
      return file == null ? null : () -> chooseSnapshot.accept(file);
    }
    if (actions.unavailableReason(action) != null) return null;
    return switch (action) {
      case SavedInputFailure.RETRY_SAVED -> savedInputRecovery(shown.source());
      case "language.retry-preferences" -> preferenceRecovery(shown.source());
      default -> () -> actions.run(action);
    };
  }

  private @Nullable Runnable savedInputRecovery(Source source) {
    if (source == Source.STARTUP) {
      // Only a startup gives its own issues.
      var starting = Objects.requireNonNull(startup);
      return starting.canRetryContext() ? starting::retryContext : null;
    }
    return session != null && session.canRetrySavedInputs() ? session::retrySavedInputs : null;
  }

  private @Nullable Runnable preferenceRecovery(Source source) {
    if (source == Source.STARTUP) {
      var starting = Objects.requireNonNull(startup);
      return starting.canRetryPreferences() ? starting::retryPreferences : null;
    }
    return engines.canRetryPreferences() ? engines::retryPreferences : null;
  }

  public void close() {
    closed = true;
    pending = null;
    rejected = null;
  }
}
