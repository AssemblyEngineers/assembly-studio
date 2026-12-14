package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.SolveSliceChanges.firstCenter;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleAction;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleState;
import javax.accessibility.AccessibleStateSet;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.ActionMap;
import javax.swing.ButtonGroup;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.schematic.MacGestures;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.ui.StudioLayers;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;

/// The 3D view: scene geometry drawn on the GPU, with a camera driven by the pointer and the
/// keyboard.
///
/// Top and Side draw design cells through a [SlicePane], Render shows saved images, and the profile
/// draws supplied section lines through a [ProfileView]. Only 3D needs the GPU.
///
/// In the 3D mode the pane draws nothing itself. A [RenderThread] owns an offscreen OpenGL context,
/// draws the scene into it and hands back finished frames, and the pane paints the newest one. The
/// camera lives here, on the event thread, as an immutable [Camera]; every change sends the render
/// thread a whole new set of parameters, so the two threads share no mutable state and GL is never
/// called from here.
///
/// The thread, and with it the context and the native libraries, start the first time the pane is
/// on screen, so a workspace that never shows it never loads them. [#close] ends them with the
/// workspace.
public final class View3dPane extends StudioPanel implements CameraMouse.Target {
  // One orbit key press turns the view by this much.
  private static final double ORBIT_STEP = Math.toRadians(10);

  // One pan key press slides the view by this fraction of its height.
  private static final double PAN_STEP = 0.1;

  // One zoom key press changes the distance by this factor.
  private static final double ZOOM_STEP = 1.25;

  private static final double GO_TO_MIN_DISTANCE = 24;
  private static final double GO_TO_MIN_PITCH = Math.toRadians(30);

  // Terrain within this many blocks of the camera's target is drawn translucent when see-through
  // is on, which is wide enough to show a tunnel the camera is inside and narrow enough that the
  // terrain around it still reads as terrain.
  static final float SEE_THROUGH_RADIUS = 24;

  private static final String SCENE_CARD = "scene";
  private static final String SLICES_CARD = "slices";
  private static final String PROFILE_CARD = "profile";
  private static final String RENDER_CARD = "render";

  private final SceneSource source;
  private final Consumer<String> status;
  private final AtomicReference<RenderThread.Frame> latest = new AtomicReference<>();
  private final JLabel emptyTitle = Ui.title("No scene yet");
  private final JLabel emptyText = Ui.small("", "text-secondary");
  private final JButton emptyAction = Buttons.secondary("", Buttons.Height.COMPACT);
  private final EmptyState emptyState = new EmptyState("axes", emptyTitle, emptyText, emptyAction);
  // Says in the middle of the view, as an empty state does, that none of the site is in the frame.
  // Journey 10: in the thin row under a blank view it was easy to miss.
  private final JButton offSiteAction =
      Buttons.secondary(Actions.get("view.zoom-reset").name(), Buttons.Height.COMPACT);
  private final EmptyState offSiteState =
      new EmptyState("axes", Ui.title(SITE_OUT_OF_VIEW), null, offSiteAction);
  private final JButton noticeAction =
      Buttons.quiet("Choose asset archive…", Buttons.Height.COMPACT);
  private final JButton noticeDetails = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private TileStreamer.PreviewProgress noticeDiagnostic;
  private final JButton dismissAssetHint =
      Buttons.quiet(Icons.get("close"), "Dismiss asset archive hint", Buttons.Height.COMPACT);
  private final JPanel noticeBanner =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
  private final PaneContent noticeBar = PaneContent.bar(noticeBanner);
  private final JPanel addressMessage = new StudioPanel(new BorderLayout());
  // Says the selection is out of the frame the builder holds, which nothing moves for them.
  private final JLabel outOfViewText = Ui.small("", "text-secondary");
  private final JButton outOfViewAction =
      Buttons.link(Actions.get("view.show-selection").name(), Buttons.Height.COMPACT);
  private final JPanel outOfViewRow =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
  private final PaneContent outOfViewBar = PaneContent.bar(outOfViewRow);
  // Names the new elements the builder has not seen, over the top of the 3D view. Journey 11: at
  // Distance 4000 the eye is on the empty view, not on the row under it, and the world is still
  // drawn, so this is a notice over it rather than an empty state in its place.
  private final JLabel newElementsText = Ui.small("", "text-primary");
  private final JButton newElementsAction =
      Buttons.secondary(SHOW_NEW_ELEMENTS, Buttons.Height.COMPACT);
  private final JButton dismissNewElements =
      Buttons.quiet(Icons.get("close"), "Dismiss the new elements notice", Buttons.Height.COMPACT);
  private final JPanel newElementsNotice =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-12"), 0));
  private final Prose solveOwnerText = Prose.small("", "text-secondary");
  private final JButton solveOwnerAction = Buttons.link("Go to element", Buttons.Height.COMPACT);
  private final PaneContent solveOwnerBar =
      PaneContent.bar(new WrappingNoticeRow(solveOwnerText, Ui.row(0, solveOwnerAction)));
  private final Prose editSaveText = Prose.small("", "text-secondary");
  private final JButton editSaveRetry = Buttons.link("Retry", Buttons.Height.COMPACT);
  private final JButton editSaveCancel = Buttons.link("Cancel", Buttons.Height.COMPACT);
  private final PaneContent editSaveBar =
      PaneContent.bar(
          new WrappingNoticeRow(editSaveText, Ui.row(0, editSaveRetry, editSaveCancel)));
  private java.util.function.BooleanSupplier canRetryEdit;
  private Runnable editRetry;
  private boolean selectedHasNoSolve;
  private boolean showSolveOwner;
  private String outOfViewName;
  // Elements made since the site opened that the builder has not yet seen, with the cells the
  // engine last gave each, or null where it gave none.
  private final java.util.Map<String, SliceSource.Extent> newElements =
      new java.util.LinkedHashMap<>();
  // The new elements, none of them the selection, that the out of view notice names.
  private List<String> noticedNew = List.of();
  private boolean sightUnknown;
  private int sightRechecks;
  private final javax.swing.Timer sightRecheck = recheck(this::refreshOutOfView);

  private static javax.swing.Timer recheck(Runnable refresh) {
    var timer = new javax.swing.Timer(200, event -> refresh.run());
    timer.setRepeats(false);
    return timer;
  }

