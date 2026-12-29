package org.assemblyengine.studio.schematic;

import java.awt.AlphaComposite;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.CellRoleWords;
import org.jspecify.annotations.Nullable;

/// The schematic: the site's cells, one slice at a time.
///
/// Top shows the layer at one Y, looking down; Side shows the section at one Z, looking north. Each
/// run of `ae/elementCells` is one mark, colored by its role, with a tick at every cell.
///
/// Conflict marks are the overlap of an element a conflict finding names with the cells other
/// elements write there. Nothing here decides what a cell holds: every run comes from the language
/// server.
///
/// Zoom with the menu shortcut key and the scroll wheel, around the pointer; scroll or drag to pan.
/// The right-click menu acts on the run or cell under the pointer.
///
/// This class owns what is shown (the site, the slice, the selection, the filters) and the
/// operations that change it. [Viewport] holds the geometry, [SchematicPainter] draws,
/// [SchematicMouse] reads the pointer and [SchematicMenu] builds the context menu. All of it runs
/// on the Swing event thread.
public final class SchematicView extends JComponent {
  private @Nullable ActionContext actionContext;
  private java.util.function.Predicate<java.awt.event.MouseEvent> placementMouse = e -> false;
  private Consumer<Graphics2D> placementPaint = g -> {};
  private java.util.function.Predicate<java.awt.event.MouseEvent> annotationMouse = e -> false;
  private Consumer<Graphics2D> annotationPaint = g -> {};
  private @Nullable BiConsumer<Graphics2D, AffineTransform> outlinePainter;
  private List<WorldPatch> worldPatches = List.of();
  private boolean worldShown = true;
  private java.util.function.Predicate<java.awt.event.MouseEvent> shapeMouse = e -> false;
  private java.util.function.Predicate<java.awt.event.MouseEvent> keepShapeSelection = e -> false;
  private java.util.function.Predicate<java.awt.event.MouseEvent> overlayClick = e -> false;
  private java.util.function.Predicate<java.awt.event.MouseEvent> toolClick = e -> false;

  public void shapeMouse(java.util.function.Predicate<java.awt.event.MouseEvent> mouse) {
    shapeMouse = mouse;
  }

  public void keepShapeSelection(java.util.function.Predicate<java.awt.event.MouseEvent> test) {
    keepShapeSelection = test;
  }

  /// Answers a click that lands on an overlay item, so it does not also choose the cell behind.
  public void overlayClick(java.util.function.Predicate<java.awt.event.MouseEvent> click) {
    overlayClick = click;
  }

  /// Answers a click that the active tool takes, before it chooses anything.
  public void toolClick(java.util.function.Predicate<java.awt.event.MouseEvent> click) {
    toolClick = click;
  }

  /// The element drawn at a point, or null over an empty cell or the labels.
  public @Nullable String elementAt(int px, int py) {
    var mark = markAt(px, py);
    return mark == null ? null : mark.element();
  }

  void chooseAt(java.awt.event.MouseEvent event) {
    if (toolClick.test(event) || overlayClick.test(event)) return;
    var mark = markAt(event.getX(), event.getY());
    if ((mark == null || Objects.equals(selected(), mark.element()))
        && keepShapeSelection.test(event)) return;
    if (planMarks != null) choosePlan(mark);
    else choose(mark == null ? null : mark.element());
  }

  private @Nullable Box outlineInSlice;

  /// Draws declared geometry above the cells but below the tool draft. The transform maps real
  /// world corner coordinates (X and Z for Top, X and Y for Side) to screen pixels.
  public void outlinePainter(BiConsumer<Graphics2D, AffineTransform> painter) {
    outlinePainter = painter;
  }

  public void placement(
      java.util.function.Predicate<java.awt.event.MouseEvent> mouse, Consumer<Graphics2D> paint) {
    placementMouse = mouse;
    placementPaint = paint;
  }

  /// Hooks canvas annotation pointer input and overlay painting over the slice grid.
  public void annotationOverlay(
      java.util.function.Predicate<java.awt.event.MouseEvent> mouse, Consumer<Graphics2D> paint) {
    annotationMouse = mouse;
    annotationPaint = paint;
  }

  public @Nullable Point placementCell(int px, int py) {
    if (Viewport.isOverLabels(px, py)) return null;
    var cell = viewport.cellAt(px, py);
    return new Point(cell.x(), cell.y(), cell.z());
  }

  /// The visible height in Side. In Top, the surface under the pointer: a design cell shown at the
  /// cut, else loaded ground, or null when neither is available. The sampler returns the top solid
  /// cell's level.
  public @Nullable Point levelCell(
      int px, int py, @Nullable BiFunction<Long, Long, @Nullable Point> ground) {
    var point = placementCell(px, py);
    if (point == null || mode() != Mode.PLAN) return point;
    if (hasShownRunAt(point)) return point;
    var loaded = loadedGroundLevel(point);
    if (loaded != null) return loaded;
    var sampled = ground == null ? null : ground.apply(point.x(), point.z());
    return sampled == null ? null : new Point(point.x(), sampled.y(), point.z());
  }

  private boolean hasShownRunAt(Point point) {
    for (var entry : cells.values())
      for (var run : entry)
        if (run.y() == point.y()
            && run.z() == point.z()
            && run.x() <= point.x()
            && run.lastX() >= point.x()
            && shown.contains(Role.of(run))) return true;
    return false;
  }

  private @Nullable Point loadedGroundLevel(Point point) {
    if (!worldShown) return null;
    for (var patch : worldPatches) {
      int height = patch.topFaceAt(point.x(), point.z());
      // A patch height is the plane of the ground's top face. The level is the cell underneath.
      if (height != WorldPatch.UNKNOWN_TOP_FACE) return new Point(point.x(), height - 1, point.z());
    }
    return null;
  }

  public double[] placementPixel(long x, long y, long z) {
    return shapePixel(x + 0.5, y + 0.5, z + 0.5);
  }

