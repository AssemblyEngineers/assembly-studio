package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.DesignDocuments;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.plan.FinishedPlans;
import org.assemblyengine.studio.workspace.plan.PlanForm;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanSource;
import org.assemblyengine.studio.workspace.plan.PlanStanding;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.jspecify.annotations.Nullable;

/// Owns a window's requests to make a plan, from the decision whether one can be made through what
/// follows its result. The window supplies facts and displays; this decides.
///
/// Each request and each result stays attached to what it was made for:
///
/// - A Repeat request carries the design and world data it approved through saving, checking and
///   opening the form. If they change, the request ends and says so.
/// - A request refused because a solve is needed waits for the solve on its engine connection, then
///   offers the same request again. It never starts a plan on its own.
/// - A finished run opens the plan it made, never the current one, and says when the design has
///   changed since the run began.
/// - After [#close], every late callback is dropped.
///
/// PlanForm owns the defaults read and the form's window, and FormSlots their lifetimes.
final class PlanWorkflow {
  sealed interface PlanDecision {
    enum Next implements PlanDecision {
      PROCEED,
      SOLVE
    }

    record Refused(String reason) implements PlanDecision {}
  }

  /// The two ways a person asks for a plan, which a continuation offers again as they were asked.
  enum Request {
    CREATE,
    REPEAT
  }

  // An edit can remove the need for a solve as well as a solve can, so this claims neither.
  static final String AFTER_SOLVE =
      "The design no longer needs a solve. You can create the plan now.";
  static final String CHANGED_SINCE_RUN =
      "The design changed after this plan started, so it shows the design as it was then. Create a"
          + " plan again to include the changes.";

  private enum Step {
    SAVING,
    CHECKING,
    READING_DEFAULTS,
    OPENING_FORM
  }

  /// Saving can advance the check without changing the source approved by this request.
  private record Subject(
      long editorRevision,
      long sourceRevision,
      long connection,
      Optional<LanguageContext> context) {
    /// Whether the design source differs from `later`. Revisions restart with a new connection, so
    /// across one nothing is known and nothing is claimed.
    boolean designChangedBy(Subject later) {
      return connection == later.connection
          && (editorRevision != later.editorRevision || sourceRevision != later.sourceRevision);
    }
  }

  private static final class Repeat {
    private final Subject subject;
    private final PlanGenerationPanel.Settings settings;
    private Step step = Step.SAVING;

    Repeat(Subject subject, PlanGenerationPanel.Settings settings) {
      this.subject = subject;
      this.settings = settings;
    }
  }

  /// A request that a solve stopped, waiting on the connection that reported the solve.
  private record AfterSolve(Request request, long connection) {}

  /// What the window answers before the plan's own facts, since command availability is its job.
  interface Preparation {
    /// Why no plan can be made now, whatever the design, or null.
    @Nullable String planPreparationReason();
  }

  private final LanguageServer language;
  private final PendingSolves pendingSolves;
  private final DesignDocuments editor;
  private final SiteInputs inputs;
  private final PlanStanding standing;
  private final SolveCommands solves;
  private final FinishedPlans finishedPlans;
  private final PlanForm form;
  private final StatusBar status;
  private final Preparation preparation;
  // Runs are identities. A run this window never saw start has no subject, and says nothing.
  private final Map<LocalCommandRuns.Entry, Subject> started = new WeakHashMap<>();
  private @Nullable Repeat pending;
  private @Nullable AfterSolve afterSolve;
  // The settings of the last run submitted from the form, which Repeat reuses once it succeeded.
  private PlanGenerationPanel.@Nullable Settings lastSettings;
  private LocalCommandRuns.@Nullable Entry lastPlan;
  private boolean closed;

  /// Each part is one thing a request reads or changes on its way to a plan.
  ///
  /// @param editor the design files a Repeat saves first, and whose edits a request is made for
  /// @param inputs whether the site is trusted
  /// @param standing the saved plans, which a new plan is weighed against
  /// @param solves starts the solve a plan waits for
  /// @param finishedPlans opens the plan a finished run made
  /// @param form the plan form, which this opens and whose defaults it reads
  PlanWorkflow(
      LanguageServer language,
      PendingSolves pendingSolves,
      DesignDocuments editor,
      SiteInputs inputs,
      PlanStanding standing,
      SolveCommands solves,
      FinishedPlans finishedPlans,
      PlanForm form,
      StatusBar status,
      Preparation preparation) {
    this.language = language;
    this.pendingSolves = pendingSolves;
    this.editor = editor;
    this.inputs = inputs;
    this.standing = standing;
    this.solves = solves;
    this.finishedPlans = finishedPlans;
    this.form = form;
    this.status = status;
    this.preparation = preparation;
  }

