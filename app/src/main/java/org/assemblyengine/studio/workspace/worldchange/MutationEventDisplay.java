package org.assemblyengine.studio.workspace.worldchange;

import org.assemblyengine.studio.cli.MutationEvents;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.cli.StagePresentation;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/** Presents reviewed choices and bounded engine reports for command history. */
final class MutationEventDisplay {
  private static final int LIMIT = 32;

  private MutationEventDisplay() {}

  static String readChoice(ReadChoice choice) {
    return switch (choice) {
      case UNRECORDED -> "";
      case NONE -> "No follow-up reads were reviewed for this command.";
      case AFTER_COMMAND -> "You chose to read the world after the command finished.";
      case LATER -> "You chose to read the world later.";
    };
  }

  static void appendReport(
      StringBuilder text, MutationOutcome.Result outcome, MutationReview.Mode mode) {
    var events = outcome.reportedEvents();
    if (events == null) return;
    boolean rollback = mode != MutationReview.Mode.APPLY;
    if (rollback) RollbackReport.appendProcess(text, outcome, true);
    for (var code :
        events.warnings().stream().map(EngineFinding::code).distinct().limit(LIMIT).toList()) {
      if (code.matches("AE[1-8][0-9]{3}")) text.append("\nWarning code: ").append(code);
    }
    for (var stage : events.reportedStages().stream().limit(LIMIT).toList()) {
      text.append("\nReported stage ")
          .append(StagePresentation.number(stage.stage()))
          .append(": record ")
          .append(stage.receiptId());
      if (rollback) {
        text.append(", ").append(RollbackReport.requested(stage.cells()));
        if (!stage.left().isEmpty())
          text.append(", ")
              .append(RollbackReport.cells(stage.left().total()))
              .append(" left in place");
      } else text.append(", cells ").append(stage.cells());
    }
    int omitted = events.reportedStages().size() - LIMIT;
    if (omitted > 0) text.append("\n").append(omitted).append(" more reported stages.");
    appendTerminal(text, events.reportedTerminal());
  }

  static void appendTerminal(StringBuilder text, MutationEvents.@Nullable Terminal terminal) {
    if (terminal == null) return;
    text.append("\nFinal engine event: ").append(terminal.event());
    if (terminal.receiptId() != null) text.append("; record ").append(terminal.receiptId());
    if (terminal.planId() != null) text.append("; plan ").append(terminal.planId());
    if (terminal.rollsBack() != null) text.append("; rolls back ").append(terminal.rollsBack());
    if (terminal.rollsBack() == null && terminal.cells() != null)
      text.append("; cells ").append(terminal.cells());
    for (var finding : terminal.findings().stream().limit(LIMIT).toList()) {
      if (finding.code().matches("AE[1-8][0-9]{3}"))
        text.append("\nFinding code: ").append(finding.code());
    }
    if (terminal.findings().size() > LIMIT) text.append("\nAdditional finding codes omitted.");
    if ("engine".equals(terminal.faultKind()) || "io".equals(terminal.faultKind()))
      text.append("\nFault kind: ").append(terminal.faultKind());
  }
}
