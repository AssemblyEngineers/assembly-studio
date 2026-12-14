package org.assemblyengine.studio.workspace;

import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.swing.JDialog;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Owns a site's command dialogs from the first disk read through disposal. Apply and rollback
/// share one review window. Independent local commands may stay open together.
final class CommandForms implements AutoCloseable {
  interface ReviewOpener {
    Runnable open(
        Path site,
        StudioPreferences preferences,
        MutationRuns runs,
        MutationReview.Mode mode,
        String target);
  }

  private final WorkspaceView workspace;
  private final DemoSite site;
  private final StudioPreferences preferences;
  private final MutationRuns mutations;
  private final CommandFormReads reads;
  private final EnumMap<CommandForm, JDialog> windows = new EnumMap<>(CommandForm.class);
  private ReviewOpener opener = this::openReview;
  private Runnable closeReview = () -> {};
  private MutationPanel mutation;
  private PlanGenerationPanel.Settings lastSettings;
  private LocalCommandRuns.Entry lastPlan;

  CommandForms(
      WorkspaceView workspace,
      DemoSite site,
      StudioPreferences preferences,
      MutationRuns mutations) {
    this.workspace = workspace;
    this.site = site;
    this.preferences = preferences;
    this.mutations = mutations;
    reads = new CommandFormReads(this::snapshot, this::failed);
  }

  /// Capture the accepted inputs on the event thread before reading the filesystem.
  private Callable<CommandDefaults> snapshot() {
    var accepted = site.lsp().context().orElse(null);
    var memory = workspace.siteMemory();
    var state = memory == null ? null : memory.state();
    return () -> CommandDefaults.load(site.root(), preferences, accepted, null, null, state);
  }

  private void failed(Throwable failure, Runnable retry) {
    workspace.showWorkspaceProblem(
        "stored-files",
        "Read saved site files",
        "Studio couldn’t read saved files for " + site.name() + ".",
        failure,
        retry);
  }

  private void request(CommandForm form, String id, Consumer<CommandDefaults> show) {
    reads.request(
        form,
        available -> {
          workspace.statusBar().clearProblem("stored-files");
          var refusal = form.refusal(id, available);
          if (refusal == null) {
            show.accept(form.select(id, available));
          } else if (form.usesPlan()) {
            workspace.planUnavailable(available);
          } else {
            workspace.statusBar().message(refusal);
          }
        });
  }

  void open(CommandForm form, String id) {
    var existing = window(form);
    if (existing == null) {
      // A disposed peer may still have a windowClosed event queued for this slot.
      windows.remove(form);
      request(form, id, defaults -> openLocal(form, defaults));
      return;
    }
    existing.toFront();
    if (id == null) return;
    var panel = (LocalCommandPanel) existing.getContentPane();
    var before = panel.selectedTarget();
    request(
        form,
        id,
        defaults -> {
          if (window(form) != existing) return;
          if (!panel.chooseTarget(before, id, defaults)) {
            workspace
                .statusBar()
                .message(
                    "The open command kept its inputs. Choose the plan or receipt in the form.");
          }
        });
  }

  private LocalCommandPanel openLocal(CommandForm form, CommandDefaults defaults) {
    var root = site.root();
    var runs = workspace.commandRuns();
    var engines = workspace.engines();
    var dialog =
        switch (form) {
          case PLAN -> PlanGenerationPanel.show(workspace, root, runs, engines, defaults);
          case RENDER -> RenderAllPanel.show(workspace, root, runs, engines, defaults);
          case NOTE -> ReceiptNotePanel.show(workspace, root, runs, engines, defaults);
          case CHECK -> CheckEvidencePanel.show(workspace, root, runs, engines, defaults);
          case DRY_RUN ->
              ApplyDryRunPanel.show(workspace, root, preferences, runs, engines, defaults);
          case FETCH ->
              FetchWorldPanel.show(
                  workspace, root, preferences, runs, workspace.siteMemory(), engines, defaults);
          case APPLY, ROLLBACK ->
              throw new IllegalArgumentException("A world change needs a review");
        };
    if (dialog == null) return null;
    track(form, dialog);
    LocalCommandPanel.attachActions(dialog, workspace);
    var panel = (LocalCommandPanel) dialog.getContentPane();
    if (panel instanceof PlanGenerationPanel plan)
      plan.onSubmitted((settings, run) -> {
        lastSettings = settings;
        lastPlan = run;
      });
    if (form == CommandForm.PLAN || form == CommandForm.RENDER)
      panel.bindResultAction(workspace::commandResultAction);
    if (form == CommandForm.FETCH) panel.snapshotInUse(workspace::usesSnapshot);
    return panel;
  }

