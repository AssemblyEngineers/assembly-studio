package org.assemblyengine.studio.view3d;

import java.awt.Cursor;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Canvas-first annotation controller mounted on [View3dPane].
///
/// Handles free-space point and box placement across 3D, Top and Side views, renders saved box
/// wireframes and live drafts through [AnnotationOverlay], and anchors the inline
/// [AnnotationPopover] directly beside the annotated point or region.
public final class AnnotationCanvas implements AutoCloseable {
  /// A design cell hit under a ray, with its owning element when known.
  public record DesignPick(Annotation.Position cell, Optional<String> element) {}

  /// Callbacks supplied by the annotations owner (file persistence, selection and permissions).
  public interface Host {
    List<Annotation> notes();

    boolean visible();

    @Nullable String selectedId();

    boolean canEdit();

    Optional<DesignPick> pickDesignCell(Ray ray);

    String targetLabel(Optional<String> pickedElement);

    String linkText(Annotation note);

    void select(String id);

    void openCoordinatesForm();

    CompletableFuture<?> saveNewPoint(
        Annotation.Position at, String note, boolean keepTarget, Optional<String> pickedElement);

    CompletableFuture<?> saveNewBox(
        Annotation.Box box, String note, boolean keepTarget, Optional<String> pickedElement);

    CompletableFuture<?> saveEdit(
        Annotation original,
        Optional<Annotation.Position> at,
        Optional<Annotation.Box> box,
        String note);

    void toggleDone(Annotation note);

    void copy(Annotation note);

    void remove(Annotation note);

    void stateChanged();
  }

  private enum Phase {
    IDLE,
    PLACING_POINT,
    PLACING_BOX_FIRST,
    PLACING_BOX_SECOND,
    PLACING_BOX_HEIGHT,
    COMPOSING,
    INSPECTING
  }

  private static final int DRAG_SLOP = PreviewPointer.TRAVEL_PIXELS;

  private final View3dPane pane;
  private final AnnotationOverlay overlay = new AnnotationOverlay();
  private final AnnotationBar bar;
  private final AnnotationPopover popover;
  private @Nullable Host host;
  private Phase phase = Phase.IDLE;
  private @Nullable String hoveredId;
  private Annotation.@Nullable Position hoverCell;
  private @Nullable Point pointerPixel;
  private Annotation.@Nullable Position firstCorner;
  private Annotation.@Nullable Position secondCorner;
  private int heightAnchorY;
  private int heightStartPixelY;
  private int boxTopY;
  private @Nullable Point pressPixel;
  private Annotation.@Nullable Position pressCell;
  private Optional<String> pickedElement = Optional.empty();
  private boolean draggingBox;
  private Annotation.@Nullable Position composingPoint;
  private Annotation.@Nullable Box composingBox;
  private @Nullable Annotation inspectingNote;
  private boolean keysInstalled;
  private final KeyEventDispatcher keyDispatcher = this::dispatchKey;

  AnnotationCanvas(View3dPane pane, PreviewCanvas layers) {
    this.pane = pane;
    bar = new AnnotationBar(this::switchMode, this::openCoordinates, this::cancel);
    popover =
        new AnnotationPopover(
            new PopoverActions(),
            this::popoverDismissed,
            this::previewPointChanged,
            this::previewBoxChanged,
            this::repositionOverlays);
    layers.annotationOverlays(bar, popover, this::popoverAnchor);
  }

  public void bind(Host host) {
    this.host = host;
    refreshDisplay();
  }

  public boolean isActive() {
    return phase != Phase.IDLE && phase != Phase.INSPECTING;
  }

  public boolean isPlacing() {
    return phase == Phase.PLACING_POINT
        || phase == Phase.PLACING_BOX_FIRST
        || phase == Phase.PLACING_BOX_SECOND
        || phase == Phase.PLACING_BOX_HEIGHT;
  }

