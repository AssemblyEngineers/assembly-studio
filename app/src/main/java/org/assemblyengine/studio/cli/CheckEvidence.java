package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.jspecify.annotations.Nullable;

/** Runs a local check against stored evidence through the bounded process adapter. */
public final class CheckEvidence {
  private final ProcessRunner runner = new ProcessRunner(ProcessRunner.EVENTS_LIMIT);

  public static Invocation invocation(Path executable, Path site, String receipt, String snapshot) {
    CheckEvents.validateReceipt(receipt);
    CheckEvents.digest(snapshot, true);
    return new Invocation(
        executable, site, List.of("--json", "check", receipt, "--snapshot", snapshot));
  }

  public static Invocation invocation(Engine engine, Path site, String receipt, String snapshot) {
    var invocation = invocation(engine.executable(), site, receipt, snapshot);
    return invocation.with(engine);
  }

  private final WorldInspect inspect = new WorldInspect();
  private volatile boolean cancelled;

  public void cancel() {
    cancelled = true;
    inspect.cancel();
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return invalid("run must not execute on the event dispatch thread.");
    if (invocation == null) return invalid("Choose a command before running.");
    var args = invocation.arguments();
    if (args.size() != 5
        || !args.get(0).equals("--json")
        || !args.get(1).equals("check")
        || !args.get(3).equals("--snapshot"))
      return refused(invocation, "arguments must match the fixed check command.");
    try {
      CheckEvents.validateReceipt(args.get(2));
      CheckEvents.digest(args.get(4), true);
    } catch (IllegalArgumentException e) {
      CommandLog.refused(invocation, "an argument is not valid.");
      return invalid(e.getMessage());
    }
    String pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) return refused(invocation, pathError);
    var expected = invocation.world();
    if (expected == null) return report(runner.run(invocation), args.get(2), args.get(4));
    ProcessRunner.Result result = null;
    try {
      var current = PlanGeneration.inspectWorld(inspect, invocation, expected, false);
      var receipt = ReceiptInspection.inspect(current.format(), args.get(2));
      var saved = receipt.receipt();
      if (saved == null || !checkable(current.format(), receipt, saved))
        return refused(invocation, "Choose a completed Apply in this world.");
      result = runner.scoped(invocation, current, null);
      return report(result, args.get(2), args.get(4), saved.planId());
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, result, failure, cancelled);
      return invalid(CommandSupport.message(failure));
    }
  }

  private static boolean checkable(
      WorldFormat world, ReceiptInspection.Result result, ReceiptInspection.Receipt saved) {
    if (result.status() != ReceiptInspection.Status.UNVERIFIED
        || !saved.kind().equals("apply")
        || !saved.state().equals("done")) return false;
    var effective = ReceiptStoreInspection.inspect(world).effectiveStatus(saved.receiptId());
    return saved.recordedStatus().equals(effective);
  }

  static CommandReport report(ProcessRunner.Result result, String receipt, String snapshot) {
    return report(result, receipt, snapshot, null);
  }

  private static CommandReport report(
      ProcessRunner.Result result, String receipt, String snapshot, @Nullable String plan) {
    return CommandSupport.report(
        result,
        (stdout, exit) -> {
          var parsed = CheckEvents.parse(stdout, exit, receipt, snapshot);
          if (plan != null
              && (parsed instanceof CheckEvents.Landed landed && !plan.equals(landed.planId())
                  || parsed instanceof CheckEvents.Differs differs
                      && !plan.equals(differs.planId())))
            parsed = new CheckEvents.Invalid("The checked plan differs from the applied change.");
          String summary;
          if (parsed instanceof CheckEvents.Landed landed) {
            summary = landedSummary(receipt, landed);
          } else if (parsed instanceof CheckEvents.Differs differs) {
            summary =
                "World snapshot differs from applied change: "
                    + receipt
                    + ", plan "
                    + differs.planId()
                    + "; "
                    + (differs.measure().equals("cells_differing")
                        ? "cells differing"
                        : "physical findings")
                    + ": "
                    + differs.count();
          } else if (parsed instanceof CheckEvents.NotChecked unchecked) {
            var text =
                new StringBuilder("Applied change could not be checked: ")
                    .append(receipt)
                    .append("; ")
                    .append(unchecked.findings().size())
                    .append(" findings.");
            CommandSupport.appendFindings(text, unchecked.findings());
            summary = text.toString();
          } else if (parsed instanceof CheckEvents.EngineFailure failure)
            summary = "Engine error (" + failure.invariant() + "): " + failure.message();
          else if (parsed instanceof CheckEvents.IoFailure failure)
            summary = "File error at " + failure.path() + ": " + failure.message();
          else if (parsed instanceof CheckEvents.Invalid invalid)
            summary = "The engine returned an unreadable result: " + invalid.reason();
          else summary = "Invalid: unsupported check event result.";
          return new CommandReport(
              summary + CommandSupport.exitSuffix(OptionalInt.of(exit)),
              stdout,
              "",
              ProcessRunner.Lifecycle.notLaunched(),
              new CommandReport.Check(parsed));
        });
  }

  private static String landedSummary(String receipt, CheckEvents.Landed landed) {
    var coverage = landed.coverage();
    String subject = receipt + ", plan " + landed.planId();
    String summary =
        switch (coverage) {
          case FULL -> "Applied change matches world snapshot: " + subject;
          case PARTIAL ->
              "The world snapshot matches the checked cells of applied change " + subject;
          case NONE -> "No cells were checked for applied change " + subject;
        };
    if (coverage != CheckEvents.Coverage.FULL) {
      summary +=
          " (cells checked: "
              + landed.cellsJudged()
              + ", cells set aside by later claims: "
              + landed.cellsClaimed()
              + ")";
    }
    return summary
        + "."
        + (coverage == CheckEvents.Coverage.NONE
            ? ""
            : " The server may have changed since this world snapshot was fetched.");
  }

  /// For a reason in Studio's own words, which the log can take as it is.
  private static CommandReport refused(Invocation invocation, String reason) {
    CommandLog.refused(invocation, reason);
    return invalid(reason);
  }

  private static CommandReport invalid(@Nullable String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }
}
