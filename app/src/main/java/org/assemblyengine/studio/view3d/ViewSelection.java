package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Owns the selection's extents and decides what can be seen. The pane applies framing only in
/// response to its existing commands and keeps ownership of every camera move.
final class ViewSelection {
  record Situation(
      ViewMode mode,
      boolean closed,
      boolean comparing,
      boolean editing,
      boolean plan,
      @Nullable CutRegion cut) {
    private boolean selectionSuppressed() {
      return closed || comparing || editing || plan;
    }

    boolean showsScene() {
      // Selected plan cells replace the design in Top and Side only.
      return mode == ViewMode.SCENE && !closed && !comparing && !editing;
    }
  }

  record SliceFrame(
      @Nullable Extent bounds,
      @Nullable Extent context,
      boolean footprint,
      boolean outline,
      OutlineSelection geometry) {}

  record Visibility(
      @Nullable String name,
      Sight sight,
      @Nullable String hidden,
      boolean newElement,
      boolean canShow) {
    @Nullable String footerName() {
      return hidden != null || (sight.outOfView() && !newElement) ? name : null;
    }

    String footerText() {
      if (hidden != null) return hidden;
      if (footerName() == null) return "";
      return name + (sight == Sight.TOO_SMALL ? " is too far away to see" : " is out of view");
    }
  }

  private final OutlineLayer outlines;
  private final UnseenElements unseen = new UnseenElements();
  @Nullable private String elementName;
  @Nullable private Path elementFile;
  @Nullable private Extent elementBounds;
  @Nullable private Extent checkedCells;
  @Nullable private ElementShapes shapes;
  private ElementShapes.@Nullable Shape shape;
  @Nullable private Extent site;
  private boolean designLayerShown = true;

  ViewSelection(OutlineLayer outlines) {
    this.outlines = outlines;
  }

  void bindShapes(ElementShapes model) {
    shapes = model;
  }

  boolean shapeChanged(ElementShapes.@Nullable Shape next) {
    boolean changed =
        !Objects.equals(shape == null ? null : shape.id(), next == null ? null : next.id());
    shape = next;
    return changed;
  }

  boolean hasShape() {
    return shape != null;
  }

  void select(@Nullable String element, @Nullable Path file, LanguageServer.@Nullable Box bounds) {
    elementName = element;
    elementFile = file;
    elementBounds = extent(bounds);
    checkedCells = element == null ? null : elementBounds;
  }

  // The framing bounds can outlive a check. Terrain evidence has to use the current binding.
  void checkedCells(List<LanguageServer.Element> elements) {
    checkedCells = null;
    if (elementName == null) return;
    var matching =
        elements.stream()
            .filter(e -> e.name().equals(elementName))
            .filter(e -> elementFile == null || elementFile.equals(Path.of(e.path())))
            .limit(2)
            .toList();
    if (matching.size() == 1) checkedCells = extent(matching.getFirst().box());
  }