  public double cellSize() {
    return viewport.cell();
  }

  public boolean hasOutlineInSlice() {
    return outlineInSlice != null && planMarks == null;
  }

  public Rectangle drawingBounds() {
    int height = Math.max(0, getHeight() - Viewport.LABEL_HEIGHT);
    int inset = Math.min(height, Math.max(0, drawingInsetBottom.getAsInt()));
    return new Rectangle(
        Viewport.LABEL_WIDTH,
        Viewport.LABEL_HEIGHT,
        getWidth() - Viewport.LABEL_WIDTH,
        height - inset);
  }

  public double[] shapePixel(double x, double y, double z) {
    return new double[] {
      viewport.originX() + (x - viewport.extent().minX()) * viewport.cell(),
      viewport.originY()
          + (mode() == Mode.PLAN ? z - viewport.extent().minZ() : viewport.extent().maxY() + 1 - y)
              * viewport.cell()
    };
  }

  @Override
  protected void processMouseEvent(java.awt.event.MouseEvent event) {
    if (!placementMouse.test(event)
        && !annotationMouse.test(event)
        && (planMarks != null || !shapeMouse.test(event))) super.processMouseEvent(event);
  }

  @Override
  protected void processMouseMotionEvent(java.awt.event.MouseEvent event) {
    if (!placementMouse.test(event)
        && !annotationMouse.test(event)
        && (planMarks != null || !shapeMouse.test(event))) super.processMouseMotionEvent(event);
  }

  /// Routes zoom commands through the window's action availability.
  public void bindActions(ActionContext context) {
    actionContext = context;
  }

  /// The window's actions, or null for a view shown on its own.
  @Nullable ActionContext actionContext() {
    return actionContext;
  }

  @Nullable String zoomUnavailableReason(String id) {
    return actionContext == null ? null : actionContext.unavailableReason(id);
  }

  void zoomAction(String id, Runnable fallback) {
    if (actionContext == null) {
      fallback.run();
    } else {
      MenuBars.dispatch(actionContext, id);
    }
  }

  /// Which slice of the site the view shows.
  public enum Mode {
    /// The layer at one Y, looking down.
    PLAN,

    /// The section at one Z, looking north.
    ELEVATION
  }

  /// What a mark means for the cells it covers.
  public enum Role {
    /// The element places blocks.
    WRITE,

    /// The element clears blocks to air.
    CLEAR,

    /// The element takes over cells as found, with no block of its own.
    ADOPT,

    /// The engine held the element's cells out of the changes.
    HELD,

    /// A later element in the same file took the cells from the element that lists them.
    TAKEN,

    /// Two elements both write the cells. Computed here, not sent by the server.
    CONFLICT;

    /// The role's name as the interface shows it, in lower case.
    public String label() {
      return name().toLowerCase(Locale.ROOT);
    }

    public String inSentence() {
      return CellRoleWords.inSentence(displayName());
    }

    public String displayName() {
      return switch (this) {
        case WRITE -> CellRoleWords.WRITE;
        case CLEAR -> CellRoleWords.CLEAR;
        case ADOPT -> CellRoleWords.ADOPT;
        case HELD -> CellRoleWords.HELD;
        case TAKEN -> CellRoleWords.TAKEN;
        case CONFLICT -> CellRoleWords.CONFLICT;
      };
    }

    /// The role the language server names for a run, such as `write`.
    ///
    /// @throws IllegalArgumentException if the server sends a role the view does not know
    static Role of(String serverRole) {
      return valueOf(serverRole.toUpperCase(Locale.ROOT));
    }

    /// The role a run is drawn with. A run the engine reports as taken is drawn as taken whatever
    /// its own role, since the element no longer sets those cells.
    static Role of(Run run) {
      return run.takenBy() != null ? TAKEN : of(run.role());
    }
  }

  private Function<Role, String> roleActionName = Role::inSentence;
  private Supplier<Set<Role>> rolesBeyondSlice = Set::of;
  private BooleanSupplier sliceWhole = () -> true;

  public void onRoleActionName(Function<Role, String> names) {
    roleActionName = Objects.requireNonNull(names);
  }

  String roleActionName(Role role) {
    return roleActionName.apply(role);
  }

  /// Names the roles the design has outside the layer and section this view holds.
  public void onRolesBeyondSlice(Supplier<Set<Role>> roles) {
    rolesBeyondSlice = Objects.requireNonNull(roles);
  }

  /// Asks whether this view holds every cell of its layer or section. While it doesn't, a role it
  /// has no cell of may still have some there.
  public void onSliceWhole(BooleanSupplier whole) {
    sliceWhole = Objects.requireNonNull(whole);
  }

  boolean sliceWhole() {
    return sliceWhole.getAsBoolean();
  }

  // The roles the design has cells of, in the order the enum lists them.
  Set<Role> designRoles() {
    var roles = heldRoles(run -> true);
    roles.addAll(rolesBeyondSlice.get());
    return roles;
  }

  // The roles with a cell in the current layer or section, hidden ones among them.
  Set<Role> sliceRoles() {
    return heldRoles(viewport::inSlice);
  }

  private EnumSet<Role> heldRoles(Predicate<Run> where) {
    var roles = EnumSet.noneOf(Role.class);
    for (var runs : cells.values())
      for (var run : runs) if (where.test(run)) roles.add(Role.of(run));
    for (var conflict : conflicts) if (where.test(conflict.run())) roles.add(Role.CONFLICT);
    return roles;
  }

  /// A run as drawn: its element and role, which conflict marks add to the server's.
  public record Mark(String element, Role role, Run run, PlanCells.@Nullable Cell planCell) {
    public Mark(String element, Role role, Run run) {
      this(element, role, run, null);
    }

