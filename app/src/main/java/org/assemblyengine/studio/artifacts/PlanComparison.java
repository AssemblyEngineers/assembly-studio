package org.assemblyengine.studio.artifacts;

import java.util.Objects;

/// Compares recorded fields only; neither plan nor its freshness has been verified.
public final class PlanComparison {
  private PlanComparison() {}

  public static String describe(
      String leftId, PlanInspection.Result left, String rightId, PlanInspection.Result right) {
    String header = "Plan A: " + leftId + "\nPlan B: " + rightId + "\n\n";
    if (left.manifest() == null || right.manifest() == null) {
      return "Studio couldn’t compare the selected plans.\n\n"
          + header
          + "Plan A: "
          + status(leftId, left)
          + "\n"
          + "Plan B: "
          + status(rightId, right);
    }
    var a = left.manifest();
    var b = right.manifest();
    if (!leftId.equals(a.planId()) || !rightId.equals(b.planId()))
      return "A saved plan no longer matches the selected plan ID.\n\n" + header.stripTrailing();
    return header
        + "Saved plan details only. This does not compare individual cells or show which plan came first.\n\n"
        + difference("Blocking findings", a.blocking() ? "Yes" : "No", b.blocking() ? "Yes" : "No")
        + "Engine model ID: "
        + match(a.provenance().model(), b.provenance().model())
        + "\n\n"
        + difference(
            "Element count", Integer.toString(a.elementCount()), Integer.toString(b.elementCount()))
        + difference(
            "World snapshot fingerprint", a.provenance().snapshot(), b.provenance().snapshot())
        + difference(
            "Engine build fingerprint", a.provenance().engineBuild(), b.provenance().engineBuild());
  }

  private static String status(String id, PlanInspection.Result result) {
    if (result.usesOlderFormat()) return "Saved plan uses an older file format.";
    return switch (result.status()) {
      case ABSENT, PARTIAL -> "Saved plan is missing files.";
      case UNVERIFIED ->
          id.equals(Objects.requireNonNull(result.manifest()).planId())
              ? "Saved plan read."
              : "Saved plan no longer matches this ID.";
      default -> "Studio couldn’t read the saved plan.";
    };
  }

  private static String match(String left, String right) {
    return left.equals(right) ? "same" : "different";
  }

  private static String difference(String label, String left, String right) {
    return label + ": " + match(left, right) + "\n" + "  A: " + left + "\n  B: " + right + "\n\n";
  }
}
