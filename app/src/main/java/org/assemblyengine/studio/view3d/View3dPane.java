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
import java.awt.geom.Area;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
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
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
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
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.ui.StudioLayers;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;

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
  // The message sits where the scene would be so it stays visible when the view is blank.
  private final JButton offSiteAction =
      Buttons.secondary(Actions.get("view.zoom-reset").name(), Buttons.Height.COMPACT);
  private final EmptyState offSiteState =
      new EmptyState("axes", Ui.title(SITE_OUT_OF_VIEW), null, offSiteAction);
  private final PreviewNotices previewNotices;
  private final NewElementsNotice newElementsNotice =
      new NewElementsNotice(
          () -> dispatchPreviewAction("view.show-new-elements", this::showNewElements),
          () -> dispatchPreviewAction("view.dismiss-new-elements", this::dismissNewElements));
  private boolean selectedHasNoSolve;
  private boolean siteOutOfView;
  private int sightRechecks;
  private final Timer sightRecheck = sightRecheck();
  private String leadingNotice;
  private final Timer leadingNoticeTimer = leadingNoticeTimer();

  private Timer sightRecheck() {
    var timer = new Timer(200, event -> refreshOutOfView());
    timer.setRepeats(false);
    return timer;
  }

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
  private final JLabel outlineSetupNotice = Ui.small(null, "text-secondary");
  private final JLabel checkedCaption = olderCellsCaption();
  // A warning background keeps the caption readable over any scene. When a check blocks the
  // preview from updating, the link leads to its findings.
  private final JButton checkedSource = Buttons.link("Show finding", Buttons.Height.COMPACT);
  private final JPanel checkedBar = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
  private final AtomicBoolean captionQueued = new AtomicBoolean();
  private final GroundPaths groundPaths = new GroundPaths();
  private final OutlineLayer outlines = new OutlineLayer();
  private final ViewSelection selection = new ViewSelection(outlines);
  private Runnable disconnectShapes = () -> {};

  void bindShapes(ElementShapes shapes) {
    selection.bindShapes(shapes);
    outlines.bind(shapes);
    outlines.redrawing = () -> toolLayer != null && toolLayer.redrawingShape();
    outlines.labelObstacles = this::outlineLabelObstacles;
    outlines.focusCanvas = () -> handles.enterCanvasFromOutline();
    disconnectShapes =
        shapes.listen((model, source) -> {
          boolean changed = selection.shapeChanged(model.currentShape().orElse(null));
          if (source == model) outlines.rebuild();
          if (changed || source == model) {
            refreshSelectionBounds();
            extensionOverlays.invalidate();
          }
          repaint();
        });
    slices.view().shapeMouse(event -> !hasToolSession() && shapeMouse(event));
    slices.paintHandles(g -> {
      if (!hasToolSession() && handles != null) handles.paint(g);
    });
  }

  private boolean shapeMouse(MouseEvent event) {
    if (elementPicker.isActive()) return false;
    if (mode != ViewMode.SCENE && event.getComponent() != sliceView()) return false;
    if (comparison != null) return false;
    if (handles != null && handles.mouse(event)) return true;
    boolean showsOutline =
        mode == ViewMode.SCENE ? outlines.hasSceneGeometry() : sliceView().hasOutlineInSlice();
    return showsOutline && outlines.mouse(event);
  }

  void selectElementName(String name) {
    outlines.select(name);
  }

  private void refreshSelectionBounds() {
    slices.selectionBounds(selection.sliceFrame());
    refreshEmptyState();
    refreshOutOfView();
  }

  /// The cached display elevation of a horizontal path at its tracked center column. Empty while
  /// sampling or when the resident world has no whole-block face there. EDT only.
  public OptionalLong footprintHeight(ElementShapes.Shape shape) {
    return groundPaths.height(shape);
  }

  private void groundPathsChanged() {
    // Recompute the fit and slice inputs without running the initial framing workflow.
    outlines.groundChanged();
    retireFirstGroundedFrame();
    elementPicker.clearTarget();
    refreshSelectionBounds();
    if (handles != null) handles.groundPathChanged();
    if (toolLayer != null) toolLayer.groundPathsChanged();
    repaint();
  }

  /// The visible 3D scene in pane coordinates. The projection and rays still use the full pane, so
  /// the drawing prompt can change height without shifting the world under the pointer.
  public Rectangle editBounds() {
    var bounds = sceneBounds();
    if (drawingPromptInset() > 0) {
      int promptTop = canvas.getY() + toolPrompt.getY();
      bounds.height = Math.clamp(promptTop - bounds.y, 0, bounds.height);
    }
    return bounds;
  }

  private Rectangle sceneBounds() {
    var bounds = canvas.getBounds();
    bounds.width = Math.max(0, Math.min(bounds.width, getWidth() - bounds.x));
    bounds.height = Math.max(0, Math.min(bounds.height, getHeight() - bounds.y));
    // BorderLayout reserves the header's preferred height. Its children may still have bounds
    // from the previous size while the pane lays out.
    int top = Math.min(bounds.height, sceneHeader.getPreferredSize().height);
    bounds.y += top;
    bounds.height -= top;
    return bounds;
  }

  private void frameSelection(SliceSource.Extent box) {
    frameSelection(box, false);
  }

  /// @param evenInside whether to bring an element closer even if it fits in the current frame
  private void frameSelection(SliceSource.Extent box, boolean evenInside) {
    var framing = sceneProjection().frameClipped(box, StudioTheme.px("space-8"), evenInside);
    if (framing != null) moveTo(framing);
  }

  /// Frames a finding with the same surrounding context as a selected shape.
  public void frameFinding(SliceSource.Extent bounds) {
    int w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0) return;
    var area = editBounds();
    if (area.isEmpty()) area = new Rectangle(0, 0, w, h);
    var fitted =
        new SceneProjection(camera, w, h, area)
            .frameCentered(ViewSelection.withContext(bounds), StudioTheme.px("space-8"));
    if (fitted != null) moveTo(fitted);
  }

  private SceneProjection sceneProjection() {
    return new SceneProjection(camera, getWidth(), getHeight(), editBounds());
  }

  /// The design's first frame as [#frameFirstScene] placed it, or null before it is placed, and the
  /// box it fits.
  private Camera firstFrame;

  private SliceSource.Extent firstFrameBox;

  // Only a declaration publication can offer a footprint for the automatic design frame.
  // A resident tile can resolve or replace its display plane after the builder has a view.
  private SliceSource.Extent firstGroundedFrame;

  private void retireFirstGroundedFrame() {
    if (firstGroundedFrame != null && !firstGroundedFrame.equals(outlines.groundedFramingExtent()))
      firstGroundedFrame = null;
  }

  /// Refits only when a smaller layout clips the initial frame and the builder has not moved the
  /// camera. A wider pane or a design change keeps the current frame.
  private void refitFirstFrame() {
    if (firstFrame == null
        || !sceneArrived
        || cameraMoved
        || mode != ViewMode.SCENE
        || !firstFrame.equals(camera)) return;
    var box = firstSceneBox();
    if (box == null
        || !box.equals(firstFrameBox)
        || siteFrameProjection(camera).fits(box, StudioTheme.px("space-8"))) return;
    placeFirstFrame(box);
  }

  /// The box the design's first frame fits: the design, down to the ground when it is known.
  private SliceSource.Extent firstSceneBox() {
    return SlicePane.union(designWithGround(outlines.authoredFramingExtent()), firstGroundedFrame);
  }

  private SliceSource.Extent designWithGround(SliceSource.Extent box) {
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
    if (box != null) placeFirstFrame(box);
  }

  private void placeFirstFrame(SliceSource.Extent box) {
    var fitted = fitSiteFrame(box);
    if (fitted == null) return;
    sceneArrived = true;
    if (frame(fitted, true)) {
      firstFrame = fitted;
      firstFrameBox = box;
    }
  }

  /// A site frame from the present direction, or null while the pane has no room for it.
  private Camera fitSiteFrame(SliceSource.Extent box) {
    return fitSiteFrame(camera, box);
  }

  /// As [#fitSiteFrame(SliceSource.Extent)], from the direction of `from`.
  private Camera fitSiteFrame(Camera from, SliceSource.Extent box) {
    return siteFrameProjection(from).frameCentered(box, StudioTheme.px("space-8"));
  }

  private SceneProjection siteFrameProjection(Camera from) {
    // The site frame also becomes the reset pose, so fit it to the persistent preview chrome.
    return new SceneProjection(from, getWidth(), getHeight(), sceneBounds());
  }

  /// The site's area at its ground, which the first view of a site with no design shows, or null
  /// while no view of a site with no design has been framed.
  private SliceSource.Extent groundBox;

  /// The frame of [#groundBox] as it was placed, while it may be fitted again, and whether it was
  /// fitted to the pane rather than placed before the pane had a size.
  private Camera groundFrame;

  private boolean groundFitted;

  /// Fits the ground of a site with no design into the unobstructed part of the pane.
  private void frameGround(Camera rough) {
    var fitted = mode == ViewMode.SCENE ? fitSiteFrame(groundBox) : null;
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
    if (groundFitted && siteFrameProjection(camera).fits(groundBox, StudioTheme.px("space-8")))
      return;
    var fitted = fitSiteFrame(groundBox);
    if (fitted != null && frame(fitted, true)) {
      groundFrame = fitted;
      groundFitted = true;
    }
  }

  private DeclaredGeometry declaredGeometry;
  private boolean olderBinding;
  private DesignState.Facts designBase;
  private final JLabel updateBadge = Ui.small("Updating", "accent-text");
  private final JPanel sceneHeader = new StudioPanel(new BorderLayout());
  private final JPanel sceneTools = new StudioPanel(new BorderLayout());
  private boolean updating;
  private boolean engineStarting;
  private boolean engineStartingSlowly;
  private final WorldSlices terrain;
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
          if (gripReadout.isVisible() || footprintReadout()) {
            coordinates.setVisible(false);
            distance.setVisible(false);
            super.doLayout();
            readoutCard.doLayout();
            return;
          }
          boolean scene = mode == ViewMode.SCENE;
          // The cell under the pointer is what the builder asked for by pointing, so its
          // coordinates keep their place and the notes take what is left.
          boolean pointing = scene && pointed != null && drawingPointer == null;
          int gap = ((BorderLayout) getLayout()).getHgap();
          int noteWidth = firstReadoutWidth(gap);
          int available = pointing ? getWidth() : getWidth() - noteWidth;
          int coords = coordinates.getPreferredSize().width;
          coordinates.setVisible((scene || drawingPointer != null) && coords <= available);
          if (coordinates.isVisible()) available -= coords + gap;
          if (pointing) available -= noteWidth;
          distance.setVisible(scene && distance.getPreferredSize().width + gap <= available);
          super.doLayout();
          readoutCard.doLayout();
          if (getWidth() > 0) fitReadout();
        }

        private int firstReadoutWidth(int gap) {
          for (var part : readoutParts)
            if (!part.isEmpty())
              return readout.getFontMetrics(readout.getFont()).stringWidth(part) + gap;
          return 0;
        }
      };
  private final JPanel statusRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
  private final JPanel overlayShelf = new StudioPanel();
  private Camera readoutCamera;
  private String readoutText;
  private String footprintStatus;
  private String[] readoutParts = {};
  private Consumer<JPopupMenu> dockOptions;
  private final Runnable unsubscribeTheme;
  private final JPanel center = new StudioPanel(new CardLayout());
  private org.assemblyengine.studio.tools.DrawingPrompt toolPrompt;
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
    Optional<Pointed> find(BooleanSupplier cancelled);
  }

  private Function<Ray, PointerPick> sceneCellAt;
  // One thread, so picks never pile up beside each other. A pick that is no longer wanted is
  // cancelled, and ends at its next tile.
  private final ExecutorService pointerPickWorker =
      Executors.newSingleThreadExecutor(task -> {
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
  // Keep the copy position on exit. Its view identifies which scene changes can retire it.
  private org.assemblyengine.studio.serve.Point lastPointed;
  private ViewMode lastPointedMode;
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
          center.setBounds(0, 0, getWidth(), getHeight());
          int left =
              (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
                  ? sliceView().drawingBounds().x
                  : 0;
          if (toolPrompt != null && toolPrompt.isVisible())
            toolPrompt.setBounds(0, getHeight() - promptHeight, available, promptHeight);
          int top = canvasContentTop() + gap;
          if (pickBanner.isVisible()) {
            var size = pickBanner.getPreferredSize();
            int width = Math.min(size.width, Math.max(0, available - left - 2 * gap));
            int height = Math.min(size.height, Math.max(0, getHeight() - top - gap));
            int x = left + (getWidth() - left - width) / 2;
            pickBanner.setBounds(x, top, width, height);
            top += height + gap;
          }
          if (newElementsNotice.isVisible()) {
            newElementsNotice.place(left, getWidth(), gap, top);
            top += newElementsNotice.getHeight() + gap;
          }
          layoutHint(left, top, gap);
          layoutDrawingInset(promptHeight, gap);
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
  private Consumer<DeclarationPick> declarationPick;
  private final List<Predicate<Ray>> pickClaims = new CopyOnWriteArrayList<>();
  private Supplier<List<String>> sceneElementNames = List::of;
  private Function<Ray, Optional<DesignLayer.Picked>> sceneElementAt = ray -> Optional.empty();
  private final ElementPicker elementPicker;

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
    disconnectAvailability = actions.onAvailabilityChanged(this::refreshNoticeSlot);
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
    refreshNoticeSlot();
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
    previewNotices.designMessage(message);
    refreshNoticeSlot();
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

  public void showPreviewProgress(TileStreamer.PreviewProgress progress) {
    previewNotices.loading().world(progress);
    refreshPreviewProgress();
    refreshEmptyState();
  }

  public void showPreviewProblem(String owner, TileStreamer.PreviewProgress problem) {
    if (previewNotices.loading().standingProblem(owner, problem)) refreshPreviewProgress();
  }

  private void refreshPreviewProgress() {
    previewNotices.refreshProgress(mode);
    refreshNoticeSlot();
  }

  /// A test drives the ten second window with its own clock.
  void useAnnouncementClock(LongSupplier clock) {
    previewNotices.useAnnouncementClock(clock);
  }

  public String previewProgressUnavailable(String id) {
    return previewNotices.progressUnavailable(mode, id);
  }

  /// What Details opens for the notice on show, or null when there is none or it has no details.
  public String previewNoticeDetails() {
    return previewNotices.progressDetails(mode);
  }

  public void runPreviewProgress(String id) {
    previewNotices.runProgress(mode, id);
  }

  /// Names the current shape or selected element while it is outside the frame, or while a new
  /// selection is too small to see. Fit and Show in view are the builder's ways to move the camera.
  public String selectionOutOfView() {
    var sight = selection.sight(selectionSituation(), this::sceneSight, slices::selectionOutOfView);
    return sight.outOfView() ? selection.name() : null;
  }

  /// Whether the slice's only representation of the selection is turned off.
  public boolean sliceSelectionHiddenByOutlines() {
    return (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
        && slices.selectionHiddenByOutlines();
  }

  /// A footprint can be framed in Top while its saved-world plane is unavailable elsewhere.
  public String footprintSelectionUnavailable() {
    return footprintMessage(selection.pathUnavailable(selectionSituation()));
  }

  /// Why Show in view cannot frame the selected geometry.
  public String selectionFramingUnavailable() {
    return sliceSelectionHiddenByOutlines()
        ? "Design outlines are hidden."
        : footprintMessage(selection.framingUnavailable(selectionSituation()));
  }

  /// The same settings that the preview names when the selection is hidden.
  public SelectionObstruction selectionObstruction() {
    return selection.obstruction(selectionSituation());
  }

  private record SelectionVisibility(
      Shown shown, SelectionObstruction obstruction, String blocked) {}

  private SelectionVisibility selectionVisibility;

  /// Reports changes even when an unavailable reference becomes available again at the same Y.
  public void onSelectionVisibilityChange(Runnable listener) {
    addPropertyChangeListener("selectionVisibility", event -> listener.run());
  }

  private void publishSelectionVisibility() {
    var previous = selectionVisibility;
    selectionVisibility =
        new SelectionVisibility(
            selectionShown(), selectionObstruction(), selectionFramingUnavailable());
    firePropertyChange("selectionVisibility", previous, selectionVisibility);
  }

  /// Why the overlay's Show and Dismiss commands are unavailable, or null when they can run. A
  /// comparison uses its own frame, so the commands wait for the scene to return.
  public String newElementsUnavailable() {
    if (selection.unseen().notice().names().isEmpty() || !newElementsNotice.isVisible())
      return NO_NEW_ELEMENTS;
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

  /// Dismissal and Show wait for the same conditions, with a message specific to each action.
  public String dismissNewElementsUnavailable() {
    var reason = newElementsUnavailable();
    return NEW_ELEMENTS_AFTER_REVIEW.equals(reason) ? DISMISS_AFTER_REVIEW : reason;
  }

  /// The name of the notice's Show command, by how many elements it names, so its button, the menu
  /// and the command palette say the same.
  public String showNewElementsName() {
    return selection.unseen().notice().names().size() == 1 ? SHOW_NEW_ELEMENT : SHOW_NEW_ELEMENTS;
  }

  private ViewSelection.Situation selectionSituation() {
    return new ViewSelection.Situation(
        mode, closed, comparison != null, hasToolSession(), slices.isPlanShowing(), cutLevel);
  }

  private Sight sceneSight(SliceSource.Extent box) {
    if (emptyState.isVisible() || openingRequested) return Sight.UNKNOWN;
    return sceneProjection().sight(box, StudioTheme.px("icon-sm"));
  }

  private void refreshOutOfView() {
    var situation = selectionSituation();
    var visibility = selection.visibility(situation, this::sceneSight, slices::selectionOutOfView);
    var name = visibility.canShow() ? visibility.footerName() : null;
    var text = selectionMessage(visibility, name);
    refreshNewElementsNotice(situation, visibility.sight());
    // The site gets the empty scene card when no selection needs the footer's recovery action.
    boolean offSite =
        name == null
            && visibility.canShow()
            && selection.siteOutOfView(situation, this::sceneSight);
    boolean offSiteChanged = offSite != siteOutOfView;
    siteOutOfView = offSite;
    if (previewNotices.selection(name, text) || offSiteChanged) refreshNoticeSlot();
    var blocked = visibility.canShow() ? null : visibility.footerText();
    if (!Objects.equals(footprintStatus, blocked)) {
      footprintStatus = blocked;
      showReadout();
    }
    if (offSiteChanged) refreshEmptyState();
    publishSelectionVisibility();
  }

  private String selectionMessage(ViewSelection.Visibility visibility, String name) {
    if (name == null) return "";
    if (visibility.hidden() == null && (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)) {
      var outside = slices.selectionOutsideSlice(name);
      if (outside != null) return outside;
    }
    return visibility.footerText();
  }

  private void refreshNewElementsNotice(ViewSelection.Situation situation, Sight sight) {
    var notice =
        selection
            .unseen()
            .refresh(selection.elementName(), sight, situation.showsScene(), this::sceneSight);
    if (newElementsNotice.display(notice.text(), showNewElementsName(), center)) {
      canvas.revalidate();
      canvas.doLayout();
      canvas.repaint();
    }
    // A pane that is opening or laying out may not be measurable yet. Bound the wait when it
    // stays that way; layout and scene changes also refresh the notice.
    // Layout can place the initial frame and refresh the notice again before returning.
    if (!selection.unseen().notice().awaitingProjection()) sightRechecks = 0;
    else if (sightRechecks++ < 25) sightRecheck.restart();
  }

  /// The text of the notice over the 3D view that names new elements, or null while it is hidden.
  public String newElementsNotice() {
    return newElementsNotice.visibleText();
  }

  /// What the 3D view says when none of the site is in its frame.
  public static final String SITE_OUT_OF_VIEW = "The site is out of view";

  /// The out of view notice's button for an element the builder has not yet seen in view.
  public static final String SHOW_NEW_ELEMENT = "Show the new element";

  /// The same button when the notice names more than one new element.
  public static final String SHOW_NEW_ELEMENTS = "Show the new elements";

  /// The elements the view holds as new to the builder, whether or not its notice names them yet,
  /// for tests.
  public Set<String> newElementsForTest() {
    return selection.unseen().names();
  }

  /// Publish the whole check before refreshing the notice. An agent can add many elements in a
  /// single turn. Each should see the same camera and no partial list should be shown.
  public void elementsChecked(ElementDiscovery.Update update) {
    var unseen = selection.unseen();
    boolean changed =
        unseen.updateCells(update.boxes(), update.current(), update.missingSources()::contains);
    for (var name : update.added()) changed |= unseen.add(name, update.boxes().get(name));
    if (changed) refreshOutOfView();
  }

  /// The notice's Show the new elements: frames what it names, whatever is selected, and they are
  /// new no longer.
  public void showNewElements() {
    if (selection.unseen().notice().names().isEmpty() || comparison != null) return;
    var all = selection.takeNewElementsFrame();
    if (all != null && mode == ViewMode.SCENE) frameSelection(all, true);
    refreshOutOfView();
  }

  /// The notice's close button: the builder has seen the names, so they are new no longer and the
  /// camera stays where it is.
  public void dismissNewElements() {
    selection.unseen().dismissNotice();
    refreshOutOfView();
  }

  /// The height and layer of the 3D selection, for the Show in view and Reveal commands.
  public record Shown(String name, int bottom, int top, boolean horizontalPath) {
    public Shown(String name, int bottom, int top) {
      this(name, bottom, top, false);
    }

    public boolean hiddenByCut(Integer cut) {
      return cut != null && (horizontalPath ? OutlinePath.hiddenByCut(bottom, cut) : cut < bottom);
    }

    public int revealCut() {
      return horizontalPath && top > Integer.MIN_VALUE ? top - 1 : top;
    }
  }

  public Shown selectionShown() {
    if (footprintSelectionUnavailable() != null) return null;
    return selection.shown(mode, comparison != null);
  }

  public void designLayerShown(boolean shown) {
    if (!selection.designLayerShown(shown)) return;
    elementPicker.clearTarget();
    refreshOutOfView();
  }

  /// Show in view: frames only the selection, at the builder's request.
  public void showSelectionInView() {
    if (selectionFramingUnavailable() != null) return;
    selection.unseen().forget(selection.elementName());
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) {
      slices.showSelection();
      refreshOutOfView();
      return;
    }
    var bounds =
        comparison != null && outlines.selection().horizontal()
            ? selection.reportedBounds()
            : selection.bounds();
    if (bounds == null) return;
    if (comparison != null) {
      frameReviewExtent(bounds);
      return;
    }
    if (mode == ViewMode.SCENE) {
      var frame = selection.withLevels(bounds);
      frameSelection(frame, sceneSight(frame) == Sight.TOO_SMALL);
    }
    refreshOutOfView();
  }

  private PreviewNotices.Context noticeContext() {
    // Path edit hints can share the footer with the owner of a solve. Without an edit hint,
    // a missing or hidden outline needs the readout to itself.
    boolean editHint = !gripEditingGuidance().isEmpty();
    return new PreviewNotices.Context(
        mode,
        openingRequested,
        tools != null,
        gripReadout.isVisible(),
        editHint,
        noticeLeads() || footprintStatus != null && !editHint,
        drawingActive,
        designBase);
  }

  private void refreshNoticeSlot() {
    previewNotices.refresh(noticeContext(), statusRow.getParent());
  }

  public void previewTools(JComponent strip) {
    if (tools != null) remove(tools);
    tools = strip;
    add(strip, BorderLayout.WEST);
    slices.consolidateNotice(this::refreshNoticeSlot);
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

  private javax.swing.JTextArea visibleHint() {
    if (gripHint.isVisible()) return gripHint;
    return cameraHint.isVisible() ? cameraHint : null;
  }

  private void layoutHint(int left, int top, int gap) {
    var hint = visibleHint();
    if (hint == null) return;
    var insets = hint.getInsets();
    // The canvas already excludes the tool rail. A slice also reserves its row labels.
    int room = canvas.getWidth() - left - 2 * gap;
    int bottom = canvas.getHeight() - gap;
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) {
      var notice = slices.sliceNotice();
      if (notice != null && notice.getParent() == slices)
        bottom -= notice.getPreferredSize().height;
    }
    if (room <= insets.left + insets.right) {
      hint.setBounds(0, 0, 0, 0);
      return;
    }
    var metrics = hint.getFontMetrics(hint.getFont());
    int width =
        Math.min(
            room,
            metrics.stringWidth(hint.getText())
                + insets.left
                + insets.right
                + StudioTheme.px("space-4"));
    hint.setSize(width, Short.MAX_VALUE);
    int height = hint.getPreferredSize().height;
    // A short canvas can have room for the controls but nowhere to show the whole hint.
    if (height > bottom - top) hint.setBounds(0, 0, 0, 0);
    else
      hint.setBounds(left + (canvas.getWidth() - left - width) / 2, bottom - height, width, height);
  }

  private List<Rectangle> outlineLabelObstacles() {
    var grips = handles == null ? List.<Rectangle>of() : handles.outlineObstacles();
    var hint = visibleHint();
    if (hint == null || hint.getBounds().isEmpty()) return grips;
    var surface = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION ? sliceView() : this;
    var obstacles = new java.util.ArrayList<>(grips);
    obstacles.add(SwingUtilities.convertRectangle(canvas, hint.getBounds(), surface));
    return obstacles;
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
            && !elementPicker.isActive()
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
    cancelElementPick.addActionListener(event -> elementPicker.cancel());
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

  private int canvasContentTop() {
    boolean slice = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    return slice
        ? SwingUtilities.convertPoint(sliceView(), 0, sliceView().drawingBounds().y, canvas).y
        : editBounds().y - canvas.getY();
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

    var sceneCard = buildSceneCard();
    slices =
        new SlicePane(
            text -> {
              sliceNote = text;
              showReadout();
            },
            this::sliceModeChanged);
    elementPicker =
        new ElementPicker(
            this,
            sliceView(),
            this::elementPickNames,
            ray -> sceneElementAt.apply(ray),
            new PickPresentation());
    previewNotices = new PreviewNotices(this, slices, this::dispatchPreviewAction);
    slices.outlines(outlines, this::toggleOutlines);
    slices.overlays(extensionOverlays);
    terrain = new WorldSlices(source, this::worldSlicePainted, this::worldSliceFailed);
    center.setOpaque(false);
    center.add(sceneCard, SCENE_CARD);
    mountPreviewCards();
    header = modeBar();
    add(header, BorderLayout.NORTH);
    bindSliceInteractions();
    mountReadout();
    mountFooterNotices();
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

    bindCameraInput();
    unsubscribeTheme =
        StudioTheme.onSwitch(() -> {
          push();
          syncTerrain();
          showReadout();
          repaint();
        });
    getAccessibleContext().setAccessibleName("3D view");
    outlines.groundPaths(groundPaths);
    groundPaths.connect(source, this::groundPathsChanged);
    source.onChange(this::sceneSourceChanged);
  }

  private StudioPanel buildSceneCard() {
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
    outlineSetupNotice.setName("previewOutlineSetup");
    outlineSetupNotice.setBorder(Ui.pad(0, PaneContent.inset(), 0, 0));
    outlineSetupNotice.setVisible(false);
    sceneTools.add(outlineSetupNotice, BorderLayout.CENTER);
    sceneTools.add(PaneContent.bar(sceneControls()), BorderLayout.EAST);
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
    return sceneCard;
  }

  private void mountPreviewCards() {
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
    canvas.add(newElementsNotice, javax.swing.JLayeredPane.PALETTE_LAYER);
    add(canvas, BorderLayout.CENTER);
  }

  @Override
  public void doLayout() {
    super.doLayout();
    if (comparison != null || mode != ViewMode.SCENE) return;
    // Refitting belongs to pane layout, outside the prompt's own layout. During entry and
    // validation, keep the drawing's current pose even as the available area changes.
    if (!drawingActive) {
      refitFirstFrame();
      refitGround();
    }
    frameFirstScene();
  }

  private void bindSliceInteractions() {
    // The slice reads again only when the design's cells are showing, and says so then. A selected
    // plan's cells are not read, so the readout follows the layer and section on its own.
    slices
        .view()
        .onViewChange(() -> {
          if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) elementPicker.clearTarget();
          refreshOutOfView();
          showReadout();
          syncTerrain();
        });
    slices.onElementPick(name -> {
      if (elementPicker.isActive()) {
        if (!elementPicker.chooseSlice(name)) slices.select(selection.elementName());
        return;
      }
      pickNote(name == null ? null : "Selected " + name + ".");
      for (var listener : elementPickListeners) listener.accept(name);
    });
    slices.view().keepShapeSelection(this::pickSliceOutline);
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

    slices.onElementHover(elementPicker::hoverSlice);
  }

  private void mountReadout() {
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
    readout.setName("previewReadout");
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
  }

  private void mountFooterNotices() {
    previewNotices.bindActions(this::showSelectionInView, this::retryEdit, this::mode);
    offSiteState.setName("previewSiteOutOfView");
    offSiteAction.setName("previewFitToSite");
    offSiteAction.putClientProperty("studio.actionId", "view.zoom-reset");
    offSiteAction.addActionListener(
        event -> dispatchPreviewAction("view.zoom-reset", this::zoomFit));
    footer.add(previewNotices.slot(), BorderLayout.CENTER);
  }

  private void dispatchPreviewAction(String id, Runnable fallback) {
    if (actions != null) MenuBars.dispatch(actions, id);
    else fallback.run();
  }

  private void bindCameraInput() {
    var mouse = new CameraMouse(this);
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addMouseWheelListener(mouse);
    MacGestures.onMagnify(this, magnification -> zoom(1 + magnification));
    addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent e) {
            if (toolLayer != null) toolLayer.viewportResized();
            refreshOutOfView();
            push();
            pointerGeometryChanged();
          }
        });
    // A display of another scale draws the same camera's picture with other tiles.
    addPropertyChangeListener("graphicsConfiguration", event -> pointerGeometryChanged());
    addHierarchyListener(e -> {
      if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) start();
    });
  }

  private void sceneSourceChanged() {
    if (closed) return;
    if (SwingUtilities.isEventDispatchThread()) groundPaths.refresh();
    var pair = comparison;
    if (pair != null) pair.worldChanged();
    if (captionQueued.compareAndSet(false, true))
      SwingUtilities.invokeLater(() -> {
        captionQueued.set(false);
        if (!closed) {
          groundPaths.refresh();
          elementPicker.sceneCellsChanged();
          refreshSceneCaption();
        }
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
        // Announce any new elements now that the comparison has returned to the scene.
        refreshOutOfView();
      }
      return;
    }
    if (comparison == null) {
      comparison = new ReviewComparison(source, camera);
      elementPicker.clearTarget();
      discardCopyPosition();
      invalidateScenePointer();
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
    groundPaths.close();
    sightRecheck.stop();
    heldFrameDeadline.stop();
    pointerRest.stop();
    cancelPointerPick();
    sceneCellAt = null;
    pointerPickWorker.shutdownNow();
    previewNotices.close();
    leadingNoticeTimer.stop();
    elementPicker.close();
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
    // Wait briefly for outlines so a world snapshot arriving first does not cause a camera jump.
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

  /// Once design outlines arrive, they take precedence over a world-only frame.
  private boolean frameFromOutlines() {
    var extent = SlicePane.union(outlines.authoredFramingExtent(), firstGroundedFrame);
    if (cameraMoved || extent == null) return false;
    sceneArrived = false;
    frameFirstScene();
    frameDesignUnfitted(extent);
    return true;
  }

  /// Uses a rough extent only when there is no fitted frame. In 3D, the initial layout supplies the
  /// fitted frame, and an existing frame is never replaced by a rough one.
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
  /// For a site with no design, keep the fitted ground as the reset pose after later updates.
  ///
  /// @param ground the site's area at its ground, or null when the site has a design
  public void frameCameraHome(Camera framing, SliceSource.Extent ground) {
    // The first frame's refit keeps the ground it fitted; only a new one replaces it.
    if (ground != null) groundBox = ground;
    var box = ground != null ? ground : firstSceneBox();
    var fitted = box == null || mode != ViewMode.SCENE ? null : fitSiteFrame(framing, box);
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
    if (mode == ViewMode.SCENE && !next.equals(camera)) elementPicker.clearTarget();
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

  /// A preview input can be missing even while the declaration outlines hide the empty state.
  public void outlineSetupNotice(String message) {
    if (java.util.Objects.equals(outlineSetupNotice.getText(), message)) return;
    outlineSetupNotice.setText(message);
    outlineSetupNotice.setToolTipText(message);
    refreshOutlineSetupNotice();
  }

  private void refreshOutlineSetupNotice() {
    outlineSetupNotice.setVisible(
        outlineSetupNotice.getText() != null
            && failure == null
            && outlines.visible()
            && !extensionOverlays.hasShadedCells());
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
    previewNotices.dismissAssetWith(dismiss);
    noticeAction(
        visible ? "Untextured preview" : null,
        visible ? "Choose asset archive…" : null,
        visible ? "scene.choose-assets" : null,
        choose);
    previewNotices.assetHint(visible);
    syncReadoutVisibility();
  }

  public void editSaveProgress(EditSaveProgress progress) {
    editSaveNotice(progress.message(), null, null);
    previewNotices.saveCancel(progress.showCancel());
  }

  public void editSaveNotice(String message, BooleanSupplier stillCurrent, Runnable retry) {
    previewNotices.editSave(message, stillCurrent, retry);
    refreshNoticeSlot();
  }

  public void clearObsoleteEditRetry() {
    if (previewNotices.editRetryObsolete()) editSaveProgress(EditSaveProgress.DONE);
  }

  public String editRetryUnavailable() {
    return previewNotices.currentEditRetry() == null ? "There’s no preview edit to retry." : null;
  }

  public void retryEdit() {
    var retry = previewNotices.currentEditRetry();
    if (retry == null) return;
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
    previewNotices.banner(text, label, actionId, callback, details);
    syncReadoutVisibility();
    revalidate();
    repaint();
  }

  public void clearNoticeAction(String actionId) {
    if (previewNotices.bannerRuns(actionId)) noticeAction(null, null, null, () -> {});
  }

  public String overlayRetryUnavailable() {
    return previewNotices.canRetryOverlay(noticeContext())
        ? null
        : "No extension overlay needs to be retried.";
  }

  public void retryOverlay() {
    previewNotices.retryOverlay(noticeContext());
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

  /// The current source address of a declaration selected in the preview. Lines are zero-based.
  public record DeclarationPick(Path file, String name, int line) {}

  public void onDeclarationPick(Consumer<DeclarationPick> pick) {
    declarationPick = Objects.requireNonNull(pick);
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
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) {
      slices.fit();
    } else if (mode == ViewMode.SCENE && comparison == null && outlines.hasHorizontalPaths()) {
      fitDesignWithFootprints();
    } else resetCamera();
  }

  private void fitDesignWithFootprints() {
    var grounded = outlines.groundedFramingExtent();
    var box = SlicePane.union(designWithGround(outlines.authoredFramingExtent()), grounded);
    if (box == null) box = groundBox;
    var fitted = box == null ? null : fitSiteFrame(box);
    if (fitted != null) moveTo(fitted);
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
    int next = level == null ? RenderThread.NO_CUT : level;
    if (next != cutLevel) {
      if (mode == ViewMode.SCENE) elementPicker.clearTarget();
      discardScenePosition();
      invalidateScenePointer();
    }
    cutLevel = next;
    outlines.cutAbove(next);
    retireFirstGroundedFrame();
    if (level != null && level != RenderThread.NO_CUT) lastCutHeight = level.toString();
    refreshEmptyState();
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
    elementPicker.clearTarget();
    outlines.clearHits();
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
    // WorldSlices only publishes the current cut. Its paint retires the slice's failure while
    // the shared world progress and the graphics failure have separate lifetimes.
    if (previewNotices.loading().slicePainted()) refreshPreviewProgress();
  }

  private void worldSliceFailed(Throwable cause) {
    previewNotices.loading().sliceFailed(mode, cause, this::retryWorldSlice);
    refreshPreviewProgress();
  }

  private void retryWorldSlice() {
    previewNotices.loading().retryingSlice();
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
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) elementPicker.clearTarget();
    if (lastPointedMode == ViewMode.PLAN || lastPointedMode == ViewMode.ELEVATION)
      discardCopyPosition();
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
    outlines.use(declarations);
    firstGroundedFrame = outlines.groundedFramingExtent();
    framePublishedOutlines();
    if (firstSceneBox() == null && !declarations.isEmpty()) releaseHeldFrame(true);
    refreshSelectionBounds();
  }

  private void framePublishedOutlines() {
    var extent = SlicePane.union(outlines.authoredFramingExtent(), firstGroundedFrame);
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
    retireFirstGroundedFrame();
    outlinesChanged();
  }

  private void outlinesChanged() {
    slices.outlinesChanged();
    refreshEmptyState();
    refreshOutOfView();
  }

  public void siteBounds(Span bounds) {
    selection.siteBounds(bounds);
    outlines.siteBounds(bounds);
    retireFirstGroundedFrame();
    refreshSelectionBounds();
    repaint();
  }

  /// The engine's references, narrowed to elements whose members declare a solve.
  public void solvingElements(boolean noOwnSolve, java.util.List<String> owners) {
    selectedHasNoSolve = noOwnSolve;
    slices.selectedHasOwnSolve(!noOwnSolve);
    previewNotices.solveOwners(owners);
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
        base.withShapes(outlines.available() && outlines.shown() ? 1 : 0)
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
    refreshNoticeSlot();
  }

  /// Goes back to the design's cells in Top and Side.
  public void clearPlanCells() {
    slices.clearPlan();
    syncBadge();
    refreshNoticeSlot();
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
    previewNotices.showDetails(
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
    selectElement(element, null, bounds);
  }

  public void selectElement(String element, Path file, LanguageServer.Box bounds) {
    elementPicker.clearTarget();
    selection.select(element, bounds);
    slices.select(element);
    outlines.select(element, file);
    refreshSelectionBounds();
    // The review's two views stand in for the scene while they show, and they are there to look
    // at what changed, so a selection there is brought into view in both.
    // An element the change removed has no place today, so it is framed where it was.
    if (comparison != null) {
      if (selection.reportedBounds() != null) frameReviewExtent(selection.reportedBounds());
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
    Objects.requireNonNull(atRay);
    if (closed) return;
    sceneCellAt = atRay;
    pointerSceneChanged();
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
    if (closed || mode != ViewMode.SCENE) return;
    switch (event.getID()) {
      case MouseEvent.MOUSE_MOVED -> {
        if (!editBounds().contains(event.getPoint())) {
          clearScenePointer();
          return;
        }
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
      case MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_EXITED -> clearScenePointer();
      default -> {}
    }
  }

  private void clearScenePointer() {
    scenePointer = null;
    cancelPointerPick();
    pointerRest.stop();
    point(null);
  }

  /// Ends the pointer's rest at once and finds the cell before returning, so a test does not wait
  /// on the clock or the worker.
  public void restPointerForTest() {
    pointerRest.stop();
    pointerRested(Runnable::run);
  }

  private void pointerRested(Executor worker) {
    if (closed || mode != ViewMode.SCENE || sceneCellAt == null) return;
    if (scenePointer == null || comparison != null || !editBounds().contains(scenePointer)) return;
    cancelPointerPick();
    var cancelled = new AtomicBoolean();
    pointerPickCancelled = cancelled;
    restedAt = scenePointer;
    var pick = sceneCellAt.apply(rayAt(scenePointer.x, scenePointer.y));
    if (cancelled.get()) return;
    worker.execute(() -> {
      if (cancelled.get()) return;
      var found = pick.find(cancelled::get);
      if (cancelled.get()) return;
      if (SwingUtilities.isEventDispatchThread()) picked(cancelled, found);
      else SwingUtilities.invokeLater(() -> picked(cancelled, found));
    });
  }

  /// Only the current request may update the readout, Copy position and the zoom anchor.
  private void picked(AtomicBoolean request, Optional<Pointed> found) {
    if (closed || request != pointerPickCancelled || request.get()) return;
    pointerPickCancelled = null;
    var cell = found.orElse(null);
    anchorZoom(cell);
    point(cell);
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

  /// Retires positions from a replaced scene source or changed layers. Call on the event thread as
  /// part of the change so an old worker result cannot update the view.
  public void pointerSceneChanged() {
    requirePickEdt();
    if (closed) return;
    if (handles != null) handles.cancelPathDrag();
    groundPaths.refresh();
    elementPicker.clearTarget();
    discardScenePosition();
    pointerGeometryChanged();
  }

  private void pointerGeometryChanged() {
    if (closed) return;
    var target = elementPicker.target();
    if (target != null && target.cell() != null) elementPicker.clearTarget();
    invalidateScenePointer();
    showReadout();
  }

  private void discardScenePosition() {
    if (lastPointedMode == ViewMode.SCENE) discardCopyPosition();
  }

  private void discardCopyPosition() {
    lastPointed = null;
    farPointed = false;
    lastPointedMode = null;
  }

  private void invalidateScenePointer() {
    if (closed) return;
    zoomAnchor = null;
    if (mode != ViewMode.SCENE) return;
    cancelPointerPick();
    boolean inside =
        scenePointer != null && comparison == null && editBounds().contains(scenePointer);
    if (inside) {
      // Even a previous miss needs another look if the scene has changed under the pointer.
      pointerRest.restart();
    } else {
      scenePointer = null;
      pointerRest.stop();
    }
    pointed = null;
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
      lastPointedMode = mode;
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
    elementPicker.clearTarget();
  }

  /// Temporarily accepts an element from the view without changing the workspace selection.
  ///
  /// Closing the returned registration cancels the pick unless an element has already been chosen.
  public Registration pickElement(
      String prompt, Predicate<String> accepts, Consumer<String> picked, Runnable cancelled) {
    requirePickEdt();
    return elementPicker.start(prompt, accepts, picked, cancelled);
  }

  private static void requirePickEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Viewport pick mode belongs to the event thread.");
  }

  private List<String> elementPickNames() {
    if (comparison != null) return List.of();
    return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION
        ? sliceView().visible().stream().map(mark -> mark.element()).toList()
        : sceneElementNames.get();
  }

  private final class PickPresentation implements ElementPicker.Presentation {
    @Override
    public void showPrompt(String prompt, Predicate<String> accepts) {
      pickPromptText.setText(prompt);
      slices.hoverFilter(accepts);
      pickBanner.setVisible(true);
      canvas.revalidate();
      canvas.doLayout();
      canvas.repaint();
    }

    @Override
    public void showTarget(ElementPicker.Target target) {
      String name = target == null ? null : target.name();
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

    @Override
    public void dismiss() {
      pickBanner.setVisible(false);
      showTarget(null);
      slices.hoverFilter(ignored -> true);
      slices.select(selection.elementName());
      canvas.revalidate();
    }

    @Override
    public JComponent focusTarget() {
      return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION ? sliceView() : View3dPane.this;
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
    refreshOutlineSetupNotice();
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

  boolean drawingCanvasContains(Component component, java.awt.Point point) {
    var drawing = component == sliceView() ? sliceView().drawingBounds() : editBounds();
    if (!drawing.contains(point) || drawingPromptContains(component, point)) return false;
    return toolInset == null
        || !toolInset.isVisible()
        || !toolInset.contains(SwingUtilities.convertPoint(component, point, toolInset));
  }

  boolean drawingPromptContains(Component component, java.awt.Point point) {
    return toolPrompt != null
        && toolPrompt.isVisible()
        && toolPrompt.contains(SwingUtilities.convertPoint(component, point, toolPrompt));
  }

  private int drawingPromptInset() {
    return toolPrompt != null && toolPrompt.isVisible() ? toolPrompt.getHeight() : 0;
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
    layer.groundPaths(groundPaths);
    handleReadoutChanged();
  }

  boolean hasToolSession() {
    return toolLayer != null && toolLayer.active();
  }

  public String previewGripUnavailable() {
    return handles == null ? "The preview is still opening." : handles.focusGripsUnavailable();
  }

  public String selectedGripUnavailable() {
    return handles == null
        ? "Select an editable box or point list."
        : handles.selectedGripUnavailable();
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
    if (elementPicker.isActive()) {
      if (event.getID() == MouseEvent.MOUSE_EXITED && mode == ViewMode.SCENE)
        elementPicker.clearTarget();
      super.processMouseEvent(event);
    } else if (hasToolSession()) {
      if (!toolLayer.mouse(event)) super.processMouseEvent(event);
    } else if (!shapeMouse(event)) super.processMouseEvent(event);
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    trackScenePointer(event);
    if (elementPicker.isActive()) {
      if (mode == ViewMode.SCENE && event.getID() == MouseEvent.MOUSE_MOVED) {
        if (canPickSceneElementAt(event.getX(), event.getY()))
          elementPicker.hoverScene(rayAt(event.getX(), event.getY()));
        else elementPicker.clearTarget();
      }
      super.processMouseMotionEvent(event);
    } else if (hasToolSession()) {
      if (!toolLayer.mouse(event)) super.processMouseMotionEvent(event);
    } else if (!shapeMouse(event)) super.processMouseMotionEvent(event);
  }

  @Override
  protected boolean isPaintingOrigin() {
    return drawingActive
        || extensionOverlays.isActive()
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
    if (mode == ViewMode.SCENE) paintSceneLayers(graphics);
    paintOverlayChrome((Graphics2D) graphics);
  }

  private void paintSceneLayers(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      // These layers paint after Swing's children. Clip them together so no later layer can
      // cover the controls or the prompt, while every layer keeps the same projection.
      var scene = editBounds();
      g.clip(scene);
      clipAwayFrom(g, toolInset);
      extensionOverlays.paint(g, camera, getWidth(), getHeight(), scene);
      if (failure == null && outlines.hasSceneGeometry())
        outlines.paintScene(g, camera, getWidth(), getHeight(), scene);
      if (hasToolSession()) toolLayer.paint(g);
      else if (handles != null) handles.paint(g);
      paintSceneMarkers(g);
    } finally {
      g.dispose();
    }
  }

  private void paintSceneMarkers(Graphics2D g) {
    if (shownStop != null) outlines.paintStop(g, shownStop, camera, getWidth(), getHeight());
    var target = elementPicker.target();
    if (target != null && target.cell() != null) {
      clipAwayFrom(g, pickBanner);
      outlines.paintHoverCell(g, target.cell(), camera, getWidth(), getHeight());
    }
  }

  private void clipAwayFrom(Graphics2D graphics, JComponent control) {
    if (control == null || !control.isVisible()) return;
    var clip = new Area(graphics.getClip());
    clip.subtract(new Area(SwingUtilities.convertRectangle(canvas, control.getBounds(), this)));
    graphics.setClip(clip);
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
      desired = paintLegend(graphics, scene, slice, key);
      legendNote = extensionOverlays.legendNote();
    } else extensionOverlays.clearChrome(graphics, getSize(), this::repaint);
    syncLegendTooltip(legendNote);
    syncLegendShelf(desired);
  }

  private Dimension paintLegend(
      Graphics2D graphics, boolean scene, boolean slice, List<Viewport.LegendEntry> key) {
    var drawing = scene ? editBounds() : sliceView().drawingBounds();
    var shape = new java.awt.Rectangle(0, 0, -1, -1);
    if (scene ? comparison == null && failure == null : sliceView().hasOutlineInSlice())
      outlines.includeCurrentBounds(shape);
    if (handles != null && !hasToolSession()) handles.includePaintedBounds(shape);
    if (slice) {
      drawing = SwingUtilities.convertRectangle(sliceView(), drawing, this);
      shape = SwingUtilities.convertRectangle(sliceView(), shape, this);
    }
    var floating = overlayObstructions();
    var shelf = new java.awt.Rectangle();
    if (overlayShelf.isVisible() && statusRow.getParent().isVisible())
      shelf = SwingUtilities.convertRectangle(statusRow, overlayShelf.getBounds(), this);
    return extensionOverlays.paintChrome(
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
  }

  private List<Rectangle> overlayObstructions() {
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
    return floating;
  }

  private void syncLegendTooltip(ExtensionOverlayLayer.LegendNote legendNote) {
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
  }

  private void syncLegendShelf(Dimension desired) {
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
    if (elementPicker.isActive()) {
      if (canPickSceneElementAt(x, y)) elementPicker.chooseScene(rayAt(x, y));
      return;
    }
    if ((scenePick == null && declarationPick == null && pickClaims.isEmpty())
        || getWidth() <= 0
        || getHeight() <= 0) return;
    if (drawingPromptInset() > 0 && !editBounds().contains(x, y)) return;
    var ray = rayAt(x, y);
    for (var claim : pickClaims) if (claim.test(ray)) return;
    if (pickSceneDeclaration(x + 0.5, y + 0.5, ray)) return;
    if (scenePick != null)
      scenePick.accept(ray, !hasToolSession() && outlines.protectsScene(x, y, ray));
  }

  private boolean declarationPickingAllowed() {
    return !closed
        && comparison == null
        && !elementPicker.isActive()
        && !hasToolSession()
        && declarationPick != null
        && declaredGeometry != null
        && (mode == ViewMode.SCENE ? outlines.hasSceneGeometry() : outlines.visible());
  }

  public boolean hasSceneDeclarationsToPick() {
    return mode == ViewMode.SCENE
        && failure == null
        && declarationPickingAllowed()
        && !declaredGeometry.sourceLines().isEmpty();
  }

  /// The existing camera-target command uses the same declaration geometry as a pointer click.
  public boolean pickDeclarationAtTarget() {
    return pickSceneDeclaration(getWidth() / 2.0, getHeight() / 2.0, camera.targetRay());
  }

  private boolean pickSceneDeclaration(double x, double y, Ray ray) {
    if (mode != ViewMode.SCENE
        || failure != null
        || !declarationPickingAllowed()
        || getWidth() < 1
        || getHeight() < 1) return false;
    var lines = declaredGeometry.sourceLines();
    if (lines.isEmpty()) return false;
    var identity =
        outlines.pickScene(
            x, y, ray, camera, getWidth(), getHeight(), editBounds(), lines::containsKey);
    // The existing scene picker owns real cells, including their ordering and conflict readout.
    return identity != null && sceneElementAt.apply(ray).isEmpty() && chooseDeclaration(identity);
  }

  private boolean pickSliceOutline(MouseEvent event) {
    if (hasToolSession() || elementPicker.isActive() || slices.isPlanShowing()) return false;
    int x = event.getX(), y = event.getY();
    if (declarationPickingAllowed()) {
      var lines = declaredGeometry.sourceLines();
      if (!lines.isEmpty() && chooseDeclaration(slices.pickDeclaration(x, y, lines::containsKey)))
        return true;
    }
    return outlines.protectsSlice(x, y, sliceView().placementCell(x, y));
  }

  private boolean chooseDeclaration(OutlineLayer.Identity identity) {
    if (identity == null) return false;
    Integer line = declaredGeometry.sourceLines().get(identity);
    if (line == null) return false;
    if (!outlines.isSelected(identity)) {
      declarationPick.accept(new DeclarationPick(identity.file(), identity.name(), line));
      pickNote("Selected " + identity.name() + ".");
    }
    return true;
  }

  private boolean canPickSceneElementAt(int x, int y) {
    return mode == ViewMode.SCENE
        && comparison == null
        && failure == null
        && editBounds().contains(x, y);
  }

  Ray rayAt(int x, int y) {
    // Pixel centres make the middle of a one pixel wide view the middle of the view.
    double ndcX = 2 * (x + 0.5) / getWidth() - 1;
    double ndcY = 1 - 2 * (y + 0.5) / getHeight();
    return camera.rayThrough(ndcX, ndcY, (double) getWidth() / getHeight());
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
    if (mode == ViewMode.SCENE) elementPicker.clearTarget();
    previewNotices.loading().graphicsFailed(failure);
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
    boolean blank = sceneIsBlank();
    var cards = opening.getParent();
    String card = sceneStateCard();
    boolean offSite = !blank && siteOutOfView;
    if (offSite) card = "off-site";
    ((CardLayout) cards.getLayout()).show(cards, card);
    cards.setVisible(blank || offSite);
    boolean wasEmpty = emptyState.isVisible();
    emptyState.setVisible(blank && "empty".equals(card));
    // While the empty state shows, the view cannot tell where anything is, so the notice is read
    // again once it goes: a new element marked meanwhile would otherwise never be named.
    if (wasEmpty != emptyState.isVisible()) SwingUtilities.invokeLater(this::refreshOutOfView);
    refreshOutlineSetupNotice();
    refreshSceneCaption();
    sceneTools.setVisible(actions != null && failure == null && (!blank || outlines.available()));
    syncBadge();
    syncReadoutVisibility();
    syncCameraHint();
    repaint();
  }

  private boolean sceneIsBlank() {
    boolean holding = updating && shown != null && !shown.isEmpty();
    return failure != null
        || (!previewNotices.loading().hasWorldProgress()
            && !outlines.hasSceneGeometry()
            && !drawingActive
            && !holding
            && (waitingForScene || sceneEmpty));
  }

  private String sceneStateCard() {
    boolean showOpening =
        openingRequested
            || (opening.isVisible() && !waitingForScene && sceneEmpty && failure == null);
    return showOpening
        ? "opening"
        : engineStartingSlowly && actions != null && failure == null ? "slow-engine" : "empty";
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
    var context = noticeContext();
    statusRow
        .getParent()
        .setVisible(
            mode != ViewMode.RENDER
                && (tools == null
                    || !previewNotices.hasNotice()
                    || previewNotices.keepsReadout(context))
                && !(mode == ViewMode.SCENE
                    && opening.getParent().isVisible()
                    && opening.isVisible()));
    previewNotices.syncBanner(context);
    previewNotices.refresh(context, statusRow.getParent());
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
    String grip = updateGripReadout(canEdit, leads);
    boolean showGrip = !grip.isEmpty();
    boolean scene = mode == ViewMode.SCENE && !footprintReadout();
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
    readoutParts = readoutParts(leads);
    String note = join(readoutParts);
    updateReadoutCoordinates(scene, pointing);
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

  private String updateGripReadout(boolean canEdit, boolean leads) {
    String grip = canEdit && !leads ? handles.focusedReadout() : "";
    if (!grip.isEmpty()) usedGripKeys = true;
    syncGripHint(canEdit);
    boolean showGrip = !grip.isEmpty();
    if (!grip.equals(gripReadout.getText())) gripReadout.setText(grip);
    ((CardLayout) readoutCard.getLayout()).show(readoutCard, showGrip ? "grip" : "regular");
    return grip;
  }

  private String[] readoutParts(boolean leads) {
    if (footprintReadout()) return new String[] {footprintMessage(footprintStatus)};
    var parts =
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
      for (var part : parts) if (!part.equals(notice)) first.add(part);
      return first.toArray(String[]::new);
    }
    return parts;
  }

  /// A hidden outline needs its own explanation. For an editable path without a surface, the grip
  /// message also tells the builder where they can still work.
  private String footprintMessage(String reason) {
    if (reason == null || !outlines.shown()) return reason;
    String guidance = gripEditingGuidance();
    return guidance.isEmpty() ? reason : guidance;
  }

  private boolean footprintReadout() {
    return footprintStatus != null && !noticeLeads();
  }

  private void updateReadoutCoordinates(boolean scene, boolean pointing) {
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
  }

  /// Keep complete phrases. The full readout remains available to assistive technology and on
  /// hover.
  private void fitReadout() {
    if (footprintReadout()) {
      readout.setText(footprintMessage(footprintStatus));
      return;
    }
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
      gripEditingGuidance(),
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
      gripEditingGuidance(),
      plannedCell ? pickNote : "",
      drawingPointer == null ? hoverNote : "",
      drawingPointer == null ? pointedNote() : "",
      sliceNote,
      notice,
      designNote,
      plannedCell ? "" : pickNote
    };
  }

  private String gripEditingGuidance() {
    if (drawingActive || handles == null || mode != ViewMode.SCENE && mode != ViewMode.ELEVATION)
      return "";
    String guidance = handles.pathEditingGuidance();
    return guidance == null ? "" : guidance;
  }

  private boolean showGripHint() {
    return !drawingActive
        && (mode == ViewMode.SCENE || mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
        && selection.hasShape()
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
    g.clip(editBounds());
    g.drawImage(shown.image(), 0, 0, getWidth(), getHeight(), null);
    g.dispose();
  }
}