  public boolean isBoxMode() {
    return phase == Phase.PLACING_BOX_FIRST
        || phase == Phase.PLACING_BOX_SECOND
        || phase == Phase.PLACING_BOX_HEIGHT
        || (phase == Phase.COMPOSING && composingBox != null);
  }

  public boolean isPopoverOpen() {
    return popover.isVisible();
  }

  /// Starts canvas annotation mode in point or box mode. Keeps 3D, Top or Side view.
  public void start(boolean boxMode) {
    if (host == null || !host.canEdit()) return;
    if (pane.mode() != ViewMode.SCENE
        && pane.mode() != ViewMode.PLAN
        && pane.mode() != ViewMode.ELEVATION) {
      pane.setMode(ViewMode.SCENE);
    }
    popover.closeNow();
    resetDraft();
    phase = boxMode ? Phase.PLACING_BOX_FIRST : Phase.PLACING_POINT;
    installKeys();
    updateBar();
    updateCursor();
    pane.focusCanvasWithoutGrip();
    notifyStateChanged();
  }

  /// Cancels active canvas placement or closes an open popover.
  public void cancel() {
    if (phase == Phase.IDLE) return;
    if (popover.isVisible()) {
      popover.closeNow();
      return;
    }
    exitToIdle();
  }

  /// Opens the inline reader/editor popover for an existing annotation.
  public void inspect(Annotation note) {
    if (host == null || note == null) return;
    resetDraft();
    uninstallKeys();
    bar.setVisible(false);
    inspectingNote = note;
    phase = Phase.INSPECTING;
    popover.openInspect(note);
    updateCursor();
    repositionOverlays();
    notifyStateChanged();
  }

  /// Called when the notes list or selection changes externally.
  public void notesChanged() {
    if (host == null) return;
    var inspecting = inspectingNote;
    if (phase == Phase.INSPECTING && inspecting != null) {
      var updated =
          host.notes().stream()
              .filter(note -> note.id().equals(inspecting.id()))
              .findFirst()
              .orElse(null);
      inspectingNote = updated;
      popover.refreshInspected(host.notes());
    }
    refreshDisplay();
  }

  void viewChanged() {
    if (pane.mode() != ViewMode.SCENE
        && pane.mode() != ViewMode.PLAN
        && pane.mode() != ViewMode.ELEVATION) {
      if (phase != Phase.IDLE) exitToIdle();
      return;
    }
    if (phase == Phase.PLACING_BOX_HEIGHT && pane.mode() != ViewMode.SCENE) {
      // Top and Side have no 3D vertical pull step; go straight to the inline composer.
      openBoxComposer(currentDraftBox());
      return;
    }
    updateBar();
    repositionOverlays();
  }

  void cameraOrLayoutChanged() {
    if (popover.isVisible()) repositionOverlays();
  }

  void paintScene(Graphics2D g, float[] matrix, int width, int height) {
    if (host == null) return;
    overlay.paintScene(
        g,
        matrix,
        width,
        height,
        host.notes(),
        host.visible(),
        host.selectedId(),
        hoveredId,
        currentDraft());
  }

  void paintSlice(Graphics2D g, SchematicView slice) {
    if (host == null) return;
    overlay.paintSlice(
        g, slice, host.notes(), host.visible(), host.selectedId(), hoveredId, currentDraft());
  }

  /// Handles pointer events on the 3D scene. Returns true when consumed.
  boolean handleSceneMouse(MouseEvent event) {
    if (host == null) return false;
    if (isPlacing()) return handlePlacementMouse(event, false);
    if (event.getID() == MouseEvent.MOUSE_MOVED) {
      updateSceneHover(event.getX(), event.getY());
      return false;
    }
    if (event.getID() == MouseEvent.MOUSE_EXITED) {
      setHovered(null);
      return false;
    }
    return false;
  }

