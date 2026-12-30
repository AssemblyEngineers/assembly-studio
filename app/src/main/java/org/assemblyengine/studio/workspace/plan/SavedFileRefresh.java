package org.assemblyengine.studio.workspace.plan;

import java.nio.file.Path;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.PlanConfirmations;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.command.SiteFileMonitor;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// Keeps the site's saved-file catalog current: rereads the saved plans, receipts, snapshots and
/// design files, and publishes what it read.
///
/// One catalog read runs at a time, and a newer request retires an older one. A read is made from
/// the plan confirmation, the remembered server and dates, and the snapshot the site uses, all
/// captured together on the event thread. A change to a design input retires the read in flight,
/// since it may already have passed the file. A publication that [SavedArtifactCatalog] refuses as
/// out of order asks for another read.
public final class SavedFileRefresh {
  /// What the window updates as the catalog changes.
  public interface Updates {
    /// A read is about to start, so files may have changed on disk since the last one.
    void reading();

    /// A catalog was published. The window updates its panes in order, which includes asking
    /// [#rememberDates] and [#followUsedSnapshot] at their places.
    void published(SiteArtifactReads.Catalog state, SavedArtifactCatalog.Published published);

    /// What the catalog says about the design changed without a publication.
    void availabilityChanged();

    /// The tick of the snapshot the site uses has been read.
    void tickRead();

    /// Something the site's listeners watch may have changed.
    void stateChanged();
  }

  /// The status problem a failed read reports, which a publication retires.
  public static final String PROBLEM = "refresh-artifacts";

  private final DemoSite site;
  private final SiteArtifactReads reads;
  private final SavedArtifactCatalog saved;
  private final PlanConfirmations confirmations;
  private final @Nullable SiteMemory memory;
  private final SiteInputs inputs;
  private final SiteFileMonitor files;
  private final WorkspaceProblems problems;
  private final Updates updates;
  private boolean closed;

  /// @param reads where the catalog and the used snapshot's tick are read
  /// @param saved the published catalog, which only this replaces
  /// @param confirmations the plan the builder confirmed, which the catalog prefers
  /// @param memory the site's remembered server and dates, or null for a site that keeps none
  /// @param files how the site's design files are found
  /// @param problems reports a failed read, with Details and Retry
  public SavedFileRefresh(
      DemoSite site,
      SiteArtifactReads reads,
      SavedArtifactCatalog saved,
      PlanConfirmations confirmations,
      @Nullable SiteMemory memory,
      SiteInputs inputs,
      SiteFileMonitor files,
      WorkspaceProblems problems,
      Updates updates) {
    this.site = site;
    this.reads = reads;
    this.saved = saved;
    this.confirmations = confirmations;
    this.memory = memory;
    this.inputs = inputs;
    this.files = files;
    this.problems = problems;
    this.updates = updates;
  }

  /// Rereads the catalog. Safe to call from any thread.
  public void refresh() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::refresh);
      return;
    }
    if (closed) return;
    updates.reading();
    reads.refresh(
        confirmations.active(),
        memory == null ? SiteState.empty() : memory.state(),
        inputs.used().snapshot(),
        files.discovery(),
        state -> {
          publish(state);
          updates.stateChanged();
        },
        failure -> {
          saved.readFailed();
          updates.availabilityChanged();
          problems.report(
              PROBLEM,
              "Refresh saved site files",
              "Studio couldn’t update this site’s saved files and available commands.",
              failure,
              this::refresh);
          updates.stateChanged();
        });
  }

  /// Retires the catalog read in flight when a design input it reads has changed.
  ///
  /// @param paths what changed, or null when that is not known
  /// @return whether any plan's design inputs were affected, so a new read is due
  public boolean invalidate(@Nullable List<Path> paths) {
    if (closed) return false;
    var affected = saved.affectedDesigns(site.root(), paths);
    if (affected.isEmpty()) return false;
    reads.cancelCatalog();
    if (saved.checkingDesign(affected)) updates.availabilityChanged();
    return true;
  }

  /// Remembers the dates the catalog read found, so the next opening of the site keeps them.
  public void rememberDates(SiteArtifactReads.Catalog state) {
    if (memory == null) return;
    var keep = state.remember();
    if (!keep.equals(memory.state().dates())) memory.update(saved -> saved.withDates(keep));
  }

  /// Reads the tick of a world snapshot the engine has come to use, so the Inspector can tell
  /// whether a run came after it. Only that file is read: the site's other files have not changed.
  public void followUsedSnapshot() {
    if (site.isDemo()) return;
    reads.snapshotTick(
        saved.unreadSnapshot(inputs.used().snapshot()),
        (selector, facts) -> {
          if (closed) return;
          if (selector.equals(inputs.used().snapshot())) {
            saved.recordTick(selector, facts);
            updates.tickRead();
            updates.stateChanged();
          } else followUsedSnapshot();
        });
  }

  /// Ignores later requests and a snapshot tick still on its way. A catalog read in flight ends
  /// when the reads close, which the window does next.
  public void close() {
    closed = true;
  }

  private void publish(SiteArtifactReads.Catalog state) {
    var published = saved.publish(state, server(), confirmations.active());
    if (published == null) {
      refresh();
      return;
    }
    reads.clearSnapshotTick();
    updates.published(state, published);
  }

  private @Nullable String server() {
    return memory == null ? null : memory.state().server();
  }
}
