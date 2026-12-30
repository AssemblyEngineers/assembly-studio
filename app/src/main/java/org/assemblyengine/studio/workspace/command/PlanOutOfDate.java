package org.assemblyengine.studio.workspace.command;

import org.jspecify.annotations.Nullable;

/// One comparison supplies the same explanation to the summary, render, review and preview. Design
/// evidence leads the short label, including when it is inconclusive. The full explanation can also
/// include a difference in the world snapshot or block list.
public record PlanOutOfDate(String brief, String sentence, boolean design, boolean inputs) {
  public static final String DESIGN_UNCHECKED = "Design match not checked";
  public static final String DESIGN_MAY_DIFFER = "Design may have changed";
  public static final String CHECKING_DESIGN = "Checking design";

  public static final PlanOutOfDate DESIGN =
      design("Design differs", PlanDesignMatch.CHANGED.note());
  public static final PlanOutOfDate UNSAVED =
      design("Unsaved design", "The design has unsaved changes.");

  static PlanOutOfDate design(String label, String reason) {
    return new PlanOutOfDate(label, reason, true, false);
  }

  /// A plan made from inputs the site no longer uses, and of another design when `design` is true.
  ///
  /// @param inputsBrief a few words for what the site uses now, such as "Another world snapshot"
  /// @param inputsSentence the same in full
  static PlanOutOfDate of(boolean design, String inputsBrief, String inputsSentence) {
    return of(design ? DESIGN : null, inputsBrief, inputsSentence);
  }

  public static PlanOutOfDate of(
      @Nullable PlanOutOfDate design, String inputsBrief, String inputsSentence) {
    return design != null
        ? new PlanOutOfDate(
            design.brief() + " · " + inputsBrief,
            design.sentence() + " " + inputsSentence,
            true,
            true)
        : new PlanOutOfDate(inputsBrief, inputsSentence, false, true);
  }
}
