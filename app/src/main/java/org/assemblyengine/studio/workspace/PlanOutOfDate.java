package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.ui.RenderPanel;

/// Why the newest plan is out of date, said the same way in its row, its summary, its render and
/// over the 3D view. The design comes first: a plan of another design is out of date whatever the
/// snapshot. When the design changed and the site also uses another world snapshot or block list,
/// all of them say both, in that order. A row said one reason and the summary another.
///
/// @param brief a few words for the note over the 3D view
/// @param sentence the same in full
/// @param design whether the design changed since the plan was made
/// @param inputs whether the plan was made from a world snapshot or block list the site no longer
///   uses
record PlanOutOfDate(String brief, String sentence, boolean design, boolean inputs) {
  static final PlanOutOfDate DESIGN =
      new PlanOutOfDate("Design changed", RenderPanel.DESIGN_CHANGED, true, false);

  /// A plan made from inputs the site no longer uses, and of another design when `design` is true.
  ///
  /// @param inputsBrief a few words for what the site uses now, such as "World snapshot changed"
  /// @param inputsSentence the same in full
  static PlanOutOfDate of(boolean design, String inputsBrief, String inputsSentence) {
    return design
        ? new PlanOutOfDate(
            "Design and " + Character.toLowerCase(inputsBrief.charAt(0)) + inputsBrief.substring(1),
            joined(inputsSentence),
            true,
            true)
        : new PlanOutOfDate(inputsBrief, inputsSentence, false, true);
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

  /// The words of the plan's row: `inputsNote`, such as "Older snapshot", or "Out of date" when the
  /// design changed too. The row's tooltip gives [#sentence] whole.
  String row(String inputsNote) {
    return design ? PlanList.OUT_OF_DATE : inputsNote;
  }

  /// What goes before the plan's summary line, which says what the plan was made from and, when
  /// `inputsDiffer`, what the site uses now: that the design changed too, or nothing.
  static String summary(PlanOutOfDate outOfDate, boolean inputsDiffer) {
    return outOfDate != null && outOfDate.design() && inputsDiffer
        ? RenderPanel.DESIGN_CHANGED + " "
        : "";
  }
}
