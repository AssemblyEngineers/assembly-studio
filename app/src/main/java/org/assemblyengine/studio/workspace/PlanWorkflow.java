package org.assemblyengine.studio.workspace;

import java.util.Optional;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;

/// Carries one explicit Repeat request through saving, checking and opening the plan form on the
/// event thread. CommandForms owns the defaults read and the lifetime of each dialog.
final class PlanWorkflow {
  sealed interface PlanDecision {
    enum Next implements PlanDecision {
      PROCEED,
      SOLVE
    }

    record Refused(String reason) implements PlanDecision {}
  }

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
      Optional<LanguageContext> context) {}

  private static final class Repeat {
    private final Subject subject;
    private final PlanGenerationPanel.Settings settings;
    private Step step = Step.SAVING;

    Repeat(Subject subject, PlanGenerationPanel.Settings settings) {
      this.subject = subject;
      this.settings = settings;
    }
  }

  private final WorkspaceView workspace;
  private final CommandForms forms;
  private final LanguageServer language;
  private Repeat pending;

  PlanWorkflow(WorkspaceView workspace, CommandForms forms, LanguageServer language) {
    this.workspace = workspace;
    this.forms = forms;
    this.language = language;
  }

  void create() {
    pending = null;
    if (workspace.proceedToPlan(() -> true)) forms.open(CommandForm.PLAN, null);
  }

  void repeat() {
    var subject = subject();
    // During a defaults read a second request can replace the first, including after a read
    // failure. Neither a save nor an opening form should start a second copy of the workflow.
    if (pending != null && pending.subject.equals(subject) && pending.step != Step.READING_DEFAULTS)
      return;
    pending = null;
    if (!workspace.proceedToPlan(() -> true) || forms.showOpenPlan()) return;

    var settings = forms.previousPlan();
    if (settings == null) {
      forms.open(CommandForm.PLAN, null);
      workspace.status("Make a plan here once. Later plans can reuse its settings.");
      return;
    }
    var editor = workspace.editorPanel();
    boolean save = editor.hasUnsavedDesignFiles();
    if (save && editor.fileOperationBlocked()) return;
    var repeat = new Repeat(subject, settings);
    pending = repeat;
    if (save) editor.saveDesignFiles(outcome -> saved(repeat, outcome));
    else readWhenChecked(repeat);
  }

  private void saved(Repeat repeat, EditorPanel.SaveOutcome outcome) {
    if (outcome.result() == SaveResult.SAVED && !workspace.editorPanel().hasUnsavedDesignFiles()) {
      readWhenChecked(repeat);
    } else if (proceed(repeat)) {
      readDefaults(repeat, "A design file was not saved, so check the plan in the form.");
    }
  }

  private void readWhenChecked(Repeat repeat) {
    // A save requests a source check. Last settings are not permission to race that check.
    if (language.checkingDesign()) {
      if (proceed(repeat)) repeat.step = Step.CHECKING;
    } else if (admit(repeat)) {
      readDefaults(repeat, null);
    }
  }

  private void readDefaults(Repeat repeat, String reviewReason) {
    repeat.step = Step.READING_DEFAULTS;
    forms.readRepeatDefaults(defaults -> openRepeat(repeat, defaults, reviewReason));
  }

  void languageChanged() {
    var repeat = pending;
    if (repeat != null && repeat.step == Step.CHECKING) readWhenChecked(repeat);
  }

  private void openRepeat(Repeat repeat, CommandDefaults defaults, String reviewReason) {
    try {
      if (!(reviewReason == null ? admit(repeat) : proceed(repeat)) || forms.showOpenPlan()) return;
      repeat.step = Step.OPENING_FORM;
      var form = forms.openPlan(defaults, null);
      if (reviewReason != null) {
        if (proceed(repeat)) workspace.status(reviewReason);
        else form.dismiss();
      } else if (!repeat.settings.matches(defaults)) {
        reviewRepeat(
            repeat,
            form,
            "The world data changed since the last plan, so check it before planning.");
      } else if (!form.repeat(repeat.settings, () -> admit(repeat))) {
        reviewRepeat(repeat, form, "Check the plan settings in the form.");
      }
    } finally {
      if (pending == repeat) pending = null;
    }
  }

  private void reviewRepeat(Repeat repeat, PlanGenerationPanel form, String message) {
    if (admit(repeat)) workspace.status(message);
    else form.dismiss();
  }

  private boolean admit(Repeat repeat) {
    // Observe readiness first. A check can publish its result while the plan decision is read.
    boolean unchecked = language.checkingDesign() || !language.checkedWithChosenInputs();
    if (!proceed(repeat)) return false;
    var stop = language.checkStop().orElse(null);
    if (stop != null || unchecked || language.checkingDesign()) {
      pending = null;
      workspace.statusBar().message(stop == null ? PlanSource.CHECK_BEFORE_PLAN : stop.sentence());
      return false;
    }
    if (!workspace.editorPanel().hasUnsavedDesignFiles()) return true;
    pending = null;
    workspace.statusBar().message("Save the design before creating a plan.");
    return false;
  }

  private boolean proceed(Repeat repeat) {
    if (!current(repeat)) return false;
    if (workspace.proceedToPlan(() -> current(repeat))) return pending == repeat;
    if (pending == repeat) pending = null;
    return false;
  }

  private boolean current(Repeat repeat) {
    if (pending != repeat) return false;
    if (repeat.subject.equals(subject())) return true;
    pending = null;
    workspace
        .statusBar()
        .message("The design or world data changed. Use Create plan to review the current inputs.");
    return false;
  }

  private Subject subject() {
    return new Subject(
        workspace.editorPanel().designEditGeneration(),
        language.designSourceRevision(),
        language.connectionGeneration(),
        language.chosenContext());
  }

  void close() {
    pending = null;
  }
}