  private static @Nullable Extent extent(LanguageServer.@Nullable Box box) {
    return box == null
        ? null
        : new Extent(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
  }

  @Nullable Extent terrainFootprint(Situation situation) {
    if (!situation.showsScene()
        || situation.selectionSuppressed()
        || !designLayerShown
        || checkedCells == null
        || outlines.selection().horizontal()) return null;
    return SlicePane.union(checkedCells, outlines.selection().bounds());
  }

  @Nullable String elementName() {
    return elementName;
  }

  @Nullable Extent reportedBounds() {
    return elementBounds;
  }

  @Nullable Extent bounds() {
    var geometry = outlines.selection();
    return geometry.bounds() != null || geometry.horizontal() ? geometry.bounds() : elementBounds;
  }

  @Nullable String name() {
    return shape != null ? shape.name() : elementName;
  }

  UnseenElements unseen() {
    return unseen;
  }

  SliceFrame sliceFrame() {
    var geometry = outlines.selection();
    if (geometry.horizontal()) return new SliceFrame(null, null, true, true, geometry);
    var bounds = bounds();
    var frame = withLevels(bounds);
    if (frame != null && shape != null) {
      var enclosing = outlines.enclosingExtent(frame);
      frame = enclosing != null && !enclosing.equals(frame) ? enclosing : withContext(frame);
    }
    return new SliceFrame(
        bounds, frame, shape != null && shape.footprint(), geometry.bounds() != null, geometry);
  }

  @Nullable Extent withLevels(@Nullable Extent bounds) {
    if (bounds == null || shape == null || shapes == null || outlines.selection().horizontal())
      return bounds;
    int low = bounds.minY(), high = bounds.maxY();
    for (var level : shapes.levelsFor(shape.id())) {
      var value = level.value().orElse(null);
      if (value == null) continue;
      double height = ElementShapes.Level.height(value);
      low = Math.min(low, (int) Math.floor(height));
      high = Math.max(high, (int) Math.ceil(height));
    }
    return low == bounds.minY() && high == bounds.maxY()
        ? bounds
        : new Extent(bounds.minX(), low, bounds.minZ(), bounds.maxX(), high, bounds.maxZ());
  }

  static Extent withContext(Extent bounds) {
    long x = (long) bounds.maxX() - bounds.minX() + 1;
    long y = (long) bounds.maxY() - bounds.minY() + 1;
    long z = (long) bounds.maxZ() - bounds.minZ() + 1;
    return new Extent(
        lowerBound(bounds.minX(), x),
        lowerBound(bounds.minY(), y),
        lowerBound(bounds.minZ(), z),
        upperBound(bounds.maxX(), x),
        upperBound(bounds.maxY(), y),
        upperBound(bounds.maxZ(), z));
  }

  private static int lowerBound(int value, long margin) {
    return (int) Math.max(Integer.MIN_VALUE, value - margin);
  }

  private static int upperBound(int value, long margin) {
    return (int) Math.min(Integer.MAX_VALUE, value + margin);
  }

  void siteBounds(@Nullable Span bounds) {
    site =
        bounds == null
            ? null
            : new Extent(
                (int) bounds.min().x(),
                (int) bounds.min().y(),
                (int) bounds.min().z(),
                (int) bounds.max().x(),
                (int) bounds.max().y(),
                (int) bounds.max().z());
  }

  boolean siteOutOfView(Situation situation, Function<Extent, Sight> sceneSight) {
    return site != null && situation.showsScene() && sceneSight.apply(site) == Sight.OUT;
  }

  Sight sight(Situation situation, Function<Extent, Sight> sceneSight, BooleanSupplier sliceAway) {
    if (situation.selectionSuppressed()) return Sight.IN;
    if (outlines.selection().horizontal()) return pathSight(situation, sceneSight, sliceAway);
    var bounds = bounds();
    // An element can be selected after it was made and before its outline arrives.
    if (bounds == null) bounds = unseen.bounds(elementName);
    var name = name();
    if (bounds == null || name == null || name.isBlank()) return Sight.IN;
    return switch (situation.mode()) {
      case SCENE -> {
        var sight = sceneSight.apply(bounds);
        // Scale only calls attention to elements the builder has yet to see.
        yield (sight == Sight.UNKNOWN || sight == Sight.TOO_SMALL) && !unseen.contains(elementName)
            ? Sight.IN
            : sight;
      }
      case PLAN, ELEVATION -> sliceAway.getAsBoolean() ? Sight.OUT : Sight.IN;
      default -> Sight.IN;
    };
  }

  private Sight pathSight(
      Situation situation, Function<Extent, Sight> sceneSight, BooleanSupplier sliceAway) {
    if (pathUnavailable(situation) != null) return Sight.IN;
    return switch (situation.mode()) {
      case SCENE -> {
        if (obstruction(situation) != null) yield Sight.IN;
        // An outline without saved ground is unavailable outside the plan.
        yield sceneSight.apply(Objects.requireNonNull(bounds()));
      }
      case PLAN, ELEVATION -> sliceAway.getAsBoolean() ? Sight.OUT : Sight.IN;
      default -> Sight.IN;
    };
  }

  Visibility visibility(
      Situation situation, Function<Extent, Sight> sceneSight, BooleanSupplier sliceAway) {
    var unavailable = framingUnavailable(situation);
    if (unavailable == null && namesMissingGround(situation))
      unavailable = "Saved ground height is unavailable for the outlines.";
    var obstruction = obstruction(situation);
    return new Visibility(
        name(),
        sight(situation, sceneSight, sliceAway),
        unavailable != null ? unavailable : obstruction == null ? null : obstruction.message(),
        situation.showsScene() && unseen.contains(elementName),
        unavailable == null);
  }

  private boolean namesMissingGround(Situation situation) {
    return name() == null
        && !situation.selectionSuppressed()
        && (situation.mode() == ViewMode.SCENE || situation.mode() == ViewMode.ELEVATION)
        && outlines.hasUnplacedOutlinesOnly();
  }

  View3dPane.@Nullable Shown shown(ViewMode mode, boolean comparing) {
    var bounds = bounds();
    if (bounds == null || mode != ViewMode.SCENE || comparing) return null;
    // The builder knows the element by its name. A shape's label may only say Box.
    var name = elementName != null ? elementName : name();
    return new View3dPane.Shown(
        name == null ? "the selection" : name,
        bounds.minY(),
        bounds.maxY(),
        outlines.selection().horizontal(),
        bounds.minX(),
        bounds.maxX(),
        bounds.minZ(),
        bounds.maxZ());
  }

  @Nullable SelectionObstruction obstruction(Situation situation) {
    if (situation.selectionSuppressed() || framingUnavailable(situation) != null) return null;
    var selection = shown(situation.mode(), situation.comparing());
    if (selection == null || name() == null) return null;
    // Ordinary outlines are drawn over the cutaway. Their lowered cells, if any, are cut.
    if (elementBounds == null && !selection.horizontalPath()) return null;
    return SelectionObstruction.at(selection, situation.cut(), !designLayerShown);
  }

  /// Why a selected element has no place to show, or null when it has one or nothing is selected.
  /// Each answer says what Studio knows: an engine that is off or still checking cannot say where
  /// the element is, and a ready engine that reports no cells or outline means there are none.
  @Nullable String absence(Situation situation, DesignState.Engine engine) {
    if (situation.selectionSuppressed() || situation.mode() == ViewMode.RENDER) return null;
    if (elementName == null || elementBounds != null || unseen.bounds(elementName) != null)
      return null;
    var geometry = outlines.selection();
    if (geometry.horizontal() || geometry.bounds() != null) return null;
    return switch (engine) {
      case OFF -> "Studio can’t tell where " + elementName + " is while the engine is not running.";
      case CHECKING ->
          "Where " + elementName + " is isn’t known yet. The engine is still checking the design.";
      case READY ->
          "The engine reports no cells or outline for "
              + elementName
              + ", so there is nothing to show.";
    };
  }

  @Nullable String framingUnavailable(Situation situation) {
    var path = pathUnavailable(situation);
    if (path != null) return path;
    return situation.showsScene()
            && elementBounds == null
            && !outlines.shown()
            && outlines.selection().bounds() != null
        ? "Design outlines are hidden."
        : null;
  }

  @Nullable String pathUnavailable(Situation situation) {
    if (situation.selectionSuppressed()
        || situation.mode() == ViewMode.RENDER
        || !outlines.selection().horizontal()) return null;
    if (!outlines.shown()) return "Design outlines are hidden.";
    return situation.mode() != ViewMode.PLAN && bounds() == null
        ? "Saved ground height is unavailable. Use Top to see the outline."
        : null;
  }

  boolean designLayerShown(boolean shown) {
    if (designLayerShown == shown) return false;
    designLayerShown = shown;
    return true;
  }

  @Nullable Extent takeNewElementsFrame() {
    Extent all = null;
    for (var name : unseen.takeNotice()) {
      var box = unseen.bounds(name);
      unseen.forget(name);
      if (name.equals(elementName) && (box == null || outlines.selection().horizontal()))
        box = outlines.selection().bounds();
      all = SlicePane.union(all, box);
    }
    return all;
  }
}
