package org.assemblyengine.studio.workspace;

import java.util.Objects;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.OperationFollowThrough.State;

/// Explains the saved observation and its receipts without inferring a world outcome.
final class OperationResultText {
  private OperationResultText() {}

  static String label(Operation operation) {
    return (operation.apply() ? "Apply" : "Roll back")
        + " · "
        + operation.server()
        + " · "
        + Objects.toString(operation.plan(), "Saved receipts");
  }

  static String verification(State state) {
    var report = new StringBuilder(state.text());
    if (state.snapshot() != null) report.append("\n\nWorld snapshot\n").append(state.snapshot());
    var receipts = state.operation().receipts();
    if (!receipts.isEmpty()) report.append("\n\nReceipts");
    for (String id : receipts)
      report.append('\n').append(id).append("  ").append(receiptStatus(state, id));
    return report.toString();
  }

  private static String receiptStatus(State state, String id) {
    // Engine Check accepts Apply receipts only. A saved difference takes precedence over a pending
    // check.
    if (!state.operation().apply()) return "Roll back";
    if (state.differences().contains(id)) return "Differences";
    if (state.unchecked().contains(id) || state.snapshot() == null) return "Not checked";
    return "Matches snapshot";
  }
}
