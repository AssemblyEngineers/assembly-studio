package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.ShapeStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.SliceSource.Plane;
import org.jspecify.annotations.Nullable;

/// Declared geometry is a screen overlay, not a guess at the cells an element will make.
final class OutlineLayer {
  record Identity(Path file, String name) {}

  record Declaration(@Nullable Path file, String name, List<Shape> values) {
    Declaration {
      values = List.copyOf(values);
    }

    @Nullable Identity identity() {
      return file == null ? null : new Identity(file, name);
    }
  }

  static Declaration fromMembers(Path file, WorkspaceClient.Members members) {
    var shapes = new ElementShapes();
    shapes.rebuild(members);
    return new Declaration(file, members.element().name(), shapes.shapes());
  }

  private Supplier<Set<String>> drawnElements = Set::of;
  private List<Declaration> declarations = List.of();
  private List<Declaration> reported = List.of();
  private @Nullable ElementShapes shapes;
  private @Nullable Span siteBounds;
  @Nullable private GroundPaths groundPaths;
  private final Map<Shape, OutlinePath> paths = new IdentityHashMap<>();
  private @Nullable CutRegion cut;

  void siteBounds(@Nullable Span bounds) {
    siteBounds = bounds;
    rebuild();
  }

  private final List<Hit> hits = new ArrayList<>();
  private final Map<Shape, Hit> traces = new IdentityHashMap<>();

  private static final class Hit {
    final Shape shape;
    final Trace lines = new Trace();
    java.awt.@Nullable Rectangle label;

    Hit(Shape shape) {
      this.shape = shape;
    }
  }

  /// Screen edges change with the camera, but their storage can be reused across paints.
  private static final class Trace extends AbstractList<Line2D.Double> {
    private final List<Line2D.Double> edges = new ArrayList<>();
    private int size;

    void edge(double x1, double y1, double x2, double y2) {
      if (size == edges.size()) edges.add(new Line2D.Double());
      edges.get(size++).setLine(x1, y1, x2, y2);
    }

    @Override
    public Line2D.Double get(int index) {
      return edges.get(Objects.checkIndex(index, size));
    }

    @Override
    public int size() {
      return size;
    }

    @Override
    public void clear() {
      size = 0;
    }
  }

  private boolean pressOwned;
  private @Nullable ShapeId hoveredWire;
  java.util.function.BooleanSupplier redrawing = () -> false;
  java.util.function.Supplier<List<Rectangle>> labelObstacles = List::of;
  // Captions are placed within this part of the drawing, which keeps them out from under controls
  // that float over its edge. Wires still trace the whole drawing.
  java.util.function.UnaryOperator<Rectangle> labelRoom =
      java.util.function.UnaryOperator.identity();
  Runnable focusCanvas = () -> {};
  private final java.awt.Rectangle paintedBounds = new java.awt.Rectangle();

  void bind(ElementShapes model) {
    shapes = model;
    trackGroundPaths();
  }

  void groundPaths(GroundPaths heights) {
    groundPaths = heights;
    trackGroundPaths();
    groundChanged();
  }

  void rebuild() {
    traces.clear();
    declarations = reported;
    if (selected != null && shapes != null && !shapes.shapes().isEmpty()) {
      var all = new ArrayList<Declaration>(reported.size() + 1);
      for (var declaration : reported) if (!isSelected(declaration)) all.add(declaration);
      all.add(new Declaration(selectedFile, selected, shapes.shapes()));
      declarations = all;
    }
    trackGroundPaths();
    groundChanged();
  }

  private void trackGroundPaths() {
    if (groundPaths == null) return;
    var declared = declarations.stream().flatMap(declaration -> declaration.values().stream());
    var tracked =
        shapes != null && selected == null
            ? Stream.concat(declared, shapes.shapes().stream())
            : declared;
    groundPaths.track(tracked, siteBounds);
  }

  /// A new plane invalidates both the measured outline and any hits from the last paint.
  void groundChanged() {
    clearHits();
    var previous = new IdentityHashMap<>(paths);
    paths.clear();
    for (var declaration : declarations)
      for (var shape : declaration.values())
        if (shape.value() instanceof MemberValue.PositionsValue value) {
          var height =
              groundPaths == null || !shape.horizontalPath()
                  ? OptionalLong.empty()
                  : groundPaths.height(shape);
          var wire = previous.get(shape);
          if (wire == null || !wire.ground().equals(height))
            wire = new OutlinePath(value.points(), shape.closed(), shape.horizontalPath(), height);
          paths.put(shape, wire);
        }
    selectedGeometry = null;
    extent = bounds(null, 0);
    horizontalPaths = paths.values().stream().anyMatch(OutlinePath::hasFootprint);
    clearWireHover();
  }

  void clearHits() {
    hits.clear();
    paintedBounds.setBounds(0, 0, 0, 0);
  }

  private SliceSource.@Nullable Extent extent;
  private boolean horizontalPaths;
  private boolean shown = true;
  private @Nullable String selected;
  private @Nullable Path selectedFile;
  private @Nullable String hoveredElement;

  void use(List<Declaration> declarations) {
    reported = declarations;
    rebuild();
  }

  boolean shown() {
    return shown;
  }

  void toggle() {
    shown = !shown;
    clearHits();
    clearWireHover();
  }

  void cutRegion(@Nullable CutRegion region) {
    if (Objects.equals(cut, region)) return;
    cut = region;
    clearHits();
    clearWireHover();
  }

  void select(@Nullable String element) {
    select(element, Objects.equals(selected, element) ? selectedFile : null);
  }

  void select(@Nullable String element, @Nullable Path file) {
    selected = element;
    selectedFile = file;
    rebuild();
  }

  private boolean isSelected(Declaration declaration) {
    return Objects.equals(selected, declaration.name())
        && (selectedFile == null || selectedFile.equals(declaration.file()));
  }

  boolean isSelected(Identity identity) {
    return identity.name().equals(selected) && identity.file().equals(selectedFile);
  }

  void hoverElement(@Nullable String element) {
    hoveredElement = element;
  }

  boolean visible() {
    return shown && available();
  }

  boolean available() {
    return extent != null || hasHorizontalPaths();
  }

  boolean hasHorizontalPaths() {
    return horizontalPaths;
  }

  boolean hasUnplacedOutlinesOnly() {
    return shown && extent == null && horizontalPaths;
  }

  boolean hasSceneGeometry() {
    if (!shown) return false;
    for (var declaration : declarations)
      for (var shape : declaration.values()) {
        var path = paths.get(shape);
        if (path == null || path.visibleAtCut(cut)) return true;
      }
    return false;
  }

  @Nullable Extent horizontalExtent(int layer) {
    if (!shown || !horizontalPaths) return null;
    var bounds = new OutlineBounds();
    for (var path : paths.values()) bounds.include(path.horizontalExtent(layer));
    return bounds.extent();
  }

  int nearest(SliceSource.Plane plane, int midpoint) {
    int best = midpoint;
    long distance = Long.MAX_VALUE;
    if (!visible()) return best;
    for (var declaration : declarations)
      for (var shape : declaration.values()) {
        var candidate = nearest(shape, plane, midpoint);
        if (candidate == null) continue;
        long delta = Math.abs((long) candidate - midpoint);
        if (delta < distance || (delta == distance && candidate < best)) {
          best = candidate;
          distance = delta;
        }
      }
    return best;
  }

