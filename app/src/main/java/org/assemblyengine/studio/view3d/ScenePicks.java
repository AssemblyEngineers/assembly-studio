package org.assemblyengine.studio.view3d;

import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Who has asked for clicks on the 3D view, the order in which a click is offered to them, and
/// choosing a declaration outline in the scene or a slice.
///
/// Workspace owners register here: the annotation command, marker layers that claim a click on
/// their own geometry, the live design and the declaration outlines. Whether the view can answer a
/// pick at all depends on what the pane is doing, which it passes in as a [PickContext] with each
/// question.
final class ScenePicks {
  private record Claim(Predicate<Ray> pick, BooleanSupplier building) {}

  private final List<Claim> claims = new CopyOnWriteArrayList<>();
  private final PreviewDesignCheck design;
  private final OutlineLayer outlines;
  private final ViewportGeometry viewport;
  private final SlicePane slices;
  private final ElementPicker picker;
  private final Consumer<String> pickNote;
  private @Nullable BiConsumer<Ray, Boolean> scenePick;
  private @Nullable Consumer<View3dPane.DeclarationPick> declarationPick;
  private BooleanSupplier annotationArmed = () -> false;
  private Consumer<Optional<Ray>> annotationClick = ray -> {};
  private Supplier<List<String>> elementNames = List::of;
  private Function<Ray, Optional<DesignLayer.Picked>> elementAt = ray -> Optional.empty();

  /// @param design the source lines a declaration pick reports
  /// @param outlines the declaration outlines a click can pick, and which one is selected
  /// @param viewport the camera and bounds a click's ray is cast through
  /// @param slices Top and Side, whose outlines a click there can pick
  /// @param picker the element pick, which takes a click while it is active
  /// @param pickNote says on the readout what a pick found
  ScenePicks(
      PreviewDesignCheck design,
      OutlineLayer outlines,
      ViewportGeometry viewport,
      SlicePane slices,
      ElementPicker picker,
      Consumer<String> pickNote) {
    this.design = design;
    this.outlines = outlines;
    this.viewport = viewport;
    this.slices = slices;
    this.picker = picker;
    this.pickNote = pickNote;
  }

  void onPickClaim(Predicate<Ray> claim, BooleanSupplier building) {
    claims.add(new Claim(claim, building));
  }

  void onAnnotationLocationClick(BooleanSupplier armed, Consumer<Optional<Ray>> click) {
    annotationArmed = Objects.requireNonNull(armed);
    annotationClick = Objects.requireNonNull(click);
  }

  void onScenePick(BiConsumer<Ray, Boolean> pick) {
    scenePick = pick;
  }

  void onDeclarationPick(Consumer<View3dPane.DeclarationPick> pick) {
    declarationPick = Objects.requireNonNull(pick);
  }

  void elementSource(
      Supplier<List<String>> names, Function<Ray, Optional<DesignLayer.Picked>> atRay) {
    elementNames = Objects.requireNonNull(names);
    elementAt = Objects.requireNonNull(atRay);
  }

  boolean annotationArmed() {
    return annotationArmed.getAsBoolean();
  }

  /// Gives a click to the armed annotation command: the ray when the view can answer it, or none so
  /// the command can offer coordinates without a cell.
  void annotationClicked(Optional<Ray> ray) {
    annotationClick.accept(ray);
  }

  /// Whether anything other than the annotation command takes clicks.
  boolean listening() {
    return scenePick != null || declarationPick != null || !claims.isEmpty();
  }

  /// Whether a marker layer is still building, so a miss could select a cell behind an old marker.
  boolean claimsBuilding() {
    for (var claim : claims) if (claim.building().getAsBoolean()) return true;
    return false;
  }

  /// Offers `ray` to the marker layers in the order they registered. Returns whether one took it.
  boolean claim(Ray ray) {
    for (var claim : claims) if (claim.pick().test(ray)) return true;
    return false;
  }

  boolean hasScenePick() {
    return scenePick != null;
  }

  /// Offers `ray` to the live design. A near miss can keep the selected element.
  void pickScene(Ray ray, boolean nearSelected) {
    // click() asks hasScenePick first.
    Objects.requireNonNull(scenePick).accept(ray, nearSelected);
  }

  /// Whether a declaration pick is registered and its reader has started.
  boolean takesDeclarations() {
    return declarationPick != null && design.reading();
  }

  /// The confirmed source line of each declared element, which a pick can report.
  Map<OutlineLayer.Identity, Integer> declarationLines() {
    return design.sourceLines();
  }

