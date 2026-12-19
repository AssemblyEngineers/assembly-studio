package org.assemblyengine.studio.workspace.command;

/// One comparison supplies the same explanation to the list row, summary, render, review and
/// preview. Design evidence leads the short label, including when it is inconclusive. The full
/// explanation can also include a difference in the world snapshot or block list.
public record PlanOutOfDate(
    String row, String brief, String sentence, boolean design, boolean inputs) {
  public static final String OUT_OF_DATE = "Out of date";
  public static final String DESIGN_UNCHECKED = "Design match not checked";
  public static final String DESIGN_MAY_DIFFER = "Design may have changed";
  public static final String CHECKING_DESIGN = "Checking design";

  public static final PlanOutOfDate DESIGN =
      design("Design differs", PlanDesignMatch.CHANGED.note());
  public static final PlanOutOfDate UNSAVED =
      design("Unsaved design", "The design has unsaved changes.");

  static PlanOutOfDate design(String label, String reason) {
    return new PlanOutOfDate(label, label, reason, true, false);
  }

  /// A plan made from inputs the site no longer uses, and of another design when `design` is true.
  ///
  /// @param inputsBrief a few words for what the site uses now, such as "Another world snapshot"
  /// @param inputsSentence the same in full
  static PlanOutOfDate of(
      boolean design, String inputsBrief, String inputsSentence, String inputsNote) {
    return of(design ? DESIGN : null, inputsBrief, inputsSentence, inputsNote);
  }

  public static PlanOutOfDate of(
      PlanOutOfDate design, String inputsBrief, String inputsSentence, String inputsNote) {
    return design != null
        ? new PlanOutOfDate(
            design.row(),
            design.brief() + " · " + inputsBrief,
            design.sentence() + " " + inputsSentence,
            true,
            true)
        : new PlanOutOfDate(
            inputsNote.isEmpty() ? OUT_OF_DATE : inputsNote,
            inputsBrief,
            inputsSentence,
            false,
            true);
  }
}