  private @Nullable Integer nearest(Shape shape, Plane plane, int midpoint) {
    if (shape.value() instanceof MemberValue.BoxValue box) {
      if (shape.footprint() && plane == Plane.LAYER) return midpoint;
      long low = OutlinePath.axis(box.span().min(), plane);
      long high = OutlinePath.axis(box.span().max(), plane);
      return OutlineBounds.clamp(Math.clamp((long) midpoint, low, high));
    }
    return path(shape).nearest(plane, midpoint);
  }

  SliceSource.@Nullable Extent extent() {
    return shown ? extent : null;
  }

  /// The box the first 3D view fits. Boxes set its height, a volume as written and a footprint at
  /// its level. XYZ paths widen that frame, and set its height when there is no box. A grounded
  /// path participates at its saved-world plane, since it may sit above or below any authored box.
  ///
  /// Waits for the design's reported outlines so a restored selection cannot determine the first
  /// frame before the other elements are known.
  SliceSource.@Nullable Extent framingExtent() {
    return SlicePane.union(authoredFramingExtent(), groundedFramingExtent());
  }

  @Nullable Extent authoredFramingExtent() {
    if (reported.isEmpty()) return null;
    var boxes = new OutlineBounds();
    var outlines = new OutlineBounds();
    for (var declaration : declarations)
      for (var shape : declaration.values()) {
        if (shape.value() instanceof MemberValue.BoxValue box)
          includeFrameBox(boxes, shape, box.span());
        else if (!shape.horizontalPath()) outlines.include(path(shape).sceneExtent());
      }
    var work = boxes.extent();
    var around = outlines.extent();
    if (work == null || around == null) return work != null ? work : around;
    return new SliceSource.Extent(
        Math.min(work.minX(), around.minX()),
        work.minY(),
        Math.min(work.minZ(), around.minZ()),
        Math.max(work.maxX(), around.maxX()),
        work.maxY(),
        Math.max(work.maxZ(), around.maxZ()));
  }

  @Nullable Extent groundedFramingExtent() {
    if (!shown || !horizontalPaths || reported.isEmpty()) return null;
    var bounds = new OutlineBounds();
    for (var path : paths.values())
      if (path.hasFootprint() && path.visibleAtCut(cut)) bounds.include(path.sceneExtent());
    return bounds.extent();
  }

  private static void includeFrameBox(OutlineBounds bounds, Shape shape, Span span) {
    var min = span.min();
    var max = span.max();
    if (shape.footprint()) {
      long y = (long) Math.floor(shape.footprintY());
      bounds.include(min.x(), y, min.z());
      bounds.include(max.x(), y, max.z());
    } else {
      bounds.include(min);
      bounds.include(max);
    }
  }

  SliceSource.@Nullable Extent sliceExtent(SliceSource.Plane plane, int at) {
    return visible() ? bounds(plane, at) : null;
  }

  private SliceSource.@Nullable Extent bounds(SliceSource.@Nullable Plane plane, int at) {
    var bounds = new OutlineBounds();
    for (var declaration : declarations)
      for (var shape : declaration.values()) {
        if (shape.value() instanceof MemberValue.BoxValue box)
          includeBoxBounds(bounds, box.span(), shape, plane, at);
        else if (plane == null) bounds.include(path(shape).sceneExtent());
        else path(shape).slice(plane, at, bounds);
      }
    return bounds.extent();
  }

  private void includeBoxBounds(
      OutlineBounds bounds, Span span, Shape shape, SliceSource.@Nullable Plane plane, int at) {
    var min = span.min();
    var max = span.max();
    if (!shape.footprint()) {
      if (plane == null
          || intersects(OutlinePath.axis(min, plane), OutlinePath.axis(max, plane), at)) {
        bounds.include(min);
        bounds.include(max);
      }
      return;
    }
    if (plane == SliceSource.Plane.SECTION && !intersects(min.z(), max.z(), at)) return;
    long y = (long) Math.floor(shape.footprintY());
    long low = y;
    long high = y;
    if (plane == SliceSource.Plane.LAYER) {
      low = high = at;
    } else if (plane == null && siteBounds != null) {
      low = siteBounds.min().y();
      high = siteBounds.max().y();
    }
    bounds.include(min.x(), low, min.z());
    bounds.include(max.x(), high, max.z());
  }

  private @Nullable ShapeId measuredShape;
  private @Nullable OutlineSelection selectedGeometry;

  OutlineSelection selection() {
    var current = currentShapeId();
    if (selectedGeometry == null || !Objects.equals(measuredShape, current)) {
      selectedGeometry = measureSelection(current);
      measuredShape = current;
    }
    return selectedGeometry;
  }

  private OutlineSelection measureSelection(@Nullable ShapeId current) {
    var bounds = new OutlineBounds();
    var footprints = new ArrayList<OutlinePath>();
    boolean authored = false;
    for (var declaration : declarations) {
      if (!isSelected(declaration)) continue;
      for (var shape : declaration.values()) {
        if (current != null && !shape.id().equals(current)) continue;
        includeShapeFrame(bounds, shape);
        if (shape.horizontalPath()) footprints.add(path(shape));
        else authored = true;
      }
    }
    return new OutlineSelection(bounds.extent(), authored ? List.of() : List.copyOf(footprints));
  }

  /// The volumes the selected element declares, for the fill drawn inside its wires: the current
  /// shape's alone when there is one, as [#selection] measures. A footprint or a path is no volume,
  /// and a shape being redrawn has no wire, so neither is filled. Empty while outlines are hidden.
  List<Span> selectedVolumes() {
    if (!visible() || selected == null) return List.of();
    var current = currentShapeId();
    var volumes = new ArrayList<Span>();
    for (var declaration : declarations) {
      if (!isSelected(declaration)) continue;
      for (var shape : declaration.values()) {
        boolean isCurrent = shape.id().equals(current);
        if ((current != null && !isCurrent) || (isCurrent && redrawing.getAsBoolean())) continue;
        if (shape.value() instanceof MemberValue.BoxValue box && !shape.footprint())
          volumes.add(box.span());
      }
    }
    return List.copyOf(volumes);
  }

  private void includeShapeFrame(OutlineBounds bounds, Shape shape) {
    if (shape.value() instanceof MemberValue.BoxValue box)
      includeFrameBox(bounds, shape, box.span());
    else bounds.include(path(shape).sceneExtent());
  }

  /// The wire of a declared shape that is no box, put here with the declarations.
  private OutlinePath path(Shape shape) {
    return Objects.requireNonNull(paths.get(shape));
  }

