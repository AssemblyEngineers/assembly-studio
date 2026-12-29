package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/** Runs a local check against stored evidence through the bounded process adapter. */
public final class CheckEvidence {
  private final ProcessRunner runner = new ProcessRunner(1024 * 1024);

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

  public void cancel() {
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
      return invalid("arguments must match the fixed check command.");
    try {
      CheckEvents.validateReceipt(args.get(2));
      CheckEvents.digest(args.get(4), true);
    } catch (IllegalArgumentException e) {
      return invalid(e.getMessage());
    }
    String pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) return invalid(pathError);
    var result = runner.run(invocation);
    return report(result, args.get(2), args.get(4));
  }

  static CommandReport report(ProcessRunner.Result result, String receipt, String snapshot) {
    return CommandSupport.report(
        result,
        (stdout, exit) -> {
          var parsed = CheckEvents.parse(stdout, exit, receipt, snapshot);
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

  private static CommandReport invalid(@Nullable String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }
}
