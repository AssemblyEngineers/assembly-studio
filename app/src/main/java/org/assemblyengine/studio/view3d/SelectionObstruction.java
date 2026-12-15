package org.assemblyengine.studio.view3d;

import org.assemblyengine.studio.view3d.View3dPane.Shown;

/// The 3D settings that hide the selected representation. A horizontal path is an outline, so the
/// visibility of the design cells cannot obstruct it.
public record SelectionObstruction(Shown selection, Integer cut, boolean designHidden) {
  static SelectionObstruction at(Shown selection, Integer cut, boolean designHidden) {
    return hidden(
        selection,
        selection.hiddenByCut(cut) ? cut : null,
        designHidden && !selection.horizontalPath());
  }

  /// Reveal can change only a setting named by Show in view that still hides the selection.
  public SelectionObstruction remainingFrom(SelectionObstruction original) {
    return hidden(
        selection, original.cut() == null ? null : cut, original.designHidden() && designHidden);
  }

  private static SelectionObstruction hidden(Shown selection, Integer cut, boolean designHidden) {
    return cut == null && !designHidden
        ? null
        : new SelectionObstruction(selection, cut, designHidden);
  }

  public String revealLabel() {
    if (cut == null) return "Show design layer";
    return designHidden ? "Show design and raise cutaway" : "Reveal above cutaway";
  }

  public String message() {
    if (cut == null)
      return "The design layer is hidden, including the cells for " + selection.name() + ".";
    if (designHidden)
      return "The design layer is hidden and the 3D cutaway at Y "
          + cut
          + " is below "
          + selection.name()
          + ".";
    return "The 3D cutaway at Y "
        + cut
        + " hides "
        + selection.name()
        + (selection.horizontalPath() ? " at Y " : ", which starts at Y ")
        + selection.bottom()
        + ".";
  }
}
