package org.assemblyengine.studio.workspace.command;

import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.jspecify.annotations.Nullable;

/// Rules about one inspected receipt. Rollback also needs the recorded store relationships.
public final class ReceiptEligibility {
  private static final String CHOOSE_COMPLETED_APPLY = " Choose a completed Apply.";
  static final String CHECK_ROLLBACK = "This is a rollback. Check requires a completed Apply.";
  static final String CHECK_ROLLED_BACK =
      "This Apply has been rolled back. Check requires a completed Apply.";
  static final String CHECK_FAILED = "This Apply failed." + CHOOSE_COMPLETED_APPLY;
  static final String CHECK_PREPARED =
      "This Apply is not recorded as completed. Check its result or choose a completed Apply.";

  private ReceiptEligibility() {}

  /// A missing header leaves eligibility unknown. Only an inspected Apply in the done state can
  /// reach the verifier.
  public static @Nullable String checkReason(@Nullable RecordedStatus status) {
    if (status == null) return null;
    if ("rollback".equals(status.kind())) return CHECK_ROLLBACK;
    if (!"apply".equals(status.kind())) return "Check requires a completed Apply.";
    return switch (status.state()) {
      case "done" -> null;
      case "rolled_back" -> CHECK_ROLLED_BACK;
      case "failed" -> CHECK_FAILED;
      case "prepared" -> CHECK_PREPARED;
      default -> "Check requires a completed Apply.";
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

  public static @Nullable String rollbackReason(ReceiptInspection.Receipt receipt) {
    if (receipt.kind().equals("rollback")) return "A roll back cannot itself be rolled back.";
    return switch (receipt.state()) {
      case "done" ->
          receipt.kind().equals("apply") ? null : "Only a completed Apply can be rolled back.";
      case "rolled_back" -> "This Apply has been rolled back already.";
      default -> "Only a completed Apply can be rolled back.";
    };
  }

  public static @Nullable String readReason(ReceiptInspection.Result result) {
    if (result.tooLarge()) return "This change is too large for Studio to open.";
    return switch (result.status()) {
      case UNVERIFIED -> null;
      case ABSENT -> "The file recording this change is missing.";
      case MALFORMED ->
          "The file recording this change is not valid. It does not record a verified result.";
      case UNSUPPORTED -> "This change is recorded in a format Studio can’t read.";
      case REFUSED -> "Studio didn’t open the file recording this change.";
      // The receipt itself parsed, so its kind and plan still show above the reason. Saying it
      // could not be read would contradict them; the gap is the request saved beside it.
      case PARTIAL ->
          "The request saved with this change is missing, so its result can’t be verified.";
      default -> "Studio couldn’t read the file recording this change.";
    };
  }
}
