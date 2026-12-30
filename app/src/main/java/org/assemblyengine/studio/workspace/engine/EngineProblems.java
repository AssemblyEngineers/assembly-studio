package org.assemblyengine.studio.workspace.engine;

import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.SavedInputFailure;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// The engine's problem in the status bar: its headline, its details, and the recovery it offers.
///
/// [WorkspaceEngineIssues] decides which problem is current. A recovery offered here is resolved
/// again when the builder takes it, so a button shown for one problem never acts on another.
public final class EngineProblems {
  private static final String DETAILS = "language.problem-details";

  private final WorkspaceEngineIssues issues;
  private final StatusBar status;
  private final WorkspaceProblems problems;
  private final ActionContext actions;
  private final Consumer<StoredInputs.Stored> chooseSnapshot;
  private final Supplier<@Nullable LanguageConnectionPanel> connection;

  /// @param problems shows a problem's details, with its recovery
  /// @param actions runs a recovery that is a window command, and says why one can't run
  /// @param chooseSnapshot chooses a refused world snapshot again
  /// @param connection the open Engine connection window, or null, whose own choice a retry prefers
  public EngineProblems(
      WorkspaceEngineIssues issues,
      StatusBar status,
      WorkspaceProblems problems,
      ActionContext actions,
      Consumer<StoredInputs.Stored> chooseSnapshot,
      Supplier<@Nullable LanguageConnectionPanel> connection) {
    this.issues = issues;
    this.status = status;
    this.problems = problems;
    this.actions = actions;
    this.chooseSnapshot = chooseSnapshot;
    this.connection = connection;
  }

  public void bind(CommandBindings commands) {
    commands.bind(DETAILS, this::showDetails, this::detailsReason);
    commands.bind(
        SavedInputFailure.RETRY_SELECTION,
        () -> {
          var retry = selectionRetry();
          if (retry != null) retry.run();
        },
        () -> selectionRetry() == null ? "No saved-file selection is ready to retry." : null);
  }

  /// Shows the current problem in the status bar, or clears it.
  public void refresh() {
    var issue = issues.current();
    if (issue == null) {
      status.persistentProblem("engine", null, null, null, null);
      return;
    }
    var problem = issue.problem();
    if (problem.details() != null) {
      status.persistentProblem(
          "engine", problem.headline(), DETAILS, "Details", () -> actions.run(DETAILS));
    } else {
      status.persistentProblem(
          "engine",
          problem.headline(),
          problem.actionId(),
          problem.actionLabel(),
          issues.recovery(issue, actions, chooseSnapshot));
    }
  }

  private void showDetails() {
    var issue = issues.current();
    if (issue == null) return;
    var problem = issue.problem();
    var details = problem.details();
    if (details == null) return;
    var headline =
        problem.reason() == null ? problem.headline() : problem.headline() + " " + problem.reason();
    problems.details(
        "Engine problem details",
        headline,
        details,
        problem.actionId(),
        problem.actionLabel(),
        issues.recovery(issue, actions, chooseSnapshot));
  }

  private @Nullable String detailsReason() {
    var issue = issues.current();
    return issue != null && issue.problem().details() != null
        ? null
        : "No engine problem has details.";
  }

  private @Nullable Runnable selectionRetry() {
    var panel = connection.get();
    if (panel != null && panel.canRetrySelection()) return panel::retrySelection;
    var file = issues.retrySnapshot();
    return file == null ? null : () -> chooseSnapshot.accept(file);
  }
}