  // The site's bounds, for saying when the 3D view has been taken off the site entirely.
  private SliceSource.Extent siteBox;
  // The action the out of view notice's button runs: Show in view, or Fit to site.
  private String outOfViewActionId = "view.show-selection";
  private String selectedElementName;
  private final JPanel noticeSlot = new StudioPanel(new BorderLayout());
  private boolean designFinding;
  private final Prose progressText = Prose.small("", "text-secondary");
  private final JButton cancelLoading = Buttons.secondary("Cancel loading", Buttons.Height.COMPACT);
  private final JButton retryLoading = Buttons.secondary("Retry", Buttons.Height.COMPACT);
  private final JButton loadingDetails = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private final LinkedHashMap<String, TileStreamer.PreviewProgress> previewProblems =
      new LinkedHashMap<>();
  private static final long ANNOUNCE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);
  private LongSupplier announceClock = System::nanoTime;
  private String announced = "";
  private String pendingAnnouncement = "";
  private long announcedAt;
  private final Timer announceLater = new Timer(0, event -> announceNow(announceClock.getAsLong()));
  private String leadingNotice;
  private final Timer leadingNoticeTimer = leadingNoticeTimer();
  private final PaneContent loadingNotice = loadingNotice();
  private TileStreamer.PreviewProgress previewProgress;
  private TileStreamer.PreviewProgress sliceProgress;
  private TileStreamer.PreviewProgress graphicsProblem;
  private final JLabel noticeText = Ui.small("Untextured preview", "text-secondary");
  private Runnable disconnectAvailability = () -> {};
  private Runnable emptyCallback = () -> {};
  private final JLabel planState = Ui.small("", "text-secondary");

  public enum SliceNotice {
    DETAILS,
    PLAN_AGAIN
  }

  private SliceNotice sliceNotice = SliceNotice.DETAILS;
  private final JButton sourceAction =
      Buttons.quiet(Icons.get("info"), "Preview details", Buttons.Height.COMPACT);
  private final JButton cellDetails = Buttons.quiet("Cell details", Buttons.Height.COMPACT);
  private final JPanel sourceRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final PaneContent planStateBar =
      StudioTheme.bg(PaneContent.bar(sourceRow), "surface-header");
  private final OpeningPreview opening = new OpeningPreview();
  private final JLabel checkedCaption = olderCellsCaption();
  // A08: the caption is read over sky, snow, caves and shade alike, so it sits on its own warning
  // ground, with the way to the check that left the drawing behind.
  private final JButton checkedSource = Buttons.link("Show finding", Buttons.Height.COMPACT);
  private final JPanel checkedBar = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
  private final AtomicBoolean captionQueued = new AtomicBoolean();
  private final OutlineLayer outlines = new OutlineLayer();
  private SliceSource.Extent elementBounds;
  private ElementShapes.Shape framedShape;
  private ElementShapes selectedShapes;
  private Runnable disconnectShapes = () -> {};

  void bindShapes(ElementShapes shapes) {
    selectedShapes = shapes;
    outlines.bind(shapes);
    outlines.redrawing = () -> toolLayer != null && toolLayer.redrawingShape();
    outlines.gripBounds = () -> handles == null ? List.of() : handles.outlineObstacles();
    outlines.focusCanvas = () -> handles.enterCanvasFromOutline();
    disconnectShapes =
        shapes.listen((model, source) -> {
          var shape = model.currentShape().orElse(null);
          boolean changed =
              !Objects.equals(
                  framedShape == null ? null : framedShape.id(), shape == null ? null : shape.id());
          framedShape = shape;
          if (source == model) outlines.rebuild();
          if (changed || source == model) {
            refreshSelectionBounds();
            extensionOverlays.invalidate();
          }
          repaint();
        });
    slices.view().shapeMouse(event -> !hasToolSession() && shapeMouse(event));
    slices
        .view()
        .keepShapeSelection(event ->
            !hasToolSession()
                && !slices.isPlanShowing()
                && outlines.protectsSlice(
                    event.getX(),
                    event.getY(),
                    slices.view().placementCell(event.getX(), event.getY())));
    slices.paintHandles(g -> {
      if (!hasToolSession() && handles != null) handles.paint(g);
    });
  }

  private boolean shapeMouse(MouseEvent event) {
    if (elementPick != null) return false;
    if (mode != ViewMode.SCENE && event.getComponent() != sliceView()) return false;
    if (comparison != null) return false;
    if (handles != null && handles.mouse(event)) return true;
    return (mode == ViewMode.SCENE || sliceView().hasOutlineInSlice()) && outlines.mouse(event);
  }

  void selectElementName(String name) {
    outlines.select(name);
  }

  private void refreshSelectionBounds() {
    var bounds = outlines.selectedExtent();
    if (bounds == null) bounds = elementBounds;
    var frame = levelFrame(bounds);
    slices.selectionBounds(
        bounds, selectionFrame(frame), framedShape != null && framedShape.footprint());
    refreshEmptyState();
    refreshOutOfView();
  }

  private SliceSource.Extent selectionFrame(SliceSource.Extent bounds) {
    if (bounds == null || framedShape == null) return bounds;
    var enclosing = outlines.enclosingExtent(bounds);
    if (enclosing != null && !enclosing.equals(bounds)) return enclosing;
    return withSelectionContext(bounds);
  }

  private static SliceSource.Extent withSelectionContext(SliceSource.Extent bounds) {
    long x = (long) bounds.maxX() - bounds.minX() + 1;
    long y = (long) bounds.maxY() - bounds.minY() + 1;
    long z = (long) bounds.maxZ() - bounds.minZ() + 1;
    return new SliceSource.Extent(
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

  private SliceSource.Extent levelFrame(SliceSource.Extent bounds) {
    if (bounds == null || framedShape == null || selectedShapes == null) return bounds;
    int low = bounds.minY(), high = bounds.maxY();
    for (var level : selectedShapes.levelsFor(framedShape.id())) {
      var value = level.value().orElse(null);
      if (value == null) continue;
      double height = ElementShapes.Level.height(value);
      low = Math.min(low, (int) Math.floor(height));
      high = Math.max(high, (int) Math.ceil(height));
    }
    return low == bounds.minY() && high == bounds.maxY()
        ? bounds
        : new SliceSource.Extent(
            bounds.minX(), low, bounds.minZ(), bounds.maxX(), high, bounds.maxZ());
  }

  /// The part of the pane that shows the 3D scene, in the pane's coordinates: the tool column, the
  /// controls above and a drawing prompt below cover the rest of the projection.
  public java.awt.Rectangle editBounds() {
    var bounds = canvas.getBounds();
    var top = checkedBar.isVisible() ? checkedBar : sceneTools;
    if (top.isVisible()) {
      int end = SwingUtilities.convertPoint(top, 0, top.getHeight(), this).y;
      int trim = Math.max(0, end - bounds.y);
      bounds.y += trim;
      bounds.height -= trim;
    }
    if (toolPrompt != null && toolPrompt.isVisible()) {
      int height =
          Math.min(toolPrompt.fit(Math.max(1, bounds.width)).height, Math.max(0, bounds.height));
      bounds.height -= height;
    }
    return bounds;
  }

  private void frameSelection(SliceSource.Extent box) {
    frameSelection(box, false);
  }

  /// @param evenInside whether a box that lies inside the frame is framed all the same: one a pixel
  ///   across at Distance 4000 is inside it, and Show the new element is pressed to see it
  private void frameSelection(SliceSource.Extent box, boolean evenInside) {
    var rect = editBounds();
    int pad = StudioTheme.px("space-8");
    var framing = cameraToFit(box, rect, pad, evenInside);
    if (framing != null) moveTo(framing);
  }

  /// Frames a finding with the same surrounding context as a selected shape.
  public void frameFinding(SliceSource.Extent bounds) {
    int w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0) return;
    var area = editBounds();
    if (area.isEmpty()) area = new Rectangle(0, 0, w, h);
    int pad = StudioTheme.px("space-8");
    area.grow(-pad, -pad);
    double x = w / 2.0, y = h / 2.0;
    double roomX = Math.min(x - area.x, area.getMaxX() - x);
    double roomY = Math.min(y - area.y, area.getMaxY() - y);
    if (roomX <= 0 || roomY <= 0) return;
    moveTo(camera.frame(withSelectionContext(bounds), roomX / y, roomY / y));
  }

  private Camera cameraToFit(
      SliceSource.Extent box, java.awt.Rectangle rect, int pad, boolean evenInside) {
    int w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0 || rect.isEmpty()) return null;
    rect.grow(-pad, -pad);
    var m = camera.viewProjection((double) w / h);
    double[] min = {box.minX(), box.minY(), box.minZ()}, max = {box.maxX(), box.maxY(), box.maxZ()};
    for (int corner = 0; corner < 8; corner++) {
      double x = (corner & 1) == 0 ? min[0] : max[0] + 1;
      double y = (corner & 2) == 0 ? min[1] : max[1] + 1;
      double z = (corner & 4) == 0 ? min[2] : max[2] + 1;
      double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
      double clipZ = m[2] * x + m[6] * y + m[10] * z + m[14];
      if (depth > 0
          && Math.abs(clipZ) <= depth
          && rect.contains(
              (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2,
              (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2)) continue;
      return fit(min, max, rect, h);
    }
    return evenInside ? fit(min, max, rect, h) : null;
  }

  private Camera fit(double[] min, double[] max, java.awt.Rectangle rect, int h) {
    var framing = Camera.framing(min, max, camera.yaw(), camera.pitch());
    double symmetricHeight = Math.min(h - 2.0 * rect.y, 2.0 * rect.getMaxY() - h);
    double usable = Math.min(rect.width, Math.min(rect.height, symmetricHeight));
    return framing.zoom(Math.min(1.0, Math.max(1.0, usable) / h));
  }

  /// The design's first frame as [#frameFirstScene] placed it, or null before it is placed, and the
  /// box it fits.
  private Camera firstFrame;

  private SliceSource.Extent firstFrameBox;

  /// Fits the design's first frame again when the pane has become too small to show the whole
  /// design in it, while the builder has not moved the camera. Journey 12: the first frame was
  /// placed before the window had its final layout, and a frame fitted to one size of the pane cut
  /// the design off at another. A pane that grows keeps its frame, so a selection that widens the
  /// view never moves it, and a design that has changed since is not chased: what is new in it is
  /// named by the notice.
  private void refitFirstFrame() {
    if (firstFrame == null
        || !sceneArrived
        || cameraMoved
        || mode != ViewMode.SCENE
        || !firstFrame.equals(camera)) return;
    var box = firstSceneBox();
    if (box == null
        || !box.equals(firstFrameBox)
        || cameraToFit(box, editBounds(), StudioTheme.px("space-8"), false) == null) return;
    sceneArrived = false;
    frameFirstScene();
  }

  /// The box the design's first frame fits: the design, down to the ground when it is known.
  private SliceSource.Extent firstSceneBox() {
    var box = outlines.framingExtent();
    if (box == null || sceneGround == null) return box;
    int ground = (int) Math.floor(sceneGround);
    return new SliceSource.Extent(
        box.minX(),
        Math.min(box.minY(), ground),
        box.minZ(),
        box.maxX(),
        Math.max(box.maxY(), ground),
        box.maxZ());
  }

  private void frameFirstScene() {
    if (sceneArrived || cameraMoved || mode != ViewMode.SCENE) return;
    var box = firstSceneBox();
    if (box == null) return;
    var fitted = fitInView(box);
    if (fitted == null) return;
    sceneArrived = true;
    if (frame(fitted, true)) {
      firstFrame = fitted;
      firstFrameBox = box;
    }
  }

  /// A camera from the present direction that shows all of `box` in the part of the pane that shows
  /// the scene, or null while the pane has no room for it.
  private Camera fitInView(SliceSource.Extent box) {
    return fitInView(camera, box);
  }

  /// As [#fitInView(SliceSource.Extent)], from the direction of `from`.
  private Camera fitInView(Camera from, SliceSource.Extent box) {
    // The renderer and camera projection span the pane, and the tool column covers its left edge.
    // Journey 12: the frame used that edge, and the west end of the design was hidden under the
    // column.
    var area = editBounds();
    int pad = StudioTheme.px("space-8");
    area.grow(-pad, -pad);
    double x = getWidth() / 2.0, y = getHeight() / 2.0;
    double roomX = Math.min(x - area.x, area.getMaxX() - x);
    double roomY = Math.min(y - area.y, area.getMaxY() - y);
    if (roomX <= 0 || roomY <= 0) return null;
    return from.frame(box, roomX / y, roomY / y);
  }

  /// The site's area at its ground, which the first view of a site with no design shows, or null
  /// while no view of a site with no design has been framed.
  private SliceSource.Extent groundBox;

  /// The frame of [#groundBox] as it was placed, while it may be fitted again, and whether it was
  /// fitted to the pane rather than placed before the pane had a size.
  private Camera groundFrame;

  private boolean groundFitted;

  /// Places the first view of a site with no design: its ground, fitted to the part of the pane
  /// that shows it. Journey 13: the frame came from the area's span alone, and in the narrow 3D
  /// pane both sides of a fresh site's region were cut off.
  private void frameGround(Camera rough) {
    var fitted = mode == ViewMode.SCENE ? fitInView(groundBox) : null;
    var framing = fitted == null ? rough : fitted;
    if (frame(framing, !sceneArrived)) {
      groundFrame = framing;
      groundFitted = fitted != null;
    }
  }

  /// Fits the ground's first frame to the pane when it was placed before the pane had a size, or
  /// when the pane has become too small for it, while the builder has not moved the camera and no
  /// design frame has replaced it. As with the design's first frame, a pane that grows keeps it.
  private void refitGround() {
    if (groundFrame == null
        || sceneArrived
        || cameraMoved
        || mode != ViewMode.SCENE
        || !groundFrame.equals(camera)) return;
    if (groundFitted
        && cameraToFit(groundBox, editBounds(), StudioTheme.px("space-8"), false) == null) return;
    var fitted = fitInView(groundBox);
    if (fitted != null && frame(fitted, true)) {
      groundFrame = fitted;
      groundFitted = true;
    }
  }

  private DeclaredGeometry declaredGeometry;
  private boolean olderBinding;
  private DesignState.Facts designBase;
  private final JLabel updateBadge = Ui.small("Updating", "accent-text");
  private final JPanel sceneTools = new StudioPanel(new BorderLayout());
  private boolean updating;
  private boolean engineStarting;
  private boolean engineStartingSlowly;
  private final WorldSlices terrain;
  private Runnable noticeCallback = () -> {};
  private Runnable dismissNotice;
  private final JLabel readout = Ui.small("", "text-secondary");
  private final javax.swing.JTextArea gripReadout = new javax.swing.JTextArea();
  private final JPanel readoutCard =
      new StudioPanel(new CardLayout()) {
        @Override
        public Dimension getPreferredSize() {
          if (!gripReadout.isVisible()) return readout.getPreferredSize();
          int width = Math.max(1, View3dPane.this.getWidth() - 2 * PaneContent.inset());
          gripReadout.setSize(width, Short.MAX_VALUE);
          return gripReadout.getPreferredSize();
        }
      };
  private final JLabel coordinateMode = Ui.small("3D", "text-primary");
  private final JLabel xValue = coordinateValue();
  private final JLabel yValue = coordinateValue();
  private final JLabel zValue = coordinateValue();
  private final JLabel distance = Ui.small("", "text-secondary");
  private final JPanel coordinates =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final JPanel sceneNumbers =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0)) {
        // During a drawing the pointer's coordinates come and go as it crosses the canvas. The row
        // keeps their line, so the drawing prompt above never moves under the pointer.
        @Override
        public Dimension getPreferredSize() {
          var size = super.getPreferredSize();
          if (drawingActive)
            size.height = Math.max(size.height, coordinates.getPreferredSize().height);
          return size;
        }

        @Override
        public void doLayout() {
          if (gripReadout.isVisible()) {
            coordinates.setVisible(false);
            distance.setVisible(false);
            super.doLayout();
            return;
          }
          boolean scene = mode == ViewMode.SCENE;
          // The cell under the pointer is what the builder asked for by pointing, so its
          // coordinates keep their place and the notes take what is left.
          boolean pointing = scene && pointed != null && drawingPointer == null;
          int available = getWidth();
          int gap = ((BorderLayout) getLayout()).getHgap();
          if (!pointing)
            for (var part : readoutParts) {
              if (!part.isEmpty()) {
                available -= readout.getFontMetrics(readout.getFont()).stringWidth(part) + gap;
                break;
              }
            }
          int coords = coordinates.getPreferredSize().width;
          coordinates.setVisible((scene || drawingPointer != null) && coords <= available);
          if (coordinates.isVisible()) available -= coords + gap;
          if (pointing)
            for (var part : readoutParts) {
              if (!part.isEmpty()) {
                available -= readout.getFontMetrics(readout.getFont()).stringWidth(part) + gap;
                break;
              }
            }
          distance.setVisible(scene && distance.getPreferredSize().width + gap <= available);
          super.doLayout();
          readoutCard.doLayout();
          if (getWidth() > 0) fitReadout();
        }
      };
  private final JPanel statusRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
  private final JPanel overlayShelf = new StudioPanel();
  private Camera readoutCamera;
  private String readoutText;
  private String[] readoutParts = {};
  private Consumer<JPopupMenu> dockOptions;
  private final Runnable unsubscribeTheme;
  private final JPanel center = new StudioPanel(new CardLayout());
  private org.assemblyengine.studio.tools.DrawingPrompt toolPrompt;
  private int drawingPromptHeight;
  private JComponent toolInset;
  private JComponent tools;
  private final javax.swing.JTextArea gripHint =
      new javax.swing.JTextArea("Drag a grip, or press Tab to edit with keys") {
        @Override
        public boolean contains(int x, int y) {
          return false;
        }
      };
  // How to turn and zoom the 3D view, shown until the builder has done either once.
  private final javax.swing.JTextArea cameraHint =
      new javax.swing.JTextArea(org.assemblyengine.studio.actions.ViewControls.sceneHint()) {
        @Override
        public boolean contains(int x, int y) {
          return false;
        }
      };
  private java.util.function.BooleanSupplier cameraHintWanted = () -> false;

  /// A cell the pointer is over.
  ///
  /// @param element the element of the design whose cell is drawn there, or null over the world
  /// @param exact whether `cell` is the cell drawn there. Far ground is drawn in two by two blocks
  ///   at the height of the highest, so there only `x` and `z` are true and the level is not shown
  ///   or copied.
  public record Pointed(org.assemblyengine.studio.serve.Point cell, String element, boolean exact) {
    /// A cell that is the one drawn.
    public Pointed(org.assemblyengine.studio.serve.Point cell, String element) {
      this(cell, element, true);
    }
  }

  /// Why Copy position has nothing to copy, or null when it has a cell.
  public String copyPositionUnavailable() {
    if (lastPointed != null) return null;
    return farPointed
        ? "Point at nearer ground to copy a position. Far ground is drawn without its height."
        : "Point at a cell in the 3D, Top or Side view first.";
  }

  // How long the pointer rests before the 3D view works out what is under it. A pointer on its way
  // across the view costs nothing.
  static final int POINTER_REST_MILLIS = 80;

  /// A search for the cell under a ray. It is made on the event thread, where the scene's tiles and
  /// design are read, and run on a worker, so it must hold what it needs.
  public interface PointerPick {
    /// The cell, or empty for none. `cancelled` turns true when the answer is no longer wanted.
    Optional<Pointed> find(java.util.function.BooleanSupplier cancelled);
  }

  private Function<Ray, PointerPick> sceneCellAt = ray -> cancelled -> Optional.empty();
  // One thread, so picks never pile up beside each other. A pick that is no longer wanted is
  // cancelled, and ends at its next tile.
  private final java.util.concurrent.ExecutorService pointerPickWorker =
      java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "studio-pointer-pick");
        thread.setDaemon(true);
        return thread;
      });
  // The pick whose answer is still wanted, or null. Only the event thread replaces it.
  private AtomicBoolean pointerPickCancelled;
  // Where the pointer is in the 3D view, or null when it is elsewhere or the camera is being moved.
  private java.awt.Point scenePointer;
  // Where the pointer was when the cell now shown was looked for.
  private java.awt.Point restedAt;
  // How far the pointer moves from there before the cell is taken to be another's. The same as
  // the travel that turns a click into a drag.
  static final int POINTER_TRAVEL_PIXELS = 4;
  private Pointed pointed;
  // The face of the cell last found under the resting pointer, where a scroll zooms to, with the
  // pointer and camera it was found for. A zoom at the pointer keeps it under the pointer, so it
  // holds while the pointer stays and only those zooms move the camera.
  private double[] zoomAnchor;
  private java.awt.Point zoomAnchorPointer;
  private Camera zoomAnchorCamera;
  // Copy position works from a menu or the palette, which the pointer leaves the view to reach.
  private org.assemblyengine.studio.serve.Point lastPointed;
  // Whether the last thing pointed at was far ground, whose level is not known.
  private boolean farPointed;
  private final Timer pointerRest =
      new Timer(POINTER_REST_MILLIS, event -> pointerRested(pointerPickWorker));
  private Runnable cameraControlsUsed = () -> {};
  private final JLabel legendTooltip = new JLabel();
  private final JLabel pickPromptText = Ui.small("", "text-primary");
  private final JLabel pickInstructionText =
      Ui.small("Point at an element or use arrow keys, then press Enter.", "text-secondary");
  private final JLabel pickTargetText = Ui.small("", "cad-hover");
  private final JButton cancelElementPick = Buttons.quiet("Cancel", Buttons.Height.COMPACT);
  private final JPanel pickBannerBody =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-12"), 0));
  private final PaneContent pickBanner = PaneContent.bar(pickBannerBody);
  private boolean usedGripKeys;
  private boolean assetNotice;
  private final javax.swing.JLayeredPane canvas =
      new StudioLayers() {
        @Override
        public void doLayout() {
          int gap = StudioTheme.px("space-8");
          int available = Math.max(0, getWidth());
          int promptHeight =
              toolPrompt == null || !toolPrompt.isVisible()
                  ? 0
                  : Math.min(toolPrompt.fit(available).height, Math.max(0, getHeight()));
          View3dPane.this.drawingPromptHeight = promptHeight;
          center.setBounds(0, 0, getWidth(), getHeight());
          int left =
              (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
                  ? sliceView().drawingBounds().x
                  : 0;
          if (toolPrompt != null && toolPrompt.isVisible())
            toolPrompt.setBounds(0, getHeight() - promptHeight, available, promptHeight);
          // The two hints never show together, so they share the place above the bottom edge.
          for (var hint : List.of(gripHint, cameraHint)) {
            if (!hint.isVisible()) continue;
            var insets = hint.getInsets();
            var metrics = hint.getFontMetrics(hint.getFont());
            int width =
                Math.min(
                    available,
                    metrics.stringWidth(hint.getText())
                        + insets.left
                        + insets.right
                        + StudioTheme.px("space-4"));
            hint.setSize(width, Short.MAX_VALUE);
            int height = hint.getPreferredSize().height;
            hint.setBounds(
                left + (getWidth() - left - width) / 2, getHeight() - gap - height, width, height);
          }
          if (pickBanner.isVisible()) {
            var size = pickBanner.getPreferredSize();
            int width = Math.min(size.width, available);
            int height = Math.min(size.height, Math.max(0, getHeight() - 2 * gap));
            int x = left + (getWidth() - left - width) / 2;
            pickBanner.setBounds(x, pickBannerY(gap), width, height);
          }
          if (newElementsNotice.isVisible()) {
            int room = Math.max(0, getWidth() - left - 2 * gap);
            arrangeNewElementsNotice(newElementsOneLine() > room);
            newElementsNotice.doLayout();
            var size = newElementsNotice.getPreferredSize();
            int width = Math.min(size.width, room);
            int x = left + (getWidth() - left - width) / 2;
            int y =
                pickBanner.isVisible()
                    ? pickBanner.getY() + pickBanner.getHeight() + gap
                    : pickBannerY(gap);
            newElementsNotice.setBounds(x, y, width, size.height);
          }
          layoutDrawingInset(promptHeight, gap);
          refitFirstFrame();
          refitGround();
          frameFirstScene();
        }
      };
  private org.assemblyengine.studio.serve.Point drawingPointer;
  private boolean drawingActive;
  private final ModeBar header;
  private JComponent extraControls;
  private final JPanel footer = new StudioPanel(new BorderLayout());
  private volatile ReviewComparison comparison;
  private final SlicePane slices;
  private final ProfileView profile = new ProfileView();
  private ProfileFeed demoProfile;
  private final LinkedHashMap<String, ProfileFeed> extensionProfiles = new LinkedHashMap<>();
  private final RenderPanel renders = new RenderPanel();
  private final Tabs.Strip modeTabs =
      Tabs.strip(
          ViewMode.PREVIEW_MODES.stream().map(ViewMode::label).toList(),
          0,
          index -> chooseMode(ViewMode.PREVIEW_MODES.get(index)));
  private final JCheckBoxMenuItem seeThroughButton =
      new JCheckBoxMenuItem("See through nearby terrain");
  private final JCheckBoxMenuItem renderDetails = new JCheckBoxMenuItem("Render details");
  private final List<Consumer<String>> elementPickListeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> modeListeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> optionListeners = new CopyOnWriteArrayList<>();

  private final List<Consumer<Camera>> cameraListeners = new CopyOnWriteArrayList<>();
  private java.util.function.BiConsumer<Ray, Boolean> scenePick;
  private final List<Predicate<Ray>> pickClaims = new CopyOnWriteArrayList<>();
  private Supplier<List<String>> sceneElementNames = List::of;
  private Function<Ray, Optional<DesignLayer.Picked>> sceneElementAt = ray -> Optional.empty();
  private ElementPick elementPick;
  private DesignLayer.Picked pickHoverCell;
  private final List<PickKeyBinding> elementPickBindings = new ArrayList<>();

  private Camera home;
  private Camera camera;
  // Set by the first move the user makes, so a scene that frames itself never overrides the user.
  private boolean cameraMoved;
  // Set while a checked design has no element, so its first one is framed when it appears.
  private boolean frameFirstElement;
  private boolean cameraFramed;
  private boolean sceneArrived;
  private Double sceneGround;
  private boolean seenCameraFrame;
  private boolean homeFramed;
  private boolean resetPending;
  private String notice = "";
  // What the design layer says (stale, missing, hidden layers) and what the last pick found, each
  // on the readout after the notice.
  private String designNote = "";
  private String pickNote = "";
  // What the plan and finding layers say, after the design's.
  private String layerNote = "";
  // What the slices say: that a slice is cut short, and what is under the pointer.
  private String sliceNote = "";
  private String hoverNote = "";
  private ViewMode mode = ViewMode.SCENE;
  private boolean seeThrough;
  private boolean designLayerShown = true;
  private int cutLevel = RenderThread.NO_CUT;
  private String lastGoToCoordinates = "";
  private String lastCutHeight = "";
  private RenderThread.Frame shown;
  private volatile RenderThread thread;
  private volatile boolean closed;
  private volatile String failure;
  private volatile boolean sceneEmpty = true;
  private boolean waitingForScene;
  private Span shownStop;
  private boolean openingRequested;
  private HandleLayer handles;
  private ToolLayer toolLayer;
  private final ExtensionOverlayLayer extensionOverlays =
      new ExtensionOverlayLayer(
          this::overlaysChanged,
          (message, enable) -> {
            if (message == null && enable == null) clearNoticeAction("scene.retry-overlay");
            else if (enable == null) notice(message);
            else
              noticeAction(
                  message,
                  "Retry",
                  "scene.retry-overlay",
                  () -> {
                    clearNoticeAction("scene.retry-overlay");
                    enable.run();
                  });
          });

  private ActionContext actions;
  private LanguageServer.Diagnostic blockingFinding;
  private Consumer<LanguageServer.Diagnostic> openDesignFinding;

  public void attachActions(ActionContext actions) {
    disconnectAvailability.run();
    this.actions = actions;
    disconnectAvailability = actions.onAvailabilityChanged(this::refreshSolveNotice);
    bindEditKeys(this);
    bindEditKeys(sliceView());
    if (mode == ViewMode.PROFILE && !actions.demo() && !hasExtensionProfiles()) {
      setMode(ViewMode.SCENE);
    }
    slices.onEmptyAction(() -> MenuBars.dispatch(actions, "engine.settings"));
    // The recorded demo has no design files to add to, so it offers no such step.
    slices.onNewDesignFile(
        actions.demo() ? null : () -> MenuBars.dispatch(actions, "file.new-design"));
    slices.onEngineDetails(this::openEngineDetails);
    updateFindingAction();
    slices.onNearestLayer(id -> MenuBars.dispatch(actions, id));
    slices.onFilterAction(id -> MenuBars.dispatch(actions, id), !actions.demo());
    refreshSolveNotice();
    refreshEmptyState();
    profile.onEmptyAction(() -> MenuBars.dispatch(actions, "scene.mode-3d"));
    header.revalidate();
  }

  private void bindEditKeys(JComponent canvas) {
    for (var action : Actions.all()) {
      var id = action.id();
      boolean history = id.equals("edit.undo") || id.equals("edit.redo");
      if (!history && !KeyBindings.previewShortcut(id)) continue;
      var key = action.keyStroke();
      if (key == null) continue;
      canvas.getInputMap(JComponent.WHEN_FOCUSED).put(key, id);
      canvas
          .getActionMap()
          .put(
              id,
              new javax.swing.AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent event) {
                  if (actions == null) return;
                  if (history) {
                    MenuBars.dispatch(actions, id + "-workspace-edit");
                  } else if (!hasToolSession()
                      && !slices.isPlanShowing()
                      && (mode == ViewMode.SCENE
                          || mode == ViewMode.PLAN
                          || mode == ViewMode.ELEVATION)) {
                    MenuBars.dispatch(actions, id);
                  }
                }
              });
    }
  }

  /// A message that carries this client property says a finding in the design is wrong, which the
  /// slice views' empty state then does not repeat.
  public static final String FINDING_NOTICE = "studio.findingNotice";

  public void designMessage(JComponent message) {
    addressMessage.removeAll();
    if (message != null) addressMessage.add(message, BorderLayout.CENTER);
    designFinding = message != null && message.getClientProperty(FINDING_NOTICE) != null;
    slices.findingNotice(designFinding);
    refreshNoticeSlot();
    addressMessage.revalidate();
    addressMessage.repaint();
  }

  /// Shows a stop with the setting it names, framed together; `setting` is null when it names none.
  public void showStop(Span span, Span setting) {
    shownStop = span;
    if (span != null && (mode == ViewMode.RENDER || mode == ViewMode.PROFILE))
      setMode(ViewMode.SCENE);
    slices.showStop(span, setting, mode == ViewMode.PLAN || mode == ViewMode.ELEVATION);
    if (span != null && mode == ViewMode.SCENE) frameSelection(SlicePane.stopFrame(span, setting));
    repaint();
  }

  private void refreshSolveNotice() {
    refreshNoticeSlot();
  }

  private PaneContent loadingNotice() {
    progressText.setName("previewLoadingText");
    announceLater.setRepeats(false);
    var row =
        new WrappingNoticeRow(
            progressText,
            Ui.row(StudioTheme.px("space-6"), cancelLoading, retryLoading, loadingDetails));
    return PaneContent.bar(row);
  }

  public void showPreviewProgress(TileStreamer.PreviewProgress progress) {
    previewProgress = progress;
    refreshPreviewProgress();
    refreshEmptyState();
  }

  public void showPreviewProblem(String owner, TileStreamer.PreviewProgress problem) {
    if (problem == null) {
      if (previewProblems.remove(owner) == null) return;
    } else {
      previewProblems.putLast(owner, problem);
    }
    refreshPreviewProgress();
  }

  private TileStreamer.PreviewProgress visiblePreviewProgress() {
    var progress = passingPreviewProgress();
    return progress != null ? progress : standingPreviewProblem();
  }

  /// Work on the preview that is said while it lasts, or a failure of the graphics.
  private TileStreamer.PreviewProgress passingPreviewProgress() {
    return switch (mode) {
      case SCENE -> graphicsProblem != null ? graphicsProblem : previewProgress;
      case PLAN, ELEVATION -> sliceProgress != null ? sliceProgress : previewProgress;
      case RENDER -> previewProgress;
      default -> null;
    };
  }

  /// A note about a preview that is drawn and stays so, such as tiles left out for want of room. It
  /// is said for as long as it is true, which may be as long as the view is open.
  private TileStreamer.PreviewProgress standingPreviewProblem() {
    if (mode == ViewMode.RENDER || mode == ViewMode.PROFILE) return null;
    var problem = previewProblems.lastEntry();
    return problem == null ? null : problem.getValue();
  }

  private void refreshPreviewProgress() {
    var progress = visiblePreviewProgress();
    if (progress != null) {
      progressText.setText(progress.message());
      announce(progress);
      cancelLoading.setVisible(progress.stop() != null);
      retryLoading.setVisible(progress.retry() != null);
      loadingDetails.setVisible(progress.details() != null);
      loadingNotice.revalidate();
    }
    refreshNoticeSlot();
  }

  /// Assistive technology hears the sentence when it changes in kind, and a changed percentage at
  /// most once every ten seconds; the visible text always shows the latest.
  private void announce(TileStreamer.PreviewProgress progress) {
    long now = announceClock.getAsLong();
    var context = progressText.getAccessibleContext();
    context.setAccessibleDescription(tileCount(progress));
    pendingAnnouncement = progress.message();
    boolean kindChanged = !withoutPercent(pendingAnnouncement).equals(withoutPercent(announced));
    if (kindChanged || now - announcedAt >= ANNOUNCE_INTERVAL_NANOS) {
      announceNow(now);
    } else if (!announceLater.isRunning()) {
      long wait = ANNOUNCE_INTERVAL_NANOS - (now - announcedAt);
      announceLater.setInitialDelay((int) TimeUnit.NANOSECONDS.toMillis(wait) + 1);
      announceLater.restart();
    }
  }

  private void announceNow(long now) {
    announceLater.stop();
    announced = pendingAnnouncement;
    announcedAt = now;
    progressText.getAccessibleContext().setAccessibleName(announced);
  }

  private static String withoutPercent(String sentence) {
    return sentence.replaceAll(": \\d+%$", "");
  }

  /// A test drives the ten second window with its own clock.
  void useAnnouncementClock(LongSupplier clock) {
    announceClock = clock;
  }

  private static String tileCount(TileStreamer.PreviewProgress progress) {
    return progress.total() > 0 ? progress.completed() + " of " + progress.total() + " tiles" : "";
  }

  public String previewProgressUnavailable(String id) {
    var loading = progressForAction(id);
    if (loading == null) return "No preview loading task.";
    boolean enabled =
        switch (id) {
          case "scene.cancel-loading" -> loading.stop() != null;
          case "scene.retry-loading" -> loading.retry() != null;
          case "scene.loading-details" -> loading.details() != null;
          default -> false;
        };
    if (enabled) return null;
    return switch (id) {
      case "scene.cancel-loading" -> "Preview loading cannot be cancelled now.";
      case "scene.retry-loading" -> "There is no failed preview load to retry.";
      case "scene.loading-details" -> "No details were recorded for this preview notice.";
      default -> "This action does not apply to the preview.";
    };
  }

  /// What Details opens for the notice on show, or null when there is none or it has no details.
  public String previewNoticeDetails() {
    var progress = visiblePreviewProgress();
    return progress == null ? null : progress.details();
  }

  private TileStreamer.PreviewProgress progressForAction(String id) {
    var progress = visiblePreviewProgress();
    if (progress != null || !id.equals("scene.loading-details") || noticeDiagnostic == null)
      return progress;
    return noticeBar.getParent() == noticeSlot ? noticeDiagnostic : null;
  }

  public void runPreviewProgress(String id) {
    if (previewProgressUnavailable(id) != null) return;
    var loading = progressForAction(id);
    switch (id) {
      case "scene.cancel-loading" -> loading.stop().run();
      case "scene.retry-loading" -> loading.retry().run();
      case "scene.loading-details" -> showLoadingDetails(loading);
      default -> throw new IllegalArgumentException(id);
    }
  }

  private void showLoadingDetails(TileStreamer.PreviewProgress loading) {
    showPreviewDetails("Preview details", loading.message(), loading.details(), tileCount(loading));
  }

  private void showPreviewDetails(String title, String headline, String diagnostic, String status) {
    var dialog =
        new org.assemblyengine.studio.ui.DialogScaffold(
                org.assemblyengine.studio.ui.DialogScaffold.Width.WIDE,
                org.assemblyengine.studio.ui.DialogScaffold.Risk.ORDINARY)
            .heading(headline);
    var output = new javax.swing.JTextArea(diagnostic, 8, 1);
    output.setEditable(false);
    output.setFont(StudioTheme.font("code"));
    output.getAccessibleContext().setAccessibleName("Exact output");
    var copy = Buttons.secondary("Copy");
    copy.putClientProperty("studio.actionId", "edit.copy");
    copy.addActionListener(event -> {
      output.selectAll();
      output.copy();
    });
    var detail = new javax.swing.JScrollPane(output);
    if (!status.isEmpty())
      dialog.body(Ui.column(StudioTheme.px("space-6"), Ui.small(status, "text-secondary"), detail));
    else dialog.body(detail);
    dialog.secondary(copy).showModal(this, title);
  }

  private void bindLoadingButton(JButton button, String id) {
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, id);
      else runPreviewProgress(id);
    });
  }

  /// The name of the current shape, or of the selected element when no shape is current, while it
  /// lies entirely outside the view, or null. Nothing here moves the camera: the builder does, with
  /// Fit or Show in view.
  public String selectionOutOfView() {
    return sight() == Sight.IN ? null : sightName();
  }

  /// Why the notice's Show and close commands can't run now, or null when they can: when it names
  /// new elements the builder has not seen, which its button frames whatever is selected. A
  /// review's comparison takes the place of the 3D view and the notice over it, and frames nothing
  /// of the design, so the notice waits for the review to end.
  public String newElementsUnavailable() {
    if (noticedNew.isEmpty() || !newElementsNotice.isVisible()) return NO_NEW_ELEMENTS;
    return comparison != null ? NEW_ELEMENTS_AFTER_REVIEW : null;
  }

  /// Why the notice's commands can't run when it names nothing.
  public static final String NO_NEW_ELEMENTS = "No new elements are out of view.";

  /// Why the notice's commands wait while a review's comparison shows in place of the 3D view.
  public static final String NEW_ELEMENTS_AFTER_REVIEW =
      "Finish the open review to see the new elements.";

  /// The same for the notice's close command, which shows nothing.
  public static final String DISMISS_AFTER_REVIEW =
      "Finish the open review to "
          + lowerFirst(Actions.get("view.dismiss-new-elements").name())
          + ".";

  private static String lowerFirst(String name) {
    return name.isEmpty() ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
  }

  /// Why the notice's close command can't run now, or null when it can, for the same reasons as its
  /// Show. Journey 11 review: its reason spoke of seeing the new elements.
  public String dismissNewElementsUnavailable() {
    var reason = newElementsUnavailable();
    return NEW_ELEMENTS_AFTER_REVIEW.equals(reason) ? DISMISS_AFTER_REVIEW : reason;
  }

  /// The name of the notice's Show command, by how many elements it names, so its button, the menu
  /// and the command palette say the same.
  public String showNewElementsName() {
    return noticedNew.size() == 1 ? SHOW_NEW_ELEMENT : SHOW_NEW_ELEMENTS;
  }

  /// Whether the selection can be seen: in the frame and big enough to make out, out of the frame,
  /// or in the frame but too small to make out from where the camera is.
  private enum Sight {
    IN,
    OUT,
    TOO_SMALL
  }

  private String sightName() {
    return framedShape != null ? framedShape.name() : selectedElementName;
  }

  /// A new element too small to make out counts as out of view: Move block made one at Distance
  /// 4000, inside the frame but a pixel across, and nothing said where it was. An element the
  /// builder has seen is left alone however far away they take the camera.
  private Sight sight() {
    if (closed || comparison != null || hasToolSession() || slices.isPlanShowing()) return Sight.IN;
    var bounds = outlines.selectedExtent();
    if (bounds == null) bounds = elementBounds;
    // A new element just selected may have no outline yet, but the engine gave its cells.
    if (bounds == null && selectedElementName != null)
      bounds = newElements.get(selectedElementName);
    if (bounds == null) return Sight.IN;
    String name = sightName();
    if (name == null || name.isBlank()) return Sight.IN;
    return switch (mode) {
      case SCENE -> {
        var seen = sceneSight(bounds);
        if (seen == null && newElements.containsKey(selectedElementName)) sightUnknown = true;
        yield seen == null
                || seen == Sight.TOO_SMALL && !newElements.containsKey(selectedElementName)
            ? Sight.IN
            : seen;
      }
      case PLAN, ELEVATION -> slices.selectionOutOfView() ? Sight.OUT : Sight.IN;
      default -> Sight.IN;
    };
  }

  /// Where `box` is in the 3D view's frame, or null while the view cannot tell: it has no size, or
  /// shows no scene yet.
  private Sight sceneSight(SliceSource.Extent box) {
    int w = getWidth(), h = getHeight();
    var rect = editBounds();
    if (w <= 0 || h <= 0 || rect.isEmpty() || emptyState.isVisible() || openingRequested)
      return null;
    var m = camera.viewProjection((double) w / h);
    if (!new Frustum(m)
        .sees(
            box.minX(),
            box.minY(),
            box.minZ(),
            box.maxX() + 1.0,
            box.maxY() + 1.0,
            box.maxZ() + 1.0)) return Sight.OUT;
    double low = Double.MAX_VALUE, left = Double.MAX_VALUE, high = -Double.MAX_VALUE;
    double right = -Double.MAX_VALUE;
    int behind = 0;
    for (int corner = 0; corner < 8; corner++) {
      double x = (corner & 1) == 0 ? box.minX() : (double) box.maxX() + 1;
      double y = (corner & 2) == 0 ? box.minY() : (double) box.maxY() + 1;
      double z = (corner & 4) == 0 ? box.minZ() : (double) box.maxZ() + 1;
      double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
      if (depth <= 0) {
        behind++;
        continue;
      }
      double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2;
      double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2;
      left = Math.min(left, px);
      right = Math.max(right, px);
      low = Math.min(low, py);
      high = Math.max(high, py);
    }
    // A box wholly behind the camera is out of view; one that crosses the camera's plane has the
    // builder in or at it.
    if (behind > 0) return behind == 8 ? Sight.OUT : Sight.IN;
    if (!new java.awt.geom.Rectangle2D.Double(left, low, right - left, high - low).intersects(rect))
      return Sight.OUT;
    // Smaller than the smallest mark the interface draws for the eye to find.
    int least = StudioTheme.px("icon-sm");
    return right - left < least && high - low < least ? Sight.TOO_SMALL : Sight.IN;
  }

  private void refreshOutOfView() {
    sightUnknown = false;
    var sight = sight();
    String name = sight == Sight.IN ? null : sightName();
    boolean fresh = name != null && newElements.containsKey(selectedElementName);
    // A new selection is named with the other new elements, over the view; the row under it says
    // only that the builder's own selection is out of view, and Show in view frames that.
    if (fresh) name = null;
    String text = name == null ? "" : name + where(sight == Sight.TOO_SMALL, false);
    String hidden = selectionHiddenByScene();
    if (hidden != null) {
      name = sightName();
      text = hidden;
    } else if (name != null && (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)) {
      var outside = slices.selectionOutsideSlice(name);
      if (outside != null) text = outside;
    }
    String button = Actions.get("view.show-selection").name();
    // New elements the builder did not select, such as the agent's, are named whatever is
    // selected: nothing else says where they went. Journey 10: Move block left platform selected,
    // and the agent's five elements went unnamed until the builder clicked empty space.
    var away = new ArrayList<String>();
    boolean allTooSmall = true;
    if (fresh) {
      away.add(selectedElementName);
      allTooSmall = sight == Sight.TOO_SMALL;
    }
    for (var unseen : unseenNewElements()) {
      away.add(unseen.getKey());
      allTooSmall &= unseen.getValue() == Sight.TOO_SMALL;
    }
    noticedNew = List.copyOf(away);
    showNewElementsNotice(
        away.isEmpty()
            ? ""
            : away.size() == 1
                ? "The new element " + away.getFirst() + where(allTooSmall, false)
                : away.size() + " new elements" + where(allTooSmall, true),
        showNewElementsName());
    // The view could not yet tell where a new element is, as while it lays out or opens its
    // scene, so it looks again shortly rather than leave the element unnamed.
    // A view that has no size stays unable to tell, so it stops asking after a few seconds; it
    // looks again when it is laid out.
    if (!sightUnknown) sightRechecks = 0;
    else if (sightRechecks++ < 25) sightRecheck.restart();
    String actionId = "view.show-selection";
    if (name == null && siteOutOfView()) {
      // Journey 9: a few quick drags at Distance 4000 took the camera off the site, and the view
      // went blank with nothing to say why or how back. The camera stays where the builder put
      // it, since a site can be far bigger than this one, but the notice says so and offers the
      // way back.
      name = SITE_OUT_OF_VIEW;
      text = SITE_OUT_OF_VIEW;
      actionId = "view.zoom-reset";
      button = Actions.get(actionId).name();
    }
    if (java.util.Objects.equals(name, outOfViewName)
        && text.equals(outOfViewText.getText())
        && button.equals(outOfViewAction.getText())) return;
    boolean offSiteChanged =
        SITE_OUT_OF_VIEW.equals(name) != SITE_OUT_OF_VIEW.equals(outOfViewName);
    outOfViewName = name;
    outOfViewActionId = actionId;
    outOfViewAction.putClientProperty("studio.actionId", actionId);
    outOfViewText.setText(text);
    outOfViewText.setToolTipText(text.isEmpty() ? null : text);
    outOfViewAction.setText(button);
    refreshNoticeSlot();
    if (offSiteChanged) refreshEmptyState();
  }

  private void showNewElementsNotice(String text, String button) {
    boolean show = !text.isEmpty();
    if (show == newElementsNotice.isVisible()
        && text.equals(newElementsText.getText())
        && button.equals(newElementsAction.getText())) return;
    newElementsText.setText(text);
    newElementsAction.setText(button);
    newElementsNotice.getAccessibleContext().setAccessibleDescription(text);
    var focus = focusOwner();
    if (!show && focus != null && SwingUtilities.isDescendingFrom(focus, newElementsNotice))
      // The notice goes with the focus in it, so the view the builder was looking at takes it.
      center.requestFocusInWindow();
    newElementsNotice.setVisible(show);
    canvas.revalidate();
    canvas.doLayout();
    canvas.repaint();
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  /// The text of the notice over the 3D view that names new elements, or null while it is hidden.
  public String newElementsNotice() {
    return newElementsNotice.isVisible() ? newElementsText.getText() : null;
  }

  /// What the 3D view says when none of the site is in its frame.
  public static final String SITE_OUT_OF_VIEW = "The site is out of view";

  /// Whether the 3D view's frame holds none of the site, so it shows nothing of it at all.
  private boolean siteOutOfView() {
    return siteBox != null
        && mode == ViewMode.SCENE
        && !closed
        && comparison == null
        && !hasToolSession()
        && sceneSight(siteBox) == Sight.OUT;
  }

  private static String where(boolean tooSmall, boolean plural) {
    return (plural ? " are" : " is") + (tooSmall ? " too far away to see" : " out of view");
  }

  /// The new elements other than the selection that lie out of the 3D view or too small in it to
  /// make out, each with which. One the view shows plainly has been seen, so it is new no longer.
  private List<java.util.Map.Entry<String, Sight>> unseenNewElements() {
    // A selected plan's cells replace the design's only in Top and Side, so the 3D view names new
    // elements while one is shown. Journey 10: the notice went for good once the plan was shown.
    if (mode != ViewMode.SCENE || closed || comparison != null || hasToolSession())
      return List.of();
    var away = new ArrayList<java.util.Map.Entry<String, Sight>>();
    for (var it = newElements.entrySet().iterator(); it.hasNext(); ) {
      var entry = it.next();
      if (entry.getValue() == null || entry.getKey().equals(selectedElementName)) continue;
      var seen = sceneSight(entry.getValue());
      if (seen == null) {
        sightUnknown = true;
        return List.of();
      }
      if (seen == Sight.IN) it.remove();
      else away.add(java.util.Map.entry(entry.getKey(), seen));
    }
    return away;
  }

  /// The out of view notice's button for an element the builder has not yet seen in view.
  public static final String SHOW_NEW_ELEMENT = "Show the new element";

  /// The same button when the notice names more than one new element.
  public static final String SHOW_NEW_ELEMENTS = "Show the new elements";

  /// The elements the view holds as new to the builder, whether or not its notice names them yet,
  /// for tests.
  public java.util.Set<String> newElementsForTest() {
    return java.util.Set.copyOf(newElements.keySet());
  }

  /// Marks an element as new to the site: one made since it was opened, such as by Move block or
  /// the agent, or one Move block put in another file. Studio does not move the camera to it, since
  /// nothing but the builder moves their frame, but while it is out of view, or too small in it to
  /// see, the notice names it as new, with a button that frames it.
  ///
  /// @param box the cells the engine gives the element, or null where it gives none
  public void newElement(String name, SliceSource.Extent box) {
    if (name == null || name.isBlank()) return;
    newElements.put(name, box);
    refreshOutOfView();
  }

  /// Takes the cells the engine now gives each element, so a new element the builder has not seen
  /// yet is looked for where it is now. One a report of an older check leaves out has no cells to
  /// look for until the engine reports it: a report between two checks can leave it out for a
  /// moment. One that no longer exists is new no longer. Journey 13: after Undo of Move block the
  /// engine kept its last good check, which still held the block in the file Undo removed, and the
  /// notice named an element that was gone, and counted it again after the agent's were kept.
  ///
  /// @param current whether `boxes` are of the design as it is now, so an element they leave out no
  ///   longer exists
  /// @param gone whether the file the engine read an element from is no longer there
  public void elementCells(
      java.util.Map<String, SliceSource.Extent> boxes, boolean current, Predicate<String> gone) {
    if (newElements.isEmpty()) return;
    boolean changed = false;
    for (var it = newElements.entrySet().iterator(); it.hasNext(); ) {
      var entry = it.next();
      String name = entry.getKey();
      if (current ? !boxes.containsKey(name) : gone.test(name)) {
        it.remove();
        changed = true;
        continue;
      }
      var box = boxes.get(name);
      if (!java.util.Objects.equals(box, entry.getValue())) {
        entry.setValue(box);
        changed = true;
      }
    }
    if (changed) refreshOutOfView();
  }

  /// The notice's Show the new elements: frames what it names, whatever is selected, and they are
  /// new no longer.
  public void showNewElements() {
    if (noticedNew.isEmpty() || comparison != null) return;
    SliceSource.Extent all = null;
    for (var name : noticedNew) {
      var box = newElements.remove(name);
      // A new selection the engine gave no cells for yet is framed by its outline.
      if (box == null && name.equals(selectedElementName)) box = outlines.selectedExtent();
      if (box != null) all = union(all, box);
    }
    noticedNew = List.of();
    if (all != null && mode == ViewMode.SCENE) frameSelection(all, true);
    refreshOutOfView();
  }

  /// The notice's close button: the builder has seen the names, so they are new no longer and the
  /// camera stays where it is.
  public void dismissNewElements() {
    for (var name : noticedNew) newElements.remove(name);
    noticedNew = List.of();
    refreshOutOfView();
  }

  /// What the 3D scene would show of the selection, for Show in view to say what hides it: its name
  /// and lowest and highest block levels, or null with nothing selected or outside the scene.
  public record Shown(String name, int bottom, int top) {}

  public Shown selectionShown() {
    var bounds = outlines.selectedExtent();
    if (bounds == null) bounds = elementBounds;
    if (bounds == null || mode != ViewMode.SCENE || comparison != null) return null;
    // The builder knows the element by its name; a shape's own label, such as Box, names no one.
    var name = selectedElementName != null ? selectedElementName : sightName();
    return new Shown(name == null ? "the selection" : name, bounds.minY(), bounds.maxY());
  }

  private String selectionHiddenByScene() {
    if (closed || hasToolSession() || slices.isPlanShowing()) return null;
    var selection = selectionShown();
    if (selection == null || sightName() == null) return null;
    boolean cutHides = selection.bottom() > cutLevel;
    if (!designLayerShown && cutHides)
      return "The design layer is hidden and the cutaway at Y "
          + cutLevel
          + " is below "
          + selection.name()
          + ".";
    if (!designLayerShown)
      return "The design layer is hidden, including the cells for " + selection.name() + ".";
    return cutHides
        ? "The cutaway at Y "
            + cutLevel
            + " hides "
            + selection.name()
            + ", which starts at Y "
            + selection.bottom()
            + "."
        : null;
  }

  public void designLayerShown(boolean shown) {
    if (designLayerShown == shown) return;
    designLayerShown = shown;
    refreshOutOfView();
  }

  /// Show in view: frames the selection, because the builder asked. Nothing else does. New elements
  /// the notice names are framed by its own button, never by this.
  public void showSelectionInView() {
    var bounds = outlines.selectedExtent();
    if (bounds == null) bounds = elementBounds;
    // A selection inside the frame but too small to make out is framed all the same: that is what
    // the notice said, and pressing its button must bring it close.
    boolean tooSmall =
        bounds != null
            && mode == ViewMode.SCENE
            && comparison == null
            && sceneSight(levelFrame(bounds)) == Sight.TOO_SMALL;
    // Once the builder has brought a new element into view, it is one like the others.
    if (selectedElementName != null) newElements.remove(selectedElementName);
    if (bounds == null) return;
    if (comparison != null) {
      frameReviewExtent(bounds);
      return;
    }
    switch (mode) {
      case SCENE -> frameSelection(levelFrame(bounds), tooSmall);
      case PLAN, ELEVATION -> slices.showSelection();
      default -> {}
    }
    refreshOutOfView();
  }

  private void refreshNoticeSlot() {
    var next = nextNotice();
    if (noticeSlot.getComponentCount() != 0 && noticeSlot.getComponent(0) == next) return;
    noticeSlot.removeAll();
    if (next != null) noticeSlot.add(next, BorderLayout.CENTER);
    noticeSlot.setVisible(next != null);
    if (tools != null)
      statusRow
          .getParent()
          .setVisible(
              (next == null || noteStandsUnderReadout())
                  && mode != ViewMode.RENDER
                  && !openingRequested);
    noticeSlot.revalidate();
    noticeSlot.repaint();
  }

  /// A notice takes the place of the readout row while it is said. A standing note about a view
  /// that is drawn would take it for good, and the cell under the pointer with it, so the row stays
  /// and the note has its own row under it.
  private boolean noteStandsUnderReadout() {
    return noticeSlot.getComponentCount() != 0
        && noticeSlot.getComponent(0) == loadingNotice
        && passingPreviewProgress() == null
        && standingPreviewProblem() != null;
  }

  private Component nextNotice() {
    // Fixing the source can unblock the design even while the world is still loading.
    if (designFinding) return addressMessage;
    if (!editSaveText.getText().isEmpty()) return editSaveBar;
    if (visiblePreviewProgress() != null) return loadingNotice;
    if (addressMessage.getComponentCount() != 0) return addressMessage;
    // A drag the file's change cancelled says so in the readout row for a while, over the hints
    // and quieter notices that otherwise take the row; problems and progress still come first.
    if (noticeLeads()) return null;
    boolean sliced = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    var reviewNotice = sliced ? slices.reviewNotice() : null;
    if (reviewNotice != null) return reviewNotice;
    // The site out of view is said in the middle of the view, where the scene would be, and the
    // row keeps the readout, whose distance says how far away the camera went.
    if (outOfViewName != null && !SITE_OUT_OF_VIEW.equals(outOfViewName)) {
      if (sliced && slices.selectionOutsideSlice(outOfViewName) != null) {
        // A selected outline can be above the cut even when its cells come from another element.
        if (showSolveOwnerNotice()) return solveOwnerBar;
        var recovery = tools == null ? null : slices.sliceRecoveryNotice();
        if (recovery != null) return recovery;
      }
      return outOfViewBar;
    }
    if (showSolveOwnerNotice()) return solveOwnerBar;
    if (showNoticeBar()) return noticeBar;
    return tools != null && !gripReadout.isVisible() && sliced ? slices.sliceNotice() : null;
  }

  private boolean showSolveOwnerNotice() {
    return showSolveOwner
        && !drawingActive
        && designBase != null
        && designBase.engine() == DesignState.Engine.READY
        && designBase.errors() == 0
        && !designBase.reviewOpen()
        && !slices.isPlanShowing()
        && (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION || mode == ViewMode.SCENE);
  }

  private boolean showNoticeBar() {
    return !openingRequested
        && (noticeAction.isVisible() || noticeDetails.isVisible())
        && (!assetNotice || mode == ViewMode.SCENE || mode == ViewMode.RENDER);
  }

  public void previewTools(JComponent strip) {
    if (tools != null) remove(tools);
    tools = strip;
    add(strip, BorderLayout.WEST);
    slices.consolidateNotice(this::refreshNoticeSlot);
  }

  private void mountNewElementsNotice() {
    newElementsNotice.setName("previewNewElementsNotice");
    newElementsNotice.getAccessibleContext().setAccessibleName("New elements");
    newElementsNotice.setOpaque(true);
    StudioTheme.bg(newElementsNotice, "surface-raised");
    newElementsNotice.setBorder(
        javax.swing.BorderFactory.createCompoundBorder(
            Ui.outline("border-strong", StudioTheme.px("stroke-hairline"), true),
            Ui.pad(
                StudioTheme.px("space-6"),
                StudioTheme.px("space-12"),
                StudioTheme.px("space-6"),
                StudioTheme.px("space-6"))));
    newElementsText.putClientProperty("html.disable", true);
    newElementsText.setName("previewNewElements");
    newElementsAction.setName("previewShowNewElements");
    newElementsAction.putClientProperty("studio.actionId", "view.show-new-elements");
    newElementsAction.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, "view.show-new-elements");
      else showNewElements();
    });
    dismissNewElements.setName("previewDismissNewElements");
    dismissNewElements.putClientProperty("studio.actionId", "view.dismiss-new-elements");
    dismissNewElements.setToolTipText(Actions.get("view.dismiss-new-elements").name());
    dismissNewElements.setFocusable(true);
    dismissNewElements.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, "view.dismiss-new-elements");
      else dismissNewElements();
    });
    arrangeNewElementsNotice(false);
    // Escape inside the notice closes it, as it closes other notices the keyboard has reached.
    newElementsNotice
        .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), "dismissNewElements");
    newElementsNotice
        .getActionMap()
        .put(
            "dismissNewElements",
            new javax.swing.AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                dismissNewElements.doClick(0);
              }
            });
    newElementsNotice.setVisible(false);
    canvas.add(newElementsNotice, javax.swing.JLayeredPane.PALETTE_LAYER);
  }

  // Whether the notice's button sits under its sentence, as it does when the view is too narrow
  // for both on one line: cut short, the sentence lost the words that say why.
  private Boolean newElementsStacked;

  private void arrangeNewElementsNotice(boolean stacked) {
    if (Boolean.valueOf(stacked).equals(newElementsStacked)) return;
    newElementsStacked = stacked;
    newElementsNotice.removeAll();
    int gap = StudioTheme.px("space-4");
    if (stacked) {
      var line = new StudioPanel(new BorderLayout(StudioTheme.px("space-12"), 0));
      line.setOpaque(false);
      line.add(newElementsText, BorderLayout.CENTER);
      line.add(dismissNewElements, BorderLayout.LINE_END);
      var actions = new StudioPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 0, 0));
      actions.setOpaque(false);
      actions.add(newElementsAction);
      newElementsNotice.add(line, BorderLayout.CENTER);
      newElementsNotice.add(actions, BorderLayout.PAGE_END);
      ((BorderLayout) newElementsNotice.getLayout()).setVgap(gap);
    } else {
      newElementsNotice.add(newElementsText, BorderLayout.CENTER);
      newElementsNotice.add(
          Ui.row(gap, newElementsAction, dismissNewElements), BorderLayout.LINE_END);
      ((BorderLayout) newElementsNotice.getLayout()).setVgap(0);
    }
    newElementsNotice.revalidate();
  }

  /// How wide the notice is with its sentence and buttons on one line.
  private int newElementsOneLine() {
    var insets = newElementsNotice.getInsets();
    return insets.left
        + newElementsText.getPreferredSize().width
        + StudioTheme.px("space-12")
        + newElementsAction.getPreferredSize().width
        + StudioTheme.px("space-4")
        + dismissNewElements.getPreferredSize().width
        + insets.right;
  }

  private void mountGripHint() {
    gripHint.setName("previewGripHint");
    mountHint(gripHint);
    cameraHint.setName("previewCameraHint");
    mountHint(cameraHint);
  }

  private void mountHint(javax.swing.JTextArea hint) {
    hint.setEditable(false);
    hint.setFocusable(false);
    hint.setLineWrap(true);
    hint.setWrapStyleWord(true);
    hint.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(hint, "text-primary");
    hint.setBorder(
        Ui.pad(
            StudioTheme.px("space-4"),
            StudioTheme.px("space-8"),
            StudioTheme.px("space-4"),
            StudioTheme.px("space-8")));
    StudioTheme.bg(hint, "surface-header");
    hint.setOpaque(true);
    hint.setVisible(false);
    canvas.add(hint, javax.swing.JLayeredPane.PALETTE_LAYER);
  }

  /// Shows how to orbit and zoom over the 3D view while `wanted` says the builder has not yet done
  /// either, and runs `used` the first time one is done here. The answer is asked again at each
  /// change, so a turn made in another window takes the hint away in this one too.
  public void cameraHint(java.util.function.BooleanSupplier wanted, Runnable used) {
    cameraHintWanted = Objects.requireNonNull(wanted);
    cameraControlsUsed = Objects.requireNonNull(used);
    syncCameraHint();
  }

  /// The hint is for a drawn 3D scene with nothing else asking for the builder's attention. A grip
  /// hint, a drawing prompt and an element pick each say what the pointer does right now.
  private void syncCameraHint() {
    boolean show =
        mode == ViewMode.SCENE
            && comparison == null
            && failure == null
            && !opening.getParent().isVisible()
            && !gripHint.isVisible()
            && (toolPrompt == null || !toolPrompt.isVisible())
            && elementPick == null
            && !hasToolSession()
            && cameraHintWanted.getAsBoolean();
    if (cameraHint.isVisible() == show) return;
    cameraHint.setVisible(show);
    canvas.revalidate();
    canvas.repaint();
  }

  /// The builder turned or zoomed the 3D view, by pointer or by key, so they know how.
  private void cameraControlUsed() {
    if (!cameraHintWanted.getAsBoolean()) return;
    cameraControlsUsed.run();
    syncCameraHint();
  }

  private void mountElementPickBanner() {
    pickPromptText.setName("elementPickPrompt");
    pickPromptText.setFont(StudioTheme.font("ui-caption"));
    pickInstructionText.setName("elementPickInstruction");
    pickTargetText.setName("elementPickTarget");
    pickTargetText.getAccessibleContext().setAccessibleName("Current element");
    pickTargetText.setVisible(false);
    cancelElementPick.getAccessibleContext().setAccessibleName("Cancel picking from view");
    cancelElementPick.addActionListener(event -> {
      var current = elementPick;
      if (current != null) current.cancel();
    });
    pickBannerBody.setOpaque(false);
    pickBannerBody.add(
        Ui.column(StudioTheme.px("space-2"), pickPromptText, pickInstructionText),
        BorderLayout.CENTER);
    pickBannerBody.add(
        Ui.row(StudioTheme.px("space-8"), pickTargetText, cancelElementPick), BorderLayout.EAST);
    pickBanner.setName("elementPickBanner");
    pickBanner.getAccessibleContext().setAccessibleName("Pick from view");
    pickBanner
        .getAccessibleContext()
        .setAccessibleDescription(
            "Point at an element or use arrow keys, then press Enter. Escape cancels.");
    pickBanner.setVisible(false);
    canvas.add(pickBanner, javax.swing.JLayeredPane.PALETTE_LAYER);
  }

  private int pickBannerY(int gap) {
    boolean slice = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    int top =
        slice
            ? SwingUtilities.convertPoint(sliceView(), 0, sliceView().drawingBounds().y, canvas).y
            : editBounds().y - canvas.getY();
    return top + gap;
  }

  public void invalidateExtensionOverlays() {
    extensionOverlays.invalidate();
  }

  public void cellRoleNames(
      java.util.Map<org.assemblyengine.studio.api.Viewport.CellRole, String> names) {
    slices.roleNames(names);
  }

  /// Builds the pane. It does nothing with the GPU until it is first shown.
  ///
  /// @param source what to draw
  /// @param status shows a line in the window's status bar
  public View3dPane(SceneSource source, Consumer<String> status) {
    this(source, status, Camera.initial());
    cameraFramed = false;
    homeFramed = false;
  }

  /// Builds the pane looking from `home`, which the view returns to when its camera is reset.
  ///
  /// @param source what to draw
  /// @param status shows a line in the window's status bar
  /// @param home where the view starts, such as a camera framed on the site's design
  public View3dPane(SceneSource source, Consumer<String> status, Camera home) {
    super(new BorderLayout());
    this.source = source;
    this.status = status;
    this.home = home;
    this.camera = home;
    this.cameraFramed = true;
    this.homeFramed = true;
    setFocusable(true);
    // A card layout asks for the largest size of its cards, and the mode bar and the controls above
    // Top and Side add to it. The dock sizes the editor's tab row from the tabs' preferred
    // heights, so a pane that asks for more than the editor shrinks the findings. The pane takes
    // whatever room its tab gives it, as the 3D view always did.
    setMinimumSize(new java.awt.Dimension(0, 0));
    setPreferredSize(new java.awt.Dimension(0, 0));
    StudioTheme.bg(this, "surface-canvas");

    emptyAction.setVisible(false);
    emptyAction.addActionListener(event -> emptyCallback.run());
    // The empty state sits on a card of its own: a card layout shows and hides its cards, and the
    // empty state's visibility belongs to the scene.
    var sceneCard =
        new StudioPanel(new BorderLayout()) {
          {
            enableEvents(
                java.awt.AWTEvent.MOUSE_EVENT_MASK
                    | java.awt.AWTEvent.MOUSE_MOTION_EVENT_MASK
                    | java.awt.AWTEvent.MOUSE_WHEEL_EVENT_MASK);
          }

          private void forward(MouseEvent event) {
            var converted = SwingUtilities.convertMouseEvent(this, event, View3dPane.this);
            View3dPane.this.dispatchEvent(converted);
            if (converted.isConsumed()) event.consume();
          }

          @Override
          protected void processMouseEvent(MouseEvent event) {
            forward(event);
          }

          @Override
          protected void processMouseMotionEvent(MouseEvent event) {
            forward(event);
          }

          @Override
          protected void processMouseWheelEvent(java.awt.event.MouseWheelEvent event) {
            forward(event);
          }
        };
    sceneCard.setOpaque(false);
    checkedBar.setName("previewOlderBar");
    checkedBar.setOpaque(true);
    StudioTheme.bg(checkedBar, "warning-bg");
    checkedBar.setBorder(
        Ui.pad(
            StudioTheme.px("space-4"),
            PaneContent.inset(),
            StudioTheme.px("space-4"),
            PaneContent.inset()));
    StudioTheme.fg(checkedCaption, "warning-text");
    checkedCaption.setIcon(Icons.get("warning"));
    checkedCaption.setIconTextGap(StudioTheme.px("space-6"));
    checkedBar.add(checkedCaption, BorderLayout.CENTER);
    checkedSource.setName("previewOlderSource");
    checkedSource.addActionListener(e -> {
      if (blockingFindingUnavailable() == null) openBlockingFinding();
      else if (actions != null) MenuBars.dispatch(actions, "view.findings");
    });
    checkedBar.add(checkedSource, BorderLayout.EAST);
    checkedBar.setVisible(false);
    StudioTheme.bg(sceneTools, "surface-header");
    sceneTools.add(PaneContent.bar(sceneControls()), BorderLayout.EAST);
    var sceneHeader = new StudioPanel(new BorderLayout());
    sceneHeader.setOpaque(false);
    sceneHeader.add(sceneTools, BorderLayout.NORTH);
    sceneHeader.add(checkedBar, BorderLayout.SOUTH);
    sceneCard.add(sceneHeader, BorderLayout.NORTH);
    var sceneStates = new StudioPanel(new CardLayout());
    sceneStates.setOpaque(false);
    sceneStates.add(PaneContent.fill(emptyState), "empty");
    sceneStates.add(PaneContent.fill(slowEngineLink(this::openEngineDetails)), "slow-engine");
    sceneStates.add(opening, "opening");
    sceneStates.add(PaneContent.fill(offSiteState), "off-site");
    sceneCard.add(sceneStates, BorderLayout.CENTER);
    slices =
        new SlicePane(
            text -> {
              sliceNote = text;
              showReadout();
            },
            this::sliceModeChanged);
    slices.outlines(outlines, this::toggleOutlines);
    slices.overlays(extensionOverlays);
    terrain = new WorldSlices(source, this::worldSlicePainted, this::worldSliceFailed);
    center.setOpaque(false);
    center.add(sceneCard, SCENE_CARD);
    var sliceCard = new StudioPanel(new BorderLayout());
    sliceCard.setOpaque(false);
    sourceRow.setOpaque(false);
    planState.setName("previewSourceState");
    planState.putClientProperty("html.disable", true);
    sourceAction.setFocusable(true);
    sourceAction.addActionListener(event -> {
      if (sliceNotice == SliceNotice.PLAN_AGAIN && actions != null)
        MenuBars.dispatch(actions, "plan.again");
      else
        Messages.inform(
            this, "Preview details", planState.getAccessibleContext().getAccessibleDescription());
    });
    sourceRow.add(planState, BorderLayout.CENTER);
    cellDetails.setVisible(false);
    cellDetails.putClientProperty("studio.actionId", "scene.plan-cell-details");
    cellDetails.addActionListener(event -> {
      if (actions == null) showPlanCellDetails();
      else MenuBars.dispatch(actions, "scene.plan-cell-details");
    });
    sourceRow.add(Ui.row(StudioTheme.px("space-4"), sourceAction, cellDetails), BorderLayout.EAST);
    planStateBar.setVisible(false);
    sliceCard.add(planStateBar, BorderLayout.NORTH);
    sliceCard.add(slices, BorderLayout.CENTER);
    center.add(sliceCard, SLICES_CARD);
    center.add(profile, PROFILE_CARD);
    center.add(renders, RENDER_CARD);
    canvas.add(center, javax.swing.JLayeredPane.DEFAULT_LAYER);
    mountGripHint();
    legendTooltip.setVisible(false);
    canvas.add(legendTooltip, javax.swing.JLayeredPane.PALETTE_LAYER);
    mountElementPickBanner();
    add(canvas, BorderLayout.CENTER);
    header = modeBar();
    add(header, BorderLayout.NORTH);
    // The slice reads again only when the design's cells are showing, and says so then. A selected
    // plan's cells are not read, so the readout follows the layer and section on its own.
    slices
        .view()
        .onViewChange(() -> {
          refreshOutOfView();
          showReadout();
          syncTerrain();
        });
    slices.onElementPick(name -> {
      var current = elementPick;
      if (current != null) {
        if (name != null && current.accepts.test(name)) current.choose(name);
        else slices.select(selectedElementName);
        return;
      }
      pickNote(name == null ? null : "Selected " + name + ".");
      for (var listener : elementPickListeners) listener.accept(name);
    });
    slices.onPlanCell(cell -> {
      pickNote(cell == null ? null : SchematicView.planCellDescription(cell));
      cellDetails.setVisible(cell != null);
      refreshPlanStateBar();
    });
    pointerRest.setRepeats(false);
    slices.onPointer((text, cell) -> {
      hoverNote = text;
      if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) point(cell);
      else showReadout();
    });

    slices.onElementHover(name -> {
      var current = elementPick;
      if (current != null) current.hover(name, null);
    });

    StudioTheme.bg(footer, "surface-header");
    coordinates.setOpaque(false);
    coordinates.setName("previewPointerCoordinates");
    yValue.setName("previewPointerY");
    coordinates.add(coordinateMode, BorderLayout.WEST);
    coordinates.add(
        Ui.row(
            StudioTheme.px("space-4"),
            axis("X", "cad-axis-x", xValue),
            axis("Y", "cad-axis-y", yValue),
            axis("Z", "cad-axis-z", zValue)),
        BorderLayout.CENTER);
    sceneNumbers.setOpaque(false);
    readout.putClientProperty("html.disable", true);
    sceneNumbers.add(coordinates, BorderLayout.WEST);
    gripReadout.setName("previewGripStatus");
    gripReadout.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(gripReadout, "text-secondary");
    gripReadout.setOpaque(false);
    gripReadout.setBorder(null);
    gripReadout.setLineWrap(true);
    gripReadout.setWrapStyleWord(true);
    gripReadout.setFocusable(false);
    gripReadout.setEditable(false);
    readoutCard.setOpaque(false);
    readoutCard.add(readout, "regular");
    readoutCard.add(gripReadout, "grip");
    sceneNumbers.add(readoutCard, BorderLayout.CENTER);
    sceneNumbers.add(distance, BorderLayout.EAST);
    statusRow.setOpaque(false);
    updateBadge.setName("previewUpdating");
    updateBadge.setIcon(Icons.get("reload", StudioTheme.px("icon-sm"), "accent-text"));
    updateBadge.setBorder(Ui.pad(0, StudioTheme.px("space-4"), 0, StudioTheme.px("space-4")));
    StudioTheme.bg(updateBadge, "info-bg");
    updateBadge.setOpaque(true);
    updateBadge.setVisible(false);
    updateBadge.setToolTipText("The engine is checking the design.");
    statusRow.add(updateBadge, BorderLayout.WEST);
    statusRow.add(sceneNumbers, BorderLayout.CENTER);
    overlayShelf.setOpaque(false);
    overlayShelf.setName("previewLegendShelf");
    overlayShelf.setVisible(false);
    statusRow.add(overlayShelf, BorderLayout.EAST);
    var footerReadout = PaneContent.bar(statusRow);
    footerReadout.setBorder(
        Ui.pad(
            StudioTheme.px("space-4"),
            PaneContent.inset(),
            StudioTheme.px("space-4"),
            PaneContent.inset()));
    footer.add(footerReadout, BorderLayout.NORTH);
    editSaveText.setName("previewSavingEdit");
    editSaveText.setFocusable(false);
    editSaveRetry.setName("previewRetryEdit");
    editSaveRetry.setActionCommand("scene.retry-edit");
    editSaveRetry.putClientProperty("studio.actionId", "scene.retry-edit");
    editSaveRetry.setVisible(false);
    editSaveRetry.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, "scene.retry-edit");
      else retryEdit();
    });
    editSaveCancel.setName("previewCancelSave");
    editSaveCancel.setActionCommand("design.cancel-save");
    editSaveCancel.putClientProperty("studio.actionId", "design.cancel-save");
    editSaveCancel.setVisible(false);
    editSaveCancel.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, "design.cancel-save");
    });
    noticeBanner.setOpaque(false);
    noticeText.putClientProperty("html.disable", true);
    noticeAction.setVisible(false);
    noticeAction.addActionListener(event -> noticeCallback.run());
    dismissAssetHint.setToolTipText("Dismiss this hint for this site");
    dismissAssetHint.setFocusable(true);
    dismissAssetHint.addActionListener(event -> dismissNotice.run());
    noticeDetails.setVisible(false);
    noticeBanner.add(noticeText, BorderLayout.CENTER);
    noticeBanner.add(
        Ui.row(StudioTheme.px("space-6"), noticeAction, noticeDetails, dismissAssetHint),
        BorderLayout.LINE_END);
    addressMessage.setOpaque(false);
    outOfViewRow.setOpaque(false);
    outOfViewText.putClientProperty("html.disable", true);
    outOfViewText.setName("previewOutOfView");
    outOfViewAction.setName("previewShowSelection");
    outOfViewAction.putClientProperty("studio.actionId", "view.show-selection");
    outOfViewAction.addActionListener(event -> {
      String id = outOfViewActionId;
      if (actions != null) MenuBars.dispatch(actions, id);
      else if (id.equals("view.zoom-reset")) zoomFit();
      else showSelectionInView();
    });
    offSiteState.setName("previewSiteOutOfView");
    offSiteAction.setName("previewFitToSite");
    offSiteAction.putClientProperty("studio.actionId", "view.zoom-reset");
    offSiteAction.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, "view.zoom-reset");
      else zoomFit();
    });
    outOfViewRow.add(outOfViewText, BorderLayout.CENTER);
    outOfViewRow.add(outOfViewAction, BorderLayout.LINE_END);
    mountNewElementsNotice();
    solveOwnerText.setName("previewSolvingElements");
    solveOwnerAction.setName("previewGoToSolvingElement");
    solveOwnerAction.putClientProperty("studio.actionId", "scene.go-to-solving-element");
    solveOwnerAction.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, "scene.go-to-solving-element");
    });
    noticeSlot.setOpaque(false);
    noticeSlot.setVisible(false);
    FocusReturn.install(noticeSlot);
    footer.add(noticeSlot, BorderLayout.CENTER);
    bindLoadingButton(cancelLoading, "scene.cancel-loading");
    bindLoadingButton(retryLoading, "scene.retry-loading");
    bindLoadingButton(loadingDetails, "scene.loading-details");
    bindLoadingButton(noticeDetails, "scene.loading-details");
    add(footer, BorderLayout.SOUTH);
    // The footer's rows come and go as the design's state changes. The drawing's frame includes the
    // footer's height, so a row appearing over the bottom of Top or Side never shifts the grid.
    sliceView().overlaidBottom(footer::getHeight);
    sliceView().drawingInsetBottom(this::drawingPromptInset);
    sliceView().onPan(this::refreshOutOfView);
    showEmpty(
        "No scene yet",
        "Switch to Top to inspect the design without 3D graphics.",
        "Show Top",
        "scene.mode-plan",
        () -> setMode(ViewMode.PLAN));
    showReadout();

    var mouse = new CameraMouse(this);
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addMouseWheelListener(mouse);
    MacGestures.onMagnify(this, magnification -> zoom(1 + magnification));
    addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent e) {
            refreshOutOfView();
            push();
            pictureChangedUnderPointer();
          }
        });
    // A display of another scale draws the same camera's picture with other tiles.
    addPropertyChangeListener("graphicsConfiguration", event -> pictureChangedUnderPointer());
    addHierarchyListener(e -> {
      if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) start();
    });
    unsubscribeTheme =
        StudioTheme.onSwitch(() -> {
          push();
          syncTerrain();
          showReadout();
          repaint();
        });
    getAccessibleContext().setAccessibleName("3D view");
    source.onChange(() -> {
      var pair = comparison;
      if (pair != null) pair.worldChanged();
      if (captionQueued.compareAndSet(false, true))
        SwingUtilities.invokeLater(() -> {
          captionQueued.set(false);
          if (!closed) refreshSceneCaption();
        });
    });
  }

  // ---- lifecycle ----
  public void compareReview(
      org.assemblyengine.studio.proposal.Review review,
      List<ReviewLayer.Box> boxes,
      ReviewMarks marks,
      org.assemblyengine.studio.shapes.AddressChanges.Change selected,
      boolean cellsPending) {
    if (review == null) {
      if (comparison != null) {
        var old = comparison;
        comparison = null;
        remove(old);
        old.close();
        add(canvas, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH);
        add(footer, BorderLayout.SOUTH);
        revalidate();
        repaint();
        // The review hid the notice and kept it from naming anything. Journey 10: after Keep
        // nothing read it again, and the agent's new elements went unnamed until the selection
        // changed.
        refreshOutOfView();
      }
      return;
    }
    if (comparison == null) {
      comparison = new ReviewComparison(source, camera);
      comparison.onRetry(() -> {
        if (actions != null) MenuBars.dispatch(actions, "proposal.refresh");
      });
      remove(header);
      remove(footer);
      remove(canvas);
      add(comparison, BorderLayout.CENTER);
      revalidate();
    }
    comparison.showReview(review, boxes, marks, selected, cellsPending);
  }

  /// Frames the cells from `low` to `high` inclusive in the review's two views, which share one
  /// camera, or in the 3D view when no comparison is showing.
  public void frameReview(double[] low, double[] high) {
    var pair = comparison;
    if (pair != null) pair.frame(low, high);
    else moveTo(Camera.framing(low, high, camera.yaw(), camera.pitch()));
  }

  public boolean comparisonDrawn() {
    return comparison != null && comparison.drawn();
  }

  /// Whether the review's two views are showing in place of the scene.
  public boolean comparisonShowing() {
    return comparison != null;
  }

  /// The boxes outlined on the view of where the shapes were, or of where they are, for tests.
  public List<Span> reviewMarksForTest(boolean was) {
    var pair = comparison;
    return pair == null ? List.of() : was ? pair.beforeMarks() : pair.afterMarks();
  }

  /// What the view of where the cells were, or of where they are, says under its title, for tests.
  public String reviewSaysForTest(boolean was) {
    var pair = comparison;
    return pair == null ? "" : was ? pair.beforeSays() : pair.afterSays();
  }

  /// The camera the review's two views share, or null when no comparison shows, for tests.
  public Camera reviewCameraForTest() {
    var pair = comparison;
    return pair == null ? null : pair.camera();
  }

  /// The exact answer under Details on the view of before, or of after, for tests.
  public String reviewDetailsForTest(boolean was) {
    var pair = comparison;
    return pair == null ? "" : was ? pair.beforeDetails() : pair.afterDetails();
  }

  /// How many runs of design cells the view of before, or of after, draws, for tests.
  public int reviewCellsForTest(boolean was) {
    var pair = comparison;
    return pair == null ? 0 : (was ? pair.beforeCells() : pair.afterCells()).size();
  }

  private void start() {
    if (closed || thread != null || failure != null) return;
    thread = new RenderThread(source, params(), new FrameSink());
    // The listener is registered once and outlives the pane in the source, so it checks the pane.
    source.onChange(() -> {
      var running = thread;
      if (!closed && running != null) running.sceneChanged();
    });
  }

  /// Ends the render thread and its context, and waits for them to go. Safe to call twice.
  ///
  /// The workspace calls this when it closes, so no thread or context outlives its window.
  public void close() {
    if (closed) return;
    closed = true;
    sightRecheck.stop();
    heldFrameDeadline.stop();
    pointerRest.stop();
    cancelPointerPick();
    pointerPickWorker.shutdown();
    announceLater.stop();
    leadingNoticeTimer.stop();
    if (elementPick != null) elementPick.cancel();
    disconnectShapes.run();
    disconnectAvailability.run();
    compareReview(null, List.of(), ReviewMarks.NONE, null, false);
    extensionOverlays.close();
    if (declaredGeometry != null) declaredGeometry.close();
    if (demoProfile != null) demoProfile.close();
    for (var feed : List.copyOf(extensionProfiles.values())) feed.close();
    profile.setSeries(List.of());
    if (handles != null) handles.close();
    unsubscribeTheme.run();
    terrain.close();
    slices.close();
    renders.close();
    var running = thread;
    thread = null;
    if (running != null) running.close();
    var pending = latest.getAndSet(null);
    if (pending != null && running != null) running.release(pending);
    shown = null;
  }

  /// Whether the render thread is running, for tests.
  boolean isRendering() {
    var running = thread;
    return running != null && running.isAlive();
  }

  /// How many frames the render thread has delivered, or zero before it starts, for tests.
  long framesDrawn() {
    var running = thread;
    return running == null ? 0 : running.frames();
  }

  /// How many times the render thread has drawn, or zero before it starts, for tests.
  long renderTurns() {
    var running = thread;
    return running == null ? 0 : running.turns();
  }

  /// Waits until the render thread has nothing left to draw or deliver, for tests. False when it
  /// did not get there within `millis` or there is no thread.
  boolean awaitRest(long millis) throws InterruptedException {
    var running = thread;
    return running != null && running.awaitRest(millis);
  }

  /// Whether a frame has arrived, for tests.
  boolean hasFrame() {
    return latest.get() != null || shown != null;
  }

  /// Whether the opening shows in place of the scene, for tests.
  boolean isOpeningShown() {
    return openingRequested;
  }

  /// Whether the empty state is showing in place of a frame, for tests.
  boolean showsEmptyState() {
    return emptyState.isVisible();
  }

  /// The failure that stopped the render thread from starting, or null, for tests.
  String failure() {
    return failure;
  }

  /// Starts the render thread as showing the pane would, for tests with no window.
  void startForTest() {
    start();
  }

  // ---- camera, as the actions use it ----

  /// The camera now.
  public Camera camera() {
    return camera;
  }

  /// The highest block level drawn, or null when nothing is cut.
  public Integer cutLevel() {
    return cutLevel == RenderThread.NO_CUT ? null : cutLevel;
  }

  /// Whether the user has moved the camera since the pane was made. Framing the scene with
  /// [#frameCamera] does not count.
  public boolean cameraMoved() {
    return cameraMoved;
  }

  /// Whether the camera has taken a site frame, rather than the unframed starting pose.
  public boolean cameraFramed() {
    return cameraFramed;
  }

  /// An automatic candidate made while looking at a slice is not a 3D view the builder has seen.
  public boolean rememberCamera() {
    return cameraMoved
        || cameraFramed && (sceneArrived || seenCameraFrame || mode == ViewMode.SCENE);
  }

  /// Calls `listener`, on the event thread, with each camera the pane takes, from the user or from
  /// [#frameCamera].
  public void onCameraChange(Consumer<Camera> listener) {
    cameraListeners.add(listener);
  }

  /// Records the site's Reset pose, preserving any camera the user restored or moved.
  public boolean frameCamera(Camera framing) {
    return frame(framing, !sceneArrived);
  }

  /// Includes the loaded ground in the first design frame without taking a moved camera.
  ///
  /// @param outlinesComing whether the design has elements whose outlines are on their way, so the
  ///   first frame waits for them
  public void frameCamera(Camera framing, double groundHeight, boolean outlinesComing) {
    frameCamera(framing, groundHeight, outlinesComing, null);
  }

  /// As [#frameCamera(Camera, double, boolean)], and with no design to frame, the first view fits
  /// `ground` in the part of the pane that shows the scene.
  ///
  /// @param ground the site's area at its ground, or null when there is none to fit
  public void frameCamera(
      Camera framing, double groundHeight, boolean outlinesComing, SliceSource.Extent ground) {
    sceneGround = groundHeight;
    if (frameFromOutlines()) {
      releaseHeldFrame(false);
      return;
    }
    // Journey 9 review: the world of a small snapshot could load before the design's outlines, and
    // the first view was framed without them and then jumped when they came. The first frame
    // waits for them, with the opening still showing, for a few seconds at most.
    if (outlinesComing && !cameraMoved && !cameraFramed) {
      home = framing;
      homeFramed = true;
      heldFrame = framing;
      heldFrameDeadline.restart();
      return;
    }
    if (ground == null || outlinesComing) {
      frameCamera(framing);
      return;
    }
    groundBox = ground;
    frameGround(framing);
  }

  /// The first frame of a design whose outlines have not arrived yet, or null.
  private Camera heldFrame;

  // Whether the opening ended while the first frame was held, so it ends when the frame is placed.
  private boolean openingEndedWhileHeld;
  private final Timer heldFrameDeadline = heldFrameDeadline();

  private Timer heldFrameDeadline() {
    // Long enough for a check on a busy machine; only a check that never comes waits it out.
    var timer = new Timer(10_000, event -> releaseHeldFrame(true));
    timer.setRepeats(false);
    return timer;
  }

  /// How long the first frame waits for the design's outlines, for tests.
  void heldFrameDeadline(int millis) {
    heldFrameDeadline.setInitialDelay(millis);
  }

  /// Stops holding the first frame, and places it when `place` and nothing has framed or moved the
  /// camera since.
  private void releaseHeldFrame(boolean place) {
    if (heldFrame == null) return;
    var framing = heldFrame;
    heldFrame = null;
    heldFrameDeadline.stop();
    if (place && !cameraMoved && !cameraFramed && !frameFromOutlines()) frameCamera(framing);
    if (openingEndedWhileHeld) {
      openingEndedWhileHeld = false;
      siteOpening(null, false, 0, 0);
    }
  }

  /// Frames the design from its outlines, if there are any and the builder has not placed the
  /// camera. Journey 10 under load: a frame of the world alone was placed after the outlines had
  /// come, because the design's own frame could not be worked out yet, and the view jumped.
  private boolean frameFromOutlines() {
    var extent = outlines.framingExtent();
    if (cameraMoved || extent == null) return false;
    sceneArrived = false;
    frameFirstScene();
    frameDesignUnfitted(extent);
    return true;
  }

  /// Places a first frame of the design from its extent alone, where the pane has no fit of its
  /// own. Journey 11: the outlines came before the window was first laid out, and this rough frame
  /// was placed in 3D, cutting off the top of the work, until the layout fitted the design a moment
  /// later. In 3D the pane's first layout fits the design, so nothing is placed before it; a frame
  /// already placed is never replaced by this rougher one.
  private void frameDesignUnfitted(SliceSource.Extent extent) {
    if (sceneArrived || cameraFramed || cameraMoved || mode == ViewMode.SCENE) return;
    frameCamera(framing(extent));
  }

  /// Keeps a Reset pending if terrain is still being checked for the new home pose.
  public void awaitingCameraHome() {
    homeFramed = false;
  }

  /// Records a provisional Reset pose while automatic placement waits for fresh design elements. An
  /// explicit Reset need not wait for that compile to finish.
  public void frameCameraHome(Camera framing) {
    frameCameraHome(framing, null);
  }

  /// As [#frameCameraHome(Camera)], fitted as the first frame is: to `ground` for a site with no
  /// design, or else to the design and its ground, in the part of the pane that shows the scene.
  /// Review of journey 13: a later frame of the site set the pose Fit to site returns to from the
  /// span alone, and Fit to site cut off the sides of the region again.
  ///
  /// @param ground the site's area at its ground, or null when the site has a design
  public void frameCameraHome(Camera framing, SliceSource.Extent ground) {
    // The first frame's refit keeps the ground it fitted; only a new one replaces it.
    if (ground != null) groundBox = ground;
    var box = ground != null ? ground : firstSceneBox();
    var fitted = box == null || mode != ViewMode.SCENE ? null : fitInView(framing, box);
    frame(fitted == null ? framing : fitted, false);
  }

  private boolean frame(Camera framing, boolean placeAutomatically) {
    home = framing;
    homeFramed = true;
    if (cameraMoved || (!placeAutomatically && !resetPending)) return false;
    resetPending = false;
    cameraFramed = true;
    place(framing);
    return true;
  }

  /// Moves the camera to `next` as a move by the user, as Go to coordinates does.
  public void moveTo(Camera next) {
    setCamera(next);
  }

  private void setCamera(Camera next) {
    cameraMoved = true;
    place(next);
  }

  private void place(Camera next) {
    camera = next;
    // The view moved under a pointer that did not, so what it is over is read again once it rests.
    if (mode == ViewMode.SCENE && (pointed != null || pointerPickCancelled != null)) {
      pointed = null;
      cancelPointerPick();
      if (scenePointer != null) pointerRest.restart();
    }
    refreshOutOfView();
    extensionOverlays.invalidate();
    showReadout();
    push();
    for (var listener : cameraListeners) listener.accept(next);
  }

  /// Says in the empty state why there is nothing to draw and what to do about it. A graphics
  /// failure keeps its own text.
  public void showEmpty(String title, String reason) {
    if (failure != null) return;
    emptyTitle.setText(title);
    showEmptyReason(reason);
    emptyState.setIcon("axes", "text-secondary");
    openingRequested = false;
    if (opening.isVisible())
      ((CardLayout) opening.getParent().getLayout()).show(opening.getParent(), "empty");
    refreshEmptyState();
    emptyAction.setVisible(false);
    emptyAction.putClientProperty("studio.actionId", null);
  }

  /// Shows the command that supplies the missing scene input.
  public void showEmpty(String title, String reason, String action, Runnable callback) {
    showEmpty(title, reason, action, null, callback);
  }

  public void showEmpty(
      String title, String reason, String action, String actionId, Runnable callback) {
    if (failure != null) return;
    showEmpty(title, reason);
    emptyCallback = callback;
    emptyAction.setText(action);
    emptyAction.getAccessibleContext().setAccessibleName(action);
    emptyAction.putClientProperty("studio.actionId", actionId);
    emptyAction.setVisible(true);
  }

  public void noWorldSnapshot(String reason, Runnable fetch) {
    showEmpty("No world snapshot yet", reason, "Fetch world…", "server.fetch-world", fetch);
    if (failure == null) emptyState.setIcon("snapshot", "text-secondary");
  }

  /// Keeps the loading state over early frames until the scene supplies its first world tiles.
  public void waitingForScene(boolean waiting) {
    waitingForScene = waiting;
    refreshEmptyState();
  }

  /// The opening surface is replaced by the first drawable frame, not by a timer.
  public void siteOpening(String site, boolean drawing, int completed, int total) {
    // Nothing is drawn before the first frame of the design is placed.
    if (site == null && heldFrame != null && openingRequested) {
      openingEndedWhileHeld = true;
      return;
    }
    openingEndedWhileHeld = false;
    openingRequested = failure == null && site != null;
    if (openingRequested) opening.setStage(site, drawing, completed, total);
    refreshEmptyState();
  }

  /// Optional, per-site setup. The Show menu and command palette keep the archive chooser.
  public void assetHint(boolean visible, Runnable choose, Runnable dismiss) {
    dismissNotice = dismiss;
    noticeAction(
        visible ? "Untextured preview" : null,
        visible ? "Choose asset archive…" : null,
        visible ? "scene.choose-assets" : null,
        choose);
    dismissAssetHint.setVisible(visible);
    assetNotice = visible;
    syncReadoutVisibility();
  }

  public void editSaveProgress(EditSaveProgress progress) {
    editSaveNotice(progress.message(), null, null);
    editSaveCancel.setVisible(progress.showCancel());
    editSaveBar.revalidate();
  }

  public void editSaveNotice(
      String message, java.util.function.BooleanSupplier stillCurrent, Runnable retry) {
    editRetry = retry;
    canRetryEdit = stillCurrent;
    editSaveCancel.setVisible(false);
    editSaveText.setText(message == null ? "" : message);
    editSaveText.getAccessibleContext().setAccessibleName(message);
    editSaveRetry.setVisible(retry != null);
    refreshNoticeSlot();
  }

  public void clearObsoleteEditRetry() {
    if (canRetryEdit != null && !canRetryEdit.getAsBoolean())
      editSaveProgress(EditSaveProgress.DONE);
  }

  public String editRetryUnavailable() {
    return editRetry != null && canRetryEdit.getAsBoolean() && editSaveBar.getParent() == noticeSlot
        ? null
        : "There’s no preview edit to retry.";
  }

  public void retryEdit() {
    if (editRetryUnavailable() != null) return;
    var retry = editRetry;
    editSaveProgress(EditSaveProgress.DONE);
    retry.run();
  }

  /// A retry is not onboarding: keep the recovery command visible until the notice clears.
  public void noticeAction(String text, String label, Runnable callback) {
    noticeAction(text, label, null, callback);
  }

  public void noticeAction(String text, String label, String actionId, Runnable callback) {
    noticeAction(text, label, actionId, callback, null);
  }

  public void noticeAction(
      String text, String label, String actionId, Runnable callback, String details) {
    assetNotice = false;
    noticeCallback = callback;
    dismissAssetHint.setVisible(false);
    noticeText.setText(text);
    noticeText.setToolTipText(text);
    noticeAction.setText(label);
    noticeAction.putClientProperty("studio.actionId", actionId);
    noticeDiagnostic =
        details == null ? null : new TileStreamer.PreviewProgress(text, 0, 0, details, null, null);
    noticeAction.setVisible(label != null);
    noticeDetails.setVisible(details != null);
    noticeBanner.setVisible(label != null || details != null);
    syncReadoutVisibility();
    revalidate();
    repaint();
  }

  public void clearNoticeAction(String actionId) {
    if (actionId.equals(noticeAction.getClientProperty("studio.actionId")))
      noticeAction(null, null, null, () -> {});
  }

  public String overlayRetryUnavailable() {
    return showNoticeBar()
            && "scene.retry-overlay".equals(noticeAction.getClientProperty("studio.actionId"))
        ? null
        : "No extension overlay needs to be retried.";
  }

  public void retryOverlay() {
    if (overlayRetryUnavailable() == null) noticeCallback.run();
  }

  /// Shows a short line after the camera's numbers, such as a failed request, or clears it for an
  /// empty text.
  public void notice(String text) {
    boolean led = noticeLeads();
    notice = text == null ? "" : text;
    if (led && !noticeLeads()) refreshNoticeSlot();
    showReadout();
  }

  /// Shows news about a gesture that just ended, such as a drag the file's change cancelled, in the
  /// readout row ahead of the grip's line and of quieter notices, for as long as a finished event
  /// stays in the status bar, then clears it. Otherwise the grip's line covers it while the grip
  /// keeps focus.
  public void leadingNotice(String text) {
    leadingNotice = text;
    leadingNoticeTimer.restart();
    notice(text);
    refreshNoticeSlot();
  }

  private boolean noticeLeads() {
    return leadingNotice != null && leadingNotice.equals(notice) && leadingNoticeTimer.isRunning();
  }

  private void leadingNoticeEnded() {
    if (leadingNotice != null && leadingNotice.equals(notice)) notice = "";
    leadingNotice = null;
    refreshNoticeSlot();
    showReadout();
  }

  private Timer leadingNoticeTimer() {
    var timer =
        new Timer(
            org.assemblyengine.studio.theme.Tokens.get().millis("status-message-duration"),
            event -> leadingNoticeEnded());
    timer.setRepeats(false);
    return timer;
  }

  void handleReadoutChanged() {
    showReadout();
    if (accessibleContext instanceof AccessibleView3dPane accessible) accessible.gripsChanged();
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new AccessibleView3dPane();
    return accessibleContext;
  }

  /// What the readout row shows now, the grip's line or the notes, for tests.
  public String shownReadoutForTest() {
    return gripReadout.isVisible() ? gripReadout.getText() : readout.getText();
  }

  /// Says on the readout what is true of the design layer, or clears it for null.
  public void designNote(String text) {
    designNote = text == null ? "" : text;
    showReadout();
  }

  /// Says on the readout what the last pick found, or clears it for null.
  public void pickNote(String text) {
    pickNote = text == null ? "" : text;
    showReadout();
  }

  /// Says on the readout what the plan and finding layers show, or clears it for null.
  public void layerNote(String text) {
    layerNote = text == null ? "" : text;
    showReadout();
  }

  /// Offers each click's ray to `claim` before the pick listeners see it. A claim that returns true
  /// has taken the click and the listeners are not called, so a marker on top of a design cell wins
  /// the click.
  public void onPickClaim(Predicate<Ray> claim) {
    pickClaims.add(claim);
  }

  /// Offers the clicked ray to the live design, after marker claims. A near miss can retain the
  /// selected element without preventing a real cell of another element from being picked.
  public void onScenePick(java.util.function.BiConsumer<Ray, Boolean> pick) {
    scenePick = pick;
  }

  /// Turns around the target by steps of ten degrees. Positive yaw swings the camera toward
  /// positive x, and positive pitch raises it.
  public void orbitSteps(double yaw, double pitch) {
    setCamera(camera.orbit(yaw * ORBIT_STEP, pitch * ORBIT_STEP));
    cameraControlUsed();
  }

  /// Slides the view by steps of a tenth of its height, right and up.
  public void panSteps(double right, double up) {
    setCamera(camera.pan(right * PAN_STEP, up * PAN_STEP));
  }

  /// Moves toward the target for a factor above 1 and away for one below.
  @Override
  public void zoom(double factor) {
    setCamera(camera.zoom(factor));
    cameraControlUsed();
  }

  /// Zooms toward what is under a spot of the view, which stays under it. Toward a cell found under
  /// the resting pointer the camera stops short of its face, so it never goes into the ground; with
  /// none it zooms toward the spot at the target's depth.
  @Override
  public void zoomAt(double factor, int x, int y) {
    if (getWidth() <= 0 || getHeight() <= 0) {
      zoom(factor);
      return;
    }
    double depth = Double.NaN;
    boolean anchored =
        zoomAnchor != null
            && camera.equals(zoomAnchorCamera)
            && Math.abs(x - zoomAnchorPointer.x) <= POINTER_TRAVEL_PIXELS
            && Math.abs(y - zoomAnchorPointer.y) <= POINTER_TRAVEL_PIXELS;
    if (anchored) {
      double[] eye = camera.eye();
      double[] forward = camera.forwardVector();
      depth = 0;
      for (int i = 0; i < 3; i++) depth += (zoomAnchor[i] - eye[i]) * forward[i];
    }
    double ndcX = 2 * (x + 0.5) / getWidth() - 1;
    double ndcY = 1 - 2 * (y + 0.5) / getHeight();
    setCamera(camera.zoomToward(factor, ndcX, ndcY, (double) getWidth() / getHeight(), depth));
    if (anchored) zoomAnchorCamera = camera;
    else zoomAnchor = null;
    cameraControlUsed();
  }

  /// One step closer.
  public void zoomIn() {
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) slices.view().zoomIn();
    else zoom(ZOOM_STEP);
  }

  /// One step farther.
  public void zoomOut() {
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) slices.view().zoomOut();
    else zoom(1 / ZOOM_STEP);
  }

  /// Fits the current CPU slice, or returns the 3D camera to the site's framed pose.
  public void zoomFit() {
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) slices.fit();
    else resetCamera();
  }

  public boolean hasNearestDesignLayer() {
    return (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) && slices.hasNearestLayer();
  }

  public void showNearestDesignLayer() {
    if (hasNearestDesignLayer()) slices.showNearestLayer();
  }

  public boolean hasNearestChangedLayer() {
    return (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) && slices.hasNearestChangedLayer();
  }

  public void showNearestChangedLayer() {
    if (hasNearestChangedLayer()) slices.showNearestChangedLayer();
  }

  /// Flies by steps: along the view, across it and up the world's vertical axis.
  public void flySteps(double forward, double right, double up) {
    double step = camera.flyStep();
    setCamera(camera.fly(forward * step, right * step, up * step));
  }

  /// Looks at a place, keeping the height for two numbers. Navigation backs out of a cell-scale
  /// view and looks down at the destination so the camera does not land inside its terrain.
  public void goTo(Coordinates place) {
    setCamera(
        new Camera(
            place.x(),
            place.y() == null ? camera.y() : place.y(),
            place.z(),
            camera.yaw(),
            Math.max(GO_TO_MIN_PITCH, camera.pitch()),
            Math.max(GO_TO_MIN_DISTANCE, camera.distance())));
    status.accept(
        String.format(
            Locale.ROOT, "Looking at X %.1f, Y %.1f, Z %.1f.", camera.x(), camera.y(), camera.z()));
  }

  /// Returns to the site's framed pose, including a frame that is still loading.
  public void resetCamera() {
    cameraMoved = false;
    resetPending = !homeFramed;
    cameraFramed = homeFramed;
    place(home);
  }

  /// Hides everything above a block level, or shows everything again for null.
  public void cutAbove(Integer level) {
    cutLevel = level == null ? RenderThread.NO_CUT : level;
    if (level != null && level != RenderThread.NO_CUT) lastCutHeight = level.toString();
    refreshOutOfView();
    showReadout();
    push();
    for (var listener : optionListeners) listener.run();
  }

  /// Calls `listener`, on the event thread, after see-through or the cut changes.
  public void onOptionChange(Runnable listener) {
    optionListeners.add(listener);
  }

  /// Moves the cut up or down by blocks. With no cut yet it starts from the camera's height.
  public void stepCut(int blocks) {
    int base = cutLevel == RenderThread.NO_CUT ? (int) Math.floor(camera.y()) : cutLevel;
    cutAbove(base + blocks);
  }

  /// Asks for a place to look at and lets the builder correct invalid input in the field.
  public void promptGoTo() {
    Messages.askValidated(
        this,
        "Go to coordinates",
        "Coordinates",
        lastGoToCoordinates,
        "Enter X, Z or X, Y, Z in blocks. For example: 12, 64, -20.",
        "Go to coordinates",
        text -> {
          Coordinates place;
          try {
            place = Coordinates.parse(text);
          } catch (IllegalArgumentException e) {
            return e.getMessage();
          }
          goTo(place);
          lastGoToCoordinates = text.strip();
          return null;
        });
  }

  /// Asks for a block level, with a separate action to remove the cut.
  public void promptCut() {
    var active = cutLevel();
    var reset = Buttons.secondary(Actions.get("camera.cut-clear").name());
    reset.putClientProperty("studio.actionId", "camera.cut-clear");
    reset.setVisible(active != null);
    reset.addActionListener(event -> cutAbove(null));
    Messages.askValidated(
        this,
        "3D cutaway height",
        "Highest visible level",
        lastCutHeight,
        "Enter a whole block height, for example 64.",
        "Set cutaway height",
        text -> {
          int level;
          try {
            level = Integer.parseInt(text.strip());
          } catch (NumberFormatException e) {
            return "Enter a whole number of blocks.";
          }
          if (level == RenderThread.NO_CUT) return "Enter a lower block height.";
          cutAbove(level);
          return null;
        },
        reset);
  }

  // ---- modes ----

  /// The current preview mode.
  public ViewMode mode() {
    return mode;
  }

  public void restoreSlices(SiteState.Slice top, SiteState.Slice side) {
    slices.restoreSlices(top, side);
  }

  public SiteState.Slice rememberSlice(SchematicView.Mode plane) {
    return slices.rememberSlice(plane);
  }

  /// Each mode keeps the view the builder left when switching away from it.
  public void setMode(ViewMode next) {
    if (next == ViewMode.PROFILE && actions != null && !actions.demo() && !hasExtensionProfiles()) {
      next = ViewMode.SCENE;
    }
    if (next == mode) return;
    org.assemblyengine.studio.diagnostics.StudioDiagnostics.interaction(
        org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction.VIEW_SWITCH);
    if (mode == ViewMode.SCENE && cameraFramed && getWidth() > 0) seenCameraFrame = true;
    mode = next;
    // The cell under the pointer belonged to the view that is going away.
    scenePointer = null;
    pointerRest.stop();
    cancelPointerPick();
    pointed = null;
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    boolean focusInView =
        owner == this || (owner != null && SwingUtilities.isDescendingFrom(owner, center));
    switch (next) {
      case SCENE -> show(SCENE_CARD);
      case PLAN, ELEVATION -> {
        var shape = next == ViewMode.PLAN ? SchematicView.Mode.PLAN : SchematicView.Mode.ELEVATION;
        slices.enter(shape);
        show(SLICES_CARD);
        if (focusInView)
          SwingUtilities.invokeLater(() -> {
            if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) slices.focusView();
          });
      }
      case PROFILE -> show(PROFILE_CARD);
      case RENDER -> {
        show(RENDER_CARD);
        // Replace focus only if it was in the view that is going away, not on a tab or in source.
        if (focusInView)
          SwingUtilities.invokeLater(() -> {
            if (mode == ViewMode.RENDER) renders.focusView();
          });
      }
    }
    modeChanged();
  }

  // The schematic view switches between Top and Side on its own key.
  private void sliceModeChanged(SchematicView.Mode shape) {
    var next = shape == SchematicView.Mode.PLAN ? ViewMode.PLAN : ViewMode.ELEVATION;
    if (mode == next || (mode != ViewMode.PLAN && mode != ViewMode.ELEVATION)) return;
    org.assemblyengine.studio.diagnostics.StudioDiagnostics.interaction(
        org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction.VIEW_SWITCH);
    mode = next;
    modeChanged();
  }

  private void modeChanged() {
    syncProfileTab();
    int selected = ViewMode.PREVIEW_MODES.indexOf(mode);
    if (selected >= 0 && showsTab(mode)) modeTabs.select(selected);
    else modeTabs.tab(0).getModel().getGroup().clearSelection();
    modeTabs.revalidate();
    seeThroughButton.setVisible(mode == ViewMode.SCENE);
    frameFirstScene();
    refreshOutOfView();
    syncTerrain();
    refreshPreviewProgress();
    syncBadge();
    showReadout();
    revalidate();
    repaint();
    for (var listener : modeListeners) listener.run();
  }

  private void syncTerrain() {
    if (closed) return;
    if (mode != ViewMode.PLAN && mode != ViewMode.ELEVATION) {
      terrain.show(null);
      return;
    }
    var view = slices.view();
    var cut =
        new WorldSlices.Cut(
            view.mode(),
            view.mode() == SchematicView.Mode.PLAN ? view.layerY() : view.sectionZ(),
            StudioTheme.color("text-muted").getRGB());
    if (updating) terrain.hold(cut);
    else terrain.show(cut);
  }

  private void worldSlicePainted(List<SchematicView.WorldPatch> patches) {
    slices.view().setWorld(patches);
    if (sliceProgress != null) {
      sliceProgress = null;
      refreshPreviewProgress();
    }
  }

  private void worldSliceFailed(Throwable cause) {
    String view = mode == ViewMode.PLAN ? "Top" : "Side";
    sliceProgress =
        new TileStreamer.PreviewProgress(
            "Could not show the world snapshot in " + view + ".",
            0,
            0,
            cause.toString(),
            null,
            this::retryWorldSlice);
    refreshPreviewProgress();
  }

  private void retryWorldSlice() {
    sliceProgress = new TileStreamer.PreviewProgress("Loading the world", 0, 0, null, null, null);
    refreshPreviewProgress();
    terrain.retry();
  }

  /// Holds the last drawing through a compile. A first compile still shows the setup state.
  public void updating(boolean pending) {
    if (closed || updating == pending) return;
    updating = pending;
    slices.updating(pending);
    syncBadge();
    refreshEmptyState();
    syncTerrain();
    if (!pending) push();
  }

  private void syncBadge() {
    updateBadge.setVisible(
        updating
            && !engineStarting
            && !opening.isVisible()
            && (mode == ViewMode.SCENE || mode == ViewMode.PLAN || mode == ViewMode.ELEVATION));
  }

  /// Calls `listener`, on the event thread, after the mode changes.
  public void onModeChange(Runnable listener) {
    modeListeners.add(listener);
  }

  private void show(String card) {
    ((CardLayout) center.getLayout()).show(center, card);
  }

  private ModeBar modeBar() {
    modeTabs.getAccessibleContext().setAccessibleName("Preview modes");
    for (int index = 0; index < ViewMode.PREVIEW_MODES.size(); index++) {
      var previewMode = ViewMode.PREVIEW_MODES.get(index);
      var tab = modeTabs.tab(index);
      if (previewMode == ViewMode.RENDER) tab.setRequestFocusEnabled(false);
      tab.getAccessibleContext().setAccessibleName(previewMode.label());
      tab.setIcon(Icons.get(previewMode.icon(), StudioTheme.px("icon-sm"), "text-secondary"));
      tab.setIconTextGap(StudioTheme.px("space-4"));
      var action = org.assemblyengine.studio.actions.Actions.get(previewMode.actionId());
      String keys = action.keyText();
      tab.setToolTipText(previewMode.description() + (keys.isEmpty() ? "" : " (" + keys + ")"));
    }
    seeThroughButton.addActionListener(e -> setSeeThrough(seeThroughButton.isSelected()));
    seeThroughButton
        .getAccessibleContext()
        .setAccessibleDescription("Makes terrain near the camera target partly transparent.");
    renderDetails.addActionListener(event -> renders.showDetails(renderDetails.isSelected()));
    var options = new JPopupMenu();
    var modeItems = new EnumMap<ViewMode, JRadioButtonMenuItem>(ViewMode.class);
    var menuGroup = new ButtonGroup();
    for (var each : ViewMode.PREVIEW_MODES) {
      var item = new JRadioButtonMenuItem(each.label());
      item.addActionListener(event -> chooseMode(each));
      menuGroup.add(item);
      modeItems.put(each, item);
    }
    var divider = new JPopupMenu.Separator();
    var more = Buttons.quiet(Icons.get("more"), "View options", Buttons.Height.COMPACT);
    more.setName("previewOptions");
    more.setFocusable(true);
    more.addActionListener(event -> {
      menuGroup.clearSelection();
      options.removeAll();
      modeItems.forEach((choice, item) -> {
        if (showsTab(choice)) options.add(item);
      });
      options.add(divider);
      options.add(seeThroughButton);
      var selected = modeItems.get(mode);
      if (selected != null) selected.setSelected(true);
      divider.setVisible(seeThroughButton.isVisible());
      if (mode == ViewMode.RENDER) {
        options.addSeparator();
        options.add(renderDetails);
      }
      if (extraControls != null && header.overflowFrom() < header.controlParts()) {
        options.addSeparator();
        if (extraControls.getComponentCount() == 0) addOverflowControls(options, extraControls);
        for (int i = header.overflowFrom(); i < extraControls.getComponentCount(); i++)
          addOverflowControls(options, extraControls.getComponent(i));
      }
      if (dockOptions != null) {
        options.addSeparator();
        dockOptions.accept(options);
      }
      options.show(more, 0, more.getHeight());
    });
    syncProfileTab();
    return new ModeBar(more);
  }

  private static final int PROFILE_TAB = ViewMode.PREVIEW_MODES.indexOf(ViewMode.PROFILE);

  private boolean showsTab(ViewMode candidate) {
    return candidate != ViewMode.PROFILE || modeTabs.tab(PROFILE_TAB).getParent() == modeTabs;
  }

  private void syncProfileTab() {
    var tab = modeTabs.tab(PROFILE_TAB);
    boolean mounted = tab.getParent() == modeTabs;
    // An initial snapshot can be opened by command without adding a fifth mode at startup.
    boolean show = !profile.showsEmpty() && mode == ViewMode.PROFILE;
    if (!show)
      for (var feed : extensionProfiles.values())
        if (feed.published && !feed.series.isEmpty()) {
          show = true;
          break;
        }
    if (show && !mounted) {
      modeTabs.add(tab);
      if (mode == ViewMode.PROFILE) modeTabs.select(PROFILE_TAB);
    } else if (!show && mounted) {
      if (tab.isSelected()) tab.getModel().getGroup().clearSelection();
      modeTabs.remove(tab);
    }
  }

  private final class ModeBar extends StudioPanel {
    private final JButton more;
    private final int gap = StudioTheme.px("space-4");
    // Tool controls from this index on do not fit and are offered in the options menu instead.
    private int overflowFrom = Integer.MAX_VALUE;

    ModeBar(JButton more) {
      super(null);
      this.more = more;
      StudioTheme.bg(this, "surface-header");
      int inset = PaneContent.inset();
      setBorder(Ui.pad(0, inset, 0, inset));
      modeTabs.setLayout(null);
      add(modeTabs);
      add(more);
    }

    @Override
    protected void paintChildren(Graphics graphics) {
      super.paintChildren(graphics);
      Tabs.paintFocusUnderline(this, graphics);
    }

    int overflowFrom() {
      return overflowFrom;
    }

    /// The controls move to the options menu one child at a time; a single control moves whole.
    int controlParts() {
      return Math.max(1, extraControls.getComponentCount());
    }

    // The width the controls' flow layout gives its first `count` children, which keeps the tool
    // menu in the header after later controls no longer fit.
    private int controlsWidth(int count) {
      if (extraControls.getComponentCount() == 0) return extraControls.getPreferredSize().width;
      int hgap = extraControls.getLayout() instanceof FlowLayout flow ? flow.getHgap() : 0;
      var insets = extraControls.getInsets();
      int width = insets.left + insets.right + 2 * hgap;
      for (int i = 0; i < count; i++)
        width += extraControls.getComponent(i).getPreferredSize().width + (i > 0 ? hgap : 0);
      return width;
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(0, StudioTheme.px("header-height"));
    }

    @Override
    public void doLayout() {
      int count = ViewMode.PREVIEW_MODES.size();
      int tabsWidth = 0;
      for (int i = 0; i < count; i++)
        if (showsTab(ViewMode.PREVIEW_MODES.get(i)))
          tabsWidth += modeTabs.tab(i).getPreferredSize().width;

      var optionsSize = more.getPreferredSize();
      var insets = getInsets();
      int left = Math.min(insets.left, getWidth());
      int right = Math.max(left, getWidth() - insets.right);
      int optionsX = Math.max(left, right - optionsSize.width);
      more.setBounds(
          optionsX, (getHeight() - optionsSize.height) / 2, right - optionsX, optionsSize.height);
      int tabsSpace = Math.max(0, optionsX - left - gap);

      // Decide from the full row before assigning any bounds, even after a compact layout or
      // when a tool changes size without resizing the dock.
      if (extraControls != null) {
        int shown = controlParts();
        while (shown > 0 && tabsWidth + controlsWidth(shown) > tabsSpace) shown--;
        overflowFrom = shown;
        for (int i = 0; i < extraControls.getComponentCount(); i++)
          extraControls.getComponent(i).setVisible(i < shown);
        extraControls.setVisible(shown > 0);
        if (shown > 0) {
          int width = controlsWidth(shown);
          int height = extraControls.getPreferredSize().height;
          extraControls.setBounds(optionsX - width, (getHeight() - height) / 2, width, height);
          tabsSpace -= width;
        }
      }

      modeTabs.setBounds(left, 0, tabsSpace, getHeight());
      boolean showAll = tabsWidth <= tabsSpace;
      int x = 0;
      for (int i = 0; i < count; i++) {
        var tab = modeTabs.tab(i);
        var size = tab.getPreferredSize();
        var candidate = ViewMode.PREVIEW_MODES.get(i);
        boolean fits =
            showsTab(candidate) && (showAll || candidate == mode && size.width <= tabsSpace);
        tab.setVisible(fits);
        if (fits) {
          tab.setBounds(x, (getHeight() - size.height) / 2, size.width, size.height);
          x += size.width;
        }
      }
    }
  }

  private void chooseMode(ViewMode next) {
    if (actions == null) setMode(next);
    else MenuBars.dispatch(actions, next.actionId());
  }

  /// Leaves a single shared options menu when the mode tabs are the only dock header.
  public void dockOptions(Consumer<JPopupMenu> populate) {
    dockOptions = populate;
  }

  private JPanel sceneControls() {
    var show = Buttons.secondary("Show", Buttons.Height.COMPACT);
    show.setIcon(Icons.get("inspect", StudioTheme.px("icon-sm"), "text-secondary"));
    show.setToolTipText("Choose which layers to show");
    show.addActionListener(event -> {
      if (actions != null) sceneVisibilityMenu().show(show, 0, show.getHeight());
    });
    var fit = Buttons.quiet(Icons.get("go-to"), "Fit design", Buttons.Height.COMPACT);
    fit.setFocusable(true);
    fit.addActionListener(event -> {
      if (actions == null) resetCamera();
      else MenuBars.dispatch(actions, "camera.reset");
    });
    return Ui.row(StudioTheme.px("space-4"), show, fit);
  }

  JPopupMenu sceneVisibilityMenu() {
    var menu = new JPopupMenu();
    addSceneLayer(menu, "World", "scene.toggle-world");
    addSceneLayer(menu, "Design", "scene.toggle-design");
    addSceneLayer(menu, "Plan changes", "scene.toggle-plan");
    addSceneLayer(menu, "Finding markers", "scene.toggle-findings");
    addSceneLayer(menu, "Outlines", "scene.toggle-outlines");
    menu.addSeparator();
    String id = "scene.choose-assets";
    var archive = new javax.swing.JMenuItem(Actions.get(id).name());
    var reason = actions.unavailableReason(id);
    archive.setEnabled(reason == null);
    archive.setToolTipText(reason);
    archive.putClientProperty("studio.actionId", id);
    archive.addActionListener(event -> MenuBars.dispatch(actions, id));
    menu.add(archive);
    return menu;
  }

  private void addSceneLayer(JPopupMenu menu, String label, String id) {
    var item = new JCheckBoxMenuItem(label, actions.isActionSelected(id));
    var reason = actions.unavailableReason(id);
    item.setEnabled(reason == null);
    item.setToolTipText(reason);
    item.putClientProperty("studio.actionId", id);
    item.addActionListener(choice -> MenuBars.dispatch(actions, id));
    menu.add(item);
  }

  public void runSliceFilter(String id) {
    if (mode != ViewMode.PLAN && (mode != ViewMode.ELEVATION || id.equals("slice.toggle-below"))) {
      setMode(ViewMode.PLAN);
    }
    slices.runFilter(id);
  }

  /// Native docking can recognize drags from the space next to the mode tabs.
  public JComponent headerDragArea() {
    return modeTabs;
  }

  /// The mode row is also the pane header when the preview is docked alone.
  public JComponent paneHeader() {
    return header;
  }

  // ---- see-through ----

  /// Whether terrain near the camera's target is drawn translucent.
  public boolean isSeeThrough() {
    return seeThrough;
  }

  /// Draws the terrain within [#SEE_THROUGH_RADIUS] blocks of the camera's target translucent, so
  /// tunnels and buried design cells show, or draws it solid again. Turning it on returns to the 3D
  /// mode, since it has no meaning in the others.
  public void setSeeThrough(boolean on) {
    if (on) setMode(ViewMode.SCENE);
    seeThrough = on;
    seeThroughButton.setSelected(on);
    showReadout();
    push();
    for (var listener : optionListeners) listener.run();
  }

  // ---- stored renders and slices ----
  /// The selected plan's render card. The workspace supplies its site, plan and Render callback.
  public RenderPanel renders() {
    return renders;
  }

  /// Draws Top and Side from `cells`, or from none for null. Their cells are read one layer or
  /// section at a time, and the view reads them again whenever the source says they changed.
  public void useSlices(SliceSource cells) {
    slices.useSource(cells);
  }

  /// Updates the declarations and cell notices from the current editor check, independently of the
  /// presence of world tiles.
  public void refreshDesign(LanguageServer lsp, Path site, List<Path> files) {
    if (closed) return;
    if (declaredGeometry == null) declaredGeometry = new DeclaredGeometry(lsp, site, this);
    declaredGeometry.refresh(files);
    // The engine's own flag stands in only while no check has been reported yet, and for the
    // recorded demo. Once one has, a finding that is not a refused source (a pending solve, say)
    // leaves the drawn design current.
    boolean bound =
        !lsp.checkingDesign()
            && lsp.completedDesignCheck()
                .map(LanguageServer.DesignCheck::bound)
                .orElse(!lsp.elementsStale())
            && lsp.elementVersions().equals(lsp.fileVersions());
    boolean hasFindings = false;
    blockingFinding = null;
    for (var finding : lsp.diagnostics()) {
      if (!SolveStanding.designError(finding)) continue;
      hasFindings = true;
      if (!finding.positioned()) continue;
      blockingFinding = finding;
      break;
    }
    engineStartingSlowly = lsp.startingSlowly();
    slices.engineStartingSlowly(engineStartingSlowly);
    designCheck(lsp.state(), hasFindings, !bound);
  }

  void designCheck(LanguageServer.State state, boolean findings, boolean stale) {
    engineStarting = state == LanguageServer.State.RELOADING;
    olderBinding = stale;
    updateFindingAction();
    slices.designCheck(
        state, findings, stale, blockingFinding == null ? null : blockingFinding.file());
    refreshEmptyState();
  }

  public void onBlockingFinding(Consumer<LanguageServer.Diagnostic> open) {
    openDesignFinding = open;
    updateFindingAction();
  }

  private void updateFindingAction() {
    if (blockingFinding != null && openDesignFinding != null)
      slices.onFindingAction(this::openBlockingFinding, "scene.open-blocking-finding");
    else if (actions != null)
      slices.onFindingAction(() -> MenuBars.dispatch(actions, "view.findings"), "view.findings");
  }

  public String blockingFindingUnavailable() {
    return blockingFinding != null
            && openDesignFinding != null
            && mode != ViewMode.PROFILE
            && mode != ViewMode.RENDER
            && !slices.isPlanShowing()
        ? null
        : "No finding is blocking the design preview.";
  }

  public void openBlockingFinding() {
    if (blockingFindingUnavailable() == null) openDesignFinding.accept(blockingFinding);
  }

  /// The engine checked the design and found no element. The first one to appear after this is
  /// framed once, unless the builder has placed the camera.
  void designHasNoElements() {
    frameFirstElement = true;
    releaseHeldFrame(true);
  }

  void useOutlines(List<OutlineLayer.Declaration> declarations) {
    var before = outlines.selectedExtent();
    outlines.use(declarations);
    var extent = outlines.framingExtent();
    if (!cameraFramed && !cameraMoved && extent != null) {
      // The design's frame at once, with the ground when it is known, so no rougher frame comes
      // first.
      frameFirstScene();
      frameDesignUnfitted(extent);
    } else if (frameFirstElement && !cameraMoved && extent != null) {
      // The site was framed on its world before there was a design. The first element is what
      // the builder just made, and it can be anywhere in the site, so it is brought into view.
      cameraFramed = true;
      place(framing(extent));
    }
    if (extent != null) frameFirstElement = false;
    frameFirstScene();
    if (extent != null) releaseHeldFrame(false);
    // The outlines came, and none has cells to frame: there is nothing more to wait for, so the
    // held frame of the world is placed now rather than at the deadline.
    else if (!declarations.isEmpty()) releaseHeldFrame(true);
    if (!java.util.Objects.equals(before, outlines.selectedExtent())) refreshSelectionBounds();
    else outlinesChanged();
  }

  private Camera framing(SliceSource.Extent extent) {
    double x = (extent.minX() + (double) extent.maxX() + 1) / 2;
    double y = (extent.minY() + (double) extent.maxY() + 1) / 2;
    double z = (extent.minZ() + (double) extent.maxZ() + 1) / 2;
    double span =
        Math.max(
            Math.max(
                (double) extent.maxX() - extent.minX(), (double) extent.maxY() - extent.minY()),
            (double) extent.maxZ() - extent.minZ());
    return new Camera(x, y, z, camera.yaw(), camera.pitch(), Math.max(12, span * 2));
  }

  /// The cells the design's outlines span, or null while there are none.
  public SliceSource.Extent outlinesExtent() {
    return outlines.extent();
  }

  public boolean outlinesShown() {
    return outlines.shown();
  }

  public void toggleOutlines() {
    outlines.toggle();
    outlinesChanged();
  }

  private void outlinesChanged() {
    slices.outlinesChanged();
    refreshEmptyState();
    refreshOutOfView();
  }

  public void siteBounds(Span bounds) {
    siteBox =
        bounds == null
            ? null
            : new SliceSource.Extent(
                (int) bounds.min().x(),
                (int) bounds.min().y(),
                (int) bounds.min().z(),
                (int) bounds.max().x(),
                (int) bounds.max().y(),
                (int) bounds.max().z());
    outlines.siteBounds(bounds);
    outlinesChanged();
  }

  /// The engine's references, narrowed to elements whose members declare a solve.
  public void solvingElements(boolean noOwnSolve, java.util.List<String> owners) {
    selectedHasNoSolve = noOwnSolve;
    slices.selectedHasOwnSolve(!noOwnSolve);
    showSolveOwner = !owners.isEmpty();
    solveOwnerText.setText(showSolveOwner ? "Solved with " + String.join(", ", owners) + "." : "");
    solveOwnerText.getAccessibleContext().setAccessibleName(solveOwnerText.getText());
    solveOwnerAction.setText(owners.size() > 1 ? "Go to element…" : "Go to element");
    refreshNoticeSlot();
  }

  /// Takes what the workspace knows of the design's standing, which the preview's sentences are
  /// made from, and says it again to the slices and the scene.
  public void designFacts(DesignState.Facts base) {
    if (java.util.Objects.equals(designBase, base)) return;
    designBase = base;
    slices.designFacts(base);
    refreshSceneCaption();
    refreshNoticeSlot();
    if (designChanged != null) designChanged.run();
  }

  private Runnable designChanged;

  /// Runs when the design's standing changed, so a scene can say it again.
  public void onDesignChanged(Runnable listener) {
    designChanged = listener;
  }

  /// The design's state as the scene sees it, with the shapes drawn and any cells in view.
  public DesignState designState() {
    var base = designBase == null ? DesignState.Facts.empty() : designBase;
    return new DesignState(
        base.withShapes(outlines.extent() == null ? 0 : 1)
            .withCells(
                source.designCells() == SceneSource.DesignCells.NONE
                        && !extensionOverlays.hasShadedCells()
                    ? DesignState.Cells.NONE
                    : DesignState.Cells.HERE),
        !selectedHasNoSolve);
  }

  static JLabel olderCellsCaption() {
    var caption = Ui.small("Cells from before your last change", "text-secondary");
    caption.setFont(StudioTheme.font("ui-caption"));
    caption.setVisible(false);
    return caption;
  }

  private void refreshSceneCaption() {
    var cells = source.designCells();
    boolean oldCells =
        cells == SceneSource.DesignCells.OLDER
            || cells == SceneSource.DesignCells.CURRENT && olderBinding;
    boolean oldShapes = olderBinding && outlines.visible();
    olderCaption(checkedCaption, oldCells, oldShapes, engineStarting, designState());
    boolean older = failure == null && !emptyState.isVisible() && (oldCells || oldShapes);
    checkedCaption.setVisible(older);
    // While the engine starts there is no finding behind the drawing, only the wait.
    checkedSource.setVisible(!engineStarting && actions != null);
    checkedSource.setText(blockingFindingUnavailable() == null ? "Show finding" : "Show findings");
    if (older != checkedBar.isVisible()) {
      checkedBar.setVisible(older);
      revalidate();
    }
  }

  /// While the engine starts, the drawing is from its last check, not older than a change of the
  /// builder's: switching or restarting the engine is no edit.
  static void olderCaption(
      JLabel caption, boolean cells, boolean shapes, boolean starting, DesignState state) {
    String subject = shapes ? cells ? "Shapes and cells" : "Shapes" : "Cells";
    if (starting) {
      caption.setText(subject + " from the last check while the engine starts");
      caption.setToolTipText(subject + " update when the engine is ready.");
      return;
    }
    caption.setText(subject + " from before your last change");
    caption.setToolTipText(state.olderTooltip(subject));
  }

  /// Draws a selected plan's cells in Top and Side in place of the design's.
  public void showPlanCells(List<PlanCells.Cell> cells) {
    slices.showPlan(cells);
    syncBadge();
    refreshSolveNotice();
  }

  /// Goes back to the design's cells in Top and Side.
  public void clearPlanCells() {
    slices.clearPlan();
    syncBadge();
    refreshSolveNotice();
    showPlanState("", "", SliceNotice.DETAILS);
  }

  /// A single scan line. The complete source, caveat and refusal remain available by keyboard.
  public void showPlanState(String summary, String detail, SliceNotice remedy) {
    if (remedy == sliceNotice
        && planState.getText().equals(summary)
        && detail.equals(planState.getAccessibleContext().getAccessibleDescription())) return;
    sliceNotice = remedy;
    boolean plan = remedy == SliceNotice.PLAN_AGAIN;
    String actionName = plan ? "Create plan…" : "Preview details";
    sourceAction.setIcon(Icons.get(plan ? "plan-again" : "info"));
    sourceAction.getAccessibleContext().setAccessibleName(actionName);
    sourceAction.getAccessibleContext().setAccessibleDescription(detail);
    sourceAction.setToolTipText(actionName);
    planState.setText(summary);
    planState.setToolTipText(
        "<html>"
            + org.assemblyengine.studio.ui.Html.escape(detail).replace("\n", "<br>")
            + "</html>");
    planState.getAccessibleContext().setAccessibleName(summary);
    planState.getAccessibleContext().setAccessibleDescription(detail);
    refreshPlanStateBar();
  }

  private void refreshPlanStateBar() {
    sourceAction.setVisible(!planState.getText().isBlank());
    planStateBar.setVisible(sourceAction.isVisible() || cellDetails.isVisible());
    revalidate();
  }

  public String planCellDetailsUnavailable() {
    return (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
            && slices.view().selectedPlanCell() != null
        ? null
        : "Select a planned cell in Top or Side first.";
  }

  public void showPlanCellDetails() {
    if (planCellDetailsUnavailable() != null) return;
    var cell = slices.view().selectedPlanCell();
    showPreviewDetails(
        "Planned cell details",
        SchematicView.planCellDescription(cell),
        SchematicView.planCellDetails(cell),
        "");
  }

  /// Marks an element chosen elsewhere in Top and Side, or none for null. It is not reported back
  /// to [#onElementPick].
  public void selectElement(String element) {
    selectElement(element, null);
  }

  public void selectElement(String element, LanguageServer.Box bounds) {
    elementBounds =
        bounds == null
            ? null
            : new SliceSource.Extent(
                bounds.minX(),
                bounds.minY(),
                bounds.minZ(),
                bounds.maxX(),
                bounds.maxY(),
                bounds.maxZ());
    selectedElementName = element;
    slices.select(element);
    outlines.select(element);
    refreshSelectionBounds();
    // The review's two views stand in for the scene while they show, and they are there to look
    // at what changed, so a selection there is brought into view in both.
    // An element the change removed has no place today, so it is framed where it was.
    if (comparison != null) {
      if (elementBounds != null) frameReviewExtent(elementBounds);
      else if (element != null) comparison.frameElement(element);
    }
    repaint();
  }

  private void frameReviewExtent(SliceSource.Extent box) {
    frameReview(
        new double[] {box.minX(), box.minY(), box.minZ()},
        new double[] {box.maxX(), box.maxY(), box.maxZ()});
  }

  /// Supplies the cell a 3D ray reaches first, for the readout of what the pointer is over.
  public void pointerCells(Function<Ray, PointerPick> atRay) {
    requirePickEdt();
    cancelPointerPick();
    sceneCellAt = Objects.requireNonNull(atRay);
  }

  /// The cell the pointer was last over in 3D, Top or Side, which Copy position copies.
  public Optional<org.assemblyengine.studio.serve.Point> pointedCell() {
    return Optional.ofNullable(lastPointed);
  }

  /// A position as a design file writes one, such as `[14, 70, 99]`.
  public static String positionText(org.assemblyengine.studio.serve.Point cell) {
    return "[" + cell.x() + ", " + cell.y() + ", " + cell.z() + "]";
  }

  private void trackScenePointer(MouseEvent event) {
    if (mode != ViewMode.SCENE) return;
    switch (event.getID()) {
      case MouseEvent.MOUSE_MOVED -> {
        // A pointer on its way somewhere else is no longer over the cell the row names. A hand
        // that only trembles keeps it.
        if (pointed != null
            && restedAt != null
            && (Math.abs(event.getX() - restedAt.x) > POINTER_TRAVEL_PIXELS
                || Math.abs(event.getY() - restedAt.y) > POINTER_TRAVEL_PIXELS)) point(null);
        scenePointer = event.getPoint();
        cancelPointerPick();
        pointerRest.restart();
      }
      // A drag moves the camera, and the cell that was under the pointer is no longer.
      case MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_EXITED -> {
        scenePointer = null;
        cancelPointerPick();
        pointerRest.stop();
        point(null);
      }
      default -> {}
    }
  }

  /// Ends the pointer's rest at once and finds the cell before returning, so a test does not wait
  /// on the clock or the worker.
  public void restPointerForTest() {
    pointerRest.stop();
    pointerRested(Runnable::run);
  }

  private void pointerRested(java.util.concurrent.Executor worker) {
    if (closed || mode != ViewMode.SCENE) return;
    if (scenePointer == null || comparison != null || getWidth() <= 0 || getHeight() <= 0) return;
    cancelPointerPick();
    var cancelled = new AtomicBoolean();
    pointerPickCancelled = cancelled;
    restedAt = scenePointer;
    var pick = sceneCellAt.apply(rayAt(scenePointer.x, scenePointer.y));
    worker.execute(() -> {
      if (cancelled.get()) return;
      var found = pick.find(cancelled::get);
      if (SwingUtilities.isEventDispatchThread()) picked(cancelled, found);
      else SwingUtilities.invokeLater(() -> picked(cancelled, found));
    });
  }

  /// Takes a worker's answer, unless the pointer or the camera has moved since it was asked for.
  private void picked(AtomicBoolean request, Optional<Pointed> found) {
    if (closed || request != pointerPickCancelled || request.get()) return;
    pointerPickCancelled = null;
    point(found.orElse(null));
    anchorZoom(found.orElse(null));
  }

  /// Keeps where the ray under the resting pointer enters the cell found there, for a scroll to
  /// zoom to. The camera has not moved since the ray was cast: a move cancels the pick.
  private void anchorZoom(Pointed found) {
    zoomAnchor = null;
    if (found == null || restedAt == null || getWidth() <= 0 || getHeight() <= 0) return;
    var ray = rayAt(restedAt.x, restedAt.y);
    var cell = found.cell();
    double along = WorldCellPick.distance(ray, cell.x(), cell.y(), cell.z());
    if (!Double.isFinite(along)) return;
    zoomAnchor = new double[3];
    for (int i = 0; i < 3; i++) zoomAnchor[i] = ray.origin()[i] + ray.direction()[i] * along;
    zoomAnchorPointer = restedAt;
    zoomAnchorCamera = camera;
  }

  /// The picture changed with no move of the camera or the pointer: the pane was resized, or went
  /// to a display of another scale. The ray under the pointer is another one, and the tiles under
  /// it may be drawn another way, so the cell the row names is no longer the one pointed at. The
  /// row stops naming it, and a pointer still over the picture is read again once it rests.
  private void pictureChangedUnderPointer() {
    if (closed || mode != ViewMode.SCENE) return;
    if (pointed == null && pointerPickCancelled == null && !pointerRest.isRunning()) return;
    cancelPointerPick();
    boolean inside =
        scenePointer != null && new java.awt.Rectangle(getSize()).contains(scenePointer);
    if (inside) {
      pointerRest.restart();
    } else {
      scenePointer = null;
      pointerRest.stop();
    }
    point(null);
  }

  private void cancelPointerPick() {
    if (pointerPickCancelled != null) pointerPickCancelled.set(true);
    pointerPickCancelled = null;
  }

  private void point(Pointed next) {
    pointed = next;
    if (next != null) {
      // An older cell is not kept behind far ground: the builder would paste a place they did
      // not point at.
      lastPointed = next.exact() ? next.cell() : null;
      farPointed = !next.exact();
    }
    showReadout();
  }

  /// What the readout adds to the coordinates. The world's cell has nothing to add: its block is
  /// the engine's to say, and `ae serve` has no request for it yet.
  private String pointedNote() {
    if (pointed == null) return "";
    if (!pointed.exact()) return "Height shows on nearer ground";
    return pointed.element() == null ? "" : "Design cell of " + pointed.element();
  }

  /// Supplies the design names and the cell under a 3D ray for temporary reference picking.
  public void elementPickSource(
      Supplier<List<String>> names, Function<Ray, Optional<DesignLayer.Picked>> atRay) {
    requirePickEdt();
    sceneElementNames = Objects.requireNonNull(names);
    sceneElementAt = Objects.requireNonNull(atRay);
  }

  /// Temporarily accepts an element from the view without changing the workspace selection.
  ///
  /// Closing the returned registration cancels the pick unless an element has already been chosen.
  public Registration pickElement(
      String prompt, Predicate<String> accepts, Consumer<String> picked, Runnable cancelled) {
    requirePickEdt();
    Objects.requireNonNull(prompt);
    Objects.requireNonNull(accepts);
    Objects.requireNonNull(picked);
    Objects.requireNonNull(cancelled);
    if (closed) {
      cancelled.run();
      return () -> {};
    }
    if (elementPick != null) elementPick.cancel();
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var next = new ElementPick(accepts, picked, cancelled, focus);
    elementPick = next;
    pickPromptText.setText(prompt);
    pickTargetText.setText("");
    pickTargetText.setVisible(false);
    slices.hoverFilter(accepts);
    pickBanner.setVisible(true);
    installPickKeys();
    canvas.revalidate();
    canvas.doLayout();
    canvas.repaint();
    SwingUtilities.invokeLater(() -> {
      if (elementPick != next) return;
      if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) sliceView().requestFocusInWindow();
      else requestFocusInWindow();
    });
    return next;
  }

  private static void requirePickEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Viewport pick mode belongs to the event thread.");
  }

  private final class ElementPick implements Registration {
    private final Predicate<String> accepts;
    private final Consumer<String> picked;
    private final Runnable cancelled;
    private final Component returnFocus;
    private String hovered;
    private boolean finished;

    ElementPick(
        Predicate<String> accepts,
        Consumer<String> picked,
        Runnable cancelled,
        Component returnFocus) {
      this.accepts = accepts;
      this.picked = picked;
      this.cancelled = cancelled;
      this.returnFocus = returnFocus;
    }

    void hover(String name, DesignLayer.Picked cell) {
      if (finished || name != null && !accepts.test(name)) name = null;
      if (Objects.equals(hovered, name)
          && Objects.equals(pickHoverCell, name == null ? null : cell)) return;
      hovered = name;
      pickHoverCell = name == null ? null : cell;
      outlines.hoverElement(name);
      pickTargetText.setText(name == null ? "" : name);
      pickTargetText.setVisible(name != null);
      pickTargetText
          .getAccessibleContext()
          .setAccessibleDescription(
              name == null
                  ? "No accepted element is under the pointer."
                  : "Current element " + name);
      canvas.repaint();
      repaint();
      if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) sliceView().repaint();
    }

    void cycle(int direction) {
      var names = acceptedPickNames(this);
      if (names.isEmpty()) {
        hover(null, null);
        return;
      }
      int current = hovered == null ? -1 : names.indexOf(hovered);
      int target =
          current < 0
              ? direction > 0 ? 0 : names.size() - 1
              : Math.floorMod(current + direction, names.size());
      hover(names.get(target), null);
    }

    void choose(String name) {
      if (!finished && name != null && accepts.test(name)) finish(name);
    }

    void cancel() {
      finish(null);
    }

    private void finish(String name) {
      if (finished) return;
      finished = true;
      boolean current = elementPick == this;
      if (current) {
        elementPick = null;
        restorePickKeys();
        pickBanner.setVisible(false);
        pickTargetText.setVisible(false);
        pickTargetText.setText("");
        pickHoverCell = null;
        outlines.hoverElement(null);
        slices.hoverFilter(ignored -> true);
        slices.select(selectedElementName);
        canvas.revalidate();
        canvas.repaint();
        repaint();
      }
      try {
        if (name == null) cancelled.run();
        else picked.accept(name);
      } finally {
        if (current && !closed && elementPick == null && returnFocus != null)
          SwingUtilities.invokeLater(() -> {
            if (!closed && elementPick == null && returnFocus.isShowing())
              returnFocus.requestFocusInWindow();
          });
      }
    }

    @Override
    public void close() {
      if (SwingUtilities.isEventDispatchThread()) cancel();
      else SwingUtilities.invokeLater(this::cancel);
    }
  }

  private List<String> acceptedPickNames(ElementPick pick) {
    var candidates =
        mode == ViewMode.PLAN || mode == ViewMode.ELEVATION
            ? sliceView().visible().stream().map(mark -> mark.element()).toList()
            : sceneElementNames.get();
    var accepted = new LinkedHashSet<String>();
    if (candidates != null)
      for (var name : candidates) if (name != null && pick.accepts.test(name)) accepted.add(name);
    return List.copyOf(accepted);
  }

  private void installPickKeys() {
    bindPickKeys(this, JComponent.WHEN_FOCUSED, true);
    bindPickKeys(this, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, false);
    bindPickKeys(sliceView(), JComponent.WHEN_FOCUSED, true);
  }

  private void bindPickKeys(JComponent component, int condition, boolean enter) {
    bindPickKey(component, condition, "UP", "viewport-pick-previous", () -> cyclePick(-1));
    bindPickKey(component, condition, "LEFT", "viewport-pick-previous", () -> cyclePick(-1));
    bindPickKey(component, condition, "DOWN", "viewport-pick-next", () -> cyclePick(1));
    bindPickKey(component, condition, "RIGHT", "viewport-pick-next", () -> cyclePick(1));
    bindPickKey(component, condition, "ESCAPE", "viewport-pick-cancel", this::cancelPick);
    if (enter) bindPickKey(component, condition, "ENTER", "viewport-pick-choose", this::choosePick);
  }

  private void bindPickKey(
      JComponent component, int condition, String stroke, String id, Runnable action) {
    var key = KeyStroke.getKeyStroke(stroke);
    var input = component.getInputMap(condition);
    var actions = component.getActionMap();
    var previousInput = input.get(key);
    var previousAction = actions.get(id);
    elementPickBindings.add(
        new PickKeyBinding(input, key, previousInput, actions, id, previousAction));
    input.put(key, id);
    actions.put(
        id,
        new AbstractAction() {
          @Override
          public void actionPerformed(java.awt.event.ActionEvent event) {
            action.run();
          }
        });
  }

  private void restorePickKeys() {
    for (int index = elementPickBindings.size() - 1; index >= 0; index--)
      elementPickBindings.get(index).restore();
    elementPickBindings.clear();
  }

  private void cyclePick(int direction) {
    if (elementPick != null) elementPick.cycle(direction);
  }

  private void cancelPick() {
    if (elementPick != null) elementPick.cancel();
  }

  private void choosePick() {
    if (elementPick != null) elementPick.choose(elementPick.hovered);
  }

  private record PickKeyBinding(
      InputMap input,
      KeyStroke stroke,
      Object previousInput,
      ActionMap actions,
      Object id,
      Action previousAction) {
    void restore() {
      if (previousInput == null) input.remove(stroke);
      else input.put(stroke, previousInput);
      if (previousAction == null) actions.remove(id);
      else actions.put(id, previousAction);
    }
  }

  /// Calls `listener`, on the event thread, with the element the user clicks in Top or Side, or
  /// null when the choice is cleared.
  public void onElementPick(Consumer<String> listener) {
    elementPickListeners.add(listener);
  }

  /// Sets the demo profile source on the event thread. Null removes only the demo lines.
  public void useProfile(ProfileSource source) {
    requireProfileEdt();
    if (closed) throw new IllegalStateException("The 3D view is closed.");
    if (demoProfile != null) demoProfile.close();
    if (source != null) {
      demoProfile = new ProfileFeed(null, source);
      startProfile(demoProfile);
    }
  }

  /// Registers a source on the event thread, after the demo and earlier contributions. Closing the
  /// registration on the event thread removes its lines and listener. The pane closes all remaining
  /// registrations when it closes.
  public Registration extensionProfile(String id, ProfileSource source) {
    requireProfileEdt();
    if (closed) throw new IllegalStateException("The 3D view is closed.");
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(source, "source");
    if (id.isBlank()) throw new IllegalArgumentException("A profile source needs an id.");
    if (extensionProfiles.containsKey(id)) {
      throw new IllegalArgumentException("Duplicate profile source id: " + id);
    }
    var feed = new ProfileFeed(id, source);
    extensionProfiles.put(id, feed);
    startProfile(feed);
    return feed;
  }

  /// Whether any extension supplies a profile, even if its current snapshot is empty.
  public boolean hasExtensionProfiles() {
    return !extensionProfiles.isEmpty();
  }

  private void startProfile(ProfileFeed feed) {
    try {
      feed.start();
    } catch (RuntimeException | Error failure) {
      try {
        feed.close();
      } catch (RuntimeException | Error cleanup) {
        if (cleanup != failure) failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  private void refreshProfile() {
    var demo = demoProfile == null ? List.<ProfileView.Series>of() : demoProfile.series;
    if (extensionProfiles.isEmpty()) {
      profile.setSeries(demo);
    } else {
      var series = new ArrayList<>(demo);
      for (var feed : extensionProfiles.values()) series.addAll(feed.series);
      profile.setSeries(List.copyOf(series));
    }
    syncProfileTab();
    header.revalidate();
    header.repaint();
    if (mode == ViewMode.PROFILE) showReadout();
  }

  private static void requireProfileEdt() {
    if (!SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Profile sources belong to the event thread.");
    }
  }

  private final class ProfileFeed implements Registration {
    private final String id;
    private final ProfileSource source;
    private final AtomicBoolean pending = new AtomicBoolean();
    private List<ProfileView.Series> series = List.of();
    private boolean published;
    private Registration listener;
    private volatile boolean active = true;

    ProfileFeed(String id, ProfileSource source) {
      this.id = id;
      this.source = source;
    }

    void start() {
      var subscribed = Objects.requireNonNull(source.listen(this::changed), "profile listener");
      if (!active) {
        subscribed.close();
        return;
      }
      listener = subscribed;
      read();
    }

    private void changed() {
      if (!active || closed || !pending.compareAndSet(false, true)) return;
      SwingUtilities.invokeLater(() -> {
        pending.set(false);
        if (active && !closed) {
          published = true;
          read();
        }
      });
    }

    private void read() {
      var snapshot = List.copyOf(source.lines());
      if (!active) return;
      series = ProfileView.Series.group(snapshot, source.sideOn());
      refreshProfile();
    }

    @Override
    public void close() {
      requireProfileEdt();
      if (!active) return;
      active = false;
      if (id == null) demoProfile = null;
      else extensionProfiles.remove(id);
      series = List.of();
      try {
        if (listener != null) listener.close();
      } finally {
        listener = null;
        if (!closed) refreshProfile();
      }
    }
  }

  /// The schematic view that draws Top and Side, for tests of what it shows.
  public SchematicView sliceView() {
    return slices.view();
  }

  /// Opens a bounded finding's conflict cells in Top.
  public SchematicView.RevealResult showConflict(
      String element, List<org.assemblyengine.studio.lsp.LanguageServer.Run> runs) {
    setMode(ViewMode.PLAN);
    return slices.showConflict(element, runs);
  }

  /// The readout's text, for tests.
  public String readoutText() {
    return readoutText;
  }

  /// The slice pane, for tests.
  SlicePane slicePane() {
    return slices;
  }

  /// The profile, for tests.
  ProfileView profileView() {
    return profile;
  }

  /// Registers a supplier read on the event thread outside paint; it must return quickly. Closing
  /// the registration removes it early; closing the pane removes all overlays.
  public Registration extensionOverlay(String id, Supplier<Viewport.Overlay> supplier) {
    return extensionOverlays.register(id, supplier);
  }

  Registration extensionOverlay(String id, Viewport.Overlay snapshot) {
    return extensionOverlays.register(id, snapshot);
  }

  private void overlaysChanged() {
    if (closed) return;
    slices.overlaysChanged();
    repaint();
  }

  private long proposalOverlayRevision;

  public Registration showProposalOverlay(Viewport.Overlay snapshot) {
    long revision = ++proposalOverlayRevision;
    var registration = extensionOverlays.register("proposal-preview", snapshot);
    return () -> {
      registration.close();
      // A Before/Proposed switch replaces the registration in the same event.
      SwingUtilities.invokeLater(() -> {
        if (!closed && revision == proposalOverlayRevision) slices.clearProposal();
      });
    };
  }

  public static final class ProposalSlices {
    private final SliceSource.Extent extent;
    private final SolveSliceChanges changes;

    public ProposalSlices(Viewport.Overlay before, Viewport.Overlay proposed) {
      extent = SlicePane.union(proposalExtent(proposed), proposalExtent(before));
      changes = SolveSliceChanges.compare(before, proposed);
    }
  }

  public void revealProposalOverlay(ProposalSlices proposal) {
    if (mode == ViewMode.RENDER) setMode(ViewMode.SCENE);
    slices.revealProposal(proposal.extent, proposal.changes);
  }

  private static SliceSource.Extent proposalExtent(Viewport.Overlay snapshot) {
    long x0 = Long.MAX_VALUE, y0 = Long.MAX_VALUE, z0 = Long.MAX_VALUE;
    long x1 = Long.MIN_VALUE, y1 = Long.MIN_VALUE, z1 = Long.MIN_VALUE;
    for (var primitive : snapshot.primitives()) {
      if (!(primitive instanceof Viewport.ShadedColumn column)) continue;
      var min = column.minimum();
      var max = column.maximum();
      x0 = Math.min(x0, firstCenter(min.x()));
      y0 = Math.min(y0, firstCenter(min.y()));
      z0 = Math.min(z0, firstCenter(min.z()));
      x1 = Math.max(x1, firstCenter(max.x()) - 1);
      y1 = Math.max(y1, firstCenter(max.y()) - 1);
      z1 = Math.max(z1, firstCenter(max.z()) - 1);
    }
    if (x0 > x1 || y0 > y1 || z0 > z1) return null;
    return new SliceSource.Extent(
        blockIndex(x0),
        blockIndex(y0),
        blockIndex(z0),
        blockIndex(x1),
        blockIndex(y1),
        blockIndex(z1));
  }

  private static int blockIndex(long value) {
    return Math.clamp(value, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  /// Installs the selected element's level zero handles on this pane.
  void handles(HandleLayer layer) {
    handles = layer;
  }

  /// Adds built-in authoring tool controls at the right of the single-row mode bar.
  public void toolControls(JComponent controls) {
    if (extraControls != null) header.remove(extraControls);
    extraControls = controls;
    header.add(controls);
    header.revalidate();
    header.repaint();
  }

  private static void addOverflowControls(JPopupMenu menu, java.awt.Component component) {
    if (component instanceof javax.swing.AbstractButton button) {
      var item = new javax.swing.JMenuItem(button.getText(), button.getIcon());
      item.setEnabled(button.isEnabled());
      item.setToolTipText(button.getToolTipText());
      item.addActionListener(event -> button.doClick());
      menu.add(item);
    } else if (component instanceof Container container) {
      for (var child : container.getComponents())
        if (child.isVisible()) addOverflowControls(menu, child);
    }
  }

  void drawing(boolean active) {
    slices.drawing(active);
    if (drawingActive == active) return;
    drawingActive = active;
    syncGripHint(showGripHint());
    refreshNoticeSlot();
    refreshEmptyState();
    sceneNumbers.revalidate();
    canvas.revalidate();
  }

  void prompt(org.assemblyengine.studio.tools.DrawingPrompt prompt, JComponent inset) {
    toolPrompt = prompt;
    canvas.add(prompt, javax.swing.JLayeredPane.PALETTE_LAYER);
    toolInset = inset;
    canvas.add(inset, javax.swing.JLayeredPane.PALETTE_LAYER);
  }

  void layoutDrawing() {
    syncGripHint((toolPrompt == null || !toolPrompt.isVisible()) && showGripHint());
    showReadout();
    canvas.revalidate();
    positionDrawingPrompt();
  }

  void drawingPromptPointer(MouseEvent event, boolean targetsCell) {
    if (!toolPrompt.isVisible()) return;
    toolPrompt.throughPointer(
        targetsCell
            ? SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), toolPrompt)
            : null);
  }

  boolean drawingPromptContains(java.awt.Component component, java.awt.Point point) {
    if (toolPrompt == null || !toolPrompt.isVisible()) return false;
    var local = SwingUtilities.convertPoint(component, point, toolPrompt);
    return toolPrompt.contains(local.x, local.y);
  }

  private int drawingPromptInset() {
    return toolPrompt != null && toolPrompt.isVisible() ? drawingPromptHeight : 0;
  }

  void positionDrawingPrompt() {
    if (toolPrompt == null || !toolPrompt.isVisible()) return;
    canvas.doLayout();
    canvas.repaint();
  }

  private void layoutDrawingInset(int promptHeight, int gap) {
    if (toolInset == null || !toolInset.isVisible()) return;
    var size = toolInset.getPreferredSize();
    int width = Math.min(size.width, canvas.getWidth() / 3);
    int lowerEdge = canvas.getHeight() - gap - promptHeight;
    int height = Math.min(size.height, Math.max(0, lowerEdge));
    toolInset.setBounds(canvas.getWidth() - gap - width, lowerEdge - height, width, height);
  }

  void drawingInsetVisible(boolean show) {
    if (toolInset.isVisible() == show) return;
    toolInset.setVisible(show);
    showReadout();
  }

  void drawingPointer(org.assemblyengine.studio.serve.Point point) {
    if (java.util.Objects.equals(drawingPointer, point)) return;
    drawingPointer = point;
    readoutCamera = null;
    showReadout();
  }

  /// The Y of the top solid cell of the loaded world in one column, or null when the 3D view holds
  /// no terrain there.
  public Integer surface(long x, long z) {
    return toolLayer == null ? null : toolLayer.surface(x, z);
  }

  void toolLayer(ToolLayer layer) {
    toolLayer = layer;
    handleReadoutChanged();
  }

  boolean hasToolSession() {
    return toolLayer != null && toolLayer.active();
  }

  public String previewGripUnavailable() {
    return handles == null ? "The preview is still opening." : handles.focusGripsUnavailable();
  }

  public String selectedGripUnavailable() {
    return handles != null && handles.hasHandles() ? null : "Select an editable box or point list.";
  }

  public void focusFirstGrip() {
    if (handles != null) handles.focusFirstGrip();
  }

  /// Gives the preview the keys the way a click on empty ground does: no grip is in key edit mode
  /// until Tab or Edit with keys picks one, so an arrow key never moves geometry by surprise.
  public void focusCanvasWithoutGrip() {
    if (handles != null) handles.enterCanvasFromOutline();
    else if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
      sliceView().requestFocusInWindow();
    else requestFocusInWindow();
  }

  void refreshHandleTraversal() {
    boolean drawingY = toolLayer != null && toolLayer.drawingYEntry();
    setFocusTraversalKeysEnabled(
        !drawingY
            && (mode != ViewMode.SCENE
                || (!hasToolSession() && (handles == null || !handles.hasEditableHandles()))));
    sliceView()
        .setFocusTraversalKeysEnabled(
            !drawingY
                && (slices.isPlanShowing()
                    || hasToolSession()
                    || handles == null
                    || !handles.hasEditableHandles()));
  }

  String toolHandleUnavailableReason(String id) {
    return toolLayer.unavailableReason(id);
  }

  void runToolHandleAction(String id) {
    toolLayer.run(id);
  }

  @Override
  protected void processMouseEvent(MouseEvent event) {
    trackScenePointer(event);
    if (elementPick != null) {
      if (event.getID() == MouseEvent.MOUSE_EXITED && mode == ViewMode.SCENE)
        elementPick.hover(null, null);
      super.processMouseEvent(event);
    } else if (hasToolSession()) {
      if (!toolLayer.mouse(event)) super.processMouseEvent(event);
    } else if (!shapeMouse(event)) super.processMouseEvent(event);
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    trackScenePointer(event);
    if (elementPick != null) {
      if (mode == ViewMode.SCENE && event.getID() == MouseEvent.MOUSE_MOVED)
        updateElementPickHover(event.getX(), event.getY());
      super.processMouseMotionEvent(event);
    } else if (hasToolSession()) {
      if (!toolLayer.mouse(event)) super.processMouseMotionEvent(event);
    } else if (!shapeMouse(event)) super.processMouseMotionEvent(event);
  }

  @Override
  protected boolean isPaintingOrigin() {
    return extensionOverlays.isActive()
        || tools != null && (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION);
  }

  @Override
  protected void paintChildren(Graphics graphics) {
    super.paintChildren(graphics);
    // The review's two views are the whole preview: the selected element's outline, grips and the
    // legend belong to the one scene, and drawn across two views they read as a single scene.
    if (comparison != null) {
      extensionOverlays.clearChrome((Graphics2D) graphics, getSize(), this::repaint);
      return;
    }
    if (mode == ViewMode.SCENE) {
      var g = (Graphics2D) graphics.create();
      try {
        var scene = canvas.getBounds();
        g.clip(scene);
        extensionOverlays.paint(g, camera, getWidth(), getHeight(), scene);
      } finally {
        g.dispose();
      }
    }
    if (comparison == null && mode == ViewMode.SCENE && failure == null && outlines.visible()) {
      var g = (Graphics2D) graphics.create();
      try {
        var scene = canvas.getBounds();
        var top = checkedBar.isVisible() ? checkedBar : sceneTools;
        if (top.isVisible()) {
          int contentY = SwingUtilities.convertPoint(top, 0, top.getHeight(), this).y;
          int trim = Math.max(0, contentY - scene.y);
          scene.y += trim;
          scene.height -= trim;
        }
        g.clip(scene);
        if (toolPrompt != null && toolPrompt.isVisible()) {
          var clip = new java.awt.geom.Area(scene);
          clip.subtract(
              new java.awt.geom.Area(
                  SwingUtilities.convertRectangle(canvas, toolPrompt.getBounds(), this)));
          g.clip(clip);
        }
        outlines.paintScene(g, camera, getWidth(), getHeight(), scene);
      } finally {
        g.dispose();
      }
    }
    boolean drawing = hasToolSession();
    if (drawing || handles != null && mode == ViewMode.SCENE) {
      var g = (Graphics2D) graphics.create();
      var bounds = canvas.getBounds();
      boolean prompt = toolPrompt != null && toolPrompt.isVisible();
      boolean inset = toolInset != null && toolInset.isVisible();
      if (prompt || inset) {
        var clip = new java.awt.geom.Area(bounds);
        if (prompt)
          clip.subtract(
              new java.awt.geom.Area(
                  SwingUtilities.convertRectangle(canvas, toolPrompt.getBounds(), this)));
        if (inset)
          clip.subtract(
              new java.awt.geom.Area(
                  SwingUtilities.convertRectangle(canvas, toolInset.getBounds(), this)));
        g.clip(clip);
      } else {
        g.clip(bounds);
      }
      if (drawing) toolLayer.paint(g);
      else handles.paint(g);
      g.dispose();
    }
    if (mode == ViewMode.SCENE && shownStop != null) {
      var g = (Graphics2D) graphics.create();
      try {
        g.clip(editBounds());
        outlines.paintStop(g, shownStop, camera, getWidth(), getHeight());
      } finally {
        g.dispose();
      }
    }
    if (mode == ViewMode.SCENE && elementPick != null && pickHoverCell != null) {
      var g = (Graphics2D) graphics.create();
      try {
        var clip = new java.awt.geom.Area(canvas.getBounds());
        if (pickBanner.isVisible())
          clip.subtract(
              new java.awt.geom.Area(
                  SwingUtilities.convertRectangle(canvas, pickBanner.getBounds(), this)));
        g.clip(clip);
        g.clip(editBounds());
        outlines.paintHoverCell(g, pickHoverCell, camera, getWidth(), getHeight());
      } finally {
        g.dispose();
      }
    }
    paintOverlayChrome((Graphics2D) graphics);
  }

  private void paintOverlayChrome(Graphics2D graphics) {
    boolean scene = mode == ViewMode.SCENE;
    boolean slice = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    var desired = new java.awt.Dimension();
    var key =
        slice && tools != null && sliceView().isVisible()
            ? slices.visibleLegend()
            : java.util.List.<Viewport.LegendEntry>of();
    ExtensionOverlayLayer.LegendNote legendNote = null;
    if ((scene || slice)
        && (!key.isEmpty() || (scene || !slices.isPlanShowing()) && extensionOverlays.hasKeys())) {
      var drawing = scene ? editBounds() : sliceView().drawingBounds();
      var shape = new java.awt.Rectangle(0, 0, -1, -1);
      if (scene ? comparison == null && failure == null : sliceView().hasOutlineInSlice())
        outlines.includeCurrentBounds(shape);
      if (handles != null && !hasToolSession()) handles.includePaintedBounds(shape);
      if (slice) {
        drawing = SwingUtilities.convertRectangle(sliceView(), drawing, this);
        shape = SwingUtilities.convertRectangle(sliceView(), shape, this);
      }
      var floating = new java.util.ArrayList<java.awt.Rectangle>(3);
      if (toolPrompt != null && toolPrompt.isVisible()) {
        floating.add(SwingUtilities.convertRectangle(canvas, toolPrompt.getBounds(), this));
      }
      if (toolInset != null && toolInset.isVisible())
        floating.add(SwingUtilities.convertRectangle(canvas, toolInset.getBounds(), this));
      if (gripHint.getParent() == canvas && gripHint.isVisible())
        floating.add(SwingUtilities.convertRectangle(canvas, gripHint.getBounds(), this));
      if (cameraHint.isVisible())
        floating.add(SwingUtilities.convertRectangle(canvas, cameraHint.getBounds(), this));
      var shelf = new java.awt.Rectangle();
      if (overlayShelf.isVisible() && statusRow.getParent().isVisible())
        shelf = SwingUtilities.convertRectangle(statusRow, overlayShelf.getBounds(), this);
      desired =
          extensionOverlays.paintChrome(
              graphics,
              drawing,
              shape,
              floating,
              shelf,
              getSize(),
              key,
              tools != null,
              scene || !slices.isPlanShowing(),
              this::repaint);
      legendNote = extensionOverlays.legendNote();
    } else extensionOverlays.clearChrome(graphics, getSize(), this::repaint);
    if (legendNote != null) {
      var hit = SwingUtilities.convertRectangle(this, legendNote.bounds(), canvas);
      boolean floatingNote = hit.intersects(new java.awt.Rectangle(canvas.getSize()));
      if (floatingNote) {
        legendTooltip.setBounds(hit);
        if (!Objects.equals(legendTooltip.getToolTipText(), legendNote.text()))
          legendTooltip.setToolTipText(legendNote.text());
      }
      legendTooltip.setVisible(floatingNote);
      setLegendShelfTooltip(floatingNote ? null : legendNote.text());
    } else {
      legendTooltip.setVisible(false);
      setLegendShelfTooltip(null);
    }
    boolean showShelf = desired.width > 0;
    if (overlayShelf.isVisible() != showShelf
        || (showShelf && !desired.equals(overlayShelf.getPreferredSize()))) {
      overlayShelf.setPreferredSize(desired);
      overlayShelf.setVisible(showShelf);
      revalidate();
      repaint();
    }
  }

  private void setLegendShelfTooltip(String text) {
    if (!Objects.equals(overlayShelf.getToolTipText(), text)) overlayShelf.setToolTipText(text);
  }

  // ---- pointer, from CameraMouse ----

  @Override
  public void pan(double dx, double dy) {
    double height = Math.max(1, getHeight());
    // The world follows the pointer, so the target slides the other way on x.
    setCamera(camera.pan(-dx / height, dy / height));
  }

  @Override
  public void orbit(double yaw, double pitch) {
    setCamera(camera.orbit(yaw, pitch));
    cameraControlUsed();
  }

  @Override
  public void focus() {
    requestFocusInWindow();
  }

  @Override
  public void click(int x, int y) {
    if ((elementPick == null && scenePick == null && pickClaims.isEmpty())
        || getWidth() <= 0
        || getHeight() <= 0) return;
    if (toolPrompt != null
        && toolPrompt.isVisible()
        && SwingUtilities.convertRectangle(canvas, toolPrompt.getBounds(), this).contains(x, y))
      return;
    var ray = rayAt(x, y);
    var picking = elementPick;
    if (picking != null) {
      var cell = sceneElementAt.apply(ray).orElse(null);
      if (cell != null)
        for (var name : cell.elements())
          if (picking.accepts.test(name)) {
            picking.choose(name);
            break;
          }
      return;
    }
    for (var claim : pickClaims) if (claim.test(ray)) return;
    if (scenePick != null)
      scenePick.accept(ray, !hasToolSession() && outlines.protectsScene(x, y, ray));
  }

  private Ray rayAt(int x, int y) {
    // Pixel centres make the middle of a one pixel wide view the middle of the view.
    double ndcX = 2 * (x + 0.5) / getWidth() - 1;
    double ndcY = 1 - 2 * (y + 0.5) / getHeight();
    return camera.rayThrough(ndcX, ndcY, (double) getWidth() / getHeight());
  }

  private void updateElementPickHover(int x, int y) {
    var current = elementPick;
    if (current == null) return;
    if (!editBounds().contains(x, y)) {
      current.hover(null, null);
      return;
    }
    var cell = sceneElementAt.apply(rayAt(x, y)).orElse(null);
    var name =
        cell == null
            ? null
            : cell.elements().stream().filter(current.accepts).findFirst().orElse(null);
    current.hover(name, name == null ? null : cell);
  }

  // ---- render thread hand-off ----

  private RenderThread.Params params() {
    double scale = 1;
    var configuration = getGraphicsConfiguration();
    if (configuration != null) scale = configuration.getDefaultTransform().getScaleX();
    Color background = StudioTheme.color("surface-canvas");
    return new RenderThread.Params(
        camera,
        cutLevel,
        (int) Math.round(getWidth() * scale),
        (int) Math.round(getHeight() * scale),
        (float) scale,
        background.getRed() / 255f,
        background.getGreen() / 255f,
        background.getBlue() / 255f,
        seeThrough ? SEE_THROUGH_RADIUS : 0f,
        MarkStyle.fromTheme());
  }

  private void push() {
    var running = thread;
    if (running != null) running.update(params());
  }

  /// Receives frames on the render thread.
  private final class FrameSink implements RenderThread.Sink {
    @Override
    public void frame(RenderThread.Frame frame) {
      var running = thread;
      if (closed || running == null) return;
      var replaced = latest.getAndSet(frame);
      if (replaced != null) running.release(replaced);
      if (frame.isEmpty() != sceneEmpty) {
        sceneEmpty = frame.isEmpty();
        SwingUtilities.invokeLater(View3dPane.this::refreshEmptyState);
      }
      repaint();
    }

    @Override
    public void failed(Throwable cause) {
      SwingUtilities.invokeLater(() -> fail(cause));
    }
  }

  private void fail(Throwable cause) {
    if (closed) return;
    thread = null;
    failure = cause.toString();
    graphicsProblem =
        new TileStreamer.PreviewProgress("Could not start 3D graphics.", 0, 0, failure, null, null);
    showEmptyReason("Switch to Top to inspect the design without 3D graphics.");
    refreshPreviewProgress();
    emptyTitle.setText("3D view unavailable");
    emptyAction.setText("Show Top");
    emptyAction.getAccessibleContext().setAccessibleName("Show Top");
    emptyAction.putClientProperty("studio.actionId", "scene.mode-plan");
    emptyCallback =
        () -> {
          if (actions != null) MenuBars.dispatch(actions, "scene.mode-plan");
          else setMode(ViewMode.PLAN);
        };
    emptyAction.setVisible(true);
    siteOpening(null, false, 0, 0);
  }

  private void refreshEmptyState() {
    boolean holding = updating && shown != null && !shown.isEmpty();
    boolean blank =
        failure != null
            || (previewProgress == null
                && !outlines.visible()
                && !drawingActive
                && !holding
                && (waitingForScene || sceneEmpty));
    var cards = opening.getParent();
    boolean showOpening =
        openingRequested
            || (opening.isVisible() && !waitingForScene && sceneEmpty && failure == null);
    String card =
        showOpening
            ? "opening"
            : engineStartingSlowly && actions != null && failure == null ? "slow-engine" : "empty";
    boolean offSite = !blank && SITE_OUT_OF_VIEW.equals(outOfViewName);
    if (offSite) card = "off-site";
    ((CardLayout) cards.getLayout()).show(cards, card);
    cards.setVisible(blank || offSite);
    boolean wasEmpty = emptyState.isVisible();
    emptyState.setVisible(blank && "empty".equals(card));
    // While the empty state shows, the view cannot tell where anything is, so the notice is read
    // again once it goes: a new element marked meanwhile would otherwise never be named.
    if (wasEmpty != emptyState.isVisible()) SwingUtilities.invokeLater(this::refreshOutOfView);
    refreshSceneCaption();
    sceneTools.setVisible(actions != null && failure == null && (!blank || outlines.available()));
    syncBadge();
    syncReadoutVisibility();
    syncCameraHint();
    repaint();
  }

  private void openEngineDetails() {
    if (actions != null) MenuBars.dispatch(actions, "engine.details");
  }

  static EmptyState slowEngineLink(Runnable openDetails) {
    var link = Buttons.link(DesignState.SLOW_ENGINE_START, Buttons.Height.COMPACT);
    link.putClientProperty("studio.actionId", "engine.details");
    link.setToolTipText("Show engine details");
    link.getAccessibleContext().setAccessibleDescription("Show engine details");
    link.addActionListener(event -> openDetails.run());
    return new EmptyState("engine", link);
  }

  private void showEmptyReason(String text) {
    emptyText.setText(text);
    emptyText.setVisible(text != null && !text.isEmpty());
  }

  private static JLabel coordinateValue() {
    var value = Ui.small("", "text-secondary");
    value.setFont(StudioTheme.font("numeric"));
    return value;
  }

  /// Shows or hides the Y of the coordinates with the space before it, so X and Z stand together
  /// when far ground has no level to give.
  private void showLevel(boolean shown) {
    var axis = yValue.getParent();
    var row = axis.getParent();
    axis.setVisible(shown);
    for (int at = 1; at < row.getComponentCount(); at++)
      if (row.getComponent(at) == axis) row.getComponent(at - 1).setVisible(shown);
  }

  private static JPanel axis(String name, String token, JLabel value) {
    var label = Ui.small(name, token);
    label.setFont(StudioTheme.font("numeric"));
    return Ui.row(StudioTheme.px("space-2"), label, value);
  }

  private void syncReadoutVisibility() {
    statusRow
        .getParent()
        .setVisible(
            mode != ViewMode.RENDER
                && (tools == null
                    || noticeSlot.getComponentCount() == 0
                    || noteStandsUnderReadout())
                && !(mode == ViewMode.SCENE
                    && opening.getParent().isVisible()
                    && opening.isVisible()));
    noticeBar.setVisible(showNoticeBar());
    refreshSolveNotice();
  }

  private void syncGripHint(boolean eligible) {
    boolean showHint = eligible && !usedGripKeys && (toolPrompt == null || !toolPrompt.isVisible());
    if (gripHint.isVisible() != showHint) {
      gripHint.setVisible(showHint);
      canvas.revalidate();
      canvas.repaint();
    }
    syncCameraHint();
  }

  private void showReadout() {
    boolean canEdit = showGripHint();
    boolean leads = noticeLeads();
    String grip = canEdit && !leads ? handles.focusedReadout() : "";
    if (!grip.isEmpty()) usedGripKeys = true;
    syncGripHint(canEdit);
    boolean showGrip = !grip.isEmpty();
    if (!grip.equals(gripReadout.getText())) gripReadout.setText(grip);
    ((CardLayout) readoutCard.getLayout()).show(readoutCard, showGrip ? "grip" : "regular");
    boolean scene = mode == ViewMode.SCENE;
    coordinates.setVisible(
        !showGrip
            && (scene
                || (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
                    && drawingPointer != null));
    coordinateMode.setVisible(scene);
    boolean pointing = scene && pointed != null && drawingPointer == null;
    if (!pointing) showLevel(true);
    String coordinateName = pointing ? "Pointer" : "3D";
    if (!coordinateName.equals(coordinateMode.getText())) coordinateMode.setText(coordinateName);
    syncReadoutVisibility();
    readoutParts =
        switch (mode) {
          case SCENE -> sceneNote();
          case PLAN, ELEVATION -> sliceReadout();
          case RENDER -> new String[] {"Render: saved images for the selected plan."};
          case PROFILE -> {
            int lineCount = profile.series().size();
            String description =
                profile.showsEmpty()
                    ? "No profile lines."
                    : lineCount == 1 ? "1 profile line." : lineCount + " profile lines.";
            yield new String[] {description, notice};
          }
        };
    if (leads) {
      var first = new java.util.ArrayList<String>(List.of(notice));
      for (var part : readoutParts) if (!part.equals(notice)) first.add(part);
      readoutParts = first.toArray(String[]::new);
    }
    String note = join(readoutParts);
    if (drawingPointer != null && (scene || mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)) {
      xValue.setText(Long.toString(drawingPointer.x()));
      yValue.setText(Long.toString(drawingPointer.y()));
      zValue.setText(Long.toString(drawingPointer.z()));
      readoutCamera = null;
    } else if (pointing) {
      showLevel(pointed.exact());
      xValue.setText(Long.toString(pointed.cell().x()));
      yValue.setText(Long.toString(pointed.cell().y()));
      zValue.setText(Long.toString(pointed.cell().z()));
      readoutCamera = null;
    } else if (scene && camera != readoutCamera) {
      readoutCamera = camera;
      xValue.setText(String.format(Locale.ROOT, "%.1f", camera.x()));
      yValue.setText(String.format(Locale.ROOT, "%.1f", camera.y()));
      zValue.setText(String.format(Locale.ROOT, "%.1f", camera.z()));
      distance.setText("Distance " + Math.round(camera.distance()));
    }
    readoutText =
        showGrip
            ? join(grip, note)
            : scene
                ? join(
                    coordinateName
                        + " X "
                        + xValue.getText()
                        + (yValue.getParent().isVisible() ? " Y " + yValue.getText() : "")
                        + " Z "
                        + zValue.getText(),
                    distance.getText(),
                    note)
                : note;
    // Before the first dock layout the label has no width, not an instruction to erase its text.
    // Publish the complete account now; layout fits it to the measured space when there is one.
    if (sceneNumbers.getWidth() == 0) readout.setText(note);
    else {
      fitReadout();
      sceneNumbers.revalidate();
    }
    String details = readoutText;
    sceneNumbers.setToolTipText(details);
    readout.setToolTipText(details);
    gripReadout.setToolTipText(details);
    gripReadout.getAccessibleContext().setAccessibleName(grip);
    readoutCard.revalidate();
    sceneNumbers.getAccessibleContext().setAccessibleName(details);
  }

  /// Keep complete phrases. The full readout remains available to assistive technology and on
  /// hover.
  private void fitReadout() {
    var metrics = readout.getFontMetrics(readout.getFont());
    int available = readout.getWidth();
    if (noticeLeads() && metrics.stringWidth(notice) > available) {
      // Keep the important notice first even when the label has to clip it.
      readout.setText(notice);
      return;
    }
    int gap = metrics.stringWidth("   ");
    var line = new StringBuilder();
    boolean overflow = false;
    for (String part : readoutParts) {
      if (part.isEmpty()) continue;
      int width = metrics.stringWidth(part);
      if (width > available) {
        overflow = true;
        continue;
      }
      if (!line.isEmpty()) line.append("   ");
      line.append(part);
      available -= width + gap;
    }
    String visible = line.toString();
    if (visible.isEmpty() && overflow && metrics.stringWidth("Details") <= readout.getWidth()) {
      visible = "Details";
    }
    if (!visible.equals(readout.getText())) readout.setText(visible);
  }

  private String[] sceneNote() {
    return new String[] {
      drawingPointer == null ? pointedNote() : "",
      pickNote,
      designNote,
      layerNote,
      notice,
      cutLevel == RenderThread.NO_CUT ? "" : "3D cutaway: Y " + cutLevel,
      seeThrough
          ? "Terrain within " + (int) SEE_THROUGH_RADIUS + " blocks is partly transparent."
          : ""
    };
  }

  // The slices show the cells the camera has brought in, without the 3D layers and cut readout.
  private String[] sliceReadout() {
    boolean plannedCell = slices.isPlanShowing() && slices.view().selectedPlanCell() != null;
    return new String[] {
      plannedCell ? pickNote : "",
      drawingPointer == null ? hoverNote : "",
      drawingPointer == null ? pointedNote() : "",
      sliceNote,
      notice,
      designNote,
      plannedCell ? "" : pickNote
    };
  }

  private boolean showGripHint() {
    return !drawingActive
        && (mode == ViewMode.SCENE || mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
        && framedShape != null
        && handles != null
        && handles.hasVisibleHandles()
        && !hasToolSession()
        && !slices.isPlanShowing();
  }

  private int shapeHandleCount() {
    return handles == null ? 0 : handles.accessibleHandleCount();
  }

  private int accessibleGripCount() {
    return shapeHandleCount() + (toolLayer == null ? 0 : toolLayer.accessibleHandleCount());
  }

  private boolean toolGripOrdinal(int ordinal) {
    return ordinal >= shapeHandleCount();
  }

  private int accessibleGripIndex(int ordinal) {
    if (ordinal < 0) return -1;
    int shapes = shapeHandleCount();
    return ordinal < shapes
        ? handles.accessibleHandleIndex(ordinal)
        : toolLayer == null ? -1 : toolLayer.accessibleHandleIndex(ordinal - shapes);
  }

  private String accessibleGripName(int ordinal) {
    int index = accessibleGripIndex(ordinal);
    if (index < 0) return "";
    return toolGripOrdinal(ordinal)
        ? toolLayer.accessibleHandleName(index)
        : handles.accessibleHandleName(index);
  }

  private String accessibleGripValue(int ordinal) {
    int index = accessibleGripIndex(ordinal);
    if (index < 0) return "";
    return toolGripOrdinal(ordinal)
        ? toolLayer.accessibleHandleValue(index)
        : handles.accessibleHandleValue(index);
  }

  private String accessibleGripDescription(int ordinal) {
    int index = accessibleGripIndex(ordinal);
    if (index < 0) return "";
    return toolGripOrdinal(ordinal)
        ? toolLayer.accessibleHandleDescription(index)
        : handles.accessibleHandleDescription(index);
  }

  private String accessibleGripUnavailableReason(int ordinal) {
    int index = accessibleGripIndex(ordinal);
    if (index < 0) return "This handle is not visible in the current view.";
    return toolGripOrdinal(ordinal)
        ? toolLayer.accessibleHandleUnavailableReason(index)
        : handles.accessibleHandleUnavailableReason(index);
  }

  private boolean accessibleGripFocused(int ordinal) {
    int index = accessibleGripIndex(ordinal);
    if (index < 0) return false;
    return toolGripOrdinal(ordinal)
        ? toolLayer.accessibleHandleFocused(index)
        : handles.accessibleHandleFocused(index);
  }

  private void focusAccessibleGrip(int ordinal) {
    int index = accessibleGripIndex(ordinal);
    if (index < 0) return;
    if (toolGripOrdinal(ordinal)) toolLayer.focusAccessibleHandle(index);
    else handles.focusAccessibleHandle(index);
  }

  protected class AccessibleView3dPane extends AccessibleJPanel {
    private final List<AccessibleGrip> grips = new ArrayList<>();
    private int previousHandleCount = handleCount();

    private int handleCount() {
      return View3dPane.this.accessibleGripCount();
    }

    void gripsChanged() {
      int next = handleCount();
      if (next != previousHandleCount) {
        firePropertyChange(AccessibleContext.ACCESSIBLE_CHILD_PROPERTY, previousHandleCount, next);
        previousHandleCount = next;
      }
      for (int index = 0; index < Math.min(next, grips.size()); index++)
        grips.get(index).context.changed();
    }

    @Override
    public int getAccessibleChildrenCount() {
      return super.getAccessibleChildrenCount() + handleCount();
    }

    @Override
    public Accessible getAccessibleChild(int index) {
      int ordinaryChildren = super.getAccessibleChildrenCount();
      if (index < ordinaryChildren) return super.getAccessibleChild(index);
      int ordinal = index - ordinaryChildren;
      if (ordinal < 0 || ordinal >= handleCount()) return null;
      while (grips.size() <= ordinal) grips.add(new AccessibleGrip(grips.size()));
      return grips.get(ordinal);
    }
  }

  private final class AccessibleGrip implements Accessible {
    private final GripContext context;

    AccessibleGrip(int ordinal) {
      context = new GripContext(ordinal);
      context.setAccessibleParent(View3dPane.this);
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      return context;
    }
  }

  private final class GripContext extends AccessibleContext {
    private final int ordinal;

    GripContext(int ordinal) {
      this.ordinal = ordinal;
    }

    private int handleIndex() {
      return View3dPane.this.accessibleGripIndex(ordinal);
    }

    @Override
    public String getAccessibleName() {
      int index = handleIndex();
      return index < 0
          ? "Handle"
          : View3dPane.this.accessibleGripName(ordinal)
              + ": "
              + View3dPane.this.accessibleGripValue(ordinal);
    }

    @Override
    public String getAccessibleDescription() {
      return View3dPane.this.accessibleGripDescription(ordinal);
    }

    @Override
    public AccessibleRole getAccessibleRole() {
      return AccessibleRole.PUSH_BUTTON;
    }

    @Override
    public AccessibleStateSet getAccessibleStateSet() {
      var states = new AccessibleStateSet();
      states.add(AccessibleState.FOCUSABLE);
      int index = handleIndex();
      if (index >= 0) {
        states.add(AccessibleState.VISIBLE);
        if (View3dPane.this.accessibleGripUnavailableReason(ordinal) == null)
          states.add(AccessibleState.ENABLED);
        if (View3dPane.this.accessibleGripFocused(ordinal)) states.add(AccessibleState.FOCUSED);
      }
      return states;
    }

    @Override
    public int getAccessibleIndexInParent() {
      return View3dPane.this.getAccessibleContext().getAccessibleChildrenCount()
          - View3dPane.this.accessibleGripCount()
          + ordinal;
    }

    @Override
    public int getAccessibleChildrenCount() {
      return 0;
    }

    @Override
    public Accessible getAccessibleChild(int index) {
      return null;
    }

    @Override
    public java.util.Locale getLocale() {
      return View3dPane.this.getLocale();
    }

    @Override
    public AccessibleAction getAccessibleAction() {
      return new AccessibleAction() {
        @Override
        public int getAccessibleActionCount() {
          return handleIndex() < 0 ? 0 : 1;
        }

        @Override
        public String getAccessibleActionDescription(int index) {
          return index == 0 && handleIndex() >= 0 ? "Focus handle" : null;
        }

        @Override
        public boolean doAccessibleAction(int index) {
          if (index != 0 || handleIndex() < 0) return false;
          View3dPane.this.focusAccessibleGrip(ordinal);
          return true;
        }
      };
    }

    void changed() {
      firePropertyChange(AccessibleContext.ACCESSIBLE_NAME_PROPERTY, null, getAccessibleName());
      firePropertyChange(
          AccessibleContext.ACCESSIBLE_DESCRIPTION_PROPERTY, null, getAccessibleDescription());
      firePropertyChange(
          AccessibleContext.ACCESSIBLE_STATE_PROPERTY, null, getAccessibleStateSet());
    }
  }

  private static String join(String... parts) {
    var text = new StringBuilder();
    for (var part : parts) {
      if (part == null || part.isEmpty()) continue;
      if (!text.isEmpty()) text.append("   ");
      text.append(part);
    }
    return text.toString();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    // Leave the newest frame in its mailbox while holding. The producer recycles superseded
    // frames, and completion can consume the newest one without a black intermediate paint.
    var fresh = updating && shown != null && !shown.isEmpty() ? null : latest.getAndSet(null);
    if (fresh != null) {
      var running = thread;
      if (shown != null && running != null) running.release(shown);
      shown = fresh;
    }
    if (mode != ViewMode.SCENE || shown == null || shown.isEmpty()) return;
    var g = (Graphics2D) graphics.create();
    // When a frame is smaller than the pane, as it is for a moment after a resize, pixels are
    // enlarged as they are. Smoothing them cost 28 ms a paint in the renderer spike.
    g.setRenderingHint(
        RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
    if (toolPrompt != null && toolPrompt.isVisible()) {
      var clip = new java.awt.geom.Area(new java.awt.Rectangle(0, 0, getWidth(), getHeight()));
      clip.subtract(
          new java.awt.geom.Area(
              SwingUtilities.convertRectangle(canvas, toolPrompt.getBounds(), this)));
      g.clip(clip);
    }
    g.drawImage(shown.image(), 0, 0, getWidth(), getHeight(), null);
    g.dispose();
  }

  private static SliceSource.Extent union(SliceSource.Extent a, SliceSource.Extent b) {
    if (a == null) return b;
    return new SliceSource.Extent(
        Math.min(a.minX(), b.minX()),
        Math.min(a.minY(), b.minY()),
        Math.min(a.minZ(), b.minZ()),
        Math.max(a.maxX(), b.maxX()),
        Math.max(a.maxY(), b.maxY()),
        Math.max(a.maxZ(), b.maxZ()));
  }
}