  /// Handles completed primary clicks on the 3D scene (from [CameraMouse]). Returns true when
  /// consumed.
  boolean handleSceneClick(int x, int y) {
    if (host == null || !pane.editBounds().contains(x, y)) return false;
    if (phase == Phase.PLACING_POINT) {
      var resolved = resolveScenePick(x, y, null, true);
      if (resolved != null) {
        pickedElement = resolved.element();
        openPointComposer(resolved.cell());
      }
      return true;
    }
    if (isPlacing()) return true;
    if (phase == Phase.COMPOSING) return true;
    if (host.visible()) {
      var hit =
          overlay.hitScene(
              x, y, pane.viewProjection(), pane.getWidth(), pane.getHeight(), host.notes());
      if (hit != null) {
        host.select(hit.id());
        inspect(hit);
        return true;
      }
    }
    if (phase == Phase.INSPECTING) {
      popover.closeNow();
    }
    return false;
  }

  /// Handles pointer events on Top or Side slice views. Returns true when consumed.
  boolean handleSliceMouse(MouseEvent event) {
    if (host == null) return false;
    if (isPlacing()) return handlePlacementMouse(event, true);
    int id = event.getID();
    if (id == MouseEvent.MOUSE_MOVED) {
      updateSliceHover(event.getX(), event.getY());
      return false;
    }
    if (id == MouseEvent.MOUSE_EXITED) {
      setHovered(null);
      return false;
    }
    if (id == MouseEvent.MOUSE_PRESSED && SwingUtilities.isLeftMouseButton(event)) {
      pressPixel = event.getPoint();
      return false;
    }
    if (id == MouseEvent.MOUSE_RELEASED && SwingUtilities.isLeftMouseButton(event)) {
      boolean cleanClick =
          pressPixel != null
              && Math.abs(event.getX() - pressPixel.x) <= DRAG_SLOP
              && Math.abs(event.getY() - pressPixel.y) <= DRAG_SLOP;
      pressPixel = null;
      if (!cleanClick) return false;
      if (host.visible()) {
        var hit = overlay.hitSlice(event.getX(), event.getY(), pane.sliceView(), host.notes());
        if (hit != null) {
          host.select(hit.id());
          inspect(hit);
          return true;
        }
      }
      if (phase == Phase.INSPECTING) popover.closeNow();
    }
    return false;
  }

  private boolean handlePlacementMouse(MouseEvent event, boolean slice) {
    if (event.isAltDown()) return false;
    int id = event.getID();
    if (id == MouseEvent.MOUSE_EXITED) {
      pointerPixel = null;
      if (!draggingBox && phase != Phase.PLACING_BOX_HEIGHT) hoverCell = null;
      repaintCanvas();
      return false;
    }
    if (!slice && !pane.editBounds().contains(event.getPoint())) return false;
    if (id == MouseEvent.MOUSE_MOVED) {
      onPlacementMove(event, slice);
      return false;
    }
    if (phase == Phase.PLACING_POINT) {
      return handlePointPlacementMouse(event, slice);
    }
    return handleBoxPlacementMouse(event, slice);
  }

  private boolean handlePointPlacementMouse(MouseEvent event, boolean slice) {
    if (!slice) return false;
    int id = event.getID();
    if (id == MouseEvent.MOUSE_PRESSED && SwingUtilities.isLeftMouseButton(event)) {
      pressPixel = event.getPoint();
      return false;
    }
    if (id == MouseEvent.MOUSE_RELEASED && SwingUtilities.isLeftMouseButton(event)) {
      boolean cleanClick =
          pressPixel != null
              && Math.abs(event.getX() - pressPixel.x) <= DRAG_SLOP
              && Math.abs(event.getY() - pressPixel.y) <= DRAG_SLOP;
      pressPixel = null;
      if (!cleanClick) return false;
      var cell = sliceCell(event.getX(), event.getY());
      if (cell != null) {
        pickedElement = Optional.empty();
        openPointComposer(cell);
        return true;
      }
    }
    return false;
  }

