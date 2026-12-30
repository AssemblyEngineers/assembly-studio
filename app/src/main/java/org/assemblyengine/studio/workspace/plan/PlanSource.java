package org.assemblyengine.studio.workspace.plan;

import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.SavedInputFailure;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.jspecify.annotations.Nullable;

/// Source-check precedence shared by the toolbar and Create plan dispatch. Saved-input failures
/// supply the recovery choice, and this rule decides when the design check needs it.
public record PlanSource(Check check, boolean errors, @Nullable String unsettled) {
  static final String FIX_DESIGN_ERRORS = "Fix design errors before creating a plan.";
  public static final String CHECK_BEFORE_PLAN = "Wait for the engine to check your last change.";
  static final String CHECK_STOPPED_RETRY =
      "The engine stopped before it checked your last change. Retry the check, or edit the design"
          + " to check it again.";
  static final String CHECK_STOPPED_EDIT =
      "The engine stopped before it checked your last change. Edit the design to check it again.";
  static final String PLAN_NEEDS_ENGINE =
      "The engine is stopped. Restart it before creating a plan.";

  public enum Check {
    AVAILABLE(null),
    STARTING(EngineReadiness.STARTING),
    STOPPED(PLAN_NEEDS_ENGINE);

    private final @Nullable String reason;

    Check(@Nullable String reason) {
      this.reason = reason;
    }
  }

  /// A site whose engine was never started can still open the form to choose its settings.
  public static Check check(LanguageServer language) {
    if (EngineReadiness.stopped(language)) return Check.STOPPED;
    return language.state() == LanguageServer.State.RELOADING ? Check.STARTING : Check.AVAILABLE;
  }

  public static PlanSource read(LanguageServer language) {
    var check = check(language);
    boolean errors = hasErrors(language);
    // Editing can hide an old error before there is a check of the replacement.
    var unsettled =
        check == Check.AVAILABLE && !errors && language.holdingBackErrors()
            ? checkBeforePlan(language)
            : null;
    return new PlanSource(check, errors, unsettled);
  }

  public static boolean hasErrors(LanguageServer language) {
    return language.diagnostics().stream().anyMatch(SolveStanding::designError);
  }

  public @Nullable String createRefusal() {
    if (check.reason != null) return check.reason;
    return errors ? FIX_DESIGN_ERRORS : unsettled;
  }

  /// Keep an expected toolbar step in place with its reason while the check catches up.
  public @Nullable String toolbarWait(CommandFlow flow) {
    if (flow.next().contains(CommandFlow.PLAN) || errors && flow.planWaitsForCorrections())
      return createRefusal();
    // An unavailable check takes precedence over the errors it has yet to check again.
    return errors ? check.reason : null;
  }

  private static String checkBeforePlan(LanguageServer language) {
    // A check after restart cannot clear earlier errors until the saved inputs have been chosen.
    var refused =
        language.selectingSavedInputs() ? null : language.savedInputFailure().orElse(null);
    if (refused != null) return savedInputsBeforePlan(refused);
    var unchosen = language.unchosenSavedInput().orElse(null);
    if (unchosen != null) return unchosenBeforePlan(unchosen);
    if (language.checkingDesign()) return CHECK_BEFORE_PLAN;
    return language
        .checkStop()
        .map(stop -> stop.retry() ? CHECK_STOPPED_RETRY : CHECK_STOPPED_EDIT)
        .orElse(CHECK_BEFORE_PLAN);
  }

  private static String unchosenBeforePlan(LanguageServer.SavedInput input) {
    var name =
        switch (input) {
          case SNAPSHOT -> "world snapshot";
          case BLOCK_LIST -> "block list";
        };
    return "No "
        + name
        + " is chosen. Use "
        + Actions.get(SavedInputFailure.changeAction(input)).name()
        + " so the engine can check your last change.";
  }

  private static String savedInputsBeforePlan(Throwable refused) {
    var problem = SavedInputFailure.decode(refused);
    return problem.savedHeadline()
        + " Use "
        + Actions.get(problem.recoveryAction(SavedInputFailure.RETRY_SAVED)).name()
        + " so the engine can check your last change.";
  }
}
