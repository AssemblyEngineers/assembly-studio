package org.assemblyengine.studio.workspace;

import java.util.Objects;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.SelectionOrigin;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Coordinates explicit shape navigation and Review reveals on the event thread. A reveal follows
/// the selected element through member reloads until navigation supersedes it.
final class ShapeNavigation {
  private final ElementSelection selection;
  private final ElementShapes shapes;
  private @Nullable DesignAddress reviewAddress;
  private @Nullable ShapeId observedAddress;

  ShapeNavigation(ElementSelection selection, ElementShapes shapes) {
    this.selection = selection;
    this.shapes = shapes;
  }

  void bind(CommandBindings commands) {
    commands.bind("scene.next-shape", () -> cycle(1), this::cycleUnavailable);
    commands.bind("scene.previous-shape", () -> cycle(-1), this::cycleUnavailable);
  }

  private @Nullable String cycleUnavailable() {
    return shapes.shapes().size() > 1 ? null : "Select an element with more than one shape.";
  }

  private void cycle(int step) {
    supersedeReveal();
    shapes.cycle(step, this);
  }

  void revealFromReview(DesignAddress address) {
    reviewAddress = address;
    // Opening a review address is a deliberate pick, even of the element already selected.
    selection.select(address.element(), null, ElementSelection.Origin.PICKED);
    restoreReviewAddress();
  }

  @Nullable DesignAddress reviewAddress() {
    return reviewAddress;
  }

  void supersedeReveal() {
    selection.addressNavigated();
    reviewAddress = null;
  }

  void elementSelected(String element) {
    if (reviewAddress != null && !reviewAddress.element().equals(element)) reviewAddress = null;
  }

  void restoreRememberedAddress(@Nullable ShapeId address) {
    if (!restoreReviewAddress() && (address == null || shapes.contains(address))) {
      shapes.select(address, this);
    }
  }

  void shapesChanged(ElementShapes model, Object source) {
    var previous = observedAddress;
    observedAddress = model.current().orElse(null);
    if (source == model) {
      // The Inspector can temporarily lack the address and rebuild it when members arrive.
      restoreReviewAddress();
      return;
    }
    // The Inspector also selects addressed messages and newly loaded rows as members arrive.
    if (source == this || source instanceof ElementInspector) return;
    // Hover leaves the address alone. A canvas pick can explicitly select the same shape.
    if (source == SelectionOrigin.CANVAS || !Objects.equals(previous, observedAddress)) {
      supersedeReveal();
    }
  }

  boolean restoreReviewAddress() {
    var address = reviewAddress;
    if (address == null
        || !address.element().equals(selection.current())
        || !shapes.contains(address.part())) return false;
    shapes.select(address.part(), this);
    return true;
  }
}
