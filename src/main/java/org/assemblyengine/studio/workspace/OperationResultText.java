package org.assemblyengine.studio.workspace;

import java.util.Objects;
import java.util.StringJoiner;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// Explains the saved observation and its receipts without inferring a world outcome.
final class OperationResultText {
  private OperationResultText() {}

  static String label(Operation operation) {
    String receipt =
        operation.receipts().isEmpty()
            ? ""
            : " · " + CommandDefaults.shortId(operation.receipts().getFirst());
    return (operation.apply() ? "Apply" : "Roll back")
        + " · "
        + operation.server()
        + " · "
        + Objects.toString(operation.plan(), "Saved records")
        + receipt;
  }

  static String verification(State state) {
    if (!state.operation().apply()) return rollback(state);
    var report = new StringBuilder(state.text());
    if (state.snapshot() != null) report.append("\n\nWorld snapshot\n").append(state.snapshot());
    var receipts = state.operation().receipts();
    if (!receipts.isEmpty()) report.append("\n\nApplied changes");
    for (String id : receipts)
      report.append('\n').append(id).append("  ").append(applyStatus(state, id));
    return report.toString();
  }

  private static String applyStatus(State state, String id) {
    // A saved difference takes precedence over a pending check.
    if (state.differences().contains(id)) return "Differences";
    if (state.unchecked().contains(id) || state.snapshot() == null) return "Not checked";
    return "Matches snapshot";
  }

  private static String rollback(State state) {
    var report = new StringBuilder("Rollback verification\n");
    if (state.restoration().orElse(null) instanceof Compared compared) {
      if (compared.compared() == 0) report.append("No block positions were compared.\n");
      appendComparison(report, state.snapshot(), compared);
    } else {
      report.append("No block comparison result is available.\n").append(state.text());
      if (state.snapshot() != null) report.append("\n\nWorld snapshot\n").append(state.snapshot());
    }
    appendReversals(report, state.operation());
    return report.toString();
  }

  private static void appendComparison(
      StringBuilder report, @Nullable String snapshot, Compared result) {
    report
        .append("World snapshot\n")
        .append(snapshot)
        .append("\nEarliest world read tick: ")
        .append(result.tick())
        .append(" · Dimension: ")
        .append(result.dimension())
        .append("\n\nPositions compared: ")
        .append(result.compared())
        .append("    Different positions: ")
        .append(result.different())
        .append("    Left alone: ")
        .append(result.left());
    if (!result.examples().isEmpty()) {
      var locations = new StringJoiner(", ");
      for (var at : result.examples())
        locations.add("(%d, %d, %d)".formatted(at.x(), at.y(), at.z()));
      report.append("\nExamples of differing positions: ").append(locations).append('.');
    }
    report.append(
        "\n\nThe comparison covers only sampled and original block states at recorded rollback"
            + " positions. Chunks may be read at different ticks. Positions left alone and"
            + " unrelated regions are outside the comparison.");
  }

  private static void appendReversals(StringBuilder report, Operation operation) {
    if (!operation.reversals().isEmpty()) {
      report.append("\n\nCompleted reversals and the changes they reversed");
      for (var pair : operation.reversals())
        report.append('\n').append(pair.id()).append(" reverses ").append(pair.rollsBack());
    } else if (!operation.receipts().isEmpty()) {
      report.append("\n\nRollbacks\nThe original applied changes are unavailable for this run.");
      for (String id : operation.receipts()) report.append('\n').append(id);
    }
  }
}
