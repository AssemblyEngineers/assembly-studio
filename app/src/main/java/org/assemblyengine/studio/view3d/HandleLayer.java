package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.ShapeStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.view3d.GripInspection.Match;
import org.jspecify.annotations.Nullable;

/// An EDT-owned, screen-space overlay. A gesture previews movement until the Engine's printed edit
/// lands. A horizontal path projects the preview onto saved ground and edits only X and Z.
public final class HandleLayer {
  private static final String MOVE_PROBLEM = "handle-move";
  private static final String OPEN_FILE = "handles.open-design-file";

  /// The address names the grip. The value is the complete member value sent to the Engine.
  @FunctionalInterface
  public interface Commit {
    void apply(
        ElementShapes.ShapeId address,
        MemberValue value,
        BooleanSupplier unchanged,
        Consumer<@Nullable String> done);
  }

  private record PointerSample(int x, int y, boolean shift) {}

  private record Grip(
      ElementShapes.ShapeId shape,
      ElementShapes.@Nullable ShapeId selection,
      TypedHandles.@Nullable Handle handle,
      ElementShapes.@Nullable LevelId level) {}

  private enum FocusIntent {
    INITIAL,
    CHOSEN,
    DISARMED
  }

  /// The writer can finish before or after the Inspector delivers the new binding. Only the writer
  /// owns the busy state, since a check with findings may never return members.
  private final class GripEdit {
    final long request = generation;
    final GripInspection inspection;
    final @Nullable Grip grip;
    // The edit address can differ from the Inspector selection held by the focus guard.
    final ElementShapes.ShapeId address;
    final String before;
    final String label;
    final int index;
    boolean follow = true;
    @Nullable String savedText;
    Match match = Match.ORIGINAL;

    GripEdit(TypedHandles.Change change, String before, String label, int index) {
      // A grip moves only under the design file of a shown selection, which has its members.
      inspection =
          new GripInspection(
              Objects.requireNonNull(shownTarget), Objects.requireNonNull(shownMembers), change);
      this.before = before;
      this.label = label;
      this.index = index;
      grip = gripAt(index);
      address = gripAddress(index);
    }

    boolean unchanged() {
      return request == generation && before.equals(text.apply(file()));
    }

    String file() {
      return inspection.target().path();
    }

    void inspect(
        WorkspaceClient.@Nullable ElementTarget target, WorkspaceClient.@Nullable Members members) {
      match = inspection.compare(target, members);
      if (match == Match.UNRELATED) follow = false;
    }

    boolean awaitingInspection() {
      return savedText != null && (match == Match.ORIGINAL || match == Match.WITHDRAWN);
    }
  }

  private final View3dPane pane;
  private final Function<String, @Nullable String> text;
  private final Commit commit;
  private @Nullable TypedHandles model;
  private final ElementShapes shapes;
  private final @Nullable BiFunction<Member, Boolean, String> names;
  private ElementShapes.@Nullable Shape active;
  private List<LevelGrip> levels = List.of();
  private LevelGrip.@Nullable Footprint footprint;
  private @Nullable MemberValue levelBefore;
  private boolean readOnly;
  private Set<String> uneditableMembers = Set.of();
  private final Runnable unsubscribe;
  private @Nullable String path;
  private WorkspaceClient.@Nullable ElementTarget shownTarget;
  private WorkspaceClient.@Nullable Members shownMembers;
  private ElementShapes.@Nullable ShapeId selectedAddress;
  private @Nullable Consumer<Path> openDesignFile;
  private @Nullable String fileToOpen;
  // The grip belongs to the current binding. Temporary focus loss only suspends its input and ring.
  private int focused = -1;
  private FocusIntent focusIntent = FocusIntent.INITIAL;
  private int hovered = -1;
  private int dragging = -1;
  private @Nullable PointerSample press;
  private @Nullable PointerSample lastDragSample;
  private int pressCut;
  private double @Nullable [] anchor;
  private @Nullable String expected;
  private @Nullable String cancelledFile;
  private @Nullable String cancelledText;
  private @Nullable GripEdit gripEdit;
  private int refusedIndex = -1;
  private @Nullable String refusedMessage;
  private long generation;
  // A cancelled gesture still owns its release, so Escape never turns it into a design pick.
  private boolean pointerOwned;

  public HandleLayer(View3dPane pane, Function<String, @Nullable String> text, Commit commit) {
    this(pane, new ElementShapes(), text, commit);
  }

  public HandleLayer(
      View3dPane pane,
      ElementShapes shapes,
      Function<String, @Nullable String> text,
      Commit commit) {
    this(pane, shapes, null, text, commit);
  }

  public HandleLayer(
      View3dPane pane,
      ElementShapes shapes,
      @Nullable BiFunction<Member, Boolean, String> names,
      Function<String, @Nullable String> text,
      Commit commit) {
    this.shapes = shapes;
    this.names = names;
    this.pane = pane;
    this.text = text;
    this.commit = commit;
    pane.handles(this);
    pane.bindShapes(shapes);
    unsubscribe = shapes.listen(this::shapesChanged);
    bindKeys(pane);
    bindKeys(pane.sliceView());
    pane.sliceView().onViewChange(this::cancelDragOnCutChange);
    pane.onModeChange(this::modeChanged);
  }

  private void modeChanged() {
    cancel();
    // Only initial keyboard entry may choose the first grip in a new projection.
    if (gripEdit != null
        || focusIntent == FocusIntent.CHOSEN && (!hasEditableHandles() || !visible(focused)))
      clearGripFocus();
    else if (focusIntent == FocusIntent.INITIAL) focused = focusAfterRefresh(null);
    pane.refreshHandleTraversal();
    pane.handleReadoutChanged();
  }