    /// How a saved plan changes the cell, or null for a mark that changes nothing or has no plan.
    PlanCellFiles.@Nullable Kind change() {
      return planCell == null || role != Role.WRITE && role != Role.CLEAR
          ? null
          : PlanCellFiles.kindOf(planCell.from(), planCell.to());
    }
  }

  /// What is under the pointer: a run, if any, and the cell's coordinates.
  ///
  /// @param mark the run under the pointer, or null over an empty cell
  public record Pointer(@Nullable Mark mark, int x, int y, int z) {}

  /// One loaded world tile projected onto the active plane, one pixel per block. Top rows increase
  /// in Z. Side rows decrease in Y. Transparent pixels carry no evidence.
  public record WorldPatch(
      int x, int top, java.awt.image.BufferedImage image, int @Nullable [] heights) {
    private static final int UNKNOWN_TOP_FACE = Integer.MIN_VALUE;

    public WorldPatch(int x, int top, java.awt.image.BufferedImage image) {
      this(x, top, image, null);
    }

    private int topFaceAt(long worldX, long worldZ) {
      long column = worldX - x, row = worldZ - top;
      if (heights == null
          || column < 0
          || row < 0
          || column >= image.getWidth()
          || row >= image.getHeight()) return UNKNOWN_TOP_FACE;
      return heights[(int) row * image.getWidth() + (int) column];
    }
  }

  public void setWorld(List<WorldPatch> tiles) {
    var previous = worldPatches;
    worldPatches = tiles;
    painter.setWorld(tiles);
    firePropertyChange("worldPatches", previous, tiles);
    repaint();
  }

  /// Hides the world projection without throwing away the tiles already drawn for the slice.
  public void setWorldShown(boolean shown) {
    worldShown = shown;
    painter.setWorldShown(shown);
    repaint();
  }

  /// The code of the finding whose elements' shared cells are marked: `compose.conflict`.
  public static final String CONFLICT_CODE = "AE3004";

  /// The zoom factor of one step in.
  static final double ZOOM_IN = 1.25;

  /// The zoom factor of one step out.
  static final double ZOOM_OUT = 0.8;

  private final java.awt.Dimension drawingSize = new java.awt.Dimension();
  private java.util.function.IntSupplier overlaidBottom = () -> 0;
  private java.util.function.IntSupplier drawingInsetBottom = () -> 0;
  private final Viewport viewport =
      new Viewport(() -> getSize(drawingSize), () -> overlaidBottom.getAsInt());
  private final Map<Mode, Viewport.Frame> framesByMode = new EnumMap<>(Mode.class);
  private final Map<Mode, Viewport.Frame> planFramesByMode = new EnumMap<>(Mode.class);
  private final SchematicPainter painter = new SchematicPainter(viewport);
  private final SchematicMenu menu = new SchematicMenu(this);

  private final Map<String, List<Run>> cells = new LinkedHashMap<>();
  private final List<Element> elements = new ArrayList<>();
  private final List<Mark> conflicts = new ArrayList<>();
  private Overlaps.Status conflictStatus = Overlaps.Status.COMPLETE;
  private final Set<Role> shown = EnumSet.allOf(Role.class);
  private final List<Runnable> viewListeners = new ArrayList<>();
  private Consumer<@Nullable String> onSelect = name -> {};
  private Consumer<@Nullable Pointer> onPointer = pointer -> {};
  private java.util.function.Predicate<String> hoverFilter = name -> true;
  private Consumer<PlanCells.@Nullable Cell> onPlanSelect = cell -> {};
  // This mark belongs to the installed plan and must remain on the active cut with its role shown.
  private @Nullable Mark selectedPlanMark;
  private @Nullable List<Mark> planMarks;

  private record DesignCut(int y, int z) {}

  private @Nullable DesignCut cutBeforePlan;
  private boolean siteLoaded;
  private boolean layerBelow = true;
  private boolean dimmed;
  private @Nullable String selectedDesignElement;
  private @Nullable Mark hover;

  // Where the pointer last was, which a pinch zooms around: gestures carry no position.
  private java.awt.@Nullable Point lastPointer;

