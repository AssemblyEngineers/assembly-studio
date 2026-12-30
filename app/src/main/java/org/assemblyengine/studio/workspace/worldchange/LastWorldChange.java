package org.assemblyengine.studio.workspace.worldchange;

import java.util.function.Consumer;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// Follows the site's last Apply or Roll back from its end through its check, and says each time
/// how it stands. Runs on the event thread.
///
/// A run says more than the check does: only it can end with nothing sent, or with an outcome
/// Studio can't tell. A check restored from an earlier session has no run, and speaks for itself
/// until a command ends in this one.
public final class LastWorldChange {
  private final OperationVerificationCommand check;
  private final Consumer<@Nullable WorldChangeResult> show;
  private @Nullable Run run;
  private boolean running;

  /// @param show takes the result, or null while there is none to tell
  public LastWorldChange(
      OperationVerificationCommand check, Consumer<@Nullable WorldChangeResult> show) {
    this.check = check;
    this.show = show;
  }

  /// A command is under way, so how the one before it went no longer describes the world.
  public void running() {
    running = true;
    show.accept(null);
  }

  /// A command ended, or a command Studio had lost track of was seen to stop.
  public void finished(Run ended) {
    if (ended.running()) return;
    running = false;
    run = ended;
    show.accept(WorldChangeResult.of(run, check));
  }

  /// The check of the last operation moved on to `state`.
  public void checked(State state) {
    if (running) return;
    show.accept(
        run == null ? WorldChangeResult.of(state, check) : WorldChangeResult.of(run, check));
  }
}
