package org.assemblyengine.studio.workspace.run;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.jspecify.annotations.Nullable;

/// Follows the site's local commands and world changes as they start, report and end, and tells the
/// window what each change means for it.
///
/// The run histories outlive the window and report from their own threads. Each report is carried
/// to the event thread and dropped once the window has closed. A finished fetch is reported once,
/// including one that ended before this window opened, which counts as reported already.
public final class CommandRunFollowing {
  /// What the window updates as the site's runs change, in this order.
  public interface Updates {
    /// The site's Create plan runs, running or finished, which the plan workflow notes as it sees
    /// them start.
    void planRuns(List<LocalCommandRuns.Entry> runs);

    /// A local run started, reported progress or ended.
    ///
    /// @param history the site's runs, newest first
    /// @param rendering the Render all run in progress, or null
    void runsChanged(
        List<LocalCommandRuns.Entry> history, LocalCommandRuns.@Nullable Entry rendering);

    /// A local run reported results, such as findings.
    void resultsChanged();

    /// A fetch this window has not reported before has finished.
    void fetched(RenderBatch.Result report);

    /// The site's Create plan runs, after one of them finished.
    void plansFinished(List<LocalCommandRuns.Entry> runs);

    /// A run may have written the site's saved files.
    void savedFilesMayHaveChanged();

    /// An Apply or Roll back is under way. Can be reported more than once for a command.
    void worldCommandRunning();

    /// An Apply or Roll back ended, or one Studio had lost track of was seen to stop.
    void worldCommandFinished(MutationRuns.Run run);

    /// Which command holds the site changed.
    ///
    /// @param worldCommandActive whether a world command still holds the site
    void ownershipChanged(boolean worldCommandActive);
  }

  private final Path root;
  private final LocalCommandRuns local;
  private final MutationRuns world;
  private final Updates updates;
  // Fetches whose stored files the engine has been told about, or that ended before this window.
  private final Set<Long> seenFetches = new HashSet<>();
  private boolean closed;

  /// @param root the site's resolved folder, which the histories are kept by
  public CommandRunFollowing(
      Path root, LocalCommandRuns local, MutationRuns world, Updates updates) {
    this.root = root;
    this.local = local;
    this.world = world;
    this.updates = updates;
  }

  /// Starts following the histories and brings the window up to date with them.
  ///
  /// @return stops following
  public Runnable watch() {
    // Earlier fetches are available to the startup selection. Reconcile after subscribing so a
    // fetch that finishes during registration still reaches the running workspace.
    for (var entry : local.manualFetchesForCanonical(root))
      if (!entry.running()) seenFetches.add(entry.id);
    var stopLocal = local.onHistoryChange(root, this::localChanged);
    var stopWorld = world.onCompletion(root, this::worldChanged);
    var stopLateExit = world.onLateExit(root, this::worldChanged);
    var stopOwnership = world.ownership().onChange(root, this::ownershipChanged);
    runsChanged();
    resultsChanged();
    return () -> {
      stopOwnership.run();
      stopLateExit.run();
      stopWorld.run();
      stopLocal.run();
    };
  }

  /// Drops every report from now on, including one already on its way to the event thread.
  public void close() {
    closed = true;
  }

  private void localChanged(LocalCommandRuns.HistoryChange change) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> localChanged(change));
      return;
    }
    if (closed) return;
    updates.planRuns(local.historyForCanonical(root, "planGeneration"));
    runsChanged();
    if (change != LocalCommandRuns.HistoryChange.ACTIVITY) resultsChanged();
    if (change == LocalCommandRuns.HistoryChange.POSSIBLE_WRITE) updates.savedFilesMayHaveChanged();
  }

  private void runsChanged() {
    updates.runsChanged(
        local.runHistoryForCanonical(root),
        local.historyForCanonical(root, "renderAll").stream()
            .filter(LocalCommandRuns.Entry::running)
            .findFirst()
            .orElse(null));
  }

  private void resultsChanged() {
    updates.resultsChanged();
    for (var entry : local.manualFetchesForCanonical(root)) {
      if (entry.running() || !seenFetches.add(entry.id)) continue;
      if (entry.batchReport() != null) updates.fetched(entry.batchReport());
    }
    updates.plansFinished(local.historyForCanonical(root, "planGeneration"));
  }

  private void worldChanged(MutationRuns.Run run) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> worldChanged(run));
      return;
    }
    if (closed) return;
    updates.worldCommandFinished(run);
    ownershipChanged();
    if (run.savedFilesMayHaveChanged()) updates.savedFilesMayHaveChanged();
  }

  private void ownershipChanged() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::ownershipChanged);
      return;
    }
    if (closed) return;
    // A settled command can still hold the site while its process is not known to have stopped.
    if (world.historyForCanonical(root).stream().anyMatch(MutationRuns.Run::running))
      updates.worldCommandRunning();
    updates.ownershipChanged(world.active(root));
  }
}