  public SchematicView() {
    setFocusable(true);
    setOpaque(true);

    var mouse = new SchematicMouse(this);
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addMouseWheelListener(mouse);
    MacGestures.onMagnify(this, magnification -> zoomAt(1 + magnification, pinchX(), pinchY()));
    bindKeys();
    getAccessibleContext().setAccessibleName("Preview");
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) {
      accessibleContext =
          new AccessibleJComponent() {
            @Override
            public AccessibleRole getAccessibleRole() {
              return AccessibleRole.CANVAS;
            }

            @Override
            public String getAccessibleDescription() {
              var slice =
                  viewport.mode() == Mode.PLAN
                      ? "Top at Y " + viewport.layerY()
                      : "Side at Z " + viewport.sectionZ();
              if (planMarks != null) {
                var cell = selectedPlanCell();
                return slice
                    + ". Use left and right arrows to select planned cells; Tab moves focus."
                    + (cell == null ? "" : " " + planCellDescription(cell));
              }
              return slice
                  + (selectedDesignElement == null
                      ? ""
                      : ", " + selectedDesignElement + " selected");
            }
          };
    }
    return accessibleContext;
  }

  private void bindKeys() {
    bind("PAGE_UP", () -> step(1));
    bind("PAGE_DOWN", () -> step(-1));
    bind("E", () -> setMode(mode() == Mode.PLAN ? Mode.ELEVATION : Mode.PLAN));
    bind("L", () -> setLayerBelow(!layerBelow));
    bind("F", () -> frame(selected()));
    bind("EQUALS", () -> zoomAction("view.zoom-in", this::zoomIn));
    bind("MINUS", () -> zoomAction("view.zoom-out", this::zoomOut));
    bind("0", () -> zoomAction("view.zoom-reset", this::fit));
    bind("TAB", this::selectNext);
    bind("RIGHT", () -> selectPlanCell(1));
    bind("LEFT", () -> selectPlanCell(-1));
    bind("ESCAPE", () -> choose(null));
    // The view has no focused row, so the keys open the menu of the cell at its centre, which is
    // where Fit to site and framing put what the person is looking at.
    ContextMenus.installKeys(
        this, () -> new Rectangle(getWidth() / 2, getHeight() / 2, 0, 0), this::showMenu);
  }

  private void bind(String key, Runnable action) {
    getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), key);
    getActionMap()
        .put(
            key,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                action.run();
              }
            });
  }

  // A pinch zooms around the pointer, or around the center if it has not moved over the view yet.
  private int pinchX() {
    return lastPointer == null ? getWidth() / 2 : lastPointer.x;
  }

  private int pinchY() {
    return lastPointer == null ? getHeight() / 2 : lastPointer.y;
  }

  /// Replaces the elements and their cells, and the elements a conflict finding names.
  ///
  /// The first site the view receives also picks the slice it opens on: the top layer, and the
  /// middle section, of the first element that has a box.
  public void setSite(
      List<Element> siteElements, Map<String, List<Run>> siteCells, List<String> inConflict) {
    setSite(siteElements, siteCells, Overlaps.of(siteCells, inConflict));
  }

  public void setSite(
      List<Element> siteElements, Map<String, List<Run>> siteCells, Overlaps.Result result) {
    restoreDesignFrame();
    elements.clear();
    elements.addAll(siteElements);
    cells.clear();
    cells.putAll(siteCells);
    viewport.setExtent(Viewport.Extent.around(siteElements));

    conflicts.clear();
    conflictStatus = result.status();
    for (var overlap : result.overlaps()) {
      conflicts.add(new Mark(overlap.element(), Role.CONFLICT, overlap.run()));
    }

    hover = null;
    if (selectedDesignElement != null
        && elements.stream().noneMatch(element -> element.name().equals(selectedDesignElement))) {
      selectedDesignElement = null;
    }
    if (!siteLoaded && elements.stream().anyMatch(element -> element.box() != null)) {
      siteLoaded = true;
      openOnFirstBox();
    }
    fireView();
    repaint();
  }

  /// Replaces the cells with the part of a larger design the caller chose to show: the runs of one
  /// layer and one section, by element.
  ///
  /// `extent` sets the slider ranges. The drawing fits this slice's own runs. Runs with the role
  /// `conflict` are drawn over the others. The selection is kept even when the selected element has
  /// no run in this slice, since the slice is not the whole design.
  public void setSlice(Box extent, Map<String, List<Run>> sliceCells, @Nullable Box outlines) {
    setSlice(extent, sliceCells, outlines, false);
  }

  public void setSlice(
      Box extent, Map<String, List<Run>> sliceCells, @Nullable Box outlines, boolean keepFrame) {
    restoreDesignFrame();
    elements.clear();
    cells.clear();
    conflicts.clear();
    outlineInSlice = outlines;
    var bounds = keepFrame ? null : new SliceBounds();
    if (bounds != null) bounds.include(outlines);
    for (var entry : sliceCells.entrySet()) {
      elements.add(new Element(entry.getKey(), "", "", "", 0, 0, null));
      for (var run : entry.getValue()) {
        if (bounds != null && viewport.inSlice(run)) bounds.include(run);
        if (run.role().equals(Role.CONFLICT.label()))
          conflicts.add(new Mark(entry.getKey(), Role.CONFLICT, run));
        else cells.computeIfAbsent(entry.getKey(), name -> new ArrayList<>()).add(run);
      }
    }
    conflictStatus = Overlaps.Status.COMPLETE;
    viewport.setRange(Viewport.Extent.around(extent));
    if (bounds != null) viewport.frameSlice(bounds.extent());
    hover = null;
    fireView();
    repaint();
  }

  /// Shows a saved plan's cells. Top and Side keep their world-space reference when a revision
  /// overlaps the plan being inspected, even when the new plan has no cells at either cut. The
  /// working design has its own cuts and frames.
  public void setPlanCells(List<PlanCells.Cell> planCells) {
    Viewport.@Nullable Extent previousRange = null;
    if (cutBeforePlan == null) {
      framesByMode.put(mode(), viewport.frame());
      cutBeforePlan = new DesignCut(layerY(), sectionZ());
    } else if (planMarks != null && !planMarks.isEmpty()) {
      previousRange = viewport.range();
    }
    siteLoaded = false;
    elements.clear();
    cells.clear();
    conflicts.clear();
    outlineInSlice = null;
    var marks = new ArrayList<Mark>();
    var runs = new ArrayList<Run>();
    var bounds = new SliceBounds();
    for (var cell : planCells) {
      var role =
          switch (cell.kind()) {
            case WRITE -> Role.WRITE;
            case CLEAR -> Role.CLEAR;
            case CONFIRM -> Role.ADOPT;
            case CONFLICT -> Role.CONFLICT;
          };
      String block = cell.to() == null ? null : cell.to().block();
      var run = new Run(cell.y(), cell.z(), cell.x(), 1, role.label(), block);
      bounds.include(run);
      String owner = cell.owner() == null ? "" : cell.owner().element();
      marks.add(new Mark(owner, role, run, cell));
      runs.add(run);
    }
    planMarks = List.copyOf(marks);
    cells.put("", List.copyOf(runs));
    conflictStatus = Overlaps.Status.COMPLETE;
    hover = null;
    navigatePlan(previousRange, bounds.extent());
    // A new plan supplies its own claims, even at a coordinate the previous plan also used.
    choosePlan(null);
    fireView();
    repaint();
  }

  private void navigatePlan(
      Viewport.@Nullable Extent previousRange, Viewport.@Nullable Extent range) {
    if (range == null) {
      planFramesByMode.clear();
      viewport.setExtent(Viewport.Extent.around(List.of()));
      viewport.setLayerY(0);
      viewport.setSectionZ(0);
    } else {
      if (previousRange != null && overlaps(previousRange, range)) {
        planFramesByMode.put(mode(), viewport.frame());
        // An empty cut shows what changed at the inspected coordinate. Keep it until asked to move.
        forgetFrameIfSliceMoved(Mode.PLAN, layerY());
        forgetFrameIfSliceMoved(Mode.ELEVATION, sectionZ());
      } else {
        planFramesByMode.clear();
        viewport.setLayerY(defaultPlanCut(Mode.PLAN, range.firstY(), range.lastY()));
        viewport.setSectionZ(defaultPlanCut(Mode.ELEVATION, range.firstZ(), range.lastZ()));
      }
      // The bounds belong to the incoming plan, independently of the frame and inspected cuts.
      viewport.setExtent(range);
    }
    var kept = planFramesByMode.get(mode());
    if (kept == null) {
      framePlanSlice();
      viewport.fit();
    } else viewport.restore(kept);
  }

  private void forgetFrameIfSliceMoved(Mode plane, int at) {
    var frame = planFramesByMode.get(plane);
    if (frame == null) return;
    var slice = planSliceExtent(plane, at);
    if (slice != null && !overlaps(frame.extent(), slice)) planFramesByMode.remove(plane);
  }

  private static boolean overlaps(Viewport.Extent a, Viewport.Extent b) {
    return overlaps(a.minX(), a.maxX(), b.minX(), b.maxX())
        && overlaps(a.minY(), a.maxY(), b.minY(), b.maxY())
        && overlaps(a.minZ(), a.maxZ(), b.minZ(), b.maxZ());
  }

  private static boolean overlaps(long aMin, long aMax, long bMin, long bMax) {
    // Drawing margins alone cannot establish a shared world-space reference.
    int margin = Viewport.MARGIN;
    return aMin + margin <= bMax - margin && bMin + margin <= aMax - margin;
  }

  private int defaultPlanCut(Mode plane, int low, int high) {
    int middle = (int) (low + ((long) high - low) / 2);
    // Only a plan on show has cuts and frames of its own.
    var marks = Objects.requireNonNull(planMarks);
    int closest = coordinate(plane, marks.getFirst().run());
    for (var mark : marks) closest = nearer(closest, coordinate(plane, mark.run()), middle);
    return closest;
  }

  private static int coordinate(Mode plane, Run run) {
    return plane == Mode.PLAN ? run.y() : run.z();
  }

  private static int nearer(int first, int second, int middle) {
    long a = Math.abs((long) first - middle), b = Math.abs((long) second - middle);
    return a == b ? Math.min(first, second) : a < b ? first : second;
  }

  /// Retires the plan and restores the design's cuts before the caller reads the design again.
  public void restoreDesignFrame() {
    if (cutBeforePlan == null) return;
    viewport.setLayerY(cutBeforePlan.y());
    viewport.setSectionZ(cutBeforePlan.z());
    var frame = framesByMode.get(mode());
    if (frame != null) viewport.restore(frame);
    cutBeforePlan = null;
    planFramesByMode.clear();
    planMarks = null;
    cells.clear();
    hover = null;
    choosePlan(null);
  }

  // The whole plan sets the sliders. Only the drawing fits this plane's occupied cells.
  private void framePlanSlice() {
    int at = mode() == Mode.PLAN ? layerY() : sectionZ();
    viewport.frameSlice(planSliceExtent(mode(), at));
  }

  private Viewport.@Nullable Extent planSliceExtent(Mode plane, int at) {
    var bounds = new SliceBounds();
    for (var mark : Objects.requireNonNull(planMarks)) {
      var run = mark.run();
      if (coordinate(plane, run) == at) bounds.include(run);
    }
    return bounds.extent();
  }

  private static final class SliceBounds {
    long x0 = Long.MAX_VALUE, y0 = Long.MAX_VALUE, z0 = Long.MAX_VALUE;
    long x1 = Long.MIN_VALUE, y1 = Long.MIN_VALUE, z1 = Long.MIN_VALUE;

    void include(Run run) {
      x0 = Math.min(x0, run.x());
      x1 = Math.max(x1, run.lastX());
      y0 = Math.min(y0, run.y());
      y1 = Math.max(y1, run.y());
      z0 = Math.min(z0, run.z());
      z1 = Math.max(z1, run.z());
    }

    void include(@Nullable Box box) {
      if (box == null) return;
      x0 = Math.min(x0, box.minX());
      x1 = Math.max(x1, box.maxX());
      y0 = Math.min(y0, box.minY());
      y1 = Math.max(y1, box.maxY());
      z0 = Math.min(z0, box.minZ());
      z1 = Math.max(z1, box.maxZ());
    }

    Viewport.@Nullable Extent extent() {
      int m = Viewport.MARGIN;
      return x0 > x1 ? null : new Viewport.Extent(x0 - m, x1 + m, y0 - m, y1 + m, z0 - m, z1 + m);
    }
  }

  public Overlaps.Status conflictStatus() {
    return conflictStatus;
  }

  private void openOnFirstBox() {
    elements.stream()
        .map(Element::box)
        .filter(box -> box != null)
        .findFirst()
        .ifPresent(box -> {
          viewport.setLayerY(box.maxY());
          viewport.setSectionZ((int) (((long) box.minZ() + box.maxZ()) / 2));
        });
  }

  /// Sets the listener that hears an element chosen in the view, or null when the choice is
  /// cleared. It replaces any earlier one.
  public void onSelect(Consumer<@Nullable String> listener) {
    onSelect = listener;
  }

  public static String planCellDescription(PlanCells.Cell cell) {
    String change =
        switch (cell.kind()) {
          case WRITE -> "Write a block";
          case CLEAR -> "Clear a block";
          case CONFIRM -> "Keep the existing block";
          case CONFLICT -> "Conflicting claims";
        };
    String place = " at X " + cell.x() + ", Y " + cell.y() + ", Z " + cell.z() + ".";
    if (cell.kind() == PlanCells.Kind.CONFLICT)
      return change + place + " Claimed by " + String.join(", ", cell.contenders()) + ".";
    if (cell.owner() == null) return change + place + " No owner.";
    return change + place + " Owner: " + cell.owner().element() + ".";
  }

  /// Exact plan metadata behind the selected cell's summary.
  public static String planCellDetails(PlanCells.Cell cell) {
    var detail = new StringBuilder("Kind: ").append(cell.kind().name().toLowerCase(Locale.ROOT));
    detail
        .append("\nCell: ")
        .append(cell.x())
        .append(", ")
        .append(cell.y())
        .append(", ")
        .append(cell.z());
    if (cell.owner() != null)
      detail
          .append("\nOwner: ")
          .append(cell.owner().element())
          .append(" (")
          .append(cell.owner().role())
          .append(")");
    if (!cell.coOwners().isEmpty())
      detail.append("\nCo-owners: ").append(String.join(", ", cell.coOwners()));
    if (!cell.contenders().isEmpty())
      detail.append("\nContenders: ").append(String.join(", ", cell.contenders()));
    if (cell.from() != null) detail.append("\nFrom: ").append(describeContent(cell.from()));
    if (cell.to() != null) detail.append("\nTo: ").append(describeContent(cell.to()));
    return detail.toString();
  }

  private static String describeContent(PlanCells.Content content) {
    return content.block()
        + (content.properties().isEmpty()
            ? ""
            : " " + new java.util.TreeMap<>(content.properties()))
        + (content.payload() == null ? "" : " (payload present)");
  }

  /// Receives each change to the selected plan cell, including null when the selection is cleared.
  public void onPlanSelect(Consumer<PlanCells.@Nullable Cell> listener) {
    onPlanSelect = Objects.requireNonNull(listener);
  }

  public PlanCells.@Nullable Cell selectedPlanCell() {
    return selectedPlanMark == null ? null : selectedPlanMark.planCell();
  }

  private void choosePlan(@Nullable Mark mark) {
    if (Objects.equals(selectedPlanMark, mark)) return;
    selectedPlanMark = mark;
    onPlanSelect.accept(selectedPlanCell());
    repaint();
  }

  /// Sets the listener called as the pointer moves, with the run and cell under it, or null when it
  /// leaves. It replaces any earlier one.
  public void onPointer(Consumer<@Nullable Pointer> listener) {
    onPointer = listener;
  }

  /// Limits the hover outline to elements accepted by the current view-pick mode.
  public void hoverFilter(java.util.function.Predicate<String> accepted) {
    hoverFilter = Objects.requireNonNull(accepted);
    repaint();
  }

  /// Adds a listener that runs when the mode, layer, section, zoom or a filter changes, so the
  /// controls can follow. Returns what removes it, for a listener that closes before the view.
  public Runnable onViewChange(Runnable listener) {
    viewListeners.add(listener);
    return () -> viewListeners.remove(listener);
  }

  private final List<Runnable> panListeners = new ArrayList<>();

  /// Calls `listener` after the builder pans the drawing, which changes what is in view and nothing
  /// else the view listeners care about.
  public void onPan(Runnable listener) {
    panListeners.add(listener);
  }

  private void fireView() {
    // A listener may remove itself, or another, while the view tells them of a change.
    List.copyOf(viewListeners).forEach(Runnable::run);
  }

  /// Selects a design element from the editor, independently of a plan cell under inspection.
  public void select(@Nullable String element) {
    if (Objects.equals(selectedDesignElement, element)) return;
    selectedDesignElement = element;
    if (planMarks == null) repaint();
  }

  /// Selects an element as a click on it does, telling the select listener.
  public void choose(@Nullable String element) {
    if (planMarks != null) {
      if (element == null) choosePlan(null);
      return;
    }
    select(element);
    onSelect.accept(element);
  }

  /// The selected element's name, or null if nothing is selected.
  public @Nullable String selected() {
    if (planMarks == null) return selectedDesignElement;
    return selectedPlanMark == null || selectedPlanMark.element().isEmpty()
        ? null
        : selectedPlanMark.element();
  }

  public Mode mode() {
    return viewport.mode();
  }

  /// Switches between Top and Side, fitting the slice on first entry.
  public void setMode(Mode mode) {
    var from = viewport.mode();
    var frames = planMarks == null ? framesByMode : planFramesByMode;
    if (from != mode) frames.put(from, viewport.frame());
    viewport.setMode(mode);
    hover = null;
    clearHiddenPlanHighlights();
    // A view the builder left comes back as they left it: its frame is theirs.
    var kept = from == mode ? null : frames.get(mode);
    if (kept == null) {
      fit();
      return;
    }
    viewport.restore(kept);
    fireView();
    repaint();
  }

  public SiteState.Slice rememberSlice(Mode plane, boolean includeFrame) {
    int at =
        cutBeforePlan == null
            ? plane == Mode.PLAN ? layerY() : sectionZ()
            : plane == Mode.PLAN ? cutBeforePlan.y() : cutBeforePlan.z();
    var frame =
        includeFrame
            ? planMarks == null && plane == mode() ? viewport.frame() : framesByMode.get(plane)
            : null;
    return new SiteState.Slice(at, frame == null ? null : frame.remembered());
  }

  public void restoreSliceFrame(Mode plane, SiteState.SliceFrame saved) {
    var frame = Viewport.Frame.from(saved);
    if (plane == mode()) viewport.restore(frame);
    else framesByMode.put(plane, frame);
  }

  /// Forgets the frame kept for one view, as when it was made before the builder ever saw it.
  public void forgetFrame(Mode mode) {
    framesByMode.remove(mode);
  }

  /// Forgets the frames of the views the builder left, as when the design they framed is gone.
  public void forgetFrames() {
    framesByMode.clear();
  }

  /// The Y of the layer Top shows.
  public int layerY() {
    return viewport.layerY();
  }

  /// The Z of the section Side shows.
  public int sectionZ() {
    return viewport.sectionZ();
  }

  /// The lowest and highest layer Y of the site, as `{low, high}`.
  public int[] yRange() {
    var extent = viewport.range();
    return new int[] {extent.firstY(), extent.lastY()};
  }

  /// The lowest and highest section Z of the site, as `{low, high}`.
  public int[] zRange() {
    var extent = viewport.range();
    return new int[] {extent.firstZ(), extent.lastZ()};
  }

  public void setLayerY(int y) {
    placeCut(Mode.PLAN, y);
    clearHiddenPlanHighlights();
    fireView();
    repaint();
  }

  public void setSectionZ(int z) {
    placeCut(Mode.ELEVATION, z);
    clearHiddenPlanHighlights();
    fireView();
    repaint();
  }

  private void placeCut(Mode plane, int at) {
    boolean top = plane == Mode.PLAN;
    int previous = top ? layerY() : sectionZ();
    if (top) viewport.setLayerY(at);
    else viewport.setSectionZ(at);
    if (planMarks == null || at == previous) return;
    // A plan slice can be far from the previous one. Fit the new cut and keep that frame on return.
    planFramesByMode.remove(plane);
    if (mode() == plane) {
      framePlanSlice();
      viewport.fit();
    }
  }

  /// Whether a plan outlines the cells one layer down.
  public boolean layerBelow() {
    return layerBelow;
  }

  public void setLayerBelow(boolean on) {
    layerBelow = on;
    fireView();
    repaint();
  }

  /// Whether marks of a role are drawn.
  public boolean isShown(Role role) {
    return shown.contains(role);
  }

  public void setShown(Role role, boolean on) {
    if (on) shown.add(role);
    else shown.remove(role);
    clearHiddenPlanHighlights();
    fireView();
    repaint();
  }

  /// Draws everything at half strength, for a site the server no longer holds as current.
  public void setDimmed(boolean dimmed) {
    this.dimmed = dimmed;
    repaint();
  }

  /// The zoom against the size that fits the whole site: 1 is fit.
  public double zoom() {
    return viewport.zoom();
  }

  /// Back to the whole site in view.
  public void fit() {
    if (planMarks != null) framePlanSlice();
    resetFrame();
  }

  private void resetFrame() {
    viewport.fit();
    fireView();
    repaint();
  }

  /// Fit a shape independently of the full extent the slice slider can reach.
  public void fitBounds(Box box) {
    var bounds = new SliceBounds();
    bounds.include(box);
    viewport.frameSlice(bounds.extent());
    resetFrame();
  }

  /// Says how many pixels along the bottom of the view an overlay covers, such as a notice row laid
  /// out below it. The frame spans the view and those pixels together, so a row that grows or goes
  /// away does not shift the drawing; a fit keeps its cells out of the covered strip.
  public void overlaidBottom(java.util.function.IntSupplier pixels) {
    overlaidBottom = pixels;
  }

  public void drawingInsetBottom(java.util.function.IntSupplier pixels) {
    drawingInsetBottom = pixels;
  }

  /// Zooms by a factor, keeping the cell under a point where it is.
  public void zoomAt(double factor, int px, int py) {
    viewport.zoomAt(factor, px, py);
    fireView();
    repaint();
  }

  /// Zooms in one step around the center of the view.
  public void zoomIn() {
    zoomAt(ZOOM_IN, getWidth() / 2, getHeight() / 2);
  }

  /// Zooms out one step around the center of the view.
  public void zoomOut() {
    zoomAt(ZOOM_OUT, getWidth() / 2, getHeight() / 2);
  }

  /// Pans the projection without changing the active layer or selected geometry.
  public void panBy(double dx, double dy) {
    viewport.panBy(dx, dy);
    panListeners.forEach(Runnable::run);
    repaint();
  }

  public enum RevealResult {
    SHOWN,
    LIMIT_EXCEEDED,
    NOT_FOUND,
    UNAVAILABLE
  }

  /// Shows an available conflict's plan layer, selected and framed, or leaves the view intact.
  public RevealResult showConflict(String element) {
    if (conflictStatus == Overlaps.Status.LIMIT_EXCEEDED) return RevealResult.LIMIT_EXCEEDED;
    var mark = conflicts.stream().filter(m -> m.element().equals(element)).findFirst();
    if (mark.isEmpty()) {
      return RevealResult.NOT_FOUND;
    }

    viewport.setLayerY(mark.get().run().y());
    viewport.setMode(Mode.PLAN);
    shown.add(Role.CONFLICT);
    select(element);
    fit();
    frame(element);
    return RevealResult.SHOWN;
  }

  /// Shows the section at a Z, as the elevation menu item does.
  void showSectionAt(int z) {
    placeCut(Mode.ELEVATION, z);
    setMode(Mode.ELEVATION);
  }

  /// Shows the plan at a Y, as the plan menu item does.
  void showPlanAt(int y) {
    placeCut(Mode.PLAN, y);
    setMode(Mode.PLAN);
  }

  /// Zooms to an element's runs in this slice, centered. With no element, fits the whole site.
  public void frame(@Nullable String element) {
    if (element == null) {
      fit();
      return;
    }

    var runs = visible().stream().filter(m -> m.element().equals(element)).map(Mark::run);
    viewport
        .projectedBounds(runs)
        .ifPresent(box -> {
          viewport.frame(box);
          fireView();
          repaint();
        });
  }

  // Page up raises the layer's Y, or lowers the section's Z, which is toward north.
  private void step(int by) {
    var extent = viewport.range();
    if (mode() == Mode.PLAN) setLayerY(steppedCut(layerY(), by, extent.firstY(), extent.lastY()));
    else setSectionZ(steppedCut(sectionZ(), -by, extent.firstZ(), extent.lastZ()));
  }

  private int steppedCut(int at, int by, int low, int high) {
    // As in the cut bar, include a retained plan cut so a step cannot run in reverse.
    if (planMarks != null) {
      low = Math.min(low, at);
      high = Math.max(high, at);
    }
    int next = Viewport.clamp((long) at + by);
    return Math.max(low, Math.min(high, next));
  }

  private void selectNext() {
    if (planMarks != null) return;
    var names = elements.stream().map(Element::name).toList();
    if (names.isEmpty()) return;
    int i = names.indexOf(selectedDesignElement);
    choose(names.get((i + 1) % names.size()));
  }

  private void selectPlanCell(int direction) {
    if (planMarks == null) return;
    var marks = visible();
    if (marks.isEmpty()) return;
    int selectedIndex = marks.indexOf(selectedPlanMark);
    int target =
        selectedIndex < 0
            ? (direction > 0 ? 0 : marks.size() - 1)
            : Math.floorMod(selectedIndex + direction, marks.size());
    choosePlan(marks.get(target));
  }

  private void clearHiddenPlanHighlights() {
    if (planMarks == null) return;
    if (hover != null && !isShownInSlice(hover)) hover = null;
    if (selectedPlanMark != null && !isShownInSlice(selectedPlanMark)) choosePlan(null);
  }

  private boolean isShownInSlice(Mark mark) {
    return shown.contains(mark.role()) && viewport.inSlice(mark.run());
  }

  /// The marks in the current slice: each element's runs, then the conflict marks over them.
  ///
  /// The order is paint order, so a later mark covers an earlier one.
  public List<Mark> visible() {
    var marks = new ArrayList<Mark>();
    if (planMarks != null) {
      for (var mark : planMarks) if (isShownInSlice(mark)) marks.add(mark);
      return marks;
    }
    for (var entry : cells.entrySet()) {
      for (var run : entry.getValue()) {
        var role = Role.of(run);
        if (shown.contains(role) && viewport.inSlice(run)) {
          marks.add(new Mark(entry.getKey(), role, run));
        }
      }
    }

    for (var conflict : conflicts) {
      if (shown.contains(Role.CONFLICT) && viewport.inSlice(conflict.run())) {
        marks.add(conflict);
      }
    }
    return marks;
  }

  /// The topmost mark under a point, or null over an empty cell or the labels.
  ///
  /// A taken mark is only drawn, never picked: the element that took the cells holds them, so a
  /// click selects it whatever order the runs are listed in.
  @Nullable Mark markAt(int px, int py) {
    if (Viewport.isOverLabels(px, py)) {
      return null;
    }

    double c = viewport.cell();
    double ox = viewport.originX(), oy = viewport.originY();
    var marks = visible();
    for (int i = marks.size() - 1; i >= 0; i--) {
      if (marks.get(i).role() == Role.TAKEN) continue;
      if (viewport.project(marks.get(i).run(), c, ox, oy).contains(px, py)) {
        return marks.get(i);
      }
    }
    return null;
  }

  void pointerAt(int px, int py) {
    lastPointer = new java.awt.Point(px, py);
    var mark = markAt(px, py);
    if (!Objects.equals(mark, hover)) {
      hover = mark;
      repaint();
    }

    if (Viewport.isOverLabels(px, py)) {
      onPointer.accept(null);
      return;
    }

    var at = viewport.cellAt(px, py);
    onPointer.accept(new Pointer(mark, at.x(), at.y(), at.z()));
  }

  void pointerLeft() {
    hover = null;
    onPointer.accept(null);
    repaint();
  }

  void showMenu(int px, int py) {
    menuAt(px, py).show(this, px, py);
  }

  /// The right-click menu at a point: actions on the run or cell there, then on the view.
  JPopupMenu menuAt(int px, int py) {
    return menu.build(planMarks == null ? markAt(px, py) : null, viewport.cellAt(px, py), px, py);
  }

  private int paintedRoles;
  private List<Rectangle> selectionMarks = List.of();

  public int paintedRoles() {
    return paintedRoles;
  }

  private Set<PlanCellFiles.Kind> paintedChanges = Set.of();

  /// The ways the saved plan's cells in the drawn slice change the world.
  public Set<PlanCellFiles.Kind> paintedChanges() {
    return paintedChanges;
  }

  /// The selected element's frame edges with their corner handles, and its name tag, as last
  /// painted in this view's coordinates. Captions painted over the schematic read this to keep
  /// clear of them, so it is current while [#paintComponent] paints the outlines.
  public List<Rectangle> selectionMarkBounds() {
    return selectionMarks.stream().map(Rectangle::new).toList();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    var scene =
        new SchematicPainter.Scene(
            visible(),
            cells,
            layerBelow,
            dimmed,
            selected(),
            hover == null || hoverFilter.test(hover.element()) ? hover : null);
    var painted = painter.paint(g, scene);
    paintedRoles = painted.roles();
    paintedChanges = painted.changes();
    selectionMarks = painted.selectionMarks();
    g.clip(drawingBounds());
    if (outlinePainter != null && planMarks == null) paintOutlines(g, outlinePainter);
    annotationPaint.accept(g);
    placementPaint.accept(g);
    g.dispose();
  }

  private void paintOutlines(Graphics2D graphics, BiConsumer<Graphics2D, AffineTransform> painter) {
    var g = (Graphics2D) graphics.create();
    g.setComposite(AlphaComposite.SrcOver);
    var extent = viewport.extent();
    double cell = viewport.cell();
    double x = viewport.originX() - extent.minX() * cell;
    boolean top = mode() == Mode.PLAN;
    double y = viewport.originY() + (top ? -extent.minZ() : extent.maxY() + 1) * cell;
    painter.accept(g, new AffineTransform(cell, 0, 0, top ? cell : -cell, x, y));
    g.dispose();
  }
}