  /// Keep the smallest enclosing box in frame when it gives the current shape context.
  SliceSource.@Nullable Extent enclosingExtent(SliceSource.Extent focused) {
    var current = currentShapeId();
    if (current == null) return null;
    Span enclosing = null;
    double enclosingSize = Double.POSITIVE_INFINITY;
    for (var declaration : declarations) {
      if (!isSelected(declaration)) continue;
      for (var shape : declaration.values()) {
        if (shape.id().equals(current) || !(shape.value() instanceof MemberValue.BoxValue box))
          continue;
        var span = box.span();
        var min = span.min();
        var max = span.max();
        if (min.x() > focused.minX()
            || max.x() < focused.maxX()
            || min.y() > focused.minY()
            || max.y() < focused.maxY()
            || min.z() > focused.minZ()
            || max.z() < focused.maxZ()) continue;
        double size =
            (max.x() - (double) min.x() + 1)
                * (max.y() - (double) min.y() + 1)
                * (max.z() - (double) min.z() + 1);
        if (size < enclosingSize) {
          enclosing = span;
          enclosingSize = size;
        }
      }
    }
    if (enclosing == null) return null;
    var bounds = new OutlineBounds();
    bounds.include(enclosing.min());
    bounds.include(enclosing.max());
    return bounds.extent();
  }

  /// Where the current shape's caption was last painted, in the painted surface's coordinates, or
  /// null when it has none.
  java.awt.@Nullable Rectangle currentLabel() {
    var current = currentShapeId();
    if (!visible() || current == null) return null;
    for (var hit : hits)
      if (current.equals(hit.shape.id()) && hit.label != null) return new Rectangle(hit.label);
    return null;
  }

  /// The painted current shape, not the overall extent or neighbouring declarations.
  void includeCurrentBounds(java.awt.Rectangle bounds) {
    if (!visible() || shapes == null) return;
    var current = currentShapeId();
    if (current == null) return;
    for (var hit : hits) {
      if (!current.equals(hit.shape.id())) continue;
      for (var line : hit.lines) {
        includePaintedPoint(bounds, line.x1, line.y1);
        includePaintedPoint(bounds, line.x2, line.y2);
      }
      if (hit.label != null) bounds.add(hit.label);
      return;
    }
  }

  private void includePaintedPoint(java.awt.Rectangle bounds, double x, double y) {
    int px = (int) Math.clamp(x, paintedBounds.getMinX(), paintedBounds.getMaxX());
    int py = (int) Math.clamp(y, paintedBounds.getMinY(), paintedBounds.getMaxY());
    bounds.add(px, py);
  }

  private @Nullable ShapeId currentShapeId() {
    return shapes == null ? null : shapes.currentShape().map(Shape::id).orElse(null);
  }

  boolean mouse(java.awt.event.MouseEvent event) {
    int type = event.getID();
    if (type == java.awt.event.MouseEvent.MOUSE_RELEASED && pressOwned) {
      pressOwned = false;
      return true;
    }
    if (type == java.awt.event.MouseEvent.MOUSE_PRESSED) pressOwned = false;
    if (shapes == null || !visible()) return false;
    if (type == java.awt.event.MouseEvent.MOUSE_EXITED) {
      clearWireHover();
      return false;
    }
    if (type != java.awt.event.MouseEvent.MOUSE_MOVED
        && type != java.awt.event.MouseEvent.MOUSE_PRESSED) return false;
    if (type == java.awt.event.MouseEvent.MOUSE_PRESSED
        && (!javax.swing.SwingUtilities.isLeftMouseButton(event) || event.isAltDown()))
      return false;
    int x = event.getX(), y = event.getY();
    var id = hit(x, y, StudioTheme.px("space-2"));
    hoveredWire = id;
    shapes.hover(id, this);
    if (id == null || type != java.awt.event.MouseEvent.MOUSE_PRESSED) return false;
    shapes.selectInCanvas(id);
    focusCanvas.run();
    pressOwned = true;
    return true;
  }

  private void clearWireHover() {
    var before = hoveredWire;
    hoveredWire = null;
    if (before != null && shapes != null && shapes.hovered().filter(before::equals).isPresent())
      shapes.hover(null, this);
  }

  private @Nullable ShapeId hit(int x, int y, int reach) {
    if (!paintedBounds.contains(x, y)) return null;
    for (var hit : hits.reversed())
      if (hit.label != null && hit.label.contains(x, y)) return hit.shape.id();
    double nearest = reach;
    ShapeId result = null;
    for (var hit : hits)
      for (var line : hit.lines) {
        double distance = line.ptSegDist(x, y);
        if (distance <= nearest) {
          nearest = distance;
          result = hit.shape.id();
        }
      }
    return result;
  }

  boolean protectsSlice(int x, int y, @Nullable Point point) {
    if (point == null || !visible() || selected == null) return false;
    if (hit(x, y, StudioTheme.px("space-6")) != null) return true;
    for (var hit : hits)
      if (hit.shape.value() instanceof MemberValue.BoxValue box) {
        var min = box.span().min();
        var max = box.span().max();
        if (intersects(min.x(), max.x(), point.x())
            && (hit.shape.footprint() || intersects(min.y(), max.y(), point.y()))
            && intersects(min.z(), max.z(), point.z())) return true;
      }
    return false;
  }

  boolean protectsScene(int x, int y, Ray ray) {
    if (!hasSceneGeometry() || selected == null || !paintedBounds.contains(x, y)) return false;
    if (hit(x, y, StudioTheme.px("space-6")) != null) return true;
    for (var hit : hits)
      if (hit.shape.value() instanceof MemberValue.BoxValue box) {
        var min = box.span().min();
        var max = box.span().max();
        if (hit.shape.footprint()) {
          double distance = (hit.shape.footprintY() - ray.origin()[1]) / ray.direction()[1];
          if (distance >= 0) {
            double px = ray.origin()[0] + distance * ray.direction()[0];
            double pz = ray.origin()[2] + distance * ray.direction()[2];
            if (px >= min.x() && px <= max.x() + 1.0 && pz >= min.z() && pz <= max.z() + 1.0)
              return true;
          }
          continue;
        }
        if (ray.crossing(
                new double[] {min.x(), min.y(), min.z()},
                new double[] {max.x() + 1.0, max.y() + 1.0, max.z() + 1.0})
            != null) return true;
      }
    return false;
  }

  /// Supplies the elements whose blocks the scene draws. Those speak for themselves, so the scene
  /// outlines one, and lets its outline be clicked, only while it is selected or hovered.
  void drawnElements(Supplier<Set<String>> names) {
    drawnElements = Objects.requireNonNull(names);
  }

  @Nullable Identity pickScene(
      double x,
      double y,
      Ray ray,
      float[] matrix,
      int width,
      int height,
      Rectangle clip,
      Predicate<Identity> addressable) {
    if (!hasSceneGeometry() || !clip.contains(x, y)) return null;
    var probe = new WireProbe(x, y, clip);
    var projection = new SceneProjection(matrix, width, height, probe);
    return pick(projection, probe, ray, addressable, drawnElements.get());
  }

  @Nullable Identity pickSlice(
      int x,
      int y,
      AffineTransform affine,
      SliceSource.Plane plane,
      int at,
      Rectangle clip,
      Predicate<Identity> addressable) {
    if (!visible() || !clip.contains(x, y)) return null;
    var probe = new WireProbe(x + 0.5, y + 0.5, clip);
    return pick(new SliceProjection(affine, plane, at, probe), probe, null, addressable, Set.of());
  }