  private boolean handleBoxPlacementMouse(MouseEvent event, boolean slice) {
    if (!SwingUtilities.isLeftMouseButton(event)) return false;
    int id = event.getID();
    return switch (id) {
      case MouseEvent.MOUSE_PRESSED -> onBoxPress(event, slice);
      case MouseEvent.MOUSE_DRAGGED -> onBoxDrag(event, slice);
      case MouseEvent.MOUSE_RELEASED -> onBoxRelease(event, slice);
      case MouseEvent.MOUSE_CLICKED -> true;
      default -> false;
    };
  }

  private void onPlacementMove(MouseEvent event, boolean slice) {
    pointerPixel = event.getPoint();
    if (phase == Phase.PLACING_BOX_HEIGHT) {
      updateBoxHeight(event.getY());
      repaintCanvas();
      return;
    }
    Integer planeY =
        phase == Phase.PLACING_BOX_SECOND && firstCorner != null ? firstCorner.y() : null;
    var pick =
        slice
            ? slicePick(event.getX(), event.getY())
            : resolveScenePick(event.getX(), event.getY(), planeY, false);
    hoverCell = pick == null ? null : pick.cell();
    if (phase == Phase.PLACING_BOX_SECOND && hoverCell != null && firstCorner != null) {
      secondCorner = hoverCell;
      boxTopY = firstCorner.y();
    }
    repaintCanvas();
  }

  private boolean onBoxPress(MouseEvent event, boolean slice) {
    event.getComponent().requestFocusInWindow();
    pointerPixel = event.getPoint();
    if (phase == Phase.PLACING_BOX_FIRST) {
      var pick =
          slice
              ? slicePick(event.getX(), event.getY())
              : resolveScenePick(event.getX(), event.getY(), null, true);
      if (pick == null) return true;
      pressPixel = event.getPoint();
      pressCell = pick.cell();
      pickedElement = pick.element();
      hoverCell = pick.cell();
      draggingBox = false;
      repaintCanvas();
      return true;
    }
    if (phase == Phase.PLACING_BOX_SECOND) {
      var pick =
          slice
              ? slicePick(event.getX(), event.getY())
              : resolveScenePick(
                  event.getX(), event.getY(), Objects.requireNonNull(firstCorner).y(), false);
      if (pick != null) secondCorner = pick.cell();
      if (secondCorner == null) secondCorner = firstCorner;
      finishBoxFootprint(event.getY(), slice);
      return true;
    }
    if (phase == Phase.PLACING_BOX_HEIGHT) {
      updateBoxHeight(event.getY());
      openBoxComposer(currentDraftBox());
      return true;
    }
    return false;
  }

  private boolean onBoxDrag(MouseEvent event, boolean slice) {
    if (phase != Phase.PLACING_BOX_FIRST || pressPixel == null || pressCell == null) return false;
    pointerPixel = event.getPoint();
    if (!draggingBox) {
      if (Math.abs(event.getX() - pressPixel.x) <= DRAG_SLOP
          && Math.abs(event.getY() - pressPixel.y) <= DRAG_SLOP) return true;
      draggingBox = true;
      firstCorner = pressCell;
    }
    // A drag sets the first corner as it starts.
    var first = Objects.requireNonNull(firstCorner);
    var pick =
        slice
            ? slicePick(event.getX(), event.getY())
            : resolveScenePick(event.getX(), event.getY(), first.y(), false);
    if (pick != null) {
      hoverCell = pick.cell();
      secondCorner = pick.cell();
      boxTopY = first.y();
    }
    repaintCanvas();
    return true;
  }

  private boolean onBoxRelease(MouseEvent event, boolean slice) {
    if (phase != Phase.PLACING_BOX_FIRST || pressPixel == null || pressCell == null) return false;
    boolean wasDrag = draggingBox;
    var corner = pressCell;
    pressPixel = null;
    pressCell = null;
    draggingBox = false;
    if (wasDrag) {
      if (secondCorner == null) secondCorner = corner;
      finishBoxFootprint(event.getY(), slice);
    } else {
      firstCorner = corner;
      secondCorner = corner;
      boxTopY = corner.y();
      phase = Phase.PLACING_BOX_SECOND;
      updateBar();
      repaintCanvas();
    }
    return true;
  }

