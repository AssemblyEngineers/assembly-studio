package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.artifacts.ReceiptInspection;

/// Rules about one inspected receipt. Rollback also needs the recorded store relationships.
final class ReceiptEligibility {
  private ReceiptEligibility() {}

  static String checkReason(String kind) {
    return "rollback".equals(kind) ? CommandDefaults.NOT_CHECKABLE : null;
  }

  static String rollbackReason(ReceiptInspection.Receipt receipt) {
    if (receipt.kind().equals("rollback")) return "A roll back cannot itself be rolled back.";
    return switch (receipt.state()) {
      case "done" ->
          receipt.kind().equals("apply") ? null : "Only a completed Apply can be rolled back.";
      case "rolled_back" -> "This Apply has been rolled back already.";
      default -> "Only a completed Apply can be rolled back.";
    };
  }

  static String readReason(ReceiptInspection.Result result) {
    return switch (result.status()) {
      case UNVERIFIED -> null;
      case ABSENT -> "The receipt file is missing.";
      case MALFORMED -> "The receipt file is not valid. It does not record a verified result.";
      case UNSUPPORTED -> "This receipt uses a format Studio cannot read.";
      case REFUSED -> "Studio did not open this receipt.";
      default -> "Studio couldn’t read this receipt.";
    };
  }
}