  private @Nullable Identity pick(
      Projection projection,
      WireProbe probe,
      @Nullable Ray ray,
      Predicate<Identity> addressable,
      Set<String> drawn) {
    Candidate best = null;
    var hiddenShape = redrawing.getAsBoolean() ? currentShapeId() : null;
    for (var declaration : declarations) {
      var identity = declaration.identity();
      if (identity == null || !addressable.test(identity)) continue;
      if (drawn.contains(declaration.name()) && !isSelected(declaration)) continue;
      for (var shape : declaration.values()) {
        if (shape.id().equals(hiddenShape) && isSelected(declaration)) continue;
        var score = score(shape, projection, probe, ray);
        if (score == null) continue;
        var candidate = new Candidate(identity, score);
        if (best == null || Candidate.ORDER.compare(candidate, best) < 0) best = candidate;
      }
    }
    return best == null ? null : best.identity();
  }

  private @Nullable PickScore score(
      Shape shape, Projection projection, WireProbe probe, @Nullable Ray ray) {
    probe.reset();
    projectShape(shape, projection);
    if (probe.edge != null) return probe.edge;
    if (!probe.visible || !(shape.value() instanceof MemberValue.BoxValue box)) return null;
    double interior = projection.interior(box.span(), shape, ray);
    return Double.isFinite(interior) ? new PickScore(Double.POSITIVE_INFINITY, interior) : null;
  }

  // The wires stay visible through one another. A close stroke wins before a box interior.
  // Depth orders 3D interiors, and a smaller enclosing rectangle is more specific in a slice.
  private record PickScore(double distance, double order) {
    static final Comparator<PickScore> ORDER =
        Comparator.comparingDouble(PickScore::distance).thenComparingDouble(PickScore::order);
  }

  private record Candidate(Identity identity, PickScore score) {
    static final Comparator<Candidate> ORDER =
        Comparator.comparing(Candidate::score, PickScore.ORDER)
            .thenComparing(candidate -> candidate.identity().file())
            .thenComparing(candidate -> candidate.identity().name());
  }

  /// A segment's parameter range after clipping. Each limit measures its distance from a plane at
  /// the two original endpoints, so clipping never changes subsequent plane tests.
  private record Interval(double first, double last) {
    private static final Interval UNIT = new Interval(0, 1);
    private static final Interval EMPTY = new Interval(1, 0);

    Interval inside(double a, double b) {
      if (a < 0 && b < 0) return EMPTY;
      if (a < 0) return new Interval(Math.max(first, a / (a - b)), last);
      if (b < 0) return new Interval(first, Math.min(last, a / (a - b)));
      return this;
    }

    boolean empty() {
      return first > last;
    }
  }

  private static final class WireProbe {
    private final double x;
    private final double y;
    private final Rectangle clip;
    private final int reach = StudioTheme.px("space-2");
    private @Nullable PickScore edge;
    private boolean visible;

    WireProbe(double x, double y, Rectangle clip) {
      this.x = x;
      this.y = y;
      this.clip = clip;
    }

    void reset() {
      edge = null;
      visible = false;
    }

    void line(double ax, double ay, double bx, double by, double wa, double wb) {
      var interval =
          Interval.UNIT
              .inside(ax - clip.getMinX(), bx - clip.getMinX())
              .inside(clip.getMaxX() - ax, clip.getMaxX() - bx)
              .inside(ay - clip.getMinY(), by - clip.getMinY())
              .inside(clip.getMaxY() - ay, clip.getMaxY() - by);
      if (interval.empty()) return;
      visible = true;
      double dx = bx - ax, dy = by - ay;
      double length = dx * dx + dy * dy;
      double t =
          length == 0
              ? interval.first()
              : Math.clamp(
                  ((x - ax) * dx + (y - ay) * dy) / length, interval.first(), interval.last());
      double distance = Math.hypot(x - (ax + t * dx), y - (ay + t * dy));
      // Perspective division makes reciprocal depth linear along the projected segment.
      recordEdge(distance, 1 / ((1 - t) / wa + t / wb));
    }

    void marker(double px, double py, double depth) {
      recordEdge(Math.hypot(x - px, y - py), depth);
    }

    private void recordEdge(double distance, double depth) {
      if (!(distance <= reach)) return;
      var score = new PickScore(distance, depth);
      if (edge == null || PickScore.ORDER.compare(score, edge) < 0) edge = score;
    }
  }

  void paintScene(
      Graphics2D graphics, float[] matrix, int width, int height, java.awt.Rectangle canvas) {
    if (!hasSceneGeometry() || width < 1 || height < 1) return;
    paint(
        graphics,
        new SceneProjection(graphics, matrix, width, height),
        canvas,
        drawnElements.get());
  }

  /// Marks the accepted design cell under the pointer without changing the selected element.
  void paintHoverCell(
      Graphics2D graphics, DesignLayer.Picked cell, float[] matrix, int width, int height) {
    if (cell == null || width < 1 || height < 1) return;
    graphics.setColor(StudioTheme.color("cad-hover"));
    graphics.setStroke(new BasicStroke(StudioTheme.px("stroke-selection")));
    var projection = new SceneProjection(graphics, matrix, width, height);
    var point = new Point(cell.x(), cell.y(), cell.z());
    projection.box(new Span(point, point));
  }

  void paintSlice(
      Graphics2D g,
      AffineTransform affine,
      SliceSource.Plane plane,
      int at,
      java.awt.Rectangle canvas) {
    if (!visible()) return;
    paint(g, new SliceProjection(g, affine, plane, at), canvas, Set.of());
  }

  void paintStop(Graphics2D g, Span stop, float[] matrix, int width, int height) {
    if (width < 1 || height < 1) return;
    var projection = new SceneProjection(g, matrix, width, height);
    drawStop(g, stop, projection);
  }

  void paintStop(Graphics2D g, Span stop, AffineTransform affine, SliceSource.Plane plane, int at) {
    drawStop(g, stop, new SliceProjection(g, affine, plane, at));
  }

  /// Uses the same caption as the normal viewport, over this side's own outline.
  static void reviewOutlines(
      Graphics2D g,
      List<Span> spans,
      @Nullable Span selected,
      @Nullable String address,
      Camera camera,
      int width,
      int height,
      java.awt.Rectangle clip) {
    // A review comparison never walks, so its planes are the orbit ones.
    var projection =
        new SceneProjection(
            g, camera.viewProjection((double) width / height, false), width, height);
    var edges = new Trace();
    for (var span : spans) {
      projection.trace = span.equals(selected) && edges.isEmpty() ? edges : null;
      projection.box(span);
    }
    if (!edges.isEmpty()) {
      g.setFont(StudioTheme.font("ui-caption"));
      // Edges are kept only for the chosen span, and a chosen span comes with its address.
      label(g, Objects.requireNonNull(address), edges, clip, g.getColor(), true, List.of());
    }
  }

  private static void drawStop(Graphics2D g, Span stop, Projection projection) {
    g.setColor(StudioTheme.color("cad-conflict"));
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-selection")));
    projection.box(stop);
  }

