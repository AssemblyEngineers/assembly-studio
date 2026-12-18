package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.plan.FormSlots;

/// Says why a site can't close while a command holds it, and offers the way to that command.
///
/// A local command that holds the site is named first, since its run can be opened. A world command
/// is either still running, when its open review can be brought forward, or not confirmed stopped,
/// when only the saved command results can tell what became of it. Nothing here waits: the builder
/// closes again once the command has ended.
final class WorldCloseBlock {
  /// The status bar key of the message, cleared once no world command is active.
  static final String KEY = "close-world";

  private final Path root;
  private final LocalCommandRuns local;
  private final MutationRuns world;
  private final StatusBar status;
  private final Supplier<FormSlots.Shown> runningReview;
  private final Consumer<LocalCommandRuns.Entry> showRun;
  private final Runnable openRecovery;

  /// @param runningReview the Apply or Roll back window whose command is running, or null
  /// @param showRun shows a local command's run in the Run pane
  /// @param openRecovery opens the saved command results
  WorldCloseBlock(
      Path root,
      LocalCommandRuns local,
      MutationRuns world,
      StatusBar status,
      Supplier<FormSlots.Shown> runningReview,
      Consumer<LocalCommandRuns.Entry> showRun,
      Runnable openRecovery) {
    this.root = root;
    this.local = local;
    this.world = world;
    this.status = status;
    this.runningReview = runningReview;
    this.showRun = showRun;
    this.openRecovery = openRecovery;
  }

  /// Says in the status bar what holds the site.
  void show() {
    var holding = local.leaseHolder(root);
    if (holding != null) {
      String text =
          holding.running()
              ? "A local command is still running, so this site can’t close yet."
              : "Studio can’t close this site until it can confirm the local command has stopped.";
      status.problem(KEY, text, "view.runs", "Open run", () -> showLocalRun(holding));
      return;
    }
    var holder = world.leaseHolder(root);
    if (holder.isEmpty() && world.ownership().blocked(root)) {
      status.problem(KEY, "A command is using this site. Wait for it to finish.", null, null, null);
      return;
    }
    boolean running =
        holder
            .map(MutationRuns.Run::running)
            .orElseGet(() -> world.history(root).stream().anyMatch(MutationRuns.Run::running));
    String text =
        running
            ? "A world command is still running, so this site can’t close yet."
            : "Studio can’t close this site until it can confirm the world command has stopped.";
    var dialog = runningReview.get();
    if (running && dialog != null) {
      status.problem(KEY, text, "status.retry", "Show running command", dialog::toFront);
    } else {
      status.problem(
          KEY, text, "server.recovery", "Inspect saved command results", openRecovery::run);
    }
  }

  /// Opens the run of the local command that holds the site, if one does.
  boolean showLocalRun() {
    var holding = local.leaseHolder(root);
    if (holding == null) return false;
    showLocalRun(holding);
    return true;
  }

  private void showLocalRun(LocalCommandRuns.Entry entry) {
    entry.openInRun();
    showRun.accept(entry);
  }
}
