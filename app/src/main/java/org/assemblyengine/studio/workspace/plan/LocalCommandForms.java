package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BiConsumer;
import javax.swing.JDialog;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.ReceiptNotePanel;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.ApplyDryRunPanel;
import org.jspecify.annotations.Nullable;

/// The site's Render, Note, Check, Dry run and Fetch forms. Each kind has one window, and several
/// kinds may stay open together.
///
/// A form's target is captured when it opens. A later catalog, selection or snapshot refreshes the
/// form's choices, but never changes what an open Render acts on. A target chosen for a form
/// already open is offered to it, and the form keeps its inputs if the person changed them.
public final class LocalCommandForms {
  /// What the window gives a new form's window, since the menus and the run list are its own.
  public interface Connection {
    /// Gives the form's window the menus' actions, the site's servers and where it reports.
    void connect(CommandForm form, JDialog dialog);

    /// Shows a short outcome in the status bar.
    void message(String text);
  }

  private final FormSlots slots;
  private final Path root;
  private final @Nullable StudioPreferences preferences;
  private final LocalCommandRuns runs;
  private final WorkspaceEngine engines;
  private final @Nullable SiteMemory memory;
  private final @Nullable LocalScene scene;
  private final Component parent;
  private final Connection connection;
  private @Nullable BiConsumer<CommandForm, CommandDefaults> openerForTest;

  /// @param slots where each form's read waits and its window is kept
  /// @param memory the site's remembered state, or null for a site that keeps none
  /// @param scene the local site's world scene, whose archives Render offers, or null for a demo
  ///   site
  /// @param parent what the forms open over
  public LocalCommandForms(
      FormSlots slots,
      Path root,
      @Nullable StudioPreferences preferences,
      LocalCommandRuns runs,
      WorkspaceEngine engines,
      @Nullable SiteMemory memory,
      @Nullable LocalScene scene,
      Component parent,
      Connection connection) {
    this.slots = slots;
    this.root = root;
    this.preferences = preferences;
    this.runs = runs;
    this.engines = engines;
    this.memory = memory;
    this.scene = scene;
    this.parent = parent;
    this.connection = connection;
  }

  /// Opens `form` on `target`, or offers `target` to the form already open.
  ///
  /// @param target what the form acts on, captured now, or null for the form's own choice
  public void open(CommandForm form, @Nullable CommandTarget target) {
    var existing = slots.shown(form);
    if (existing == null) {
      // A disposed peer may still have a windowClosed event queued for this slot.
      slots.forgetClosed(form);
      slots.request(
          form,
          target,
          selection -> {
            if (openerForTest == null) show(form, selection);
            else openerForTest.accept(form, selection.choices());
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
          // A read of a chosen target carries it, or refuses and never gets here.
          var chosen = Objects.requireNonNull(selection.target());
          if (!panel.chooseTarget(before, chosen, selection.choices()))
            connection.message(
                "The open command kept its inputs. Choose the plan or applied change in the form.");
        });
  }

  private void show(CommandForm form, CommandForm.Selection selection) {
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
    if (dialog == null) return;
    slots.track(form, FormSlots.Shown.of(dialog), () -> {});
    connection.connect(form, dialog);
  }

  /// Shows the open Fetch form what the site's world snapshots are now.
  public void refreshFetchSummary() {
    var shown = slots.shown(CommandForm.FETCH);
    if (shown != null) ((LocalCommandPanel) shown.content()).refreshSummary();
  }

  public void openerForTest(BiConsumer<CommandForm, CommandDefaults> opener) {
    openerForTest = opener;
  }
}