  private void paint(
      Graphics2D g, Projection projection, java.awt.Rectangle clip, Set<String> drawn) {
    hits.clear();
    paintedBounds.setBounds(clip);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    var hairline = new BasicStroke(StudioTheme.px("stroke-hairline"));
    for (var declaration : declarations) {
      if (isSelected(declaration)) continue;
      boolean hovered = Objects.equals(declaration.name(), hoveredElement);
      if (!hovered && drawn.contains(declaration.name())) continue;
      g.setColor(StudioTheme.color(hovered ? "cad-hover" : "cad-dimension"));
      for (var shape : declaration.values()) {
        g.setStroke(
            hovered
                ? sideFootprint(shape, projection)
                    ? footprintStroke(true)
                    : ShapeStroke.forRole(shape.role(), true)
                : sideFootprint(shape, projection) ? footprintStroke(false) : hairline);
        projectShape(shape, projection);
      }
    }
    if (selected == null) return;
    // An extension can trace the very same limit with a heavier selection stroke. An underlay
    // keeps the editable wire legible over that stroke, including between its dashes.
    var underlay = (Graphics2D) g.create();
    try {
      underlay.setColor(StudioTheme.color("surface-canvas"));
      underlay.setStroke(
          new BasicStroke(
              StudioTheme.px("stroke-selection") + 2 * StudioTheme.px("stroke-hairline")));
      projection.underlay = underlay;
      paintSelected(g, projection, clip);
    } finally {
      underlay.dispose();
    }
  }

  private void paintSelected(Graphics2D g, Projection projection, java.awt.Rectangle clip) {
    g.setFont(StudioTheme.font("ui-caption"));
    paintSelectedWires(g, projection);
    // Complete every wire before placing captions, so a crossing edge cannot obscure a name.
    double sectionCell = sectionCellHeight(projection);
    var occupied = new ArrayList<>(labelObstacles.get());
    for (var hit : hits)
      if (sectionCell == 0 || !hit.shape.horizontalPath()) paintLabel(g, clip, hit, occupied, 0);
    if (sectionCell > 0)
      for (var hit : hits)
        if (hit.shape.horizontalPath()) paintLabel(g, clip, hit, occupied, sectionCell);
  }

  private static double sectionCellHeight(Projection projection) {
    return projection instanceof SliceProjection slice && slice.plane == Plane.SECTION
        ? Math.abs(slice.affine.getScaleY())
        : 0;
  }

  private void paintSelectedWires(Graphics2D g, Projection projection) {
    var active = currentShapeId();
    for (var declaration : declarations) {
      if (!isSelected(declaration)) continue;
      for (var shape : declaration.values()) {
        boolean current = shape.id().equals(active);
        if (current && redrawing.getAsBoolean()) continue;
        boolean hover = shapeHovered(shape);
        boolean pickHover = Objects.equals(hoveredElement, declaration.name());
        var ink = StudioTheme.color(ShapeStroke.ink(shape.role(), declaration.values().size()));
        g.setColor(pickHover ? StudioTheme.color("cad-hover") : hover ? ink.brighter() : ink);
        boolean emphasized = current || hover || pickHover;
        g.setStroke(
            sideFootprint(shape, projection)
                ? footprintStroke(emphasized)
                : ShapeStroke.forRole(shape.role(), emphasized));
        var hit = traces.computeIfAbsent(shape, Hit::new);
        hit.lines.clear();
        projection.trace = hit.lines;
        projectShape(shape, projection);
        projection.finishWire();
        projection.trace = null;
        if (!hit.lines.isEmpty()) hits.add(hit);
      }
    }
  }

  private void paintLabel(
      Graphics2D g, Rectangle clip, Hit hit, List<Rectangle> occupied, double sectionCell) {
    var shape = hit.shape;
    boolean current = shape.id().equals(currentShapeId());
    boolean hover = shapeHovered(shape);
    boolean pickHover = Objects.equals(hoveredElement, selected);
    hit.label =
        label(
            g,
            shape.name(),
            measurement(shape),
            hit.lines,
            clip,
            labelRoom.apply(clip),
            current && !pickHover,
            hover || pickHover,
            occupied,
            sectionCell);
    if (hit.label != null) occupied.add(hit.label);
  }

  private boolean shapeHovered(Shape shape) {
    return shapes != null && shapes.hovered().filter(shape.id()::equals).isPresent();
  }

  static java.awt.@Nullable Rectangle label(
      Graphics2D g,
      String name,
      List<Line2D.Double> lines,
      java.awt.Rectangle clip,
      java.awt.Color ink,
      boolean current,
      List<java.awt.Rectangle> occupied) {
    return label(g, name, "", lines, clip, clip, current, false, occupied, 0);
  }

  /// @param clip the drawing, where the wires' anchor is looked for
  /// @param space the part of the drawing the caption may cover
  private static java.awt.@Nullable Rectangle label(
      Graphics2D g,
      String name,
      String measurement,
      List<Line2D.Double> lines,
      java.awt.Rectangle clip,
      java.awt.Rectangle space,
      boolean current,
      boolean hover,
      List<java.awt.Rectangle> occupied,
      double sectionCell) {
    int pad = StudioTheme.px("space-4");
    var room = new Rectangle(space);
    // Keep the chip away from the drawing's hard clip.
    int edge = StudioTheme.px("space-4");
    room.grow(-edge, -edge);
    var dot = current ? "cad-selection" : hover ? "cad-hover" : null;
    int across = Caption.across(dot);
    var caption = Caption.fit(g, name, measurement, room.width - across, room.height - 2 * pad);
    if (caption == null) return null;
    var box =
        placeLabel(
            g,
            labelAnchor(lines, clip),
            caption.width() + across,
            caption.height() + 2 * pad,
            room,
            occupied,
            pad,
            sectionCell);
    if (box != null) caption.paint(g, box, pad, dot);
    return box;
  }

  private record Caption(List<TextLayout> lines, int width, int height) {
    /// Measure the same lines we paint, including the measurement's numeric face.
    static @Nullable Caption fit(
        Graphics2D g, String name, String measurement, int width, int height) {
      if (width <= 0 || height <= 0 || name.isEmpty() && measurement.isEmpty()) return null;
      var text = captionText(name, measurement);
      var iterator = text.getIterator();
      var breaker = new LineBreakMeasurer(iterator, g.getFontRenderContext());
      var lines = new ArrayList<TextLayout>();
      float usedHeight = 0;
      int usedWidth = 0;
      while (breaker.getPosition() < iterator.getEndIndex()) {
        var line = breaker.nextLayout(width);
        usedHeight += lineHeight(line);
        usedWidth = Math.max(usedWidth, (int) Math.ceil(line.getVisibleAdvance()));
        if (usedHeight > height || usedWidth > width) return null;
        lines.add(line);
      }
      return new Caption(lines, usedWidth, (int) Math.ceil(usedHeight));
    }

    private static AttributedString captionText(String name, String measurement) {
      String label = measurement.isEmpty() ? name : name + " " + measurement;
      var text = new AttributedString(label);
      text.addAttribute(TextAttribute.FONT, StudioTheme.font("ui-caption"));
      text.addAttribute(TextAttribute.FOREGROUND, StudioTheme.color("text-primary"));
      if (!measurement.isEmpty()) {
        int start = name.length() + 1;
        text.addAttribute(TextAttribute.FONT, StudioTheme.font("numeric"), start, label.length());
        text.addAttribute(
            TextAttribute.FOREGROUND, StudioTheme.color("text-secondary"), start, label.length());
      }
      return text;
    }

