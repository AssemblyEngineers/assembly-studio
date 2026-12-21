package org.assemblyengine.studio.workspace.command;

import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;

/// Rules about one inspected receipt. Rollback also needs the recorded store relationships.
public final class ReceiptEligibility {
  private static final String CHOOSE_COMPLETED_APPLY = " Choose a completed Apply receipt.";
  static final String CHECK_ROLLBACK =
      "This is a rollback receipt. Check requires a completed Apply receipt.";
  static final String CHECK_ROLLED_BACK =
      "This Apply has been rolled back. Check requires a completed Apply receipt.";
  static final String CHECK_FAILED =
      "This receipt records an Apply failure." + CHOOSE_COMPLETED_APPLY;
  static final String CHECK_PREPARED =
      "This receipt does not record a completed Apply. Check the Apply result or choose a completed Apply receipt.";

  private ReceiptEligibility() {}

  /// A missing header leaves eligibility unknown. Only an inspected Apply in the done state can
  /// reach the verifier.
  public static String checkReason(RecordedStatus status) {
    if (status == null) return null;
    if ("rollback".equals(status.kind())) return CHECK_ROLLBACK;
    if (!"apply".equals(status.kind())) return "Check requires a completed Apply receipt.";
    return switch (status.state()) {
      case "done" -> null;
      case "rolled_back" -> CHECK_ROLLED_BACK;
      case "failed" -> CHECK_FAILED;
      case "prepared" -> CHECK_PREPARED;
      default -> "Check requires a completed Apply receipt.";
    };
  }

  public static String stateLabel(RecordedStatus status) {
    boolean apply = status.kind().equals("apply");
    return switch (status.state()) {
      case "done" -> apply ? CommandDefaults.APPLY_RECORDED : "Roll back recorded";
      case "rolled_back" -> "Rolled back";
      case "prepared" -> "Completion not recorded";
      case "failed" -> apply ? "Apply failure recorded" : "Roll back failure recorded";
      default -> "Unavailable";
    };
  }

  public static String rollbackReason(ReceiptInspection.Receipt receipt) {
    if (receipt.kind().equals("rollback")) return "A roll back cannot itself be rolled back.";
    return switch (receipt.state()) {
      case "done" ->
          receipt.kind().equals("apply") ? null : "Only a completed Apply can be rolled back.";
      case "rolled_back" -> "This Apply has been rolled back already.";
      default -> "Only a completed Apply can be rolled back.";
    };
  }

  public static String readReason(ReceiptInspection.Result result) {
    return switch (result.status()) {
      case UNVERIFIED -> null;
      case ABSENT -> "The receipt file is missing.";
      case MALFORMED -> "The receipt file is not valid. It does not record a verified result.";
      case UNSUPPORTED -> "This receipt uses a format Studio can’t read.";
      case REFUSED -> "Studio didn’t open this receipt.";
      // The receipt itself parsed, so its kind and plan still show above the reason. Saying it
      // could not be read would contradict them; the gap is the request saved beside it.
      case PARTIAL ->
          "The request saved with this receipt is missing, so its result can’t be verified.";
      default -> "Studio couldn’t read this receipt.";
    };
  }
}
