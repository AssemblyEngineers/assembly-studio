package org.assemblyengine.studio.view3d;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;
import org.assemblyengine.studio.view3d.SliceSource.Extent;

/// Owns the selection's extents and decides what can be seen. The pane applies framing only in
/// response to its existing commands and keeps ownership of every camera move.
final class ViewSelection {
  record Situation(
      ViewMode mode, boolean closed, boolean comparing, boolean editing, boolean plan, int cut) {
    private boolean selectionSuppressed() {
      return closed || comparing || editing || plan;
    }

    boolean showsScene() {
      // Selected plan cells replace the design in Top and Side only.
      return mode == ViewMode.SCENE && !closed && !comparing && !editing;
    }
  }

  record SliceFrame(
      Extent bounds,
      Extent context,
      boolean footprint,
      boolean outline,
      OutlineSelection geometry) {}

  record Visibility(String name, Sight sight, String hidden, boolean newElement, boolean canShow) {
    String footerName() {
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
  private String elementName;
  private Extent elementBounds;
  private ElementShapes shapes;
  private ElementShapes.Shape shape;
  private Extent site;
  private boolean designLayerShown = true;

  ViewSelection(OutlineLayer outlines) {
    this.outlines = outlines;
  }

  void bindShapes(ElementShapes model) {
    shapes = model;
  }

  boolean shapeChanged(ElementShapes.Shape next) {
    boolean changed =
        !Objects.equals(shape == null ? null : shape.id(), next == null ? null : next.id());
    shape = next;
    return changed;
  }

  boolean hasShape() {
    return shape != null;
  }

  void select(String element, LanguageServer.Box bounds) {
    elementName = element;
    elementBounds =
        bounds == null
            ? null
            : new Extent(
                bounds.minX(),
                bounds.minY(),
                bounds.minZ(),
                bounds.maxX(),
                bounds.maxY(),
                bounds.maxZ());
  }

  String elementName() {
    return elementName;
  }

  Extent reportedBounds() {
    return elementBounds;
  }

  Extent bounds() {
    var geometry = outlines.selection();
    return geometry.bounds() != null || geometry.horizontal() ? geometry.bounds() : elementBounds;
  }

  String name() {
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

  Extent withLevels(Extent bounds) {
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

  void siteBounds(Span bounds) {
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
        if (pathCut(situation) != null) yield Sight.IN;
        yield sceneSight.apply(bounds());
      }
      case PLAN, ELEVATION -> sliceAway.getAsBoolean() ? Sight.OUT : Sight.IN;
      default -> Sight.IN;
    };
  }

  Visibility visibility(
      Situation situation, Function<Extent, Sight> sceneSight, BooleanSupplier sliceAway) {
    var unavailable = pathUnavailable(situation);
    if (unavailable == null && namesMissingGround(situation))
      unavailable = "Saved ground height is unavailable for the outlines.";
    return new Visibility(
        name(),
        sight(situation, sceneSight, sliceAway),
        unavailable != null ? unavailable : hidden(situation),
        situation.showsScene() && unseen.contains(elementName),
        unavailable == null);
  }

  private boolean namesMissingGround(Situation situation) {
    return name() == null
        && !situation.selectionSuppressed()
        && (situation.mode() == ViewMode.SCENE || situation.mode() == ViewMode.ELEVATION)
        && outlines.hasUnplacedOutlinesOnly();
  }

  View3dPane.Shown shown(ViewMode mode, boolean comparing) {
    var bounds = bounds();
    if (bounds == null || mode != ViewMode.SCENE || comparing) return null;
    // The builder knows the element by its name. A shape's label may only say Box.
    var name = elementName != null ? elementName : name();
    return new View3dPane.Shown(
        name == null ? "the selection" : name,
        bounds.minY(),
        bounds.maxY(),
        outlines.selection().horizontal());
  }

  private String hidden(Situation situation) {
    if (situation.selectionSuppressed()) return null;
    if (outlines.selection().horizontal()) return pathCut(situation);
    var selection = shown(situation.mode(), situation.comparing());
    if (selection == null || name() == null) return null;
    int cut = situation.cut();
    boolean cutHides = selection.bottom() > cut;
    if (!designLayerShown && cutHides)
      return "The design layer is hidden and the cutaway at Y "
          + cut
          + " is below "
          + selection.name()
          + ".";
    if (!designLayerShown)
      return "The design layer is hidden, including the cells for " + selection.name() + ".";
    return cutHides
        ? "The cutaway at Y "
            + cut
            + " hides "
            + selection.name()
            + ", which starts at Y "
            + selection.bottom()
            + "."
        : null;
  }

  String pathUnavailable(Situation situation) {
    if (situation.selectionSuppressed()
        || situation.mode() == ViewMode.RENDER
        || !outlines.selection().horizontal()) return null;
    if (!outlines.shown()) return "Design outlines are hidden.";
    return situation.mode() != ViewMode.PLAN && bounds() == null
        ? "Saved ground height is unavailable for " + name() + "."
        : null;
  }

  private String pathCut(Situation situation) {
    var geometry = outlines.selection();
    if (situation.mode() != ViewMode.SCENE
        || geometry.bounds() == null
        || situation.cut() == RenderThread.NO_CUT) return null;
    for (var path : geometry.footprints()) if (path.visibleAtCut(situation.cut())) return null;
    return "The 3D cutaway at Y "
        + situation.cut()
        + " hides "
        + name()
        + " at Y "
        + geometry.bounds().minY()
        + ".";
  }

  boolean designLayerShown(boolean shown) {
    if (designLayerShown == shown) return false;
    designLayerShown = shown;
    return true;
  }

  Extent takeNewElementsFrame() {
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