    private static float lineHeight(TextLayout line) {
      return line.getAscent() + line.getDescent() + line.getLeading();
    }

    /// The chip's width beyond its text: the side insets, and the dot with its gap when it has one.
    static int across(@Nullable String dot) {
      int lead = dot == null ? 0 : StudioTheme.px("space-6") + StudioTheme.px("space-6");
      return 2 * StudioTheme.px("space-8") + lead;
    }

    /// A filled chip with no outline, so it reads as a quiet note on the scene and not as one more
    /// wire. A selected or hovered shape's chip leads with a dot of that state's color, which ties
    /// it to the wire without boxing the text in the same strong ink.
    void paint(Graphics2D g, Rectangle box, int pad, @Nullable String dot) {
      int arc = 2 * StudioTheme.px("radius-md");
      g.setColor(StudioTheme.color("surface-raised"));
      g.fillRoundRect(box.x, box.y, box.width, box.height, arc, arc);
      // A neutral hairline keeps the chip's edge where the canvas is nearly its color, as in Light.
      g.setColor(StudioTheme.color("border-subtle"));
      g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
      g.drawRoundRect(box.x, box.y, box.width - 1, box.height - 1, arc, arc);
      int x = box.x + StudioTheme.px("space-8");
      if (dot != null) {
        int size = StudioTheme.px("space-6");
        g.setColor(StudioTheme.color(dot));
        g.fillOval(x, box.y + (box.height - size) / 2, size, size);
        x += 2 * size;
      }
      float y = box.y + pad;
      for (var line : lines) {
        line.draw(g, x, y + line.getAscent());
        y += lineHeight(line);
      }
    }
  }

  private static @Nullable Rectangle placeLabel(
      Graphics2D g,
      Point2D.Double anchor,
      int width,
      int height,
      Rectangle clip,
      List<Rectangle> occupied,
      int pad,
      double sectionCell) {
    if (!Double.isFinite(anchor.y)) return null;
    int gap = StudioTheme.px("space-6");
    int left = Math.clamp(Math.round(anchor.x + gap), clip.x, clip.x + clip.width - width);
    double preferredY = sectionCell > 0 ? anchor.y + gap : anchor.y - height - gap;
    int top = Math.clamp(Math.round(preferredY), clip.y, clip.y + clip.height - height);
    var preferred = new Rectangle(left, top, width, height);
    var reserved = sectionCell > 0 ? sectionWireBand(clip, anchor.y, sectionCell) : null;
    var best = nearestLabelBox(preferred, clip, occupied, reserved, pad);
    if (best != null && !best.equals(preferred)) {
      g.setColor(StudioTheme.color("border-subtle"));
      g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
      g.draw(
          new Line2D.Double(
              anchor.x,
              anchor.y,
              Math.clamp(anchor.x, best.x, best.getMaxX()),
              Math.clamp(anchor.y, best.y, best.getMaxY())));
    }
    return best;
  }

  private static Rectangle sectionWireBand(Rectangle clip, double face, double cellHeight) {
    // The wire lies on the lower face of any proposed cells at this height. Leave room for
    // that row as well as the thin crossing, even when a nearby caption displaces this one.
    int top = (int) Math.max(clip.getMinY(), Math.floor(face - cellHeight));
    int bottom = (int) Math.min(clip.getMaxY(), Math.ceil(face + StudioTheme.px("space-2")));
    return new Rectangle(clip.x, top, clip.width, bottom - top);
  }

  /// The uppermost endpoint of a visible edge anchors the caption, breaking ties to the left.
  private static Point2D.Double labelAnchor(List<Line2D.Double> lines, java.awt.Rectangle clip) {
    double ax = 0, ay = Double.POSITIVE_INFINITY;
    for (var lineSegment : lines) {
      if (!clip.intersectsLine(lineSegment) && !clip.contains(lineSegment.x1, lineSegment.y1))
        continue;
      if (lineSegment.y1 < ay || (lineSegment.y1 == ay && lineSegment.x1 < ax)) {
        ax = lineSegment.x1;
        ay = lineSegment.y1;
      }
      if (lineSegment.y2 < ay || (lineSegment.y2 == ay && lineSegment.x2 < ax)) {
        ax = lineSegment.x2;
        ay = lineSegment.y2;
      }
    }
    return new Point2D.Double(ax, ay);
  }

  /// Searches both sides of the preferred position without covering grips or earlier captions.
  private static java.awt.@Nullable Rectangle nearestLabelBox(
      java.awt.Rectangle preferred,
      java.awt.Rectangle clip,
      List<java.awt.Rectangle> occupied,
      @Nullable Rectangle reserved,
      int pad) {
    var box = new java.awt.Rectangle(preferred);
    int left = preferred.x, top = preferred.y, w = preferred.width, h = preferred.height;
    int bestX = 0, bestY = 0;
    double nearest = Double.POSITIVE_INFINITY;
    for (int column = 0; column <= 2 * clip.width / (w + pad) + 2; column++) {
      box.x =
          Math.clamp(
              left + (column % 2 == 0 ? column / 2 : -(column + 1) / 2) * (w + pad),
              clip.x,
              clip.x + clip.width - w);
      double dx = box.x - left;
      if (dx * dx >= nearest) continue;
      for (int step = 0; step <= 2 * clip.height / (h + pad) + 2; step++) {
        box.y = top + (step % 2 == 0 ? -step / 2 : (step + 1) / 2) * (h + pad);
        if (!clip.contains(box)
            || (reserved != null && reserved.intersects(box))
            || overlapsLabel(box, occupied)) continue;
        double dy = box.y - top;
        double distance = dx * dx + dy * dy;
        if (distance < nearest) {
          nearest = distance;
          bestX = box.x;
          bestY = box.y;
          if (distance == 0) break;
        }
      }
    }
    return Double.isFinite(nearest) ? new java.awt.Rectangle(bestX, bestY, w, h) : null;
  }

  private static String measurement(Shape shape) {
    return switch (shape.value()) {
      case MemberValue.BoxValue box -> {
        var span = box.span();
        long width = span.max().x() - span.min().x() + 1;
        long depth = span.max().z() - span.min().z() + 1;
        if (shape.footprint()) yield width + " × " + depth + " blocks";
        long height = span.max().y() - span.min().y() + 1;
        yield width + " × " + height + " × " + depth + " blocks";
      }
      case MemberValue.PositionsValue points -> {
        int count = points.points().size();
        yield count + (count == 1 ? " point" : " points");
      }
    };
  }

  private static boolean overlapsLabel(java.awt.Rectangle box, List<java.awt.Rectangle> occupied) {
    for (var other : occupied) if (box.intersects(other)) return true;
    return false;
  }

  private void projectShape(Shape shape, Projection projection) {
    if (shape.value() instanceof MemberValue.BoxValue box) {
      if (shape.footprint())
        projection.footprint(box.span(), shape.footprintY(), shape.hasFootprintLevel(), siteBounds);
      else projection.box(box.span());
    } else projection.path(path(shape), cut);
  }

  private static boolean sideFootprint(Shape shape, Projection projection) {
    return shape.footprint()
        && !shape.horizontalPath()
        && projection instanceof SliceProjection slice
        && slice.plane == SliceSource.Plane.SECTION;
  }

