package org.assemblyengine.studio.workspace.worldchange;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.cli.MutationEvents;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.StagePresentation;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.assemblyengine.studio.contracts.RollbackLeft.Cause;

/// Wording shared by rollback review, process reports and saved receipts. Original Apply counts,
/// reversal request counts and cells left in place say nothing about a later snapshot.
public final class RollbackReport {
  private RollbackReport() {}

  public static String cells(long count) {
    return String.format(Locale.ROOT, "%,d %s", count, count == 1 ? "cell" : "cells");
  }

  static String requested(long count) {
    return cells(count) + " requested for reversal";
  }

  /// What a rollback may leave as it is, said before it runs. The engine decides cell by cell.
  static String reviewLeft() {
    return "The engine leaves a cell in place if "
        + reason(Cause.CHANGED)
        + ", "
        + reason(Cause.SUPPORT)
        + ", or "
        + reason(Cause.UNIT)
        + ".";
  }

  public static String recordedRequest(ReceiptInspection.Result result) {
    // The one caller has already required the receipt of the record it shows.
    var receipt = Objects.requireNonNull(result.receipt());
    // Only a full read checks that a receipt without a request fingerprint has no request file.
    if (result.version() != null && receipt.requestFingerprint() == null) return requested(0);
    return receipt.cells() == null ? "Reversal request count unknown" : requested(receipt.cells());
  }

  public static String recordedLeft(RollbackLeft left) {
    var cells = new LeftCells();
    cells.add(MutationEvents.Left.of(left), "");
    var text = new StringBuilder();
    cells.append(text, "The record shows ", true);
    return text.toString().stripLeading();
  }

  /// Only a complete successful report has a command total. The details can also show cells from
  /// valid stage events in an otherwise incomplete or unsuccessful report.
  static void appendProcess(StringBuilder text, MutationOutcome.Result outcome, boolean details) {
    var events = outcome.reportedEvents();
    if (events == null) return;
    boolean complete = outcome.status() == MutationOutcome.Status.REPORTED_SUCCESS;
    if (!complete && !details) return;
    var left = new LeftCells();
    for (var stage : events.reportedStages())
      left.add(stage.left(), "stage " + StagePresentation.number(stage.stage()) + " ");
    if (complete) {
      var terminal = events.reportedTerminal();
      // Success is only read from a finished line, which always counts its cells.
      var cells = Objects.requireNonNull(Objects.requireNonNull(terminal).cells());
      text.append("\nThe engine reported ").append(requested(cells)).append('.');
      left.add(terminal.left(), "");
    }
    left.append(text, leftSource(complete, !events.reportedStages().isEmpty()), details);
  }

  private static String leftSource(boolean complete, boolean staged) {
    if (!complete) return "For the stages it reported, the engine listed ";
    return staged ? "Across the stages, the engine reported " : "The engine reported ";
  }

  private static String reason(Cause cause) {
    return switch (cause) {
      case CHANGED -> "the block changed after Apply";
      case SUPPORT -> "restoring the original block would remove support for another block";
      case UNIT -> "another cell in the same unit was left in place";
    };
  }

  /// Count every entry even when only a few positions fit. A position left in two stages is two
  /// reports about those stages, so examples retain their stage and the total is not a union.
  private static final class LeftCells {
    private final EnumMap<Cause, LeftCause> causes = new EnumMap<>(Cause.class);
    private long total;

    void add(MutationEvents.Left left, String stage) {
      total += left.total();
      left.counts().forEach((cause, count) -> cause(cause).count += count);
      for (var cell : left.cells()) {
        var examples = cause(cell.cause()).examples;
        if (examples.size() < MutationEvents.Left.KEPT)
          examples.add(stage + "(" + cell.x() + ", " + cell.y() + ", " + cell.z() + ")");
      }
    }

    private LeftCause cause(Cause cause) {
      return causes.computeIfAbsent(cause, ignored -> new LeftCause());
    }

    void append(StringBuilder text, String source, boolean details) {
      if (total == 0) return;
      text.append('\n').append(source).append(cells(total)).append(" left in place.");
      causes.forEach((cause, tally) -> tally.append(text, cause, details));
    }
  }

  private static final class LeftCause {
    private long count;
    private final ArrayList<String> examples = new ArrayList<>();

    void append(StringBuilder text, Cause cause, boolean details) {
      text.append('\n')
          .append(cells(count))
          .append(" left because ")
          .append(reason(cause))
          .append('.');
      if (details) {
        text.append(" Positions include ").append(String.join(", ", examples));
        if (count > examples.size())
          text.append(String.format(Locale.ROOT, " (%,d more)", count - examples.size()));
        text.append('.');
      }
    }
  }
}