  /// Whether a plan can be made now, or what comes first. Window-level refusals come before a
  /// solve, and a solve before the comparison with saved plans.
  PlanDecision decision() {
    var refusal = preparation.planPreparationReason();
    if (refusal != null) return new PlanDecision.Refused(refusal);
    // A solve is an available next action, but it terminates this request to create a plan.
    if (pendingSolves.any()) return PlanDecision.Next.SOLVE;
    refusal = standing.freshness().createRefusal(editor.hasUnsavedDesignFiles(), inputs.trusted());
    return refusal == null ? PlanDecision.Next.PROCEED : new PlanDecision.Refused(refusal);
  }

  void bind(CommandBindings commands) {
    commands.bind("plan.again", this::create, this::unavailableReason);
    commands.bind("plan.repeat", this::repeat, this::unavailableReason);
  }

  /// Why Create plan and Repeat are unavailable, or null.
  @Nullable String unavailableReason() {
    return decision() instanceof PlanDecision.Refused refused ? refused.reason() : null;
  }

  void create() {
    pending = null;
    if (proceed(Request.CREATE, () -> true)) form.open(this::submitted);
  }

  void repeat() {
    var subject = subject();
    // During a defaults read a second request can replace the first, including after a read
    // failure. Neither a save nor an opening form should start a second copy of the workflow.
    if (pending != null && pending.subject.equals(subject) && pending.step != Step.READING_DEFAULTS)
      return;
    pending = null;
    if (!proceed(Request.REPEAT, () -> true) || form.raise()) return;

    var settings = previousSettings();
    if (settings == null) {
      form.open(this::submitted);
      status.message("Make a plan here once. Later plans can reuse its settings.");
      return;
    }
    boolean save = editor.hasUnsavedDesignFiles();
    if (save && editor.fileOperationBlocked()) return;
    var repeat = new Repeat(subject, settings);
    pending = repeat;
    if (save) editor.saveDesignFiles(outcome -> saved(repeat, outcome));
    else readWhenChecked(repeat);
  }

  /// Says why `request` cannot go ahead, or returns true when it can. A refusal for a solve offers
  /// the solve and waits for it, so the same request can be offered once the design is solved.
  private boolean proceed(Request request, BooleanSupplier current) {
    return switch (decision()) {
      case PlanDecision.Next.PROCEED -> {
        boolean admitted = current.getAsBoolean();
        // A request that goes ahead supersedes one still waiting for a solve.
        if (admitted) afterSolve = null;
        yield admitted;
      }
      case PlanDecision.Next.SOLVE -> {
        if (current.getAsBoolean()) {
          afterSolve = new AfterSolve(request, language.connectionGeneration());
          solves.offerForPlan(pendingSolves.blockingPlan(), this::solveForPlan);
        }
        yield false;
      }
      case PlanDecision.Refused refused -> {
        if (current.getAsBoolean()) status.message(refused.reason());
        yield false;
      }
    };
  }

  private void saved(Repeat repeat, EditorPanel.SaveOutcome outcome) {
    if (outcome.result() == SaveResult.SAVED && !editor.hasUnsavedDesignFiles()) {
      readWhenChecked(repeat);
    } else if (proceed(repeat)) {
      readDefaults(repeat, reviewAfter(outcome));
    }
  }

  /// Why Repeat stops at the form after a save that did not finish.
  static String reviewAfter(EditorPanel.SaveOutcome outcome) {
    if (outcome.completion() == EditorPanel.SaveCompletion.NOT_PAINTED)
      // A save that could not paint always has its reason.
      return Objects.requireNonNull(outcome.error()).getMessage() + " Check the plan in the form.";
    return "A design file was not saved, so check the plan in the form.";
  }

  private void readWhenChecked(Repeat repeat) {
    // A save requests a source check. Last settings are not permission to race that check.
    if (language.checkingDesign()) {
      if (proceed(repeat)) repeat.step = Step.CHECKING;
    } else if (admit(repeat)) {
      readDefaults(repeat, null);
    }
  }

  private void readDefaults(Repeat repeat, @Nullable String reviewReason) {
    repeat.step = Step.READING_DEFAULTS;
    form.readDefaults(defaults -> openRepeat(repeat, defaults, reviewReason));
  }

  /// Runs after the engine reports anything: a Repeat waiting for its check goes on, and a request
  /// waiting for a solve is offered again once nothing needs one.
  void languageChanged() {
    if (closed) return;
    var repeat = pending;
    if (repeat != null && repeat.step == Step.CHECKING) readWhenChecked(repeat);
    continueAfterSolve();
  }