  PlanGenerationPanel.Settings previousPlan() {
    return lastPlan != null && lastPlan.succeeded() ? lastSettings : null;
  }

  boolean showOpenPlan() {
    var dialog = window(CommandForm.PLAN);
    if (dialog == null) return false;
    dialog.toFront();
    return true;
  }

  void repeatPlan(PlanGenerationPanel.Settings settings) {
    if (showOpenPlan()) return;
    request(
        CommandForm.PLAN,
        null,
        defaults -> {
          var refusal = workspace.unavailableReason("plan.again");
          if (refusal != null) {
            workspace.status(refusal);
            return;
          }
          var form = (PlanGenerationPanel) openLocal(CommandForm.PLAN, defaults);
          if (form == null) return;
          if (!settings.matches(defaults)) {
            workspace.status(
                "The world data changed since the last plan, so check it before planning.");
          } else if (!form.repeat(settings)) {
            workspace.status("Check the plan settings in the form.");
          }
        });
  }

  void refreshFetchSummary() {
    var dialog = window(CommandForm.FETCH);
    if (dialog != null) ((LocalCommandPanel) dialog.getContentPane()).refreshSummary();
  }

  void review(MutationReview.Mode mode, String id) {
    var busy = busyReview();
    if (busy != null) {
      busy.toFront();
      return;
    }
    closeReview.run();
    closeReview = () -> {};
    closeReview = opener.open(site.root(), preferences, mutations, mode, id);
  }

  private Runnable openReview(
      Path root, StudioPreferences prefs, MutationRuns runs, MutationReview.Mode mode, String id) {
    var form = mode == MutationReview.Mode.APPLY ? CommandForm.APPLY : CommandForm.ROLLBACK;
    request(
        form,
        id,
        defaults -> {
          var dialog =
              MutationPanel.show(workspace, root, prefs, runs, mode, workspace.engines(), defaults);
          mutation = (MutationPanel) dialog.getContentPane();
          track(form, dialog);
        });
    return () -> close(form);
  }

  JDialog busyReview() {
    if (mutation == null || !mutation.busyDialog()) return null;
    var apply = window(CommandForm.APPLY);
    return apply != null ? apply : window(CommandForm.ROLLBACK);
  }

  MutationPanel mutation() {
    return mutation;
  }

  void reviewOpener(ReviewOpener opener) {
    this.opener = opener;
  }

  void mutationForTest(MutationPanel panel) {
    mutation = panel;
    panel.siteUses(workspace::siteUses);
  }

  void refresh() {
    var updates = new EnumMap<CommandForm, Consumer<CommandDefaults>>(CommandForm.class);
    windows.forEach((form, dialog) -> {
      if (!dialog.isDisplayable()) return;
      updates.put(
          form,
          defaults -> {
            if (window(form) != dialog) return;
            workspace.statusBar().clearProblem("stored-files");
            if (dialog.getContentPane() instanceof LocalCommandPanel local)
              local.refreshDefaults(defaults);
            else if (dialog.getContentPane() instanceof MutationPanel review)
              review.refreshDefaults(defaults);
          });
    });
    reads.refresh(updates);
  }

  private JDialog window(CommandForm form) {
    var dialog = windows.get(form);
    return dialog != null && dialog.isDisplayable() ? dialog : null;
  }

  private void track(CommandForm form, JDialog dialog) {
    windows.put(form, dialog);
    dialog.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            if (!windows.remove(form, dialog)) return;
            reads.cancel(form);
            if (dialog.getContentPane() == mutation) mutation = null;
          }
        });
  }

  private void close(CommandForm form) {
    reads.cancel(form);
    var dialog = windows.remove(form);
    if (dialog == null) return;
    if (dialog.getContentPane() instanceof LocalCommandPanel local) local.close();
    else if (dialog.getContentPane() instanceof MutationPanel review) {
      review.close();
      mutation = null;
    }
    dialog.dispose();
  }

  @Override
  public void close() {
    reads.close();
    closeReview.run();
    closeReview = () -> {};
    for (var form : CommandForm.values()) close(form);
  }
}
