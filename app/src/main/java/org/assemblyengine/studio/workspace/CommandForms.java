package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.util.function.BiConsumer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.StatusBar;

/// Owns a site's command dialogs from the first disk read through disposal. Apply and rollback
/// share one review window. Independent local commands may stay open together.
///
/// A form's target is captured when it opens: a later catalog, selection or snapshot refreshes the
/// form's choices, but never changes what an open Apply, Roll back or Render acts on.
final class CommandForms {
  /// What the window answers about its commands, since their targets and availability are its job.
  interface Commands {
    /// The target `id` names for `form` now, or null for no id.
    CommandTarget target(CommandForm form, String id);

    /// Opens what a finished command made, as the run list does.
    void openResult(LocalCommandRuns.Entry run);
  }

  private final DemoSite site;
  private final StudioPreferences preferences;
  private final LocalCommandRuns runs;
  private final WorkspaceEngine engines;
  private final SiteMemory memory;
  private final SiteInputs inputs;
  private final LocalScene scene;
  private final ServerCommands servers;
  private final StatusBar status;
  private final Component parent;
  private final ActionContext actions;
  private final Commands commands;
  private final FormSlots slots;
  private BiConsumer<CommandForm, CommandDefaults> localOpener;

  /// Seven kinds of form read and report to the parts below, and each part is one of them. They
  /// were reached through the window before, so the list is the honest size of what forms touch.
  ///
  /// @param memory the site's remembered state, or null for a site that keeps none
  /// @param scene the local site's world scene, or null for a demo site
  /// @param parent what the forms open over
  /// @param actions runs a command as the menus do, and says why one can't run
  CommandForms(
      DemoSite site,
      StudioPreferences preferences,
      LocalCommandRuns runs,
      WorkspaceEngine engines,
      SiteMemory memory,
      SiteInputs inputs,
      LocalScene scene,
      ServerCommands servers,
      StatusBar status,
      FormSlots slots,
      Component parent,
      ActionContext actions,
      Commands commands) {
    this.site = site;
    this.preferences = preferences;
    this.runs = runs;
    this.engines = engines;
    this.memory = memory;
    this.inputs = inputs;
    this.scene = scene;
    this.servers = servers;
    this.status = status;
    this.slots = slots;
    this.parent = parent;
    this.actions = actions;
    this.commands = commands;
  }

  void open(CommandForm form, String id) {
    openTarget(form, commands.target(form, id));
  }

  void openTarget(CommandForm form, CommandTarget target) {
    var existing = slots.shown(form);
    if (existing == null) {
      // A disposed peer may still have a windowClosed event queued for this slot.
      slots.forgetClosed(form);
      slots.request(
          form,
          target,
          selection -> {
            if (localOpener == null) openLocal(form, selection);
            else localOpener.accept(form, selection.choices());
          });
      return;
    }
    existing.toFront();
    if (target == null) return;
    var panel = (LocalCommandPanel) existing.content();
    long before = panel.targetRevision();
    slots.request(
        form,
        target,
        selection -> {
          if (slots.shown(form) != existing) return;
          if (!panel.chooseTarget(before, selection.target(), selection.choices()))
            status.message(
                "The open command kept its inputs. Choose the plan or receipt in the form.");
        });
  }

  private LocalCommandPanel openLocal(CommandForm form, CommandForm.Selection selection) {
    var root = site.root();
    var defaults = selection.choices();
    var dialog =
        switch (form) {
          case RENDER ->
              RenderAllPanel.show(
                  parent,
                  root,
                  runs,
                  engines,
                  selection,
                  scene == null ? null : scene.archiveChoices());
          case NOTE -> ReceiptNotePanel.show(parent, root, runs, engines, selection);
          case CHECK -> CheckEvidencePanel.show(parent, root, runs, engines, selection);
          case DRY_RUN ->
              ApplyDryRunPanel.show(parent, root, preferences, runs, engines, selection);
          case FETCH ->
              FetchWorldPanel.show(parent, root, preferences, runs, memory, engines, defaults);
          case APPLY, ROLLBACK ->
              throw new IllegalArgumentException("A world change needs a review");
          case PLAN -> throw new IllegalArgumentException("Planning has its own form");
        };
    if (dialog == null) return null;
    slots.track(form, FormSlots.Shown.of(dialog), () -> {});
    LocalCommandPanel.attachActions(dialog, actions, memory, servers::recover);
    var panel = (LocalCommandPanel) dialog.getContentPane();
    if (form == CommandForm.RENDER) panel.bindResultAction(commands::openResult);
    if (form == CommandForm.FETCH) panel.snapshotInUse(inputs::usesSnapshot);
    return panel;
  }

  void refreshFetchSummary() {
    var shown = slots.shown(CommandForm.FETCH);
    if (shown != null) ((LocalCommandPanel) shown.content()).refreshSummary();
  }

  void localOpener(BiConsumer<CommandForm, CommandDefaults> opener) {
    localOpener = opener;
  }
}
