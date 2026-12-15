package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.ui.RenderPanel;

/// One comparison supplies the same explanation to the list row, summary, render, review and
/// preview. A design edit takes precedence in the short label. The full sentence includes both that
/// edit and any changes to the world snapshot or block list.
record PlanOutOfDate(String row, String brief, String sentence, boolean design, boolean inputs) {
  static final String OUT_OF_DATE = "Out of date";
  static final String DESIGN_UNCHECKED = "Design match not checked";

  static final PlanOutOfDate DESIGN =
      new PlanOutOfDate(OUT_OF_DATE, "Design changed", RenderPanel.DESIGN_CHANGED, true, false);

  static PlanOutOfDate unchecked(String reason) {
    return new PlanOutOfDate(DESIGN_UNCHECKED, DESIGN_UNCHECKED, reason, true, false);
  }

  /// A plan made from inputs the site no longer uses, and of another design when `design` is true.
  ///
  /// @param inputsBrief a few words for what the site uses now, such as "World snapshot changed"
  /// @param inputsSentence the same in full
  static PlanOutOfDate of(
      boolean design, String inputsBrief, String inputsSentence, String inputsNote) {
    return of(design ? DESIGN : null, inputsBrief, inputsSentence, inputsNote);
  }

  static PlanOutOfDate of(
      PlanOutOfDate design, String inputsBrief, String inputsSentence, String inputsNote) {
    return design != null
        ? new PlanOutOfDate(
            design.row(),
            designAndInputs(design, inputsBrief),
            design == DESIGN ? joined(inputsSentence) : design.sentence() + " " + inputsSentence,
            true,
            true)
        : new PlanOutOfDate(
            inputsNote.isEmpty() ? OUT_OF_DATE : inputsNote,
            inputsBrief,
            inputsSentence,
            false,
            true);
  }

  private static String designAndInputs(PlanOutOfDate design, String inputsBrief) {
    return design == DESIGN
        ? "Design and " + Character.toLowerCase(inputsBrief.charAt(0)) + inputsBrief.substring(1)
        : inputsBrief;
  }

  // The design's sentence and the inputs' as one, so "this plan" is said once: "The design changed
  // since this plan was made, and it was made from an older world snapshot than the site uses
  // now."
  private static String joined(String inputsSentence) {
    String subject = "This plan ";
    String design = RenderPanel.DESIGN_CHANGED;
    return inputsSentence.startsWith(subject)
        ? design.substring(0, design.length() - 1)
            + ", and it "
            + inputsSentence.substring(subject.length())
        : design + " " + inputsSentence;
  }

  /// What goes before the plan's summary line, which says what the plan was made from and, when
  /// `inputsDiffer`, what the site uses now: that the design changed too, or nothing.
  static String summary(PlanOutOfDate outOfDate, boolean inputsDiffer) {
    return outOfDate != null && outOfDate.design() && inputsDiffer
        ? RenderPanel.DESIGN_CHANGED + " "
        : "";
  }
}
