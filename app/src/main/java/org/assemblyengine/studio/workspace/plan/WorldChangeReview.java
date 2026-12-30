package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Consumer;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.jspecify.annotations.Nullable;

/// The site's one Apply or Roll back review, from the read of what it acts on until it closes.
///
/// One review at a time. A new review replaces an idle one, but never one whose command is running
/// or being rehearsed: that review is brought forward instead. Its target is the one captured when
/// it was asked for, and a later catalog only refreshes its choices.
public final class WorldChangeReview implements AutoCloseable {
  /// Opens a review in place of the window, for tests that have no display.
  public interface Opener {
    Runnable open(
        Path site,
        @Nullable StudioPreferences preferences,
        MutationRuns runs,
        MutationReview.Mode mode,
        @Nullable String target);
  }

  private final FormSlots slots;
  private final Path root;
  private final @Nullable StudioPreferences preferences;
  private final MutationRuns mutations;
  private final WorkspaceEngine engines;
  private final Component parent;
  private final Consumer<MutationPanel> connect;
  private @Nullable Opener opener;
  private Runnable closeReview = () -> {};
  private @Nullable MutationPanel mutation;

  /// @param slots where the review's read waits and its window is kept
  /// @param parent what the review opens over
  /// @param connect gives a new review what it reads from the site and where it reports
  public WorldChangeReview(
      FormSlots slots,
      Path root,
      @Nullable StudioPreferences preferences,
      MutationRuns mutations,
      WorkspaceEngine engines,
      Component parent,
      Consumer<MutationPanel> connect) {
    this.slots = slots;
    this.root = root;
    this.preferences = preferences;
    this.mutations = mutations;
    this.engines = engines;
    this.parent = parent;
    this.connect = connect;
  }

  public static CommandForm form(MutationReview.Mode mode) {
    return mode == MutationReview.Mode.APPLY ? CommandForm.APPLY : CommandForm.ROLLBACK;
  }

  /// Opens the review of `target`, unless a review is busy, which comes forward instead.
  public void open(MutationReview.Mode mode, @Nullable CommandTarget target) {
    var busy = busy();
    if (busy != null) {
      busy.toFront();
      return;
    }
    closeReview.run();
    closeReview = () -> {};
    closeReview =
        opener == null
            ? read(mode, target)
            : opener.open(root, preferences, mutations, mode, target == null ? null : target.id());
  }

  private Runnable read(MutationReview.Mode mode, @Nullable CommandTarget target) {
    var form = form(mode);
    slots.request(
        form,
        target,
        selection -> {
          var panel = new MutationPanel(root, mutations, mode, engines, MutationReview::capture);
          connect.accept(panel);
          panel.openSelection(selection);
          var dialog =
              panel.show(
                  parent,
                  mode == MutationReview.Mode.APPLY ? "Apply plan" : "Roll back an applied change");
          mutation = panel;
          slots.track(
              form,
              FormSlots.Shown.of(dialog),
              () -> {
                if (mutation == panel) mutation = null;
              });
        });
    return () -> slots.close(form);
  }

  /// The review whose command is running or being rehearsed, or null.
  public FormSlots.@Nullable Shown busy() {
    if (mutation == null || !mutation.busyDialog()) return null;
    var apply = slots.shown(CommandForm.APPLY);
    return apply != null ? apply : slots.shown(CommandForm.ROLLBACK);
  }

  /// The review open now, or null.
  public @Nullable MutationPanel panel() {
    return mutation;
  }

  public void openerForTest(Opener opener) {
    this.opener = opener;
  }

  /// Stands in for a review opened in a window.
  public void panelForTest(MutationPanel panel) {
    if (mutation != null && mutation != panel) mutation.close();
    mutation = panel;
    connect.accept(panel);
  }

  /// Closes the review and drops the read it waits for.
  @Override
  public void close() {
    closeReview.run();
    closeReview = () -> {};
    if (mutation != null) {
      mutation.close();
      mutation = null;
    }
  }
}
