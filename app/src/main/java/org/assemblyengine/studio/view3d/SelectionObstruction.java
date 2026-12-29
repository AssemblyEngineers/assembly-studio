package org.assemblyengine.studio.view3d;

import org.assemblyengine.studio.view3d.View3dPane.Shown;
import org.jspecify.annotations.Nullable;

/// The 3D settings that hide the selected representation. A horizontal path is an outline, so the
/// visibility of the design cells cannot obstruct it.
///
/// @param cut the cut region that leaves the selection out, or null when the cut does not hide it
public record SelectionObstruction(Shown selection, @Nullable CutRegion cut, boolean designHidden) {
  static @Nullable SelectionObstruction at(
      Shown selection, @Nullable CutRegion cut, boolean designHidden) {
    return hidden(
        selection,
        selection.hiddenByCut(cut) ? cut : null,
        designHidden && !selection.horizontalPath());
  }

  /// Reveal can change only a setting named by Show in view that still hides the selection.
  public @Nullable SelectionObstruction remainingFrom(SelectionObstruction original) {
    return hidden(
        selection, original.cut() == null ? null : cut, original.designHidden() && designHidden);
  }

  private static @Nullable SelectionObstruction hidden(
      Shown selection, @Nullable CutRegion cut, boolean designHidden) {
    return cut == null && !designHidden
        ? null
        : new SelectionObstruction(selection, cut, designHidden);
  }

  public String revealLabel() {
    if (cut == null) return "Show design layer";
    boolean above = cut.aboveLevel().isPresent();
    if (designHidden)
      return above ? "Show design and raise cutaway" : "Show design and move cutaway";
    return above ? "Reveal above cutaway" : "Move cutaway off selection";
  }

  public String message() {
    if (cut == null)
      return "The design layer is hidden, including the cells for " + selection.name() + ".";
    var level = cut.aboveLevel();
    // The old cutaway keeps its wording, since it is the same cutaway as before.
    if (level.isEmpty()) return regionMessage(cut);
    if (designHidden)
      return "The design layer is hidden and the 3D cutaway at Y "
          + level.getAsInt()
          + " is below "
          + selection.name()
          + ".";
    return "The 3D cutaway at Y "
        + level.getAsInt()
        + " hides "
        + selection.name()
        + (selection.horizontalPath() ? " at Y " : ", which starts at Y ")
        + selection.bottom()
        + ".";
  }

  private String regionMessage(CutRegion cut) {
    var where = "the 3D cutaway (" + cut.describe() + ")";
    if (designHidden)
      return "The design layer is hidden and " + where + " covers " + selection.name() + ".";
    return "The 3D cutaway (" + cut.describe() + ") hides " + selection.name() + ".";
  }
}