  private static BasicStroke footprintStroke(boolean current) {
    int dash = StudioTheme.px("space-4");
    return new BasicStroke(
        StudioTheme.px(current ? "stroke-selection" : "stroke-hairline"),
        BasicStroke.CAP_BUTT,
        BasicStroke.JOIN_MITER,
        10f,
        new float[] {dash, dash},
        0f);
  }

  private static boolean intersects(long min, long max, long at) {
    return min <= at && at <= max;
  }

  private abstract static class Projection implements OutlinePath.Wire {
    final @Nullable Graphics2D g;
    final @Nullable WireProbe probe;
    final Line2D.Double line = new Line2D.Double();
    private final Ellipse2D.Double marker = new Ellipse2D.Double();
    private final int radius = StudioTheme.px("space-2");
    @Nullable Trace trace;
    @Nullable Graphics2D underlay;
    private Path2D.@Nullable Double wire;
    private Path2D.@Nullable Double points;

    Projection(@Nullable Graphics2D g, @Nullable WireProbe probe) {
      this.g = g;
      this.probe = probe;
    }

    abstract void box(Span span);

    abstract void footprint(Span span, double height, boolean level, @Nullable Span siteBounds);

    abstract void path(OutlinePath path, @Nullable CutRegion cut);

    abstract double interior(Span box, Shape shape, @Nullable Ray ray);

    final void line(double x1, double y1, double x2, double y2) {
      line(x1, y1, x2, y2, 1, 1);
    }

    final void line(double x1, double y1, double x2, double y2, double w1, double w2) {
      // Without a graphics this is a pick. The test is on the graphics so drawing checks once.
      var canvas = g;
      if (canvas == null) {
        Objects.requireNonNull(probe).line(x1, y1, x2, y2, w1, w2);
        return;
      }
      line.setLine(x1, y1, x2, y2);
      if (trace != null) trace.edge(x1, y1, x2, y2);
      if (trace == null || underlay == null) {
        canvas.draw(line);
      } else {
        underlay.draw(line);
        if (wire == null) wire = new Path2D.Double();
        wire.moveTo(x1, y1);
        wire.lineTo(x2, y2);
      }
    }

    final void marker(double x, double y) {
      marker(x, y, 1);
    }

    final void marker(double x, double y, double depth) {
      var canvas = g;
      if (canvas == null) {
        Objects.requireNonNull(probe).marker(x, y, depth);
        return;
      }
      marker.setFrame(x - radius, y - radius, radius * 2, radius * 2);
      if (trace == null || underlay == null) {
        canvas.fill(marker);
      } else {
        trace.edge(x, y, x, y);
        underlay.draw(marker);
        if (points == null) points = new Path2D.Double();
        points.append(marker, false);
      }
    }

    // Stroke after all the backing edges: a box corner must not erase the edge it joins.
    void finishWire() {
      // Only drawing collects a wire or points to stroke.
      if (wire != null) {
        Objects.requireNonNull(g).draw(wire);
        wire.reset();
      }
      if (points != null) {
        Objects.requireNonNull(g).fill(points);
        points.reset();
      }
    }
  }

  private static final class SceneProjection extends Projection {
    private final float[] matrix;
    private final double halfWidth;
    private final double halfHeight;

    SceneProjection(Graphics2D g, float[] matrix, int width, int height) {
      this(g, matrix, width, height, null);
    }

    SceneProjection(float[] matrix, int width, int height, WireProbe probe) {
      this(null, matrix, width, height, probe);
    }

    private SceneProjection(
        @Nullable Graphics2D g, float[] matrix, int width, int height, @Nullable WireProbe probe) {
      super(g, probe);
      this.matrix = matrix;
      halfWidth = width / 2.0;
      halfHeight = height / 2.0;
    }

    @Override
    void box(Span span) {
      var min = span.min();
      var max = span.max();
      double x = max.x() + 1.0, y = max.y() + 1.0, z = max.z() + 1.0;
      for (int a = 0; a < 2; a++)
        for (int b = 0; b < 2; b++) {
          double yy = a == 0 ? min.y() : y;
          double zz = b == 0 ? min.z() : z;
          double xx = a == 0 ? min.x() : x;
          edge(min.x(), yy, zz, x, yy, zz);
          edge(xx, min.y(), zz, xx, y, zz);
          yy = b == 0 ? min.y() : y;
          edge(xx, yy, min.z(), xx, yy, z);
        }
    }

    @Override
    void footprint(Span span, double height, boolean level, @Nullable Span siteBounds) {
      var min = span.min();
      var max = span.max();
      double x1 = max.x() + 1.0, z1 = max.z() + 1.0;
      if (g != null) footprintGuides(min, x1, z1, height, siteBounds);
      edge(min.x(), height, min.z(), x1, height, min.z());
      edge(x1, height, min.z(), x1, height, z1);
      edge(x1, height, z1, min.x(), height, z1);
      edge(min.x(), height, z1, min.x(), height, min.z());
    }

    // The faded vertical guides lead to the working level. They do not enclose a volume.
    private void footprintGuides(
        Point min, double x1, double z1, double height, @Nullable Span siteBounds) {
      var canvas = Objects.requireNonNull(g);
      double depth = Math.max(x1 - min.x(), z1 - min.z());
      double bottom = siteBounds == null ? height - depth : siteBounds.min().y();
      double top = siteBounds == null ? height + depth : siteBounds.max().y() + 1.0;
      var color = canvas.getColor();
      var ink =
          new java.awt.Color(
              color.getRed(),
              color.getGreen(),
              color.getBlue(),
              StudioTheme.color("dock-overlay").getAlpha());
      var faded =
          new java.awt.Color(
              color.getRed(),
              color.getGreen(),
              color.getBlue(),
              StudioTheme.color("transparent").getAlpha());
      for (int corner = 0; corner < 4; corner++) {
        double x = (corner & 1) == 0 ? min.x() : x1;
        double z = (corner & 2) == 0 ? min.z() : z1;
        fade(x, height, z, bottom, ink, faded);
        fade(x, height, z, top, ink, faded);
      }
      canvas.setColor(color);
    }

    private void fade(
        double x, double y, double z, double end, java.awt.Color ink, java.awt.Color faded) {
      double near = component(3, x, y, z) + component(2, x, y, z);
      if (near <= 0 || end == y) return;
      double endNear = component(3, x, end, z) + component(2, x, end, z);
      if (endNear < 0) end = y + (end - y) * near / (near - endNear);
      double w0 = component(3, x, y, z), w1 = component(3, x, end, z);
      if (w0 <= 0 || w1 <= 0) return;
      float x0 = (float) pixelX(x, y, z, w0), y0 = (float) pixelY(x, y, z, w0);
      float x1 = (float) pixelX(x, end, z, w1), y1 = (float) pixelY(x, end, z, w1);
      if (x0 == x1 && y0 == y1 || !Float.isFinite(x1) || !Float.isFinite(y1)) return;
      var canvas = Objects.requireNonNull(g);
      canvas.setPaint(new java.awt.GradientPaint(x0, y0, ink, x1, y1, faded));
      line.setLine(x0, y0, x1, y1);
      canvas.draw(line);
    }

