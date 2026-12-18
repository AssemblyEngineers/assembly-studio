package org.assemblyengine.studio.workspace.worldchange;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JButton;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RecoveryInspection;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;

/// Reaches the world change package's package-private seams from tests in other packages, so the
/// seams stay out of the public surface the window uses.
public final class WorldChangeTestHooks {
  private WorldChangeTestHooks() {}

  // The mutation panel.

  public static final String INPUTS_MOVED = MutationPanel.INPUTS_MOVED;
  public static final String OUTSIDE_CHANGED = ReviewInputCheck.OUTSIDE_CHANGED;

  /// Mirrors [MutationPanel]'s input check so a lambda in another package can stand in for it.
  public interface InputCheck {
    MutationReview.Part changed(MutationReview frozen) throws MutationReview.ReviewException;
  }

  public static JButton button(MutationPanel panel, String name) {
    return panel.button(name);
  }

  public static void open(MutationPanel panel, CommandDefaults defaults) {
    panel.open(defaults);
  }

  public static void inputCheckForTest(MutationPanel panel, InputCheck check) {
    panel.inputCheckForTest(check::changed);
  }

  public static LocalCommandRuns commandRunsForTest(MutationPanel panel) {
    return panel.commandRunsForTest();
  }

  // The Apply dry run.

  /// Lets a test's command stand in for the dry run's own.
  public interface DryRun extends ApplyDryRunPanel.Run {}

  public static ApplyDryRunPanel dryRunPanel(
      Path site, StudioPreferences preferences, Runnable closeDialog) {
    return new ApplyDryRunPanel(site, preferences, closeDialog);
  }

  public static ApplyDryRunPanel dryRunPanel(
      Path site, Supplier<? extends DryRun> runs, Runnable closeDialog, int deadlineMillis) {
    return new ApplyDryRunPanel(site, runs::get, closeDialog, deadlineMillis);
  }

  // The recovery panel.

  /// Mirrors [RecoveryPanel]'s inspection so a method reference in another package fits it.
  public interface Inspect {
    RecoveryInspection.Result inspect(Path site);
  }

  public static RecoveryPanel recoveryPanel(Path site, MutationRuns runs, Inspect inspect) {
    return new RecoveryPanel(site, runs, inspect::inspect);
  }

  public static String historyStatus(MutationOutcome.Status status) {
    return RecoveryPanel.historyStatus(status);
  }

  // Operations and their follow-through.

  public static Operation operation(
      boolean apply,
      String server,
      List<Invocation> reads,
      List<String> receipts,
      Path executable,
      Path site) {
    return new Operation(apply, server, reads, receipts, executable, site);
  }

  public static Operation operation(
      boolean apply,
      String server,
      List<Invocation> reads,
      List<String> receipts,
      Path executable,
      Path site,
      String plan,
      String baseline,
      MutationReview.ReadTarget target) {
    return new Operation(apply, server, reads, receipts, executable, site, plan, baseline, target);
  }

  public static State state(
      Operation operation, Phase phase, String snapshot, List<String> unchecked, String text) {
    return new State(operation, phase, snapshot, unchecked, text);
  }

  public static State state(
      Operation operation,
      Phase phase,
      String snapshot,
      List<String> unchecked,
      List<String> differences,
      String text) {
    return new State(operation, phase, snapshot, unchecked, differences, text);
  }

  public static List<Invocation> outstandingReads(State state) {
    return state.outstandingReads();
  }

  /// What a read reported, copied out of the runner's own record.
  public record Read(String snapshot, boolean complete, String registry) {}

  public static void read(
      OperationReadRunner runner, List<Invocation> reads, String staged, Consumer<Read> done) {
    runner.read(
        reads,
        staged,
        result -> done.accept(new Read(result.snapshot(), result.complete(), result.registry())));
  }

  public static void publishRead(OperationReadRunner runner, Read read) {
    runner.publishRead(
        new OperationFollowThrough.ReadResult(read.snapshot(), read.complete(), read.registry()));
  }

  public static OperationReadRunner readRunner(
      LocalCommandRuns commands,
      BiConsumer<String, String> publishPair,
      LanguageServer server,
      Supplier<? extends LocalCommandPanel.Run> receiptChecks) {
    return new OperationReadRunner(commands, publishPair, server, receiptChecks);
  }

  /// What a scripted follow-through runner does, in types a test in another package can name.
  public interface ScriptedRunner {
    /// Reports the snapshot digest read and whether the pair is complete.
    void read(List<Invocation> reads, String staged, BiConsumer<String, Boolean> done);

    void check(Invocation check, Consumer<CheckEvents.Result> done);
  }

  /// A follow-through, with the calls a test makes on it.
  public static final class FollowThrough {
    private final OperationFollowThrough followThrough;

    private FollowThrough(OperationFollowThrough followThrough) {
      this.followThrough = followThrough;
    }

    public void completed(Operation operation, boolean refresh) {
      followThrough.completed(operation, refresh);
    }

    public void restore(State saved) {
      followThrough.restore(saved);
    }

    public void resume() {
      followThrough.resume();
    }

    public State state() {
      return followThrough.state();
    }
  }

  public static FollowThrough followThrough(ScriptedRunner script, Consumer<State> changed) {
    var runner =
        new OperationFollowThrough.Runner() {
          @Override
          public void read(
              List<Invocation> reads,
              String staged,
              Consumer<OperationFollowThrough.ReadResult> done) {
            script.read(
                reads,
                staged,
                (snapshot, complete) ->
                    done.accept(new OperationFollowThrough.ReadResult(snapshot, complete)));
          }

          @Override
          public void check(Invocation check, Consumer<CheckEvents.Result> done) {
            script.check(check, done);
          }
        };
    return new FollowThrough(new OperationFollowThrough(runner, changed));
  }

  public static State state(SiteOperationVerification verification) {
    return verification.state();
  }

  public static void resume(SiteOperationVerification verification, State reviewed) {
    verification.resume(reviewed);
  }

  public static void run(OperationVerificationCommand command, Component parent) {
    command.run(parent);
  }

  public static String unavailableReason(OperationVerificationCommand command) {
    return command.unavailableReason();
  }

  public static State offeredState(OperationVerificationCommand command, MutationRuns.Run run) {
    return command.offer(run).state();
  }

  // Status text.

  public static String deferred(Operation operation) {
    return OperationStatusText.deferred(operation);
  }

  public static String readFailed(Operation operation, boolean snapshotSaved) {
    return OperationStatusText.readFailed(operation, snapshotSaved);
  }

  /// @param failure the name of an [OperationFollowThrough.ComparisonFailure]
  public static String comparisonFailed(Operation operation, String failure) {
    return OperationStatusText.comparisonFailed(
        operation, OperationFollowThrough.ComparisonFailure.valueOf(failure));
  }

  public static String comparison(Operation operation, RollbackComparison result) {
    return OperationStatusText.comparison(operation, result);
  }

  // The saved operation.

  public static CompletableFuture<State> load(Path file, Path site) {
    return PendingOperationStore.load(file, site);
  }

  public static SaveQueue writes() {
    return PendingOperationStore.WRITES;
  }
}