  private void finishBoxFootprint(int pixelY, boolean slice) {
    // Both callers have set the two corners.
    var first = Objects.requireNonNull(firstCorner);
    if (slice) {
      openBoxComposer(Annotation.Box.spanning(first, Objects.requireNonNull(secondCorner)));
      return;
    }
    heightAnchorY = first.y();
    boxTopY = first.y();
    heightStartPixelY = pixelY;
    phase = Phase.PLACING_BOX_HEIGHT;
    updateBar();
    repaintCanvas();
  }

  private void updateBoxHeight(int pixelY) {
    if (firstCorner == null || secondCorner == null) return;
    double pixelsPerBlock = scenePixelsPerBlock(secondCorner.x(), heightAnchorY, secondCorner.z());
    int delta = (int) Math.round((heightStartPixelY - (double) pixelY) / pixelsPerBlock);
    long target = (long) heightAnchorY + delta;
    boxTopY = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, target));
    updateBar();
  }

  private double scenePixelsPerBlock(int x, int y, int z) {
    var matrix = pane.viewProjection();
    var low = project(matrix, x + 0.5, y, z + 0.5);
    var high = project(matrix, x + 0.5, y + 1.0, z + 0.5);
    if (low != null && high != null) {
      double span = Math.abs(high[1] - low[1]);
      if (span >= 1.0) return span;
    }
    return StudioTheme.px("space-4");
  }

  private void openPointComposer(Annotation.Position at) {
    composingPoint = at;
    composingBox = null;
    hoverCell = at;
    phase = Phase.COMPOSING;
    bar.setVisible(false);
    updateCursor();
    popover.openNewPoint(at, boundHost().targetLabel(pickedElement));
    repositionOverlays();
    repaintCanvas();
    notifyStateChanged();
  }

  private void openBoxComposer(Annotation.@Nullable Box drafted) {
    // Every caller has a first corner set, and so a box.
    var box = Objects.requireNonNull(drafted);
    composingPoint = null;
    composingBox = box;
    phase = Phase.COMPOSING;
    bar.setVisible(false);
    updateCursor();
    popover.openNewBox(box, boundHost().targetLabel(pickedElement));
    repositionOverlays();
    repaintCanvas();
    notifyStateChanged();
  }

  private void switchMode(boolean boxMode) {
    if (!isPlacing()) return;
    resetDraft();
    phase = boxMode ? Phase.PLACING_BOX_FIRST : Phase.PLACING_POINT;
    updateBar();
    repaintCanvas();
    pane.focusCanvasWithoutGrip();
    notifyStateChanged();
  }

  private void openCoordinates() {
    exitToIdle();
    if (host != null) host.openCoordinatesForm();
  }

  private void popoverDismissed() {
    exitToIdle();
  }

  private void exitToIdle() {
    phase = Phase.IDLE;
    resetDraft();
    inspectingNote = null;
    bar.setVisible(false);
    uninstallKeys();
    updateCursor();
    repositionOverlays();
    repaintCanvas();
    notifyStateChanged();
  }

  private void resetDraft() {
    hoverCell = null;
    pointerPixel = null;
    firstCorner = null;
    secondCorner = null;
    pressPixel = null;
    pressCell = null;
    draggingBox = false;
    pickedElement = Optional.empty();
    composingPoint = null;
    composingBox = null;
  }

  private void previewPointChanged(Optional<Annotation.Position> next) {
    composingPoint = next.orElse(null);
    hoverCell = composingPoint;
    repositionOverlays();
    repaintCanvas();
  }

  private void previewBoxChanged(Optional<Annotation.Box> next) {
    composingBox = next.orElse(null);
    repositionOverlays();
    repaintCanvas();
  }

  private AnnotationOverlay.@Nullable Draft currentDraft() {
    return switch (phase) {
      case PLACING_POINT ->
          hoverCell == null
              ? null
              : new AnnotationOverlay.Draft(false, hoverCell, null, null, pointerPixel, false);
      case PLACING_BOX_FIRST ->
          draggingBox && firstCorner != null && secondCorner != null
              ? new AnnotationOverlay.Draft(
                  true,
                  hoverCell,
                  firstCorner,
                  Annotation.Box.spanning(firstCorner, secondCorner),
                  pointerPixel,
                  false)
              : hoverCell == null
                  ? null
                  : new AnnotationOverlay.Draft(true, hoverCell, null, null, pointerPixel, false);
      case PLACING_BOX_SECOND, PLACING_BOX_HEIGHT ->
          firstCorner == null
              ? null
              : new AnnotationOverlay.Draft(
                  true, hoverCell, firstCorner, currentDraftBox(), pointerPixel, false);
      case COMPOSING ->
          new AnnotationOverlay.Draft(
              composingBox != null, composingPoint, composingPoint, composingBox, null, true);
      default -> null;
    };
  }

  private Annotation.@Nullable Box currentDraftBox() {
    if (firstCorner == null) return null;
    var end = secondCorner == null ? firstCorner : secondCorner;
    var top =
        phase == Phase.PLACING_BOX_HEIGHT
            ? new Annotation.Position(end.x(), boxTopY, end.z())
            : end;
    return Annotation.Box.spanning(firstCorner, top);
  }

  private @Nullable Rectangle popoverAnchor() {
    Annotation.@Nullable Position at = null;
    Annotation.@Nullable Box box = null;
    if (phase == Phase.COMPOSING) {
      at = composingPoint;
      box = composingBox;
    } else if (phase == Phase.INSPECTING && inspectingNote != null) {
      at = inspectingNote.at().orElse(null);
      box = inspectingNote.box().orElse(null);
    }
    if (at == null && box == null) return null;
    if (pane.mode() == ViewMode.SCENE) {
      return overlay.anchorBoundsInScene(
          pane.viewProjection(), pane.getWidth(), pane.getHeight(), at, box);
    }
    if (pane.mode() == ViewMode.PLAN || pane.mode() == ViewMode.ELEVATION) {
      var rect = overlay.anchorBoundsInSlice(pane.sliceView(), at, box);
      return rect == null ? null : SwingUtilities.convertRectangle(pane.sliceView(), rect, pane);
    }
    return null;
  }

  private @Nullable DesignPick resolveScenePick(
      int x, int y, @Nullable Integer fixedPlaneY, boolean allowFullWorld) {
    var ray = pane.rayAt(x, y);
    if (fixedPlaneY != null) {
      return new DesignPick(intersectHorizontalOrRay(ray, fixedPlaneY), Optional.empty());
    }
    var design =
        pane.canPickSceneCells() ? boundHost().pickDesignCell(ray) : Optional.<DesignPick>empty();
    var terrain = pane.visibleWorldMeshes();
    var groundPoint = GroundFaces.pick(ray, pane.cutRegion(), terrain);
    Annotation.@Nullable Position ground =
        groundPoint == null
            ? null
            : new Annotation.Position(
                clampInt(groundPoint.x()), clampInt(groundPoint.y()), clampInt(groundPoint.z()));
    if (ground == null && allowFullWorld && !terrain.isEmpty()) {
      var worldHit = WorldCellPick.pick(ray, pane.cutRegion(), terrain);
      if (worldHit != null && worldHit.cell() != null) {
        var c = worldHit.cell();
        ground = new Annotation.Position(clampInt(c.x()), clampInt(c.y()), clampInt(c.z()));
      }
    }
    if (design.isPresent()) {
      if (ground == null) return design.get();
      var cell = design.get().cell();
      double designDist = WorldCellPick.distance(ray, cell.x(), cell.y(), cell.z());
      double groundDist = WorldCellPick.distance(ray, ground.x(), ground.y(), ground.z());
      if (designDist <= groundDist) return design.get();
    }
    if (ground != null) return new DesignPick(ground, Optional.empty());
    int fallbackY = clampInt(Math.round(pane.camera().y()));
    return new DesignPick(intersectHorizontalOrRay(ray, fallbackY), Optional.empty());
  }

  private Annotation.Position intersectHorizontalOrRay(Ray ray, int planeY) {
    var origin = ray.origin();
    var dir = ray.direction();
    if (Math.abs(dir[1]) > 1e-5) {
      double t = (planeY - origin[1]) / dir[1];
      if (t > 0 && t < 10_000) {
        return new Annotation.Position(
            clampInt(Math.floor(origin[0] + t * dir[0])),
            planeY,
            clampInt(Math.floor(origin[2] + t * dir[2])));
      }
    }
    double distance = Math.min(Math.max(pane.camera().distance(), 8.0), 64.0);
    return new Annotation.Position(
        clampInt(Math.floor(origin[0] + distance * dir[0])),
        planeY,
        clampInt(Math.floor(origin[2] + distance * dir[2])));
  }

  private @Nullable DesignPick slicePick(int x, int y) {
    var cell = sliceCell(x, y);
    return cell == null ? null : new DesignPick(cell, Optional.empty());
  }

  private Annotation.@Nullable Position sliceCell(int x, int y) {
    var point = pane.sliceView().placementCell(x, y);
    return point == null
        ? null
        : new Annotation.Position(clampInt(point.x()), clampInt(point.y()), clampInt(point.z()));
  }

  private void updateSceneHover(int x, int y) {
    var host = boundHost();
    if (!host.visible() || !pane.editBounds().contains(x, y)) {
      setHovered(null);
      return;
    }
    var hit =
        overlay.hitScene(
            x, y, pane.viewProjection(), pane.getWidth(), pane.getHeight(), host.notes());
    setHovered(hit == null ? null : hit.id());
  }

  private void updateSliceHover(int x, int y) {
    var host = boundHost();
    if (!host.visible()) {
      setHovered(null);
      return;
    }
    var hit = overlay.hitSlice(x, y, pane.sliceView(), host.notes());
    setHovered(hit == null ? null : hit.id());
  }

  private void setHovered(@Nullable String id) {
    if (Objects.equals(hoveredId, id)) return;
    hoveredId = id;
    updateCursor();
    repaintCanvas();
  }

  private void updateCursor() {
    Cursor cursor;
    if (isPlacing()) cursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR);
    else if (hoveredId != null) cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR);
    else cursor = Cursor.getDefaultCursor();
    pane.setCursor(cursor);
    pane.sliceView().setCursor(cursor);
  }

  private void updateBar() {
    boolean show = isPlacing();
    bar.setVisible(show);
    if (!show) {
      repositionOverlays();
      return;
    }
    boolean slice = pane.mode() == ViewMode.PLAN || pane.mode() == ViewMode.ELEVATION;
    String text =
        switch (phase) {
          case PLACING_POINT ->
              slice
                  ? "Click anywhere on the grid to place a note"
                  : "Click anywhere to place a note · Right-drag or Option-drag to orbit";
          case PLACING_BOX_FIRST -> "Click or drag the first corner of the area";
          case PLACING_BOX_SECOND -> "Click the opposite corner · Backspace undoes";
          case PLACING_BOX_HEIGHT -> {
            var box = currentDraftBox();
            yield "Move up or down to set height, then click or press Enter"
                + (box == null ? "" : " · " + box.sizeLabel());
          }
          default -> "";
        };
    bar.showState(isBoxMode(), text, true);
    repositionOverlays();
  }

  private boolean dispatchKey(KeyEvent event) {
    if (event.getID() != KeyEvent.KEY_PRESSED || !isPlacing()) return false;
    var window = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
    if (window == null || window != SwingUtilities.getWindowAncestor(pane)) return false;
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner instanceof JTextComponent) return false;
    return switch (event.getKeyCode()) {
      case KeyEvent.VK_ESCAPE -> {
        stepBackOrCancel();
        yield true;
      }
      case KeyEvent.VK_BACK_SPACE -> {
        if (phase == Phase.PLACING_BOX_HEIGHT || phase == Phase.PLACING_BOX_SECOND) {
          stepBackOrCancel();
          yield true;
        }
        yield false;
      }
      case KeyEvent.VK_ENTER -> {
        if (phase == Phase.PLACING_BOX_HEIGHT) {
          openBoxComposer(currentDraftBox());
          yield true;
        }
        yield false;
      }
      case KeyEvent.VK_P -> {
        switchMode(false);
        yield true;
      }
      case KeyEvent.VK_B -> {
        switchMode(true);
        yield true;
      }
      default -> false;
    };
  }

  private void stepBackOrCancel() {
    if (phase == Phase.PLACING_BOX_HEIGHT) {
      phase = Phase.PLACING_BOX_SECOND;
      updateBar();
      repaintCanvas();
    } else if (phase == Phase.PLACING_BOX_SECOND) {
      firstCorner = null;
      secondCorner = null;
      phase = Phase.PLACING_BOX_FIRST;
      updateBar();
      repaintCanvas();
    } else {
      exitToIdle();
    }
  }

  private void installKeys() {
    if (keysInstalled) return;
    keysInstalled = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher);
  }

  private void uninstallKeys() {
    if (!keysInstalled) return;
    keysInstalled = false;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher);
  }

  // Placing, hovering and the popover run only while a host is bound. Each starts behind a check
  // for one, and closing the canvas ends them.
  private Host boundHost() {
    return Objects.requireNonNull(host);
  }

  private void repositionOverlays() {
    pane.layoutAnnotationOverlays();
  }

  private void repaintCanvas() {
    pane.repaint();
    pane.sliceView().repaint();
  }

  private void refreshDisplay() {
    repositionOverlays();
    repaintCanvas();
  }

  private void notifyStateChanged() {
    if (host != null) host.stateChanged();
  }

  private double @Nullable [] project(float[] m, double x, double y, double z) {
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    if (w <= 0) return null;
    double depth = (m[2] * x + m[6] * y + m[10] * z + m[14]) / w;
    if (depth < -1 || depth > 1) return null;
    return new double[] {
      ((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * pane.getWidth() / 2.0,
      (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * pane.getHeight() / 2.0
    };
  }

  private static int clampInt(double value) {
    if (value >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
    if (value <= Integer.MIN_VALUE) return Integer.MIN_VALUE;
    return (int) Math.round(value);
  }

  private static int clampInt(long value) {
    return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, value));
  }

  @Override
  public void close() {
    uninstallKeys();
    bar.setVisible(false);
    popover.closeNow();
    phase = Phase.IDLE;
    host = null;
  }

  private final class PopoverActions implements AnnotationPopover.Actions {
    @Override
    public CompletableFuture<?> saveNew(AnnotationPopover.Submission submission) {
      if (submission.box().isPresent()) {
        return boundHost()
            .saveNewBox(
                submission.box().get(), submission.note(), submission.keepTarget(), pickedElement);
      }
      return boundHost()
          .saveNewPoint(
              submission.at().orElseThrow(),
              submission.note(),
              submission.keepTarget(),
              pickedElement);
    }

    @Override
    public CompletableFuture<?> saveEdit(
        Annotation original, AnnotationPopover.Submission submission) {
      return boundHost().saveEdit(original, submission.at(), submission.box(), submission.note());
    }

    @Override
    public void toggleDone(Annotation note) {
      boundHost().toggleDone(note);
    }

    @Override
    public void copy(Annotation note) {
      boundHost().copy(note);
    }

    @Override
    public void remove(Annotation note) {
      boundHost().remove(note);
    }

    @Override
    public boolean canEdit() {
      return host != null && host.canEdit();
    }

    @Override
    public String linkText(Annotation note) {
      return host == null ? "" : host.linkText(note);
    }
  }
}