  private void continueAfterSolve() {
    var waiting = afterSolve;
    if (waiting == null) return;
    if (waiting.connection() != language.connectionGeneration()) {
      afterSolve = null;
      return;
    }
    // A refusal can be the review that holds the solve's result, so the request keeps waiting
    // until the design is solved and ready. Selection plays no part: a solve is of the design.
    if (decision() != PlanDecision.Next.PROCEED) return;
    afterSolve = null;
    status.message(
        AFTER_SOLVE,
        CommandFlow.PLAN,
        "Create plan",
        () -> {
          if (waiting.request() == Request.REPEAT) repeat();
          else create();
        });
  }

  /// Starts the solve a plan needs, and waits for it to offer the plan again.
  void solveForPlan(List<String> elements) {
    if (closed) return;
    afterSolve = new AfterSolve(Request.CREATE, language.connectionGeneration());
    solves.solveForPlan(elements);
  }

  /// Notes a run submitted from the plan form, whichever request opened it.
  void submitted(PlanGenerationPanel.Settings settings, LocalCommandRuns.Entry run) {
    lastSettings = settings;
    lastPlan = run;
    started(run);
  }

  private PlanGenerationPanel.@Nullable Settings previousSettings() {
    return lastPlan != null && lastPlan.succeeded() ? lastSettings : null;
  }

  /// Notes what a Create plan run started from, the first time this window sees it.
  void started(LocalCommandRuns.Entry run) {
    if (!closed && run.running()) started.putIfAbsent(run, subject());
  }

  /// Acts on the result of a finished Create plan run, when its form hands it off or the person
  /// opens it. Any other run is left alone.
  void followUp(LocalCommandRuns.Entry run) {
    var report = run.report();
    if (closed || report == null || !(report.observation() instanceof CommandReport.Plan plan))
      return;
    switch (plan.result()) {
      case PlanEvents.Refused refused when refused.needsSolve() ->
          solveForPlan(refused.solveElements());
      case PlanEvents.Finished finished -> {
        var then = started.get(run);
        boolean changed = then != null && then.designChangedBy(subject());
        finishedPlans.planFinished(
            finished, run.planConfirmation(), changed ? CHANGED_SINCE_RUN : null);
      }
      default -> {}
    }
  }

  private void openRepeat(Repeat repeat, CommandDefaults defaults, @Nullable String reviewReason) {
    try {
      if (!(reviewReason == null ? admit(repeat) : proceed(repeat)) || form.raise()) return;
      repeat.step = Step.OPENING_FORM;
      var shown = form.show(defaults, this::submitted);
      if (reviewReason != null) {
        if (proceed(repeat)) status.message(reviewReason);
        else shown.dismiss();
      } else if (!repeat.settings.matches(defaults)) {
        reviewRepeat(
            repeat,
            shown,
            "The world data changed since the last plan, so check it before planning.");
      } else if (!shown.repeat(repeat.settings, () -> admit(repeat))) {
        reviewRepeat(repeat, shown, "Check the plan settings in the form.");
      }
    } finally {
      if (pending == repeat) pending = null;
    }
  }

  private void reviewRepeat(Repeat repeat, PlanGenerationPanel form, String message) {
    if (admit(repeat)) status.message(message);
    else form.dismiss();
  }

  private boolean admit(Repeat repeat) {
    // Observe readiness first. A check can publish its result while the plan decision is read.
    boolean unchecked = language.checkingDesign() || !language.checkedWithChosenInputs();
    if (!proceed(repeat)) return false;
    var stop = language.checkStop().orElse(null);
    if (stop != null || unchecked || language.checkingDesign()) {
      pending = null;
      status.message(stop == null ? PlanSource.CHECK_BEFORE_PLAN : stop.sentence());
      return false;
    }
    if (!editor.hasUnsavedDesignFiles()) return true;
    pending = null;
    status.message("Save the design before creating a plan.");
    return false;
  }

  private boolean proceed(Repeat repeat) {
    if (!current(repeat)) return false;
    if (proceed(Request.REPEAT, () -> current(repeat))) return pending == repeat;
    if (pending == repeat) pending = null;
    return false;
  }

  private boolean current(Repeat repeat) {
    if (closed || pending != repeat) return false;
    if (repeat.subject.equals(subject())) return true;
    pending = null;
    status.message(
        "The design or world data changed. Use Create plan to review the current inputs.");
    return false;
  }

  private Subject subject() {
    return new Subject(
        editor.designEditGeneration(),
        language.designSourceRevision(),
        language.connectionGeneration(),
        language.chosenContext());
  }

  /// Ends every request and drops every result still to arrive. The window calls this before it
  /// releases the editor and language session the requests read.
  void close() {
    closed = true;
    pending = null;
    afterSolve = null;
    started.clear();
  }
}