  private void bindKeys(JComponent canvas) {
    // Split panes and docking tabs bind arrows on their ancestors. Bind handle commands on the
    // focused canvas itself so those UI defaults cannot consume a nudge before the workspace sees
    // it.
    for (var action : Actions.all()) {
      if (!action.id().startsWith("handles.") || action.keyStroke() == null) continue;
      String id = action.id();
      var map = canvas.getInputMap(JComponent.WHEN_FOCUSED);
      Object old = map.get(action.keyStroke());
      var previous = old == null ? null : canvas.getActionMap().get(old);
      map.put(action.keyStroke(), id);
      canvas
          .getActionMap()
          .put(
              id,
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                  if (previous != null && escapeIsThePanes(id, canvas)) {
                    previous.actionPerformed(event);
                    return;
                  }
                  if (id.equals("handles.cancel")
                      && !pane.hasToolSession()
                      && !pane.slicePane().isPlanShowing()
                      && !pending()
                      && dragging < 0
                      && shapes.current().isPresent()) {
                    shapes.select(null, HandleLayer.this);
                    return;
                  }
                  if (canvas == pane.sliceView()
                      && !pending()
                      && (!editableSlice() || !hasEditableHandles())) {
                    if (previous != null) previous.actionPerformed(event);
                  } else run(id);
                }
              });
    }
    canvas.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            if (event.getComponent() != canvas()) return;
            if (focused < 0) focused = focusAfterRefresh(null);
            resumeGripEdit();
            pane.handleReadoutChanged();
            pane.repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            // The hidden canvas can lose focus after a grip press on the newly shown canvas.
            if (event.getComponent() != canvas()) return;
            cancel();
            if (!event.isTemporary()) clearGripFocus();
            pane.handleReadoutChanged();
            pane.repaint();
          }
        });
  }

  /// A null reply clears the selection. Locked shapes retain their disabled grips.
  public void show(
      WorkspaceClient.@Nullable ElementTarget target,
      WorkspaceClient.@Nullable Members members,
      boolean readOnly) {
    show(target, members, readOnly, Set.of());
  }

  /// A replay can show a shape whose member has no recorded print. Its grips are omitted.
  public void show(
      WorkspaceClient.@Nullable ElementTarget target,
      WorkspaceClient.@Nullable Members members,
      boolean readOnly,
      Set<String> uneditableMembers) {
    boolean locked = readOnly || target == null || inLibrary(target.path());
    boolean sameBinding = sameBinding(target, members);
    if (sameBinding && keepsPreview(members, locked, uneditableMembers)) return;
    if (gripEdit != null) gripEdit.inspect(target, members);
    if (focused >= 0 && (locked || !sameBinding)) disarmGrip();
    shownTarget = target;
    shownMembers = members;
    cancel();
    generation++;
    path = target == null ? null : target.path();
    pane.clearObsoleteEditRetry();
    this.readOnly = locked;
    this.uneditableMembers = Set.copyOf(uneditableMembers);
    if (members != null) {
      pane.selectElementName(members.element().name());
      shapes.rebuild(members, names, MemberPresentation.from(members)::levelFields);
    } else resetModel(null);
  }

  private boolean sameBinding(
      WorkspaceClient.@Nullable ElementTarget target, WorkspaceClient.@Nullable Members members) {
    return members != null
        && shownMembers != null
        && Objects.equals(target, shownTarget)
        && members.element().equals(shownMembers.element())
        && members.retained().versions().equals(shownMembers.retained().versions())
        && members.members().equals(shownMembers.members())
        && members.presentation().equals(shownMembers.presentation());
  }

  /// Changes to solved facts can leave the current preview and its write guard in place.
  private boolean keepsPreview(
      WorkspaceClient.@Nullable Members members, boolean locked, Set<String> uneditableMembers) {
    // The caller found the same binding, so both selections have their members.
    return previewWorkInFlight()
        && Objects.requireNonNull(members)
            .retained()
            .snapshot()
            .equals(Objects.requireNonNull(shownMembers).retained().snapshot())
        && locked == readOnly
        && this.uneditableMembers.equals(uneditableMembers);
  }

  public void onOpenDesignFile(Consumer<Path> action) {
    openDesignFile = action;
  }

  /// Whether the builder has work in the preview: a print the engine has not answered, a drag under
  /// the pointer, or an edit the engine refused and the builder may retry.
  private boolean previewWorkInFlight() {
    return pending() || dragging >= 0 || pane.editRetryUnavailable() == null;
  }

  // The grip cancel binding replaces the pane's Escape binding on the 3D canvas, so while walking
  // or showing a survey's stop, with no grip drag or key edit to cancel, Escape goes back to the
  // pane's binding, which leaves the walk or takes the outline away.
  private boolean escapeIsThePanes(String id, JComponent canvas) {
    return id.equals("handles.cancel")
        && canvas == pane
        && (pane.isWalking() || pane.escapableStopShown())
        && dragging < 0
        && !pending();
  }

  private boolean pending() {
    return gripEdit != null && gripEdit.savedText == null;
  }

  public @Nullable String openDesignFileUnavailable() {
    return openDesignFile != null && fileToOpen != null
        ? null
        : "There is no design file to open for the preview grips.";
  }

  public void openDesignFile() {
    if (openDesignFileUnavailable() != null) return;
    var file = Path.of(fileToOpen);
    clearFileNotice();
    // Nothing is unavailable, so there is an action.
    Objects.requireNonNull(openDesignFile).accept(file);
  }

  private void clearFileNotice() {
    if (fileToOpen == null) return;
    fileToOpen = null;
    pane.clearNoticeAction(OPEN_FILE);
  }

  private void shapesChanged(ElementShapes state, Object source) {
    var next = state.currentShape().orElse(null);
    var address = state.current().orElse(null);
    boolean selected =
        source != state
            && (!Objects.equals(address, selectedAddress)
                || source == ElementShapes.SelectionOrigin.CANVAS);
    selectedAddress = address;
    if (source == state) {
      // A site selection clears the shared shapes. Withdrawing an inspection goes through show.
      if (state.shapes().isEmpty()) clearGripFocus();
    } else if (selected) {
      generation++;
      clearGripFocus();
      cancel();
      pane.clearObsoleteEditRetry();
    }
    if (active != next || source == state) resetModel(next);
    else if (selected) pane.handleReadoutChanged();
  }

  private void clearGripFocus() {
    if (focused >= 0 || gripEdit != null) disarmGrip();
    retireGripEdit();
  }

  private void disarmGrip() {
    focused = -1;
    focusIntent = FocusIntent.DISARMED;
  }

  private void chooseGrip(int index) {
    if (index < 0) disarmGrip();
    else {
      focused = index;
      focusIntent = FocusIntent.CHOSEN;
    }
  }

  private void retireGripEdit() {
    if (gripEdit != null) gripEdit.follow = false;
  }

  private void resetModel(ElementShapes.@Nullable Shape next) {
    var previous = gripAt(focused);
    cancel();
    clearFileNotice();
    pane.showPreviewProblem(MOVE_PROBLEM, null);
    generation++;
    pane.clearObsoleteEditRetry();
    active = next;
    hovered = -1;
    refusedIndex = -1;
    refusedMessage = null;
    model =
        next == null || awaitingGripInspection() && !readOnly
            ? null
            : new TypedHandles(shapes, false);
    levels = model == null ? List.of() : shownLevels();
    footprint = model == null ? null : LevelGrip.Footprint.of(model.value());
    focused = focusAfterRefresh(previous);
    if (previous != null && focused < 0) disarmGrip();
    resumeGripEdit();
    pane.refreshHandleTraversal();
    pane.handleReadoutChanged();
    pane.repaint();
  }

  private List<LevelGrip> shownLevels() {
    // A horizontal path's display plane is a terrain reference, so it has no level grip.
    return active == null || horizontalPath()
        ? List.of()
        : shapes.levelsFor(active.id()).stream()
            .filter(level -> level.value().isPresent())
            .filter(level -> !uneditableMembers.contains(level.id().member()))
            .map(LevelGrip::new)
            .toList();
  }

  private int focusAfterRefresh(@Nullable Grip previous) {
    if (pending() || !hasEditableHandles()) return -1;
    if (previous != null) return findGrip(previous);
    return focusIntent == FocusIntent.INITIAL && canvas().isFocusOwner() ? firstVisible() : -1;
  }

  private @Nullable Grip gripAt(int index) {
    if (index < 0 || index >= count()) return null;
    var level = levelGrip(index);
    return level == null
        ? new Grip(shape().id(), selectedAddress, grips().handles().get(index), null)
        : new Grip(shape().id(), selectedAddress, null, level.level.id());
  }

  private int findGrip(@Nullable Grip grip) {
    if (grip == null
        || active == null
        || !grip.shape().equals(active.id())
        || !Objects.equals(grip.selection(), selectedAddress)) return -1;
    if (grip.level() == null)
      return showsGeometryGrips() ? grips().handles().indexOf(grip.handle()) : -1;
    for (int i = gripCount(); i < count(); i++)
      if (grip.level().equals(levelAt(i).level.id())) return i;
    return -1;
  }

  boolean hasEditableHandles() {
    return !readOnly && hasGrips() && pathViewUnavailable() == null;
  }

  private boolean hasGrips() {
    return showsGeometryGrips() || !levels.isEmpty() && footprint != null;
  }

  private boolean showsGeometryGrips() {
    return gripCount() > 0 && !uneditableMembers.contains(shape().id().member());
  }

  boolean hasVisibleHandles() {
    return !readOnly && !pending() && firstVisible() >= 0;
  }

  private int count() {
    return model == null ? 0 : gripCount() + (footprint == null ? 0 : levels.size());
  }

  private int gripCount() {
    return model == null ? 0 : model.handles().size();
  }

  /// The handles behind an index within [#count], which only a model gives.
  private TypedHandles grips() {
    return Objects.requireNonNull(model);
  }

  /// The shape behind the model, which is made only for one.
  private ElementShapes.Shape shape() {
    return Objects.requireNonNull(active);
  }

  /// The level grip at an index past the geometry grips and within [#count].
  private LevelGrip levelAt(int index) {
    return Objects.requireNonNull(levelGrip(index));
  }

  private boolean horizontalPath() {
    return active != null && active.horizontalPath();
  }

  private @Nullable String pathViewUnavailable() {
    if (!horizontalPath() || pane.mode() == ViewMode.PLAN) return null;
    if (pane.footprintHeight(shape()).isEmpty())
      return "Saved ground height unavailable. Edit points in Top.";
    return pane.mode() == ViewMode.ELEVATION ? "Edit path points in Top or 3D." : null;
  }

  @Nullable String pathEditingGuidance() {
    if (readOnly
        || !showsGeometryGrips()
        || pane.hasToolSession()
        || pane.slicePane().isPlanShowing()) return null;
    return pathViewUnavailable();
  }

  private @Nullable LevelGrip levelGrip(int index) {
    int at = index - gripCount();
    return model != null && at >= 0 && at < levels.size() ? levels.get(at) : null;
  }

  private boolean slice() {
    return pane.mode() == ViewMode.PLAN || pane.mode() == ViewMode.ELEVATION;
  }

  private int sliceCut() {
    return pane.mode() == ViewMode.PLAN ? pane.sliceView().layerY() : pane.sliceView().sectionZ();
  }

  private boolean editableSlice() {
    return slice() && !pane.slicePane().isPlanShowing() && !pane.hasToolSession();
  }

  private JComponent canvas() {
    return slice() ? pane.sliceView() : pane;
  }

  void enterCanvasFromOutline() {
    retireGripEdit();
    disarmGrip();
    canvas().requestFocusInWindow();
    pane.handleReadoutChanged();
    pane.repaint();
  }

  @Nullable String focusGripsUnavailable() {
    if (pane.hasToolSession()) return "Finish or cancel the edit already in the preview.";
    if (pane.slicePane().isPlanShowing()) return "Switch back to the design to edit grips.";
    if (pending()) return "Wait for this edit to finish.";
    return selectedGripUnavailable();
  }

  @Nullable String selectedGripUnavailable() {
    if (path != null && readOnly) return readOnlyReason();
    return hasGrips() ? pathViewUnavailable() : noEditableGrip();
  }

  void focusFirstGrip() {
    if (!hasEditableHandles() || focusGripsUnavailable() != null) return;
    retireGripEdit();
    if (!slice() && pane.mode() != ViewMode.SCENE) pane.setMode(ViewMode.SCENE);
    int first = firstVisible();
    if (slice()
        && !horizontalPath()
        && (first < 0 || showsGeometryGrips() && first >= gripCount())) {
      bringGripsIntoSlice();
      first = firstVisible();
    }
    chooseGrip(first);
    if (first < 0) return;
    canvas().requestFocusInWindow();
    pane.handleReadoutChanged();
    pane.repaint();
  }

  /// A slice with no editable grip can still have a footprint to bring into view.
  private void bringGripsIntoSlice() {
    var view = pane.sliceView();
    boolean top = pane.mode() == ViewMode.PLAN;
    int at = sliceCut();
    var value = grips().value();
    long closest = at;
    if (value instanceof MemberValue.BoxValue box) {
      var min = box.span().min();
      var max = box.span().max();
      closest = Math.clamp(at, top ? min.y() : min.z(), top ? max.y() : max.z());
    } else if (value instanceof MemberValue.PositionsValue positions) {
      double distance = Double.POSITIVE_INFINITY;
      for (var point : positions.points()) {
        long coordinate = top ? point.y() : point.z();
        double gap = Math.abs(coordinate - (double) at);
        if (gap >= distance) continue;
        distance = gap;
        closest = coordinate;
      }
    }
    int coordinate = Math.clamp(closest, Integer.MIN_VALUE, Integer.MAX_VALUE);
    if (top) view.setLayerY(coordinate);
    else view.setSectionZ(coordinate);
  }

  private boolean visible(int index) {
    if (pane.hasToolSession() || pane.slicePane().isPlanShowing()) return false;
    if (index >= gripCount()) return footprint != null && levelInSlice();
    if (!showsGeometryGrips()) return false;
    if (horizontalPath())
      return (pane.mode() == ViewMode.PLAN || pane.mode() == ViewMode.SCENE)
          && pathViewUnavailable() == null;
    if (!slice()) return pane.mode() == ViewMode.SCENE;
    boolean top = pane.mode() == ViewMode.PLAN;
    int at = sliceCut();
    var handle = grips().handles().get(index);
    if (grips().value() instanceof MemberValue.BoxValue box)
      return boxGripVisible(box, handle, top, at);
    var point = ((MemberValue.PositionsValue) grips().value()).points().get(handle.index());
    return (top ? point.y() : point.z()) == at;
  }

  /// Projected corners coincide in pairs. Keep the corner on the nearer side of the slice.
  private boolean boxGripVisible(
      MemberValue.BoxValue box, TypedHandles.Handle handle, boolean top, int at) {
    var min = box.span().min();
    var max = box.span().max();
    if (shape().footprint()) {
      if (top) return true;
      if (at < min.z() || at > max.z() || handle.shape() != TypedHandles.Shape.CORNER) return false;
      return ((handle.sides() & 4) != 0) == (max.z() - (double) at < at - (double) min.z());
    }
    int hidden = top ? 1 : 2;
    long low = top ? min.y() : min.z(), high = top ? max.y() : max.z();
    if (at < low || at > high) return false;
    if (handle.shape() == TypedHandles.Shape.FACE) return handle.axes() != (1 << hidden);
    return ((handle.sides() >> hidden) & 1) == (high - (double) at < at - (double) low ? 1 : 0);
  }

  private boolean levelInSlice() {
    if (!slice()) return pane.mode() == ViewMode.SCENE;
    if (footprint == null) return false;
    if (pane.mode() == ViewMode.ELEVATION) {
      int at = pane.sliceView().sectionZ();
      return at >= footprint.north() && at < footprint.south();
    }
    return pane.sliceView().hasOutlineInSlice();
  }

  private int firstVisible() {
    for (int i = 0; i < count(); i++) if (visible(i)) return i;
    return -1;
  }

  public @Nullable String unavailableReason(String id) {
    if (pane.hasToolSession()) return pane.toolHandleUnavailableReason(id);
    var editReason = editUnavailableReason(id);
    if (editReason != null) return editReason;
    if (!canvas().isFocusOwner() || ((focused < 0 || !visible(focused)) && !traversesGrips(id)))
      return "Focus a grip in the preview first.";
    if (id.equals("handles.cancel") && dragging < 0) return "There is no drag to cancel.";
    return axisUnavailableReason(id);
  }

  private static boolean traversesGrips(String id) {
    return id.equals("handles.next") || id.equals("handles.previous");
  }

  private @Nullable String editUnavailableReason(String id) {
    if (path != null && readOnly) return readOnlyReason();
    if (!hasGrips()) return noEditableGrip();
    if (pane.slicePane().isPlanShowing()) return "Switch back to the design to edit grips.";
    var pathReason = pathViewUnavailable();
    if (pathReason != null) return pathReason;
    if (pane.mode() != ViewMode.SCENE && !editableSlice())
      return "Switch to 3D, Top or Side to edit grips.";
    if (pending()) return "Wait for this edit to finish.";
    if (dragging >= 0 && !id.equals("handles.cancel"))
      return "Finish or cancel the current drag first.";
    return null;
  }

  private String readOnlyReason() {
    return path != null && inLibrary(path)
        ? "Shapes in a locked library cannot be edited."
        : "Fix the findings before editing these out-of-date shapes.";
  }

  private static boolean inLibrary(String path) {
    return DesignFiles.inLibraryStore(Path.of(path.replace('\\', '/')));
  }

  private String noEditableGrip() {
    return active != null && uneditableMembers.contains(active.id().member())
        ? "This recorded shape is read-only. Open a local site to edit it."
        : "Select an editable box or point list.";
  }

  private @Nullable String axisUnavailableReason(String id) {
    if (levelGrip(focused) == null) {
      if (!shape().footprint()) return null;
      boolean movesY =
          pane.mode() == ViewMode.ELEVATION
              ? id.equals("handles.forward") || id.equals("handles.back")
              : id.equals("handles.up") || id.equals("handles.down");
      return movesY ? "Footprints move in X and Z." : null;
    }
    if (id.equals("handles.left")
        || id.equals("handles.right")
        || pane.mode() == ViewMode.PLAN
            && (id.equals("handles.forward") || id.equals("handles.back"))
        || pane.mode() != ViewMode.PLAN && (id.equals("handles.up") || id.equals("handles.down")))
      return "Use " + levelKeys() + " to change the level.";
    return null;
  }

  public void run(String id) {
    if (pane.hasToolSession()) {
      pane.runToolHandleAction(id);
      return;
    }
    if (unavailableReason(id) != null) return;
    if (levelGrip(focused) != null) {
      switch (id) {
        case "handles.forward", "handles.up" -> nudge(0, 1, 0);
        case "handles.back", "handles.down" -> nudge(0, -1, 0);
        case "handles.next" -> traverse(1);
        case "handles.previous" -> traverse(-1);
        case "handles.cancel" -> cancel();
        default -> throw new IllegalArgumentException(id);
      }
      return;
    }
    boolean side = pane.mode() == ViewMode.ELEVATION;
    switch (id) {
      case "handles.next" -> traverse(1);
      case "handles.previous" -> traverse(-1);
      case "handles.left" -> nudge(-1, 0, 0);
      case "handles.right" -> nudge(1, 0, 0);
      case "handles.forward" -> nudge(0, side ? 1 : 0, side ? 0 : -1);
      case "handles.back" -> nudge(0, side ? -1 : 0, side ? 0 : 1);
      case "handles.up" -> nudge(0, side ? 0 : 1, side ? -1 : 0);
      case "handles.down" -> nudge(0, side ? 0 : -1, side ? 1 : 0);
      case "handles.cancel" -> cancel();
      default -> throw new IllegalArgumentException(id);
    }
  }

  private void traverse(int direction) {
    cancel();
    retireGripEdit();
    int next = focused < 0 && direction < 0 ? count() - 1 : focused + direction;
    while (next >= 0 && next < count() && !visible(next)) next += direction;
    if (next < 0 || next >= count()) {
      clearGripFocus();
      if (direction < 0) canvas().transferFocusBackward();
      else canvas().transferFocus();
    } else {
      shapes.selectInCanvas(gripAddress(next));
      chooseGrip(next);
    }
    pane.handleReadoutChanged();
    pane.repaint();
  }

  private ElementShapes.ShapeId gripAddress(int index) {
    var level = levelGrip(index);
    if (level != null) return level.level.id().address();
    var handle = grips().handles().get(index);
    if (handle.shape() == TypedHandles.Shape.POINT && shape().id().row() < 0)
      return new ElementShapes.ShapeId(shape().id().member(), handle.index(), null);
    return shape().id();
  }

  private void nudge(int dx, int dy, int dz) {
    if (!begin(focused)) return;
    chooseGrip(dragging);
    try {
      var level = levelGrip(dragging);
      if (level == null) grips().move(dx, dy, dz);
      // A level drag holds the value it started from.
      else level.set(ElementShapes.Level.shifted(Objects.requireNonNull(levelBefore), dy));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      String label = gripName(focused);
      cancel();
      pane.notice(label + " didn’t move. The new position is outside the coordinate range.");
      return;
    }
    release();
  }

  private boolean begin(int index) {
    if (readOnly || pending() || path == null || index < 0 || index >= count() || !visible(index))
      return false;
    pane.showPreviewProblem(MOVE_PROBLEM, null);
    cancelledFile = null;
    cancelledText = null;
    expected = text.apply(path);
    if (expected == null) {
      String message = "Studio couldn’t move " + gripName(index) + ". Open its design file first.";
      if (openDesignFile == null) pane.notice(message);
      else {
        fileToOpen = path;
        pane.noticeAction(message, "Open design file", OPEN_FILE, this::openDesignFile);
      }
      return false;
    }
    clearFileNotice();
    generation++;
    pane.clearObsoleteEditRetry();
    dragging = index;
    var level = levelGrip(index);
    if (level == null) {
      var handle = grips().handles().get(index);
      anchor = displayedPosition(handle);
      grips().begin(handle);
    } else {
      levelBefore = level.value();
      // Level grips are counted only with a footprint.
      anchor = level.anchor(Objects.requireNonNull(footprint));
    }
    return true;
  }

  private String gripName(int index) {
    var level = levelGrip(index);
    return level == null ? shape().name() : level.level.name();
  }

  private void release() {
    if (dragging < 0) return;
    int target = dragging;
    var level = levelGrip(target);
    String label = gripName(target);
    var change =
        level == null
            ? grips().release()
            : level.value().equals(levelBefore)
                ? null
                : new TypedHandles.Change(
                    level.level.id().member(), shapes.withLevel(level.level.id(), level.value()));
    levelBefore = null;
    dragging = -1;
    if (change == null) return;
    // A drag begins only under a design file and its text.
    String before = Objects.requireNonNull(expected);
    String file = Objects.requireNonNull(path);
    var current = text.apply(file);
    if (!before.equals(current)) {
      if (current == null)
        pane.notice(label + " didn’t move. Its design file is not active for editing.");
      else pane.leadingNotice(changedWhileDragging(file));
      clearPreview();
      return;
    }
    submit(new GripEdit(change, before, label, target));
  }

  private void submit(GripEdit edit) {
    edit.follow =
        edit.follow && canvas().isFocusOwner() && Objects.equals(edit.grip, gripAt(focused));
    gripEdit = edit;
    refusedIndex = -1;
    refusedMessage = null;
    var change = edit.inspection.change();
    commit.apply(
        edit.address, change.value(), edit::unchanged, refusal -> finishWrite(edit, refusal));
    pane.repaint();
  }

  private void finishWrite(GripEdit edit, @Nullable String refusal) {
    String now = text.apply(edit.file());
    if (gripEdit == edit) {
      if (refusal != null || edit.before.equals(now)) gripEdit = null;
      else acceptGripWrite(edit, now);
    }
    if (refusal != null) handleRefusal(edit, refusal, now);
    pane.handleReadoutChanged();
    pane.repaint();
  }

  private void acceptGripWrite(GripEdit edit, @Nullable String now) {
    edit.savedText = now;
    if (edit.match == Match.ORIGINAL) {
      // The old interpretation is unusable as soon as the writer changes the buffer.
      clearPreview();
    }
    if (now == null) gripEdit = null;
    else resumeGripEdit();
  }

  private boolean awaitingGripInspection() {
    return gripEdit != null && gripEdit.awaitingInspection();
  }

  private void resumeGripEdit() {
    var edit = gripEdit;
    if (edit == null || pending() || edit.awaitingInspection()) return;
    if (canResumeGripEdit(edit)) {
      // A matching inspection can arrive while the window is inactive. A permanent focus
      // transfer retires the edit, but temporary focus loss allows this exact grip to resume.
      if (!canvas().isFocusOwner()) return;
      chooseGrip(findGrip(edit.grip));
    }
    gripEdit = null;
  }

  private boolean canResumeGripEdit(GripEdit edit) {
    return edit.follow
        && edit.match == Match.EDITED
        // An edit that is no longer pending has its saved text.
        && Objects.requireNonNull(edit.savedText).equals(text.apply(edit.file()))
        && !readOnly
        && !pane.hasToolSession()
        && !pane.slicePane().isPlanShowing();
  }

  private void handleRefusal(GripEdit edit, String refusal, @Nullable String now) {
    String file = edit.file();
    boolean fileChanged = now != null && !now.equals(edit.before);
    if (edit.request != generation) {
      if (fileChanged) pane.leadingNotice(changedWhileDragging(file));
      return;
    }
    if (edit.unchanged()) {
      restoreAcceptedPreview(edit.index, refusal);
      pane.editSaveNotice(refusal, edit::unchanged, () -> submit(edit));
    } else {
      clearPreview();
      if (fileChanged) pane.leadingNotice(changedWhileDragging(file));
      else
        pane.showPreviewProblem(
            MOVE_PROBLEM,
            new TileStreamer.PreviewProgress(
                "Studio couldn’t move " + edit.label + ".", 0, 0, refusal, null, null));
    }
  }

  private void restoreAcceptedPreview(int target, String refusal) {
    model = active == null ? null : new TypedHandles(shapes, false);
    levels = shownLevels();
    footprint = model == null ? null : LevelGrip.Footprint.of(model.value());
    refusedIndex = target;
    refusedMessage = refusal;
    pane.refreshHandleTraversal();
  }

  private void clearPreview() {
    // No new values can be trusted until the next members reply arrives.
    model = null;
    levels = List.of();
    footprint = null;
    disarmGrip();
    hovered = -1;
    refusedIndex = -1;
    refusedMessage = null;
    pane.refreshHandleTraversal();
    pane.handleReadoutChanged();
    pane.repaint();
  }

  public void cancel() {
    if (model != null) model.cancel();
    var level = levelGrip(dragging);
    // A drag of a level grip holds the value it started from.
    if (level != null) level.set(Objects.requireNonNull(levelBefore));
    levelBefore = null;
    if (dragging >= 0) {
      var current = path == null ? null : text.apply(path);
      if (current == null || current.equals(expected)) {
        pane.notice("Drag cancelled.");
        if (pointerOwned) {
          cancelledFile = path;
          cancelledText = expected;
        }
        // Text was read, so there is a path.
      } else pane.leadingNotice(changedWhileDragging(Objects.requireNonNull(path)));
    }
    dragging = -1;
    pane.repaint();
  }

  void cancelPathDrag() {
    if (horizontalPath() && dragging >= 0) cancel();
  }

  private void cancelDragOnCutChange() {
    if (pointerOwned && dragging >= 0 && slice() && sliceCut() != pressCut) cancel();
  }

  void groundPathChanged() {
    if (!horizontalPath()) return;
    // A retired plane cancels its gesture. Grip keys remain unavailable until a plane returns.
    if (pane.mode() == ViewMode.SCENE && pane.footprintHeight(shape()).isEmpty()) {
      cancelPathDrag();
      hovered = -1;
    }
    pane.refreshHandleTraversal();
    pane.handleReadoutChanged();
  }

  /// An outside reload can clear members before the editor publishes its replacement text.
  public void externalReload(Path file, String replacement) {
    if (gripEdit != null && Path.of(gripEdit.file()).equals(file)) clearGripFocus();
    if (pointerOwned
        && cancelledFile != null
        && Path.of(cancelledFile).equals(file)
        && !replacement.equals(cancelledText)) {
      pane.leadingNotice(changedWhileDragging(cancelledFile));
      cancelledFile = null;
      cancelledText = null;
    }
  }

  /// Says why the drag stopped when its design file changed under it, as when an agent or another
  /// editor writes the file, so the cancel never reads as a glitch. It leads the readout for a
  /// while, since the grip's own line would otherwise cover it.
  private static String changedWhileDragging(String path) {
    return "Drag cancelled: " + path + " changed while you were dragging.";
  }

  /// Invalidates pending callbacks when the owning workspace closes.
  void close() {
    unsubscribe.run();
    gripEdit = null;
    show(null, null, true);
  }

  boolean mouse(MouseEvent event) {
    // Finish the claimed gesture before checking visibility, which can change during a drag.
    if (pointerOwned && updateOwnedDrag(event)) return true;
    if (event.getID() == MouseEvent.MOUSE_EXITED) {
      showHoveredGrip(-1);
      return false;
    }
    boolean available = hasEditableHandles() && (pane.mode() == ViewMode.SCENE || editableSlice());
    if (event.getID() == MouseEvent.MOUSE_MOVED) {
      showHoveredGrip(
          available && overEditableGeometry(event) ? hit(event.getX(), event.getY()) : -1);
      return false;
    }
    return available
        && overEditableGeometry(event)
        && event.getID() == MouseEvent.MOUSE_PRESSED
        && SwingUtilities.isLeftMouseButton(event)
        && !event.isAltDown()
        && pressGrip(event);
  }

  private boolean updateOwnedDrag(MouseEvent event) {
    if (dragging >= 0 && !visible(dragging)) cancel();
    if (event.getID() == MouseEvent.MOUSE_RELEASED && SwingUtilities.isLeftMouseButton(event)) {
      observeDrag();
      finishPointerDrag(event);
      return true;
    }
    if (event.getID() == MouseEvent.MOUSE_DRAGGED) {
      observeDrag();
      if (dragging >= 0) movePointer(event, event.isShiftDown());
      return true;
    }
    return false;
  }

  private void finishPointerDrag(MouseEvent event) {
    // The release supplies the final position. Only the press or a drag sample chooses the axis.
    // A pointer drag has the sample of its press.
    if (dragging >= 0) movePointer(event, Objects.requireNonNull(lastDragSample).shift());
    pointerOwned = false;
    cancelledFile = null;
    cancelledText = null;
    release();
    // Even a click removes the moving wire and the drag appearance.
    pane.repaint();
  }

  private void movePointer(MouseEvent event, boolean shift) {
    var next = new PointerSample(event.getX(), event.getY(), shift);
    if (next.equals(lastDragSample)) return;
    lastDragSample = next;
    drag(next);
  }

  private boolean overEditableGeometry(MouseEvent event) {
    return !slice() || pane.sliceView().placementCell(event.getX(), event.getY()) != null;
  }

  private void showHoveredGrip(int grip) {
    if (grip == hovered) return;
    hovered = grip;
    pane.repaint();
  }

  private boolean pressGrip(MouseEvent event) {
    int hit = hit(event.getX(), event.getY());
    if (pending()) return hit >= 0;
    if (hit < 0) {
      retireGripEdit();
      disarmGrip();
      hovered = -1;
      pane.handleReadoutChanged();
      pane.repaint();
      return false;
    }
    observeDrag();
    shapes.selectInCanvas(gripAddress(hit));
    chooseGrip(hit);
    hovered = hit;
    canvas().requestFocusInWindow();
    pointerOwned = true;
    press = new PointerSample(event.getX(), event.getY(), event.isShiftDown());
    lastDragSample = press;
    if (slice()) pressCut = sliceCut();
    begin(hit);
    pane.handleReadoutChanged();
    pane.repaint();
    return true;
  }

  private void observeDrag() {
    switch (pane.mode()) {
      case SCENE -> StudioDiagnostics.interaction(Interaction.GRIP_DRAG_3D);
      case PLAN -> StudioDiagnostics.interaction(Interaction.GRIP_DRAG_TOP);
      case ELEVATION -> StudioDiagnostics.interaction(Interaction.GRIP_DRAG_SIDE);
      default -> {}
    }
  }

  private void drag(PointerSample pointer) {
    var level = levelGrip(dragging);
    // A pointer moves a grip only after a press took hold of it.
    var start = Objects.requireNonNull(press);
    try {
      if (level != null) {
        if (pane.mode() == ViewMode.PLAN) return;
        double delta =
            slice()
                ? (start.y() - (double) pointer.y()) / pane.sliceView().cellSize()
                : verticalDelta(pointer.y());
        level.set(
            ElementShapes.Level.shifted(
                Objects.requireNonNull(levelBefore), TypedHandles.snap(delta)));
        pane.handleReadoutChanged();
      } else if (slice()) {
        double cell = pane.sliceView().cellSize();
        double dx = (pointer.x() - (double) start.x()) / cell;
        double dv = (pointer.y() - (double) start.y()) / cell;
        if (pane.mode() == ViewMode.PLAN) grips().move(dx, 0, dv);
        else grips().move(dx, -dv, 0);
      } else if (!shape().footprint()
          && (pointer.shift() || grips().handles().get(dragging).axes() == 2)) {
        grips().move(0, verticalDelta(pointer.y()), 0);
      } else {
        double height = Objects.requireNonNull(anchor)[1];
        var from = horizontal(start.x(), start.y(), height);
        var to = horizontal(pointer.x(), pointer.y(), height);
        if (from != null && to != null) grips().move(to[0] - from[0], 0, to[1] - from[1]);
      }
      if (horizontalPath()) pane.handleReadoutChanged();
      pane.repaint();
    } catch (IllegalArgumentException | ArithmeticException failure) {
      String label = gripName(dragging);
      cancel();
      pane.notice(label + " didn’t move. The new position is outside the coordinate range.");
    }
  }

  private double verticalDelta(int y) {
    var from = Objects.requireNonNull(anchor);
    var a = project(from[0], from[1], from[2]);
    var b = project(from[0], from[1] + 1, from[2]);
    double scale = a == null || b == null ? 0 : b[1] - a[1];
    return Math.abs(scale) > 0.001 ? (y - (double) Objects.requireNonNull(press).y()) / scale : 0;
  }

  private double @Nullable [] horizontal(int x, int y, double height) {
    var ray =
        pane.camera()
            .rayThrough(
                2.0 * (x + 0.5) / pane.getWidth() - 1,
                1 - 2.0 * (y + 0.5) / pane.getHeight(),
                (double) pane.getWidth() / pane.getHeight());
    if (Math.abs(ray.direction()[1]) < 0.000001) return null;
    double t = (height - ray.origin()[1]) / ray.direction()[1];
    return t <= 0
        ? null
        : new double[] {
          ray.origin()[0] + t * ray.direction()[0], ray.origin()[2] + t * ray.direction()[2]
        };
  }

  private int hit(int x, int y) {
    int found = -1;
    double nearest = Double.POSITIVE_INFINITY;
    int radius = StudioTheme.px("cad-handle-hit") / 2;
    float[] matrix = projectionMatrix();
    for (int index = 0; index < gripCount(); index++) {
      if (!visible(index)) continue;
      var screen = gripPixel(matrix, grips().handles().get(index));
      if (screen == null) continue;
      double distance = Math.hypot(x - screen[0], y - screen[1]);
      // Keep the focused grip only to break a tie between coincident grips.
      if (distance <= radius && (distance < nearest || distance == nearest && found != focused)) {
        found = index;
        nearest = distance;
      }
    }
    return hitLevelGrip(x, y, radius, matrix, found, nearest);
  }

  /// A level label claims the hit even when a position grip is closer.
  private int hitLevelGrip(
      int x, int y, int radius, float @Nullable [] matrix, int found, double nearest) {
    if (!levels.isEmpty()) {
      var obstacles = gripBounds(matrix);
      var marks = levelMarks(matrix, obstacles);
      for (int index = 0; index < marks.size(); index++) {
        var mark = marks.get(index);
        if (mark == null) continue;
        double distance = Math.hypot(x - mark.x(), y - mark.y());
        if (mark.label().contains(x, y)
            || distance <= radius && distance < nearest
            || found == -1 && mark.hit(x, y)) return gripCount() + index;
      }
    }
    return found;
  }

  String focusedReadout() {
    if (pane.hasToolSession() || pane.mode() != ViewMode.SCENE && !editableSlice()) return "";
    if (focused < 0 || focused >= count() || !canvas().isFocusOwner() || !visible(focused))
      return "";
    var level = levelGrip(focused);
    if (level != null)
      return shape().name()
          + ", "
          + level.level.name()
          + " "
          + level.value().toJson()
          + ". "
          + levelKeys()
          + " move Y.";
    var grip = grips().handles().get(focused);
    String title = horizontalPath() ? grip.label() + ". " + gripCoordinates(grip) : grip.label();
    return title + ". " + movementKeys(grip);
  }

  int accessibleHandleCount() {
    if (model == null
        || pane.hasToolSession()
        || pane.slicePane().isPlanShowing()
        || pane.mode() != ViewMode.SCENE && !editableSlice()) return 0;
    int visible = 0;
    for (int index = 0; index < count(); index++) if (visible(index)) visible++;
    return visible;
  }

  int accessibleHandleIndex(int ordinal) {
    if (ordinal < 0) return -1;
    for (int index = 0; index < count(); index++)
      if (visible(index) && ordinal-- == 0) return index;
    return -1;
  }

  String accessibleHandleName(int index) {
    var level = levelGrip(index);
    return level == null
        ? grips().handles().get(index).label()
        : shape().name() + ", " + level.level.name();
  }

  String accessibleHandleValue(int index) {
    var level = levelGrip(index);
    if (level != null) return String.valueOf(level.value().toJson());
    return gripCoordinates(grips().handles().get(index));
  }

  private String gripCoordinates(TypedHandles.Handle grip) {
    if (horizontalPath()) {
      var authored = grips().pointAt(grip);
      return "X " + authored.x() + ", Z " + authored.z();
    }
    var point = grips().position(grip);
    return "X "
        + coordinate(point[0])
        + ", Y "
        + coordinate(point[1])
        + ", Z "
        + coordinate(point[2]);
  }

  @Nullable String accessibleHandleUnavailableReason(int index) {
    if (index < 0 || index >= count() || !visible(index))
      return "This handle is not visible in the current view.";
    if (readOnly) return readOnlyReason();
    if (pending()) return "Wait for this edit to finish.";
    if (dragging >= 0 && dragging != index) return "Finish or cancel the current drag first.";
    return null;
  }

  boolean accessibleHandleFocused(int index) {
    return focused == index && canvas().isFocusOwner();
  }

  void focusAccessibleHandle(int index) {
    if (accessibleHandleUnavailableReason(index) != null) return;
    shapes.selectInCanvas(gripAddress(index));
    chooseGrip(index);
    hovered = -1;
    canvas().requestFocusInWindow();
    pane.handleReadoutChanged();
    pane.repaint();
  }

  String accessibleHandleDescription(int index) {
    String unavailable = accessibleHandleUnavailableReason(index);
    if (unavailable != null) return unavailable;
    var level = levelGrip(index);
    if (level != null)
      return "Use " + levelKeys() + " to move this level. Tab moves between handles.";
    var handle = grips().handles().get(index);
    String refusal = index == refusedIndex ? refusedMessage : null;
    return (refusal == null ? "" : refusal + " ")
        + movementKeys(handle)
        + " Tab moves between handles.";
  }

  private String movementKeys(TypedHandles.Handle handle) {
    boolean side = pane.mode() == ViewMode.ELEVATION;
    return switch (handle.axes()) {
      case 1 -> "Left and Right move X.";
      case 2 -> side ? "Up and Down move Y." : "Shift Up and Down move Y.";
      case 4 -> side ? "Shift Up and Down move Z." : "Up and Down move Z.";
      case 5 -> side ? "Left and Right move X. Shift Up and Down move Z." : "Arrows move X and Z.";
      default ->
          side
              ? "Arrows move X and Y. Shift Up and Down move Z."
              : "Arrows move X and Z. Shift Up and Down move Y.";
    };
  }

  private String levelKeys() {
    return pane.mode() == ViewMode.PLAN ? "Shift Up and Down" : "Up and Down";
  }

  private double @Nullable [] project(double x, double y, double z) {
    return project(pane.viewProjection(), x, y, z);
  }

  private double @Nullable [] project(float[] matrix, double x, double y, double z) {
    double w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    if (w <= 0) return null;
    double depth = (matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14]) / w;
    if (depth < -1 || depth > 1) return null;
    return new double[] {
      ((matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / w + 1) * pane.getWidth() / 2,
      (1 - (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / w) * pane.getHeight() / 2
    };
  }

  /// Only a slice draws without a projection matrix, so 3D has one.
  private double @Nullable [] screen(float @Nullable [] matrix, double[] point) {
    if (!slice()) return project(Objects.requireNonNull(matrix), point[0], point[1], point[2]);
    double center = grips().value() instanceof MemberValue.PositionsValue ? 0.5 : 0;
    return pane.sliceView().shapePixel(point[0] + center, point[1] + center, point[2] + center);
  }

  /// Top projects X and Z independently of the layer. In 3D only, visible path grips share the
  /// terrain plane of the accepted shape throughout a move.
  private double[] displayedPosition(TypedHandles.Handle handle) {
    var point = grips().position(handle);
    if (horizontalPath() && pane.mode() == ViewMode.SCENE)
      point[1] = pane.footprintHeight(shape()).orElseThrow();
    return point;
  }

  private double @Nullable [] gripPixel(float @Nullable [] matrix, TypedHandles.Handle handle) {
    return screen(matrix, displayedPosition(handle));
  }

  private float @Nullable [] projectionMatrix() {
    return slice() ? null : pane.viewProjection();
  }

  private List<Rectangle> gripBounds(float @Nullable [] matrix) {
    var bounds = new ArrayList<Rectangle>();
    int radius = StudioTheme.px("cad-handle-hit") / 2, gap = StudioTheme.px("space-2");
    for (int index = 0; index < gripCount(); index++) {
      if (!visible(index)) continue;
      var point = gripPixel(matrix, grips().handles().get(index));
      if (point == null) continue;
      int reach = index == focused && canvas().isFocusOwner() ? radius + gap : radius;
      bounds.add(
          new Rectangle((int) point[0] - reach, (int) point[1] - reach, 2 * reach, 2 * reach));
    }
    return bounds;
  }

  List<Rectangle> outlineObstacles() {
    if (firstVisible() < 0) return List.of();
    var matrix = projectionMatrix();
    var bounds = gripBounds(matrix);
    levelMarks(matrix, bounds);
    return bounds;
  }

  private final Rectangle paintedBounds = new Rectangle(0, 0, -1, -1);

  void includePaintedBounds(Rectangle bounds) {
    bounds.add(paintedBounds);
  }

  private LevelGrip.@Nullable Range levelRange() {
    if (model == null || !(model.value() instanceof MemberValue.BoxValue box)) return null;
    return new LevelGrip.Range(box.span().min().y(), box.span().max().y());
  }

  private List<LevelGrip.Mark> levelMarks(float @Nullable [] matrix, List<Rectangle> occupied) {
    if (levels.isEmpty() || !levelInSlice()) return List.of();
    var clip = slice() ? pane.sliceView().drawingBounds() : pane.editBounds();
    if (clip.isEmpty()) return List.of();
    LevelGrip.Projection project =
        slice()
            ? pane.sliceView()::shapePixel
            : (x, y, z) -> project(Objects.requireNonNull(matrix), x, y, z);
    var metrics = canvas().getFontMetrics(StudioTheme.font("ui-caption"));
    var marks = new ArrayList<LevelGrip.Mark>(levels.size());
    for (int index = 0; index < levels.size(); index++) {
      var mark =
          levels
              .get(index)
              .mark(
                  footprint,
                  levelRange(),
                  pane.mode(),
                  project,
                  metrics,
                  clip,
                  index,
                  box -> collides(occupied, box));
      marks.add(mark);
      if (mark != null) {
        occupied.add(mark.label());
        for (var range : mark.rangeLabels()) occupied.add(range.bounds());
      }
    }
    return marks;
  }

  private static boolean collides(List<Rectangle> occupied, Rectangle box) {
    for (var other : occupied) if (other.intersects(box)) return true;
    return false;
  }

  void paint(Graphics2D graphics) {
    paintedBounds.setBounds(0, 0, -1, -1);
    if (firstVisible() < 0) return;
    var g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    float[] matrix = projectionMatrix();
    int radius = StudioTheme.px("cad-handle") / 2;
    int ring = StudioTheme.px("stroke-focus");
    String role = ShapeStroke.ink(shape().role(), shapes.shapes().size());
    paintMovingWire(g, matrix);
    // Draw the focused grip last so it stays legible over coincident marks.
    for (int index = 0; index < gripCount(); index++) {
      if (index != focused) paintGrip(g, matrix, index, radius, ring, role);
    }
    paintGrip(g, matrix, focused, radius, ring, role);
    paintLevels(g, matrix);
    g.dispose();
  }

  private void paintMovingWire(Graphics2D g, float @Nullable [] matrix) {
    // Trace only the moving wire; the outline layer owns the complete resting shape.
    if (dragging < 0 || dragging >= gripCount()) return;
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(StudioTheme.color("cad-selection"));
    if (horizontalPath()) {
      if (pane.outlinesShown()) paintMovingPathEdges(g, matrix);
      return;
    }
    var model = grips();
    for (int index = 0; index < model.handles().size(); index++) {
      var handle = model.handles().get(index);
      if (handle.shape() != TypedHandles.Shape.CORNER) continue;
      var point = model.position(handle);
      var from = screen(matrix, point);
      if (from == null) continue;
      for (int axis = 0; axis < 3; axis++) {
        if ((handle.index() & (1 << axis)) != 0) continue;
        var other = model.handles().get(index - handle.index() + (handle.index() | (1 << axis)));
        var endpoint = model.position(other);
        var to = screen(matrix, endpoint);
        if (to != null) g.draw(new Line2D.Double(from[0], from[1], to[0], to[1]));
      }
    }
  }

  private void paintMovingPathEdges(Graphics2D g, float @Nullable [] matrix) {
    var handles = grips().handles();
    var moving = gripPixel(matrix, handles.get(dragging));
    if (moving == null) return;
    int last = handles.size() - 1;
    boolean wraps = shape().closed() && last > 1;
    if (dragging > 0 || wraps)
      paintPathEdge(g, matrix, moving, handles.get(dragging > 0 ? dragging - 1 : last));
    if (dragging < last || wraps)
      paintPathEdge(g, matrix, moving, handles.get(dragging < last ? dragging + 1 : 0));
  }

  private void paintPathEdge(
      Graphics2D g, float @Nullable [] matrix, double[] moving, TypedHandles.Handle neighbor) {
    var end = gripPixel(matrix, neighbor);
    if (end != null) g.draw(new Line2D.Double(moving[0], moving[1], end[0], end[1]));
  }

  private void paintGrip(
      Graphics2D g, float @Nullable [] matrix, int index, int radius, int ring, String role) {
    if (index < 0 || index >= gripCount() || !visible(index)) return;
    var handle = grips().handles().get(index);
    var screen = gripPixel(matrix, handle);
    if (screen == null) return;
    double x = screen[0], y = screen[1];
    var paint = gripPaint(index);
    int reach = radius;
    if (paint.focused()) reach += 3 * ring;
    else if (paint.pointer() != GripPaint.Pointer.AWAY) reach += ring;
    paintedBounds.add((int) Math.floor(x) - reach, (int) Math.floor(y) - reach);
    paintedBounds.add((int) Math.ceil(x) + reach, (int) Math.ceil(y) + reach);
    Shape mark = handleShape(handle, x, y, radius);
    g.setColor(StudioTheme.color(paint.fillToken()));
    g.fill(mark);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(StudioTheme.color(paint.nativeOutlineToken(role)));
    g.draw(mark);
    if (paint.focused()) {
      g.setStroke(new BasicStroke(ring));
      g.setColor(StudioTheme.color("focus-ring"));
      g.draw(handleShape(handle, x, y, radius + 2 * ring));
    }
    if (paint.showsReadout()) {
      String readout = handle.label() + "  " + gripCoordinates(handle);
      if (paint.refused()) readout += " · " + refusedMessage;
      var clip = slice() ? pane.sliceView().drawingBounds() : pane.editBounds();
      paintedBounds.add(paint.paintReadout(g, readout, x, y, clip));
    }
  }

  private GripPaint gripPaint(int index) {
    // A native edit refusal belongs to the grip that initiated it.
    return new GripPaint(
        index == focused && canvas().isFocusOwner(),
        GripPaint.Pointer.at(index, hovered, dragging),
        readOnly || pending(),
        index == refusedIndex && refusedMessage != null);
  }

  private void paintLevels(Graphics2D g, float @Nullable [] matrix) {
    if (levels.isEmpty()) return;
    var marks = levelMarks(matrix, gripBounds(matrix));
    for (int index = 0; index < marks.size(); index++) {
      var mark = marks.get(index);
      if (mark == null) continue;
      paintedBounds.add(mark.label());
      if (mark.plane() != null) paintedBounds.add(mark.plane().getBounds());
      if (mark.line() != null) paintedBounds.add(mark.line().getBounds());
      if (mark.bracket() != null) paintedBounds.add(mark.bracket().getBounds());
      for (var range : mark.rangeLabels()) paintedBounds.add(range.bounds());
      levels.get(index).paint(g, mark, gripPaint(gripCount() + index));
    }
  }

  private static Shape handleShape(TypedHandles.Handle handle, double x, double y, int radius) {
    return switch (handle.shape()) {
      case POINT, FACE -> new Ellipse2D.Double(x - radius, y - radius, radius * 2, radius * 2);
      case CORNER -> new Rectangle2D.Double(x - radius, y - radius, radius * 2, radius * 2);
    };
  }

  private static String coordinate(double value) {
    return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
  }
}