    @Override
    void path(OutlinePath path, @Nullable CutRegion cut) {
      path.scene(cut, this);
    }

    @Override
    public void vertex(double x, double y, double z) {
      double w = component(3, x, y, z), depth = component(2, x, y, z);
      if (w > 0 && depth >= -w && depth <= w) marker(pixelX(x, y, z, w), pixelY(x, y, z, w), w);
    }

    public void edge(double ax, double ay, double az, double bx, double by, double bz) {
      double wa = component(3, ax, ay, az), wb = component(3, bx, by, bz);
      double za = component(2, ax, ay, az), zb = component(2, bx, by, bz);
      var interval = Interval.UNIT.inside(wa + za, wb + zb).inside(wa - za, wb - zb);
      if (interval.empty()) return;
      double first = interval.first(), last = interval.last();
      double w1 = wa + first * (wb - wa), w2 = wa + last * (wb - wa);
      if (w1 <= 0 || w2 <= 0) return;
      double dx = bx - ax, dy = by - ay, dz = bz - az;
      line(
          pixelX(ax + first * dx, ay + first * dy, az + first * dz, w1),
          pixelY(ax + first * dx, ay + first * dy, az + first * dz, w1),
          pixelX(ax + last * dx, ay + last * dy, az + last * dz, w2),
          pixelY(ax + last * dx, ay + last * dy, az + last * dz, w2),
          w1,
          w2);
    }

    @Override
    double interior(Span span, Shape shape, @Nullable Ray ray) {
      // Only a slice picks without a ray.
      var sight = Objects.requireNonNull(ray);
      var min = span.min();
      var max = span.max();
      double middle = shape.footprintY();
      var crossing =
          sight.crossing(
              new double[] {min.x(), shape.footprint() ? middle : min.y(), min.z()},
              new double[] {
                max.x() + 1.0, shape.footprint() ? middle : max.y() + 1.0, max.z() + 1.0
              });
      if (crossing == null) return Double.POSITIVE_INFINITY;
      // When the near plane is inside a box, its first visible surface is the exit.
      double entry = visibleDepth(sight, crossing[0]);
      return Double.isFinite(entry) ? entry : visibleDepth(sight, crossing[1]);
    }

    private double visibleDepth(Ray ray, double t) {
      var origin = ray.origin();
      var direction = ray.direction();
      double x = origin[0] + t * direction[0];
      double y = origin[1] + t * direction[1];
      double z = origin[2] + t * direction[2];
      double w = component(3, x, y, z);
      return w > 0 && Math.abs(component(2, x, y, z)) <= w ? w : Double.POSITIVE_INFINITY;
    }

    private double component(int row, double x, double y, double z) {
      return matrix[row] * x + matrix[4 + row] * y + matrix[8 + row] * z + matrix[12 + row];
    }

    private double pixelX(double x, double y, double z, double w) {
      return (1 + component(0, x, y, z) / w) * halfWidth;
    }

    private double pixelY(double x, double y, double z, double w) {
      return (1 - component(1, x, y, z) / w) * halfHeight;
    }
  }

  private static final class SliceProjection extends Projection {
    private final AffineTransform affine;
    private final SliceSource.Plane plane;
    private final int at;

    SliceProjection(Graphics2D g, AffineTransform affine, SliceSource.Plane plane, int at) {
      this(g, affine, plane, at, null);
    }

    SliceProjection(AffineTransform affine, SliceSource.Plane plane, int at, WireProbe probe) {
      this(null, affine, plane, at, probe);
    }

    private SliceProjection(
        @Nullable Graphics2D g,
        AffineTransform affine,
        SliceSource.Plane plane,
        int at,
        @Nullable WireProbe probe) {
      super(g, probe);
      this.affine = affine;
      this.plane = plane;
      this.at = at;
    }

    @Override
    void box(Span span) {
      var min = span.min();
      var max = span.max();
      if (!intersects(OutlinePath.axis(min, plane), OutlinePath.axis(max, plane), at)) return;
      double x1 = x(min.x()), x2 = x(max.x() + 1.0);
      double y1 = y(vertical(min)), y2 = y(vertical(max) + 1.0);
      line(x1, y1, x2, y1);
      line(x2, y1, x2, y2);
      line(x2, y2, x1, y2);
      line(x1, y2, x1, y1);
    }

    @Override
    void footprint(Span span, double height, boolean level, @Nullable Span siteBounds) {
      var min = span.min();
      var max = span.max();
      double x1 = x(min.x()), x2 = x(max.x() + 1.0);
      if (plane == SliceSource.Plane.LAYER) {
        double z1 = y(min.z()), z2 = y(max.z() + 1.0);
        line(x1, z1, x2, z1);
        line(x2, z1, x2, z2);
        line(x2, z2, x1, z2);
        line(x1, z2, x1, z1);
      } else if (intersects(min.z(), max.z(), at)) {
        var clip = probe == null ? Objects.requireNonNull(g).getClipBounds() : probe.clip;
        double bottom = siteBounds == null ? clip.getMaxY() : y(siteBounds.min().y());
        double top = siteBounds == null ? clip.getMinY() : y(siteBounds.max().y() + 1.0);
        line(x1, bottom, x1, top);
        line(x2, bottom, x2, top);
        if (level && g != null) {
          var color = g.getColor();
          var dashed = g.getStroke();
          g.setColor(StudioTheme.color("cad-axis-y"));
          g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
          g.draw(new Line2D.Double(x1, y(height), x2, y(height)));
          g.setStroke(dashed);
          g.setColor(color);
        } else if (level) {
          line(x1, y(height), x2, y(height));
        }
      }
    }

    @Override
    double interior(Span span, Shape shape, @Nullable Ray ray) {
      if (shape.footprint() && plane == SliceSource.Plane.SECTION) return Double.POSITIVE_INFINITY;
      // Only a pick asks for an interior.
      var cursor = Objects.requireNonNull(probe);
      var min = span.min();
      var max = span.max();
      double x1 = x(min.x()), x2 = x(max.x() + 1.0);
      double y1 = y(vertical(min)), y2 = y(vertical(max) + 1.0);
      if (cursor.x < x1
          || cursor.x > x2
          || cursor.y < Math.min(y1, y2)
          || cursor.y > Math.max(y1, y2)) return Double.POSITIVE_INFINITY;
      return Math.abs((x2 - x1) * (y2 - y1));
    }

    @Override
    void path(OutlinePath path, @Nullable CutRegion cut) {
      path.slice(plane, at, this);
    }

    @Override
    public void edge(double ax, double ay, double az, double bx, double by, double bz) {
      line(x(ax), y(plane == Plane.LAYER ? az : ay), x(bx), y(plane == Plane.LAYER ? bz : by));
    }

    @Override
    public void vertex(double x, double y, double z) {
      marker(x(x), y(plane == Plane.LAYER ? z : y));
    }

    private long vertical(Point point) {
      return plane == SliceSource.Plane.LAYER ? point.z() : point.y();
    }

    private double x(double x) {
      return affine.getTranslateX() + x * affine.getScaleX();
    }

    private double y(double y) {
      return affine.getTranslateY() + y * affine.getScaleY();
    }
  }
}