  /// Reports `identity` with its source line unless it is already selected. Returns false when it
  /// has no confirmed line, so the click can go on to another pick.
  boolean chooseDeclaration(OutlineLayer.@Nullable Identity identity) {
    if (identity == null) return false;
    Integer line = design.sourceLines().get(identity);
    if (line == null) return false;
    if (!outlines.isSelected(identity)) {
      // Both callers come here only while takesDeclarations holds.
      Objects.requireNonNull(declarationPick)
          .accept(new View3dPane.DeclarationPick(identity.file(), identity.name(), line));
      pickNote.accept("Selected " + identity.name() + ".");
    }
    return true;
  }

  List<String> elementNames() {
    return elementNames.get();
  }

  Optional<DesignLayer.Picked> elementAt(Ray ray) {
    return elementAt.apply(ray);
  }

  /// Offers a completed primary click in pane coordinates, in order: the element pick while it is
  /// active, an armed annotation, the marker claims, a declaration outline unless a drawn element
  /// is under the ray, then the live design.
  void click(int x, int y, PickContext context) {
    if (!viewport.editBounds().contains(x, y)) return;
    if (picker.isActive()) {
      if (canClickSceneMeshes(context)) picker.chooseScene(viewport.rayAt(x, y));
      return;
    }
    if (claimAnnotationLocation(x, y, context)) return;
    if (!listening()) return;
    if (!context.overlayPicks()) return;
    var ray = viewport.rayAt(x, y);
    if (canClickSceneMeshes(context) && claim(ray)) return;
    if (pickSceneDeclaration(x + 0.5, y + 0.5, ray, context)) return;
    if (hasScenePick() && canClickSceneMeshes(context))
      pickScene(ray, !context.toolSession() && outlines.protectsScene(x, y, ray));
  }

  private boolean claimAnnotationLocation(int x, int y, PickContext context) {
    if (!context.sceneInput() || !annotationArmed()) return false;
    annotationClicked(
        canClickSceneMeshes(context) ? Optional.of(viewport.rayAt(x, y)) : Optional.empty());
    return true;
  }

  private boolean canClickSceneMeshes(PickContext context) {
    return !claimsBuilding() && context.picksCells();
  }

  private boolean declarationPickingAllowed(PickContext context) {
    return !context.closed()
        && !context.comparing()
        && !picker.isActive()
        && !context.toolSession()
        && takesDeclarations()
        && (context.mode() == ViewMode.SCENE ? outlines.hasSceneGeometry() : outlines.visible());
  }

  boolean hasSceneDeclarationsToPick(PickContext context) {
    return context.overlayPicks()
        && declarationPickingAllowed(context)
        && !declarationLines().isEmpty();
  }

  /// Picks the declaration on the camera's target ray, with the same geometry as a click.
  boolean pickDeclarationAtTarget(PickContext context) {
    return pickSceneDeclaration(
        viewport.width() / 2.0, viewport.height() / 2.0, viewport.camera().targetRay(), context);
  }

  private boolean pickSceneDeclaration(double x, double y, Ray ray, PickContext context) {
    int width = viewport.width(), height = viewport.height();
    if (!hasSceneDeclarationsToPick(context) || width < 1 || height < 1) return false;
    var lines = declarationLines();
    var identity =
        outlines.pickScene(
            x,
            y,
            ray,
            viewport.viewProjection(),
            width,
            height,
            viewport.editBounds(),
            lines::containsKey);
    // The existing scene picker owns real cells, including their ordering and conflict readout.
    return identity != null
        && pickDrawnElement(ray, context).isEmpty()
        && chooseDeclaration(identity);
  }

  /// Picks a declaration outline under a press in Top or Side. Returns whether the press keeps the
  /// shape selection, either because it chose a declaration or because it is on the selected one.
  boolean pickSliceOutline(MouseEvent event, PickContext context) {
    if (context.toolSession() || picker.isActive() || slices.isPlanShowing()) return false;
    int x = event.getX(), y = event.getY();
    if (declarationPickingAllowed(context)) {
      var lines = declarationLines();
      if (!lines.isEmpty() && chooseDeclaration(slices.pickDeclaration(x, y, lines::containsKey)))
        return true;
    }
    return outlines.protectsSlice(x, y, slices.view().placementCell(x, y));
  }

  boolean canPickSceneElementAt(int x, int y, PickContext context) {
    return context.picksCells() && viewport.editBounds().contains(x, y);
  }

  /// The drawn element under `ray`, when a frame on screen can answer for it.
  Optional<DesignLayer.Picked> pickDrawnElement(Ray ray, PickContext context) {
    return context.picksCells() ? elementAt(ray) : Optional.empty();
  }
}
