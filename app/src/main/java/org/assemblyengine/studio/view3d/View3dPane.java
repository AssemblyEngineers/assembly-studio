package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.SolveSliceChanges.firstCenter;

import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Area;
import java.beans.PropertyChangeListener;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoublePredicate;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.DoubleStream;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.ViewControls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.schematic.MacGestures;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CameraActions;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.PreviewNotices.TerrainNotice;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;
import org.jspecify.annotations.Nullable;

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
///
/// The pane composes parts that each own one decision: [ViewPose] where the camera is and what is
/// cut, [DisplayedFrame] which drawn frame input resolves against, [PointerOwnership] which layer
/// takes a pointer event, [ModeBar] the header row, [ReadoutNotes] and [ReadoutRow] what the
/// readout says and how it fits, [PreviewNotices] and [OpeningPreview] the footer notices and the
/// opening, [AccessibleGrips] the grips that assistive technology sees, [ProfileFeeds] the
/// profile's sources, [CanvasHints], [LegendShelf] and [ElementPickBanner] what floats over the
/// canvas, and [SceneCards] what stands in for the scene. The pane keeps the mode, the render
/// thread's lifetime, which card shows, and the order in which one change reaches each part, which
/// is why the overlay painting stays here: it reads several parts at once and owns no state.
public final class View3dPane extends StudioPanel implements CameraMouse.Target {
  // Terrain within this many blocks of the camera's target is drawn translucent when see-through
  // is on, which is wide enough to show a tunnel the camera is inside and narrow enough that the
  // terrain around it still reads as terrain.
  static final float SEE_THROUGH_RADIUS = 24;

  private static final String SCENE_CARD = "scene";
  private static final String SLICES_CARD = "slices";
  private static final String PROFILE_CARD = "profile";
  private static final String RENDER_CARD = "render";

  private final SceneSource source;
  // The one instance given to the source, so close can take it back.
  private final Runnable sourceChanged = this::sceneSourceChanged;
  private final Consumer<String> status;
  private final SceneRendering rendering;
  // What the renderer draws: the source, with the selection's declared boxes filled where it draws
  // no cells.
  private final SelectionFill selectionFill;
  private boolean designLayerShown = true;
  private final SceneCards cards =
      new SceneCards(
          this::dispatchPreviewAction,
          () -> runPreviewProgress(PreviewLoading.CANCEL),
          this::zoomFit,
          this::openEngineDetails);
  private final PreviewNotices previewNotices;
  private final NewElementsNotice newElementsNotice =
      new NewElementsNotice(
          () -> dispatchPreviewAction("view.show-new-elements", this::showNewElements),
          () -> dispatchPreviewAction("view.dismiss-new-elements", this::dismissNewElements),
          this::refreshOutOfView);
  private boolean selectedWithoutOwnSolve;
  private boolean siteOutOfView;

  private Runnable disconnectAvailability = () -> {};

  /// The remedy the plan source row over Top and Side offers.
  public enum SliceNotice {
    DETAILS,
    PLAN_AGAIN
  }

  private final PlanSourceBar planBar =
      new PlanSourceBar(
          this,
          this::shownPlanCell,
          () -> {
            if (this.actions == null) return false;
            MenuBars.dispatch(this.actions, "plan.again");
            return true;
          },
          () -> {
            if (this.actions == null) showPlanCellDetails();
            else MenuBars.dispatch(this.actions, "scene.plan-cell-details");
          });
  private final JLabel outlineSetupNotice = Ui.small(null, "text-secondary");
  private final OlderPreviewNotice checkedBar =
      new OlderPreviewNotice(this::previewContentWidth, this::showCheckedFinding);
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
    outlines.labelRoom = this::outlineLabelRoom;
    outlines.focusCanvas =
        () -> {
          if (handles != null) handles.enterCanvasFromOutline();
        };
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
    slices.view().shapeMouse(event -> !hasToolSession() && sliceShapeMouse(event));
    slices.paintHandles(g -> {
      if (!hasToolSession() && handles != null) handles.paint(g);
    });
  }

  // A grip or outline that takes the pointer is in front of any overlay item under it.
  private boolean sliceShapeMouse(MouseEvent event) {
    boolean taken = shapeMouse(event);
    if (taken) overlayControls.hover(sliceView(), null);
    return taken;
  }

  private boolean shapeMouse(MouseEvent event) {
    if (shapeInputBlocked(event)) return false;
    if (handles != null && handles.mouse(event)) return true;
    // Grips keep their gesture priority. A new press on a member outline goes to the armed pick.
    if (mode == ViewMode.SCENE
        && event.getID() == MouseEvent.MOUSE_PRESSED
        && picks.annotationArmed()) return false;
    boolean showsOutline =
        mode == ViewMode.SCENE ? outlines.hasSceneGeometry() : sliceView().hasOutlineInSlice();
    return showsOutline && outlines.mouse(event);
  }

  private boolean shapeInputBlocked(MouseEvent event) {
    return elementPicker.isActive()
        || (annotationCanvas != null && annotationCanvas.isActive())
        || (mode != ViewMode.SCENE && event.getComponent() != sliceView())
        || comparison != null
        || (mode == ViewMode.SCENE && !openingPreview.drawsLayers(drawingActive));
  }

  void selectElementName(String name) {
    outlines.select(name);
    syncSelectionFill();
  }

  // Every change of the selection or its shapes reaches publishSelectionVisibility, so the fill is
  // kept in step there. A review shows its own view in place of the scene, so it has none.
  // A hidden design layer has none either: its cells are missing because the builder hid them,
  // and a fill would put the design back in another color.
  private void syncSelectionFill() {
    boolean wanted = comparison == null && designLayerShown;
    var boxes = wanted ? outlines.selectedVolumes() : List.<Span>of();
    if (selectionFill.select(boxes)) rendering.marksChanged();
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
    framing.groundedExtentChanged(outlines::groundedFramingExtent);
    elementPicker.clearTarget();
    refreshSelectionBounds();
    if (handles != null) handles.groundPathChanged();
    if (toolLayer != null) toolLayer.groundPathsChanged();
    repaint();
  }

  /// The visible 3D scene in pane coordinates. The projection and rays still use the full pane, so
  /// the drawing prompt can change height without shifting the world under the pointer.
  public Rectangle editBounds() {
    return viewport.editBounds();
  }

  private void frameSelection(SliceSource.Extent box) {
    navigation.frameSelection(box, false);
  }

  /// Frames a finding with the same surrounding context as a selected shape.
  public void frameFinding(SliceSource.Extent bounds) {
    navigation.frameFinding(bounds);
  }

  private SceneProjection sceneProjection() {
    return viewport.sceneProjection();
  }

  private SceneFraming.View framingView() {
    return new SceneFraming.View(mode, viewport.framingProjection(), StudioTheme.px("space-8"));
  }

  private final PreviewDesignCheck design =
      new PreviewDesignCheck(
          new DeclaredGeometry.Outlines() {
            @Override
            public void use(List<OutlineLayer.Declaration> declarations) {
              useOutlines(declarations);
            }

            @Override
            public void noElements() {
              designHasNoElements();
            }
          });
  private DesignState.@Nullable Facts designBase;
  private final JLabel updateBadge = Ui.small("Updating", "accent-text");
  private final JPanel sceneHeader = new StudioPanel(new BorderLayout());
  private final JPanel sceneTools = new StudioPanel(new BorderLayout());
  private final PaneContent sceneControls = PaneContent.bar(sceneControls());
  // The layers menu's button once it stands in the mode row, or null while the scene has its own.
  private @Nullable JButton layers3d;
  private final ProvenanceNote provenance = new ProvenanceNote();
  private boolean updating;
  private final WorldSlices terrain;
  private final ReadoutNotes notes = new ReadoutNotes(this::leadingNoticeEnded);
  private final ReadoutRow readout = new ReadoutRow(() -> getWidth() - 2 * PaneContent.inset());
  private final JPanel statusRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
  private final JPanel readoutRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
  private final LegendShelf legendShelf = new LegendShelf();
  private String readoutText;
  private @Nullable String footprintStatus;
  private final Runnable unsubscribeTheme;
  private final JPanel center = new StudioPanel(new CardLayout());
  private @Nullable JComponent tools;
  private final CanvasHints hints = new CanvasHints();

  /// A cell the pointer is over.
  ///
  /// @param element the element of the design whose cell is drawn there, or null over the world
  /// @param exact whether `cell` is the cell drawn there. Far ground is drawn in two by two blocks
  ///   at the height of the highest, so there only `x` and `z` are true and the level is not shown
  ///   or copied.
  /// @param solid the cell the camera goes by, for zooming at the pointer and for walking: that of
  ///   the nearest solid face or design cell, whether see-through dims it or not. It is `cell`
  ///   unless that shows through dimmed ground, and null where the ground in front of it names no
  ///   cell.
  /// @param change what the open plan does to the cell, in words, or null when it does nothing
  public record Pointed(
      org.assemblyengine.studio.serve.Point cell,
      @Nullable String element,
      boolean exact,
      org.assemblyengine.studio.serve.@Nullable Point solid,
      @Nullable String change) {
    /// A cell with nothing solid in front of it, and that no plan changes.
    public Pointed(
        org.assemblyengine.studio.serve.Point cell, @Nullable String element, boolean exact) {
      this(cell, element, exact, cell, null);
    }

    /// A cell that is the one drawn.
    public Pointed(org.assemblyengine.studio.serve.Point cell, @Nullable String element) {
      this(cell, element, true);
    }

    /// This cell as one that shows through dimmed ground, with `ground` in front of it.
    public Pointed shownThrough(Optional<Pointed> ground) {
      return new Pointed(cell, element, exact, ground.map(Pointed::cell).orElse(null), change);
    }
  }

  /// Why Copy position has nothing to copy, or null when it has a cell.
  public @Nullable String copyPositionUnavailable() {
    var last = pointer.lastPointed();
    if (last == null) return "Point at a cell in the 3D, Top or Side view first.";
    return last.exact()
        ? null
        : "Point at nearer ground to copy a position. Far ground is drawn without its height.";
  }

  /// A search for the cell under a ray. It is made on the event thread, where the scene's tiles and
  /// design are read, and run on a worker, so it must hold what it needs.
  public interface PointerPick {
    /// The cell, or empty for none. `cancelled` turns true when the answer is no longer wanted.
    Optional<Pointed> find(BooleanSupplier cancelled);
  }

  static final int POINTER_TRAVEL_PIXELS = PreviewPointer.TRAVEL_PIXELS;
  private final PreviewPointer pointer =
      new PreviewPointer(this::sceneProjection, this::showReadout);
  private final ElementPickBanner pickBanner = new ElementPickBanner(this::cancelElementPick);
  private boolean usedGripKeys;
  private final PreviewCanvas layers =
      new PreviewCanvas(
          center,
          hints,
          pickBanner,
          newElementsNotice,
          new PreviewCanvas.Layout() {
            @Override
            public int contentLeft() {
              return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION
                  ? sliceView().drawingBounds().x
                  : 0;
            }

            @Override
            public int contentTop() {
              return canvasContentTop();
            }

            @Override
            public int floorReserve() {
              return sliceFloorReserve();
            }

            @Override
            public void laidOut() {
              if (pointer.clipChanged()) showReadout();
            }
          });
  private final JLayeredPane canvas = layers.component();
  private final PlanChangesView planChanges =
      new PlanChangesView(PlanChangesView.Subject.PLAN, this::planLookChanged, this::frameChange);
  private org.assemblyengine.studio.serve.@Nullable Point drawingPointer;
  private boolean drawingActive;
  private final ModeBar header;
  // Whether the mode bar and the hint now show walking.
  private boolean walkStyleShown;
  private final JPanel footer = new StudioPanel(new BorderLayout());
  private volatile @Nullable ReviewComparison comparison;
  private final SlicePane slices;
  private final ProfileView profile = new ProfileView();
  // The same chart again, for the panel below the view.
  private final ProfileView profilePanel = new ProfileView();
  private Runnable profileSourcesChanged = () -> {};
  private Consumer<Runnable> profileFrameMove = Runnable::run;
  private final ProfileFeeds profileFeeds = new ProfileFeeds(this::refreshProfile);
  private final RenderPanel renders = new RenderPanel();
  private final List<Consumer<@Nullable String>> elementPickListeners =
      new CopyOnWriteArrayList<>();
  private final List<Runnable> modeListeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> optionListeners = new CopyOnWriteArrayList<>();

  private final ElementPicker elementPicker;
  private final ScenePicks picks;
  private final PointerOwnership pointerOwnership = new PointerOwnership();

  private final SceneFraming framing;
  private final OpeningPreview openingPreview;
  private final ViewPose pose;
  private final SeeThroughControl seeThrough = new SeeThroughControl();
  private final ViewNavigation navigation;
  private final ViewportGeometry viewport;
  private ViewMode mode = ViewMode.SCENE;
  private volatile boolean closed;
  private @Nullable Span shownStop;
  private @Nullable Span shownSetting;
  private @Nullable Span runStop;
  private @Nullable HandleLayer handles;
  private @Nullable ToolLayer toolLayer;
  private final AnnotationCanvas annotationCanvas;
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
  private final OverlayControls overlayControls =
      new OverlayControls(extensionOverlays, this, canvas, legendShelf.shelf());

  private @Nullable ActionContext actions;

  // For the menus and finding links, which are offered only once the actions are attached.
  private ActionContext attached() {
    return Objects.requireNonNull(actions);
  }

  public void attachActions(ActionContext actions) {
    disconnectAvailability.run();
    this.actions = actions;
    disconnectAvailability = actions.onAvailabilityChanged(this::refreshNoticeSlot);
    bindEditKeys(this);
    bindEditKeys(sliceView());
    bindRenderKeys();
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

  /// The camera keys of a saved render are plain keys, so they act only while the render image has
  /// focus. Binding them on the window would take letters, Home and the page keys from the editor.
  private void bindRenderKeys() {
    var target = renders.cameraKeyTarget();
    for (var id : CameraActions.ids()) {
      var key = Actions.get(id).keyStroke();
      if (key == null) continue;
      target.getInputMap(JComponent.WHEN_FOCUSED).put(key, id);
      target
          .getActionMap()
          .put(
              id,
              new AbstractAction() {
                // A disabled action does not consume the key, so while the camera is unavailable
                // Page up, Page down and Home still scroll the image.
                @Override
                public boolean isEnabled() {
                  return renders.cameraAvailable();
                }

                @Override
                public void actionPerformed(ActionEvent event) {
                  if (actions != null) MenuBars.dispatch(actions, id);
                }
              });
    }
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
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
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

  public void designMessage(@Nullable JComponent message) {
    previewNotices.designMessage(message);
  }

  /// Shows a stop with the setting it names, framed together; `setting` is null when it names none.
  public void showStop(@Nullable Span span, @Nullable Span setting) {
    shownStop = span;
    shownSetting = setting;
    if (span != null) {
      clearSurveyStop();
      runStop = null;
      outlineStop(span, setting);
    } else if (runStop == null) outlineStop(null, null);
  }

  /// Shows where a run stopped, over the stop [#showStop] holds, which returns when this one goes.
  /// Escape here takes it away too.
  ///
  /// @return what takes this outline away, and no later one
  public Registration showRunStop(Span span) {
    clearSurveyStop();
    runStop = span;
    outlineStop(span, null);
    return () -> {
      if (runStop == span) clearRunStop();
    };
  }

  private void clearRunStop() {
    runStop = null;
    // Nothing frames the stop that returns: the builder was not asking for it.
    slices.showStop(shownStop, shownSetting, false);
    repaint();
  }

  private void outlineStop(@Nullable Span span, @Nullable Span setting) {
    if (span != null && (mode == ViewMode.RENDER || mode == ViewMode.PROFILE))
      setMode(ViewMode.SCENE);
    slices.showStop(span, setting, mode == ViewMode.PLAN || mode == ViewMode.ELEVATION);
    if (span != null && mode == ViewMode.SCENE) frameSelection(SlicePane.stopFrame(span, setting));
    repaint();
  }

  private @Nullable Span drawnStop() {
    return runStop != null ? runStop : shownStop;
  }

  private @Nullable Registration surveyStop;

  /// Frames a place a survey stopped at and outlines its cells, until another stop is shown, Escape
  /// is pressed here or [#clearSurveyStop] is called.
  ///
  /// @return what takes this outline away, and no later one
  public Registration showSurveyStop(Span span) {
    clearSurveyStop();
    setMode(ViewMode.SCENE);
    var min = span.min();
    var max = span.max();
    var outline =
        new Viewport.Outline(
            new Workspace.Point(min.x(), min.y(), min.z()),
            // A box's far corner is past its last cell, so one cell has an outline too.
            new Workspace.Point(max.x() + 1.0, max.y() + 1.0, max.z() + 1.0),
            "cad-conflict",
            "stroke-selection",
            Viewport.LineStyle.SOLID);
    var legend = new Viewport.LegendEntry("Survey stop", "cad-conflict");
    var shown =
        extensionOverlays.register(
            "survey-stop", new Viewport.Overlay(List.of(outline), List.of(legend), ""));
    surveyStop = shown;
    frameFinding(SlicePane.stopExtent(span));
    return () -> {
      if (surveyStop == shown) clearSurveyStop();
    };
  }

  /// The cells of the solve stop that is outlined, or null, for tests.
  public @Nullable Span shownStopForTest() {
    return drawnStop();
  }

  boolean surveyStopShown() {
    return surveyStop != null;
  }

  /// Whether an outline is up that Escape in this view takes away: a survey's or a run's.
  boolean escapableStopShown() {
    return surveyStopShown() || runStop != null;
  }

  /// Takes the outline of a survey's stop away, if one is up.
  public void clearSurveyStop() {
    if (surveyStop == null) return;
    surveyStop.close();
    surveyStop = null;
  }

  /// The outline of a survey's stop, or null, for tests.
  public Viewport.@Nullable Overlay surveyStopForTest() {
    return extensionOverlays.snapshot("survey-stop");
  }

  public void showPreviewProgress(TileStreamer.@Nullable PreviewProgress progress) {
    previewNotices.loading().world(progress);
    if (openingPreview.progress(progress, hasShownMesh())) {
      push();
      showReadout();
      publishSelectionVisibility();
    }
    refreshPreviewProgress();
    refreshEmptyState();
  }

  public void showPreviewProblem(String owner, TileStreamer.@Nullable PreviewProgress problem) {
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

  public @Nullable String previewProgressUnavailable(String id) {
    return previewNotices.progressUnavailable(mode, id);
  }

  /// What Details opens for the notice on show, or null when there is none or it has no details.
  public @Nullable String previewNoticeDetails() {
    return previewNotices.progressDetails(mode);
  }

  public void runPreviewProgress(String id) {
    previewNotices.runProgress(mode, id);
  }

  /// Names the current shape or selected element while it is outside the frame, or while a new
  /// selection is too small to see. Fit and Show in view are the builder's ways to move the camera.
  public @Nullable String selectionOutOfView() {
    var sight = selection.sight(selectionSituation(), this::sceneSight, slices::selectionOutOfView);
    return sight.outOfView() ? selection.name() : null;
  }

  /// Whether the slice's only representation of the selection is turned off.
  public boolean sliceSelectionHiddenByOutlines() {
    return (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION)
        && slices.selectionHiddenByOutlines();
  }

  /// A footprint can be framed in Top while its saved-world plane is unavailable elsewhere.
  public @Nullable String footprintSelectionUnavailable() {
    return footprintMessage(selection.pathUnavailable(selectionSituation()));
  }

  /// Why Show in view cannot frame the selected geometry.
  public @Nullable String selectionFramingUnavailable() {
    if (sliceSelectionHiddenByOutlines()) return "Design outlines are hidden.";
    var unavailable = footprintMessage(selection.framingUnavailable(selectionSituation()));
    if (unavailable != null || designBase == null) return unavailable;
    // The footer stays free for the notices that already compete for it; this reason is for the
    // command that cannot run and for anyone who asks why.
    return selection.absence(selectionSituation(), designBase.engine());
  }

  /// The same settings that the preview names when the selection is hidden.
  public @Nullable SelectionObstruction selectionObstruction() {
    return selection.obstruction(selectionSituation());
  }

  /// A workspace action scoped to the selection described in the preview footer.
  public record SelectionNotice(String message, String actionId, String label, Runnable invoke) {}

  public void selectionNotice(@Nullable SelectionNotice notice) {
    previewNotices.selectionOverride(notice);
  }

  private record SelectionVisibility(
      @Nullable Shown shown,
      @Nullable SelectionObstruction obstruction,
      @Nullable String blocked,
      boolean canPickCells,
      boolean canPickDeclarations) {}

  private @Nullable SelectionVisibility selectionVisibility;

  /// Tracks the selection reference and the settings a reveal can restore. The owner removes all
  /// three listeners together when its workspace closes.
  public Runnable observeSelectionView(Runnable visibilityChanged, Runnable viewChanged) {
    PropertyChangeListener visibility = event -> visibilityChanged.run();
    Consumer<Camera> camera = ignored -> viewChanged.run();
    Runnable options = viewChanged::run;
    addPropertyChangeListener("selectionVisibility", visibility);
    onCameraChange(camera);
    onOptionChange(options);
    return () -> {
      removePropertyChangeListener("selectionVisibility", visibility);
      navigation.removeCameraListener(camera);
      optionListeners.remove(options);
    };
  }

  private void publishSelectionVisibility() {
    syncSelectionFill();
    var previous = selectionVisibility;
    selectionVisibility =
        new SelectionVisibility(
            selectionShown(),
            selectionObstruction(),
            selectionFramingUnavailable(),
            canPickSceneCells(),
            hasSceneDeclarationsToPick());
    firePropertyChange("selectionVisibility", previous, selectionVisibility);
  }

  /// Why the overlay's Show and Dismiss commands are unavailable, or null when they can run. A
  /// comparison uses its own frame, so the commands wait for the scene to return.
  public @Nullable String newElementsUnavailable() {
    return newElementsNotice.unavailable(selection.unseen(), comparison != null);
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
  public @Nullable String dismissNewElementsUnavailable() {
    return newElementsNotice.dismissUnavailable(selection.unseen(), comparison != null);
  }

  /// The name of the notice's Show command, by how many elements it names, so its button, the menu
  /// and the command palette say the same.
  public String showNewElementsName() {
    return NewElementsNotice.showName(selection.unseen());
  }

  private ViewSelection.Situation selectionSituation() {
    return new ViewSelection.Situation(
        mode, closed, comparison != null, hasToolSession(), slices.isPlanShowing(), pose.cut());
  }

  private Sight sceneSight(SliceSource.Extent box) {
    boolean awaitingDrawing = cards.emptyShowing() || openingShown();
    if (rendering.failed() || awaitingDrawing && !framing.moved()) return Sight.UNKNOWN;
    var sight = sceneProjection().sight(box, StudioTheme.px("icon-sm"));
    // The builder's pose can tell what is outside the view before it can show what is inside.
    return awaitingDrawing && sight == Sight.IN ? Sight.UNKNOWN : sight;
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
    previewNotices.selection(name, text);
    previewNotices.absence(visibility.canShow() ? noPlaceReason(situation) : null);
    refreshNoticeSlot();
    var blocked = visibility.canShow() ? null : visibility.footerText();
    if (!Objects.equals(footprintStatus, blocked)) {
      footprintStatus = blocked;
      showReadout();
    }
    if (offSiteChanged) refreshEmptyState();
    publishSelectionVisibility();
  }

  private @Nullable String noPlaceReason(ViewSelection.Situation situation) {
    return designBase == null ? null : selection.absence(situation, designBase.engine());
  }

  private String selectionMessage(ViewSelection.Visibility visibility, @Nullable String name) {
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
    // Layout can place the initial frame and refresh the notice again before returning, so the
    // notice is read again here.
    newElementsNotice.recheckWhile(selection.unseen().notice().awaitingProjection());
  }

  /// Whether the new elements notice will ask again where they are, for tests.
  boolean newElementsRecheckPending() {
    return newElementsNotice.recheckPending();
  }

  /// How long the new elements notice waits before it asks again, for tests.
  void newElementsRecheckDelay(int millis) {
    newElementsNotice.recheckDelay(millis);
  }

  /// The text of the notice over the 3D view that names new elements, or null while it is hidden.
  public @Nullable String newElementsNotice() {
    return newElementsNotice.visibleText();
  }

  /// What the 3D view says when none of the site is in its frame.
  public static final String SITE_OUT_OF_VIEW = "The site is out of view";

  /// The out of view notice's button for an element the builder has not yet seen in view.
  public static final String SHOW_NEW_ELEMENT = "Show the new element";

  /// The same button when the notice names more than one new element.
  public static final String SHOW_NEW_ELEMENTS = "Show the new elements";

  /// Where the selected shape's caption was last painted, for tests: in [#sliceView] coordinates
  /// while a slice shows and in this pane's otherwise, or null when none was painted.
  public @Nullable Rectangle selectionCaptionForTest() {
    return outlines.currentLabel();
  }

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
    if (all != null && mode == ViewMode.SCENE) navigation.frameSelection(all, true);
    refreshOutOfView();
  }

  /// The notice's close button: the builder has seen the names, so they are new no longer and the
  /// camera stays where it is.
  public void dismissNewElements() {
    selection.unseen().dismissNotice();
    refreshOutOfView();
  }

  /// Where the 3D selection is, for the Show in view and Reveal commands: its name, its levels, its
  /// footprint on x and z, and whether it is a horizontal path.
  public record Shown(
      String name,
      int bottom,
      int top,
      boolean horizontalPath,
      int minX,
      int maxX,
      int minZ,
      int maxZ) {
    public Shown(String name, int bottom, int top, boolean horizontalPath) {
      this(
          name,
          bottom,
          top,
          horizontalPath,
          CutRegion.OPEN_LOW,
          CutRegion.OPEN_HIGH,
          CutRegion.OPEN_LOW,
          CutRegion.OPEN_HIGH);
    }

    public Shown(String name, int bottom, int top) {
      this(name, bottom, top, false);
    }

    /// Whether the cut leaves out the whole selection. A selection that is only partly inside the
    /// region still shows, and a footprint that is not known counts as reaching everywhere.
    public boolean hiddenByCut(@Nullable CutRegion cut) {
      if (cut == null) return false;
      if (horizontalPath) return cut.hidesFace(bottom, minX, minZ, maxX, maxZ, true);
      return cut.hidesBox(minX, bottom, minZ, maxX, top, maxZ);
    }

    /// The cut with its active face moved just clear of the selection, which shows it whole and
    /// changes nothing else about the cut. Null when that leaves no cut at all.
    public @Nullable CutRegion revealedFrom(CutRegion cut) {
      int level = horizontalPath && top > Integer.MIN_VALUE ? top - 1 : top;
      long clear =
          switch (cut.active()) {
            case MIN_X -> (long) maxX + 1;
            case MAX_X -> (long) minX - 1;
            case MIN_Y -> (long) level + 1;
            case MAX_Y -> (long) bottom - 1;
            case MIN_Z -> (long) maxZ + 1;
            case MAX_Z -> (long) minZ - 1;
          };
      return cut.withActiveAt(
          (int) Math.clamp(clear, CutRegion.OPEN_LOW + 1L, CutRegion.OPEN_HIGH - 1L));
    }
  }

  public @Nullable Shown selectionShown() {
    if (footprintSelectionUnavailable() != null) return null;
    return selection.shown(mode, comparison != null);
  }

  public void designLayerShown(boolean shown) {
    designLayerShown = shown;
    syncSelectionFill();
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
      // Judge what is in sight from the orbit view the framing will fit from.
      navigation.leaveWalk();
      // Only a null box comes back as null.
      var frame = Objects.requireNonNull(selection.withLevels(bounds));
      navigation.frameSelection(frame, sceneSight(frame) == Sight.TOO_SMALL);
    }
    refreshOutOfView();
  }

  private PreviewNotices.Context noticeContext() {
    // Path edit hints can share the footer with the owner of a solve. Without an edit hint,
    // a missing or hidden outline needs the readout to itself.
    boolean editHint = !gripEditingGuidance().isEmpty();
    return new PreviewNotices.Context(
        mode,
        openingPreview.explicitOpening() && openingShown(),
        tools != null,
        readout.showsGrip(),
        editHint,
        notes.leads() || footprintStatus != null && !editHint,
        drawingActive,
        designBase);
  }

  private void refreshNoticeSlot() {
    mountPreviewNotice(noticeContext());
  }

  private @Nullable TerrainNotice terrainNotice() {
    var situation = selectionSituation();
    groundPaths.trackSelection(
        updating || design.olderBinding() || rendering.failed()
            ? null
            : selection.terrainFootprint(situation));
    if (!situation.showsScene()) return null;
    var through = seeThroughNotice();
    if (through != null) return through;
    if (siteOutOfView || openingShown()) return null;
    return groundPaths.selectionBelowTerrain(cutRegion()) ? TerrainNotice.BELOW_TERRAIN : null;
  }

  private ModeBar createModeBar() {
    return new ModeBar(
        this::chooseMode,
        this::setSeeThrough,
        new ModeBar.Selection(this::seeThroughSelection, this::syncSelectionItem),
        on -> renders.showDetails(on),
        this::chooseWalk);
  }

  private void syncSelectionItem(JCheckBoxMenuItem item) {
    var reason = seeThroughSelectionUnavailable();
    item.setSelected(seesThroughToSelection());
    item.setEnabled(reason == null);
    item.setToolTipText(reason);
    item.getAccessibleContext()
        .setAccessibleDescription(
            reason == null
                ? "Makes terrain in front of the selected element partly transparent."
                : reason);
  }

  // What the preview says while see-through is on, or null while it is off.
  private @Nullable TerrainNotice seeThroughNotice() {
    var shown = seeThrough.showing().shown();
    if (shown.nearby()) return TerrainNotice.SEE_THROUGH;
    return shown.element() == null
        ? null
        : TerrainNotice.through(shown.element(), shown.extension());
  }

  private void toggleBuriedCells(TerrainNotice expected) {
    if (Objects.equals(terrainNotice(), expected))
      dispatchPreviewAction(PreviewNotices.TOGGLE_BURIED, () -> setSeeThrough(!isSeeThrough()));
    else refreshNoticeSlot();
  }

  public void previewTools(JComponent strip) {
    tools = strip;
    layers.palette(strip);
    slices.consolidateNotice(this::refreshNoticeSlot);
  }

  /// Puts the view's commands in the mode row and takes the 3D controls' own row away, so the view
  /// has one row above it and the scene gets the rest.
  public void headerActions(JComponent... commands) {
    sceneTools.remove(sceneControls);
    var show = layersButton(Buttons.quiet(Icons.get("layers"), "Show layers"));
    layers3d = show;
    var strip = new JComponent[commands.length + 1];
    strip[0] = show;
    System.arraycopy(commands, 0, strip, 1, commands.length);
    header.actions(Ui.row(StudioTheme.px("space-2"), strip));
    refreshEmptyState();
  }

  /// Says where the scene's data comes from, at the end of the readout: `full` where it fits beside
  /// the coordinates and `brief` where it does not, with the whole of it in the tooltip.
  public void provenance(String brief, String full) {
    provenance.say(brief, full);
  }

  /// Captions start past the tool palette that floats over the canvas's leading edge, as the hints
  /// do. Placed beside it as an obstacle, a long name would still be fitted to the whole width and
  /// end up under the palette.
  private Rectangle outlineLabelRoom(Rectangle clip) {
    var palette = layers.paletteBounds();
    if (palette == null) return clip;
    var surface = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION ? sliceView() : this;
    var rail = SwingUtilities.convertRectangle(canvas, palette, surface);
    int left = rail.x + rail.width + StudioTheme.px("space-8");
    if (left <= clip.x) return clip;
    int right = clip.x + clip.width;
    return new Rectangle(left, clip.y, Math.max(0, right - left), clip.height);
  }

  private List<Rectangle> outlineLabelObstacles() {
    boolean slice = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    var obstacles = new ArrayList<Rectangle>();
    if (handles != null) obstacles.addAll(handles.outlineObstacles());
    // Top and Side draw the selected element's own frame, handles and name tag under the outline.
    // The caption sat on them and hid the tag and the top left handle.
    if (slice) obstacles.addAll(sliceView().selectionMarkBounds());
    var hint = hints.boundsIn(canvas, slice ? sliceView() : this);
    if (hint != null) obstacles.add(hint);
    return obstacles;
  }

  /// Shows how to orbit and zoom over the 3D view while `wanted` says the builder has not yet done
  /// either, and runs `used` the first time one is done here. The answer is asked again at each
  /// change, so a turn made in another window takes the hint away in this one too.
  public void cameraHint(BooleanSupplier wanted, Runnable used) {
    hints.cameraHint(wanted, used);
    syncCameraHint();
  }

  /// The hint is for a drawn 3D scene with nothing else asking for the builder's attention. A grip
  /// hint, a drawing prompt and an element pick each say what the pointer does right now.
  private void syncCameraHint() {
    boolean show =
        mode == ViewMode.SCENE
            && comparison == null
            && !rendering.failed()
            && !cards.showing()
            && !hints.gripVisible()
            && !layers.promptShowing()
            && !elementPicker.isActive()
            && !hasToolSession()
            && (hints.cameraWanted() || pose.walking());
    if (!hints.showCamera(show)) return;
    canvas.revalidate();
    canvas.repaint();
  }

  /// The builder turned or zoomed the 3D view, by pointer or by key, so they know how.
  private void cameraControlUsed() {
    if (!hints.cameraWanted()) return;
    hints.cameraUsed();
    syncCameraHint();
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

  public void cellRoleNames(Map<Viewport.CellRole, String> names) {
    slices.roleNames(names);
  }

  /// Builds the pane. It does nothing with the GPU until it is first shown.
  ///
  /// @param source what to draw
  /// @param status shows a line in the window's status bar
  public View3dPane(SceneSource source, Consumer<String> status) {
    this(source, status, Camera.initial(), false);
  }

  /// Builds the pane looking from `home`, which the view returns to when its camera is reset.
  ///
  /// @param source what to draw
  /// @param status shows a line in the window's status bar
  /// @param home where the view starts, such as a camera framed on the site's design
  public View3dPane(SceneSource source, Consumer<String> status, Camera home) {
    this(source, status, home, true);
  }

  private View3dPane(SceneSource source, Consumer<String> status, Camera home, boolean homeReady) {
    super(new BorderLayout());
    this.source = source;
    selectionFill = new SelectionFill(source);
    rendering = new SceneRendering(selectionFill, this::presentLatestFrame, this::fail);
    this.status = status;
    pose = new ViewPose(home);
    viewport = new ViewportGeometry(pose, this, layers, sceneHeader);
    framing = new SceneFraming(home, homeReady, this::place, this::outlineDeadlinePassed);
    openingPreview = new OpeningPreview(framing, home);
    setFocusable(true);
    planChanges.onDismiss(this::closeComparison);
    // A card layout asks for the largest size of its cards, and the mode bar and the controls above
    // Top and Side add to it. The dock sizes the editor's tab row from the tabs' preferred
    // heights, so a pane that asks for more than the editor shrinks the findings. The pane takes
    // whatever room its tab gives it, as the 3D view always did.
    setMinimumSize(new Dimension(0, 0));
    setPreferredSize(new Dimension(0, 0));
    StudioTheme.bg(this, "surface-canvas");

    var sceneCard = buildSceneCard();
    slices =
        new SlicePane(
            text -> {
              notes.slice(text);
              showReadout();
            },
            this::sliceModeChanged);
    elementPicker =
        new ElementPicker(
            this,
            sliceView(),
            this::elementPickNames,
            this::pickDrawnElement,
            new PickPresentation());
    picks = new ScenePicks(design, outlines, viewport, slices, elementPicker, this::pickNote);
    navigation = buildNavigation();
    previewNotices =
        new PreviewNotices(this, slices, this::dispatchPreviewAction, this::refreshNoticeSlot);
    slices.outlines(outlines, this::toggleOutlines);
    slices.overlays(extensionOverlays);
    bindOverlayPointer();
    terrain = new WorldSlices(source, this::worldSlicePainted, this::worldSliceFailed);
    center.setOpaque(false);
    center.add(sceneCard, SCENE_CARD);
    mountPreviewCards();
    header = createModeBar();
    syncProfileTab();
    add(header, BorderLayout.NORTH);
    bindSliceInteractions();
    mountReadout();
    mountFooterNotices();
    add(footer, BorderLayout.SOUTH);
    // The footer's rows come and go as the design's state changes. The drawing's frame includes the
    // footer's height, so a row appearing over the bottom of Top or Side never shifts the grid.
    sliceView().overlaidBottom(footer::getHeight);
    sliceView().drawingInsetBottom(this::drawingPromptInset);
    sliceView()
        .onPan(() -> {
          pointer.slicePanned();
          refreshOutOfView();
          showReadout();
        });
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
    groundPaths.connect(source, this::groundPathsChanged, this::refreshNoticeSlot);
    annotationCanvas = connectAnnotationCanvas();
    source.onChange(sourceChanged);
  }

  private AnnotationCanvas connectAnnotationCanvas() {
    var canvasOverlay = new AnnotationCanvas(this, layers);
    sliceView()
        .annotationOverlay(
            event ->
                !hasToolSession()
                    && !isPickingElement()
                    && comparison == null
                    && canvasOverlay.handleSliceMouse(event),
            g -> {
              if (comparison == null) canvasOverlay.paintSlice(g, sliceView());
            });
    sliceView().onViewChange(canvasOverlay::cameraOrLayoutChanged);
    return canvasOverlay;
  }

  public AnnotationCanvas annotationCanvas() {
    return annotationCanvas;
  }

  /// Frames an annotation box in the active 3D or slice view.
  public void frameAnnotationBox(Annotation.Box box) {
    var extent =
        new SliceSource.Extent(
            box.min().x(),
            box.min().y(),
            box.min().z(),
            box.max().x(),
            box.max().y(),
            box.max().z());
    frameFinding(extent);
  }

  List<TileMesh> visibleWorldMeshes() {
    return source.meshes();
  }

  void layoutAnnotationOverlays() {
    layers.layoutAnnotations();
  }

  // Needs the pose, the framing, the viewport, the slices, the element picker and the opening.
  private ViewNavigation buildNavigation() {
    return new ViewNavigation(
        pose,
        framing,
        viewport,
        slices,
        () -> mode,
        elementPicker,
        openingPreview,
        pointer,
        this::cameraPlaced);
  }

  private StudioPanel buildSceneCard() {
    // The empty state sits on a card of its own: a card layout shows and hides its cards, and the
    // empty state's visibility belongs to the scene.
    var sceneCard =
        new StudioPanel(new BorderLayout()) {
          {
            enableEvents(
                AWTEvent.MOUSE_EVENT_MASK
                    | AWTEvent.MOUSE_MOTION_EVENT_MASK
                    | AWTEvent.MOUSE_WHEEL_EVENT_MASK);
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
          protected void processMouseWheelEvent(MouseWheelEvent event) {
            forward(event);
          }
        };
    sceneCard.setOpaque(false);
    StudioTheme.bg(sceneTools, "surface-header");
    outlineSetupNotice.setName("previewOutlineSetup");
    outlineSetupNotice.setBorder(Ui.pad(0, PaneContent.inset(), 0, 0));
    outlineSetupNotice.setVisible(false);
    sceneTools.add(outlineSetupNotice, BorderLayout.CENTER);
    sceneTools.add(sceneControls, BorderLayout.EAST);
    sceneHeader.setOpaque(false);
    sceneHeader.add(sceneTools, BorderLayout.NORTH);
    sceneHeader.add(checkedBar, BorderLayout.SOUTH);
    sceneCard.add(sceneHeader, BorderLayout.NORTH);
    sceneCard.add(cards.component(), BorderLayout.CENTER);
    return sceneCard;
  }

  private void mountPreviewCards() {
    var sliceCard = new StudioPanel(new BorderLayout());
    sliceCard.setOpaque(false);
    sliceCard.add(planBar.component(), BorderLayout.NORTH);
    sliceCard.add(slices, BorderLayout.CENTER);
    center.add(sliceCard, SLICES_CARD);
    center.add(profile, PROFILE_CARD);
    center.add(renders, RENDER_CARD);
    installPreviewMenu(renders.cameraKeyTarget(), "Render actions", RENDER_MENU);
    installPreviewMenu(profile, "Profile actions", PROFILE_MENU);
    profile.onFrame(this::frameProfileCells);
    profilePanel.onFrame(this::frameProfileCells);
    canvas.add(center, JLayeredPane.DEFAULT_LAYER);
    hints.mountOn(canvas);
    legendShelf.mountTooltipOn(canvas);
    canvas.add(pickBanner.bar(), JLayeredPane.PALETTE_LAYER);
    canvas.add(newElementsNotice, JLayeredPane.PALETTE_LAYER);
    layers.planBar(planChanges.bar(), planChanges.divider());
    add(canvas, BorderLayout.CENTER);
  }

  @Override
  public void doLayout() {
    super.doLayout();
    if (comparison != null || mode != ViewMode.SCENE) return;
    // Refitting belongs to pane layout, outside the prompt's own layout. During entry and
    // validation, keep the drawing's current pose even as the available area changes.
    framing.layout(outlines::authoredFramingExtent, framingView(), !drawingActive);
  }

  private void bindSliceInteractions() {
    // The slice reads again only when the design's cells are showing, and says so then. A selected
    // plan's cells are not read, so the readout follows the layer and section on its own.
    slices
        .view()
        .onViewChange(() -> {
          if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) elementPicker.clearTarget();
          pointer.sliceViewChanged(sliceView().layerY(), sliceView().sectionZ());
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
    slices
        .view()
        .onPlanSelect(ignored -> {
          refreshPlanStateBar();
          showReadout();
        });
    slices.onPointer((text, cell) -> {
      pointer.slicePointed(cell == null ? null : new PreviewPointer.SlicePoint(cell, text));
      showReadout();
    });

    slices.onElementHover(elementPicker::hoverSlice);
  }

  private void mountReadout() {
    StudioTheme.bg(footer, "surface-header");
    statusRow.setOpaque(false);
    updateBadge.setName("previewUpdating");
    updateBadge.setIcon(Icons.get("reload", StudioTheme.px("icon-sm"), "accent-text"));
    updateBadge.setBorder(Ui.pad(0, StudioTheme.px("space-4"), 0, StudioTheme.px("space-4")));
    StudioTheme.bg(updateBadge, "info-bg");
    updateBadge.setOpaque(true);
    updateBadge.setVisible(false);
    updateBadge.setToolTipText("The engine is checking the design.");
    statusRow.add(updateBadge, BorderLayout.WEST);
    statusRow.add(readout.component(), BorderLayout.CENTER);
    statusRow.add(legendShelf.shelf(), BorderLayout.EAST);
    readoutRow.setOpaque(false);
    readoutRow.add(statusRow, BorderLayout.CENTER);
    readoutRow.add(provenance, BorderLayout.EAST);
    var footerReadout = PaneContent.bar(readoutRow);
    footerReadout.setBorder(
        Ui.pad(
            StudioTheme.px("space-4"),
            PaneContent.inset(),
            StudioTheme.px("space-4"),
            PaneContent.inset()));
    footer.add(footerReadout, BorderLayout.NORTH);
  }

  private void mountFooterNotices() {
    previewNotices.bindActions(
        this::showSelectionInView, this::retryEdit, this::mode, this::toggleBuriedCells);
    footer.add(previewNotices.slot(), BorderLayout.CENTER);
  }

  private void dispatchPreviewAction(String id, Runnable fallback) {
    if (actions != null) MenuBars.dispatch(actions, id);
    else fallback.run();
  }

  /// The commands for the element the menu names, in the site tree's group order: its source, then
  /// other places it can be seen, then copies. Rename and findings stay with the tree's row. There
  /// is no Select row: the right click that opens the menu has already selected the element.
  private static final List<List<String>> ELEMENT_MENU =
      List.of(
          List.of("element.open-in-editor"),
          List.of("view.show-selection", "view.inspector"),
          List.of("element.copy-name", "view.copy-position"));

  /// The views the pane can show, which every menu of the pane offers.
  private static final List<String> MODE_MENU =
      List.of(
          "scene.mode-3d",
          "scene.mode-plan",
          "scene.mode-elevation",
          "scene.mode-render",
          "scene.mode-profile");

  /// The commands that act on the view itself, which every canvas menu ends with.
  private static final List<List<String>> SCENE_MENU =
      List.of(
          MODE_MENU,
          List.of("view.zoom-reset", "camera.reset"),
          List.of("annotations.add-by-click"));

  /// The saved render's own commands, then the other views. Fit to site and Reset camera of the 3D
  /// view are left out: in Render they move the 3D camera, which the image does not show.
  private static final List<List<String>> RENDER_MENU =
      List.of(List.of("plan.render"), List.of("render.reset-camera"), MODE_MENU);

  /// The profile has no command of its own, so its menu offers the other views.
  private static final List<List<String>> PROFILE_MENU = List.of(MODE_MENU);

  private static final ContextMenus.Submenu SHOW_MENU =
      new ContextMenus.Submenu("Show", MenuBars.SHOW_LAYERS);

  private static final String OPEN_MENU = "studio.scene-menu";

  /// Shows a canvas menu at a point of the pane. A test has no screen to show one on.
  interface MenuDisplay {
    void show(JPopupMenu menu, int x, int y);
  }

  private MenuDisplay menuDisplay = (menu, x, y) -> menu.show(this, x, y);

  void menuDisplayForTest(MenuDisplay display) {
    menuDisplay = display;
  }

  /// Opens the canvas menu where the pointer clicked. The click selects what is under it first, as
  /// a primary click and a right click in the site tree do, and empty space clears the selection,
  /// so the menu names the element its commands act on or offers only the scene's commands.
  @Override
  public void menu(int x, int y) {
    if (!sceneMenuAllowed()) return;
    // A right click selects what is under it, and never picks an overlay item.
    if (!annotationClicked(x, y)) picks.click(x, y, pickContext());
    showSceneMenu(x, y);
  }

  /// Lets a right click anywhere on `surface`, and Shift+F10 or the Context Menu key while it has
  /// the focus, open the menu of `groups` at the pointer, or at the middle of the surface from the
  /// keyboard. The listener goes on every part, since Swing gives a click to the innermost part
  /// that listens and the render image listens for drags.
  private void installPreviewMenu(JComponent surface, String name, List<List<String>> groups) {
    var mouse =
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            menuAt(event);
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            menuAt(event);
          }

          private void menuAt(MouseEvent event) {
            if (!event.isPopupTrigger()) return;
            var at = SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), surface);
            showPreviewMenu(surface, name, groups, at.x, at.y);
          }
        };
    listenForMenu(surface, mouse);
    ContextMenus.installKeys(
        surface,
        () -> new Rectangle(surface.getWidth() / 2, surface.getHeight() / 2, 0, 0),
        (x, y) -> showPreviewMenu(surface, name, groups, x, y));
  }

  private static void listenForMenu(Component part, MouseAdapter mouse) {
    part.addMouseListener(mouse);
    if (part instanceof Container container)
      for (var child : container.getComponents()) listenForMenu(child, mouse);
  }

  /// Shows a preview's menu at a point of `surface`, through the same display as the canvas menu so
  /// a test can see it.
  private void showPreviewMenu(
      JComponent surface, String name, List<List<String>> groups, int x, int y) {
    var menu = previewMenu(surface, name, groups);
    if (menu == null) return;
    var at = SwingUtilities.convertPoint(surface, x, y, this);
    menuDisplay.show(menu, at.x, at.y);
  }

  private @Nullable JPopupMenu previewMenu(
      JComponent surface, String name, List<List<String>> groups) {
    return actions == null ? null : ContextMenus.build(name, actions, surface, groups);
  }

  /// The Render view's menu, for tests.
  @Nullable JPopupMenu renderMenu() {
    return previewMenu(renders.cameraKeyTarget(), "Render actions", RENDER_MENU);
  }

  /// The Profile view's menu, for tests.
  @Nullable JPopupMenu profileMenu() {
    return previewMenu(profile, "Profile actions", PROFILE_MENU);
  }

  private boolean sceneMenuAllowed() {
    return actions != null && mode == ViewMode.SCENE && !hasToolSession() && !isPickingElement();
  }

  private void showSceneMenu(int x, int y) {
    var menu = sceneMenu(selection.elementName());
    if (menu == null) return;
    coverCameraHintWhileOpen(menu);
    menuDisplay.show(menu, x, y);
  }

  private int openSceneMenus;

  /// The menu opens at the pointer, so near the canvas floor it covered part of the camera hint and
  /// the two read as one muddle. The hint is left undrawn while a menu is open. Menus are counted,
  /// since a menu opened over another is shown before the other is hidden. A cancelled menu is
  /// hidden as well, so only hiding counts down.
  private void coverCameraHintWhileOpen(JPopupMenu menu) {
    menu.addPopupMenuListener(
        new PopupMenuListener() {
          @Override
          public void popupMenuWillBecomeVisible(PopupMenuEvent event) {
            openSceneMenus++;
            hints.coverCamera(true);
          }

          @Override
          public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
            openSceneMenus = Math.max(0, openSceneMenus - 1);
            hints.coverCamera(openSceneMenus > 0);
          }

          @Override
          public void popupMenuCanceled(PopupMenuEvent event) {}
        });
  }

  /// Whether the camera hint is left undrawn for an open canvas menu, for tests.
  boolean cameraHintCoveredForTest() {
    return hints.cameraCovered();
  }

  /// The canvas menu for `element`, led by its name and its commands, or the scene's commands alone
  /// for null.
  @Nullable JPopupMenu sceneMenu(@Nullable String element) {
    var groups = new ArrayList<List<String>>();
    if (element != null) groups.addAll(ELEMENT_MENU);
    groups.addAll(SCENE_MENU);
    var name = element == null ? "Preview actions" : "Actions for " + element;
    return ContextMenus.build(name, attached(), this, element, groups, List.of(SHOW_MENU));
  }

  /// The menu's keyboard path, for a view that has focus and no pointer over it. It acts on the
  /// current selection and selects nothing, since there is no pointer to say what to select.
  private void bindSceneMenuKey() {
    var keys = getInputMap(WHEN_FOCUSED);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_F10, InputEvent.SHIFT_DOWN_MASK), OPEN_MENU);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_CONTEXT_MENU, 0), OPEN_MENU);
    getActionMap()
        .put(
            OPEN_MENU,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (sceneMenuAllowed()) showSceneMenu(getWidth() / 2, getHeight() / 2);
              }
            });
  }

  private void bindCameraInput() {
    bindSceneMenuKey();
    var mouse = new CameraMouse(this);
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addMouseWheelListener(mouse);
    MacGestures.onMagnify(this, magnification -> zoom(1 + magnification));
    bindWalkEscape();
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
    addPropertyChangeListener(
        "graphicsConfiguration",
        event -> {
          pointerGeometryChanged();
          push();
        });
    addHierarchyListener(e -> {
      if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) {
        start();
        push();
      }
    });
  }

  // Escape leaves walking, or else takes a survey's or a run's outline away. The action is
  // disabled when there is none of them, and Swing passes a key whose action is disabled on, so
  // Escape keeps every
  // other meaning in the pane.
  private void bindWalkEscape() {
    String id = "studio.leaveWalk";
    getInputMap(JComponent.WHEN_FOCUSED).put(javax.swing.KeyStroke.getKeyStroke("ESCAPE"), id);
    getActionMap()
        .put(
            id,
            new AbstractAction() {
              @Override
              public boolean isEnabled() {
                return pose.walking() || escapableStopShown();
              }

              @Override
              public void actionPerformed(ActionEvent event) {
                if (pose.walking()) leaveWalk();
                else if (surveyStopShown()) clearSurveyStop();
                else clearRunStop();
              }
            });
  }

  private void sceneSourceChanged() {
    if (closed) return;
    retireSceneFrame();
    pointer.scenePublished();
    if (SwingUtilities.isEventDispatchThread()) {
      groundPaths.refresh();
      refreshNoticeSlot();
    }
    var pair = comparison;
    if (pair != null) pair.worldChanged();
    if (captionQueued.compareAndSet(false, true))
      SwingUtilities.invokeLater(() -> {
        captionQueued.set(false);
        if (!closed) {
          if (pointer.refreshPublication()) showReadout();
          groundPaths.refresh();
          elementPicker.sceneCellsChanged();
          refreshSceneCaption();
          refreshNoticeSlot();
          publishSelectionVisibility();
        }
      });
  }

  // ---- lifecycle ----
  public void compareReview(
      @Nullable Review review,
      List<ReviewLayer.Box> boxes,
      ReviewMarks marks,
      AddressChanges.@Nullable Change selected,
      boolean cellsPending) {
    if (review == null) {
      if (comparison != null) {
        var old = comparison;
        comparison = null;
        pointer.comparisonChanged(false);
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
      comparison = new ReviewComparison(source, pose.framingCamera());
      elementPicker.clearTarget();
      pointer.comparisonChanged(true);
      showReadout();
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
    publishSelectionVisibility();
  }

  /// Frames the cells from `low` to `high` inclusive in the review, which has its own camera, or in
  /// the 3D view when no comparison is showing.
  public void frameReview(double[] low, double[] high) {
    var pair = comparison;
    if (pair != null) pair.frame(low, high);
    else
      goToPlace(
          Camera.framing(low, high, pose.framingCamera().yaw(), pose.framingCamera().pitch()));
  }

  public boolean comparisonDrawn() {
    return comparison != null && comparison.drawn();
  }

  /// Whether a review is showing in place of the scene.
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

  /// The camera the review has, or null when no comparison shows, for tests.
  public @Nullable Camera reviewCameraForTest() {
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
    if (closed) return;
    rendering.start(this::params);
  }

  /// Closes the pane on the event thread and asks the renderer to release its context. Safe to call
  /// twice.
  public void close() {
    if (closed) return;
    closed = true;
    // A late frame must find the mailbox sealed before any other part closes.
    rendering.seal();
    // A notice already on its way from the publishing thread still finds the pane closed.
    source.removeChangeListener(sourceChanged);
    groundPaths.close();
    newElementsNotice.close();
    framing.cancelWait();
    pointer.close();
    planChanges.close();
    previewNotices.close();
    notes.close();
    elementPicker.close();
    disconnectShapes.run();
    disconnectAvailability.run();
    compareReview(null, List.of(), ReviewMarks.NONE, null, false);
    extensionOverlays.close();
    design.close();
    profileFeeds.close();
    profile.show(List.of());
    profilePanel.show(List.of());
    if (handles != null) handles.close();
    annotationCanvas.close();
    unsubscribeTheme.run();
    terrain.close();
    slices.close();
    renders.close();
    rendering.close();
  }

  /// Whether the render thread is running, for tests.
  boolean isRendering() {
    return rendering.isRendering();
  }

  /// How many frames the render thread has delivered, or zero before it starts, for tests.
  long framesDrawn() {
    return rendering.framesDrawn();
  }

  /// How many times the render thread has drawn, or zero before it starts, for tests.
  long renderTurns() {
    return rendering.renderTurns();
  }

  /// Waits until the render thread has nothing left to draw or deliver, for tests. False when it
  /// did not get there within `millis` or there is no thread.
  boolean awaitRest(long millis) throws InterruptedException {
    return rendering.awaitRest(millis);
  }

  /// Whether the pane has published a frame, including an ordinary empty frame, for tests.
  boolean hasFrame() {
    return rendering.shown() != null;
  }

  /// A capture needs the pixels for the pane's current layout and pose. The render mailbox may
  /// contain a newer readback that the event thread has yet to admit.
  boolean hasCurrentSceneFrame() {
    return pickContext().sceneInput() && rendering.wasDrawnWith(params());
  }

  /// Whether the opening shows in place of the scene, for tests.
  boolean isOpeningShown() {
    return openingShown();
  }

  /// Whether the empty state is showing in place of a frame, for tests.
  boolean showsEmptyState() {
    return cards.emptyShowing();
  }

  /// The failure that stopped the render thread from starting, or null, for tests.
  @Nullable String failure() {
    return rendering.failure();
  }

  /// Puts a frame on screen as the render thread's delivery would, for tests.
  void showFrameForTest(RenderThread.Frame frame) {
    rendering.showForTest(frame);
  }

  /// Starts the render thread as showing the pane would, for tests with no window.
  void startForTest() {
    start();
  }

  /// Attaches a producer to the pane's frame mailbox in place of a render thread, for tests that
  /// deliver synthetic readbacks with no graphics driver.
  RenderThread.Sink attachFrameSinkForTest(Consumer<RenderThread.Frame> recycle) {
    return rendering.attachForTest(recycle);
  }

  /// Takes the readback the event thread has yet to present, or null, for tests.
  RenderThread.@Nullable Frame takePendingFrameForTest() {
    return rendering.take();
  }

  // ---- camera, as the actions use it ----

  /// The camera now, which is the walking camera while walking. A caller that builds a framing move
  /// or records a view to return to reads [#framingCamera] instead.
  public Camera camera() {
    return pose.camera();
  }

  /// The view and projection of the pane as drawn now, with the near plane the pose gives it. The
  /// overlays and picks that project through the pane take it here, so a walker's close surfaces
  /// are in front of their clip volume as in the draw.
  public float[] viewProjection() {
    return pose.camera()
        .viewProjection((double) getWidth() / Math.max(1, getHeight()), pose.walking());
  }

  /// The orbit camera that leaving walk gives back while walking, and [#camera] otherwise. Framing
  /// moves and saved or restorable views read this, because they leave walk before they place.
  public Camera framingCamera() {
    return pose.framingCamera();
  }

  /// The cells the view leaves out, or null when nothing is cut.
  public @Nullable CutRegion cutRegion() {
    return pose.cut();
  }

  /// Whether the user has moved the camera since the pane was made. Framing the scene with
  /// [#frameCamera] does not count.
  public boolean cameraMoved() {
    return framing.moved();
  }

  /// Whether the camera has taken a site frame, rather than the unframed starting pose.
  public boolean cameraFramed() {
    return framing.framed();
  }

  /// An automatic candidate made while looking at a slice is not a 3D view the builder has seen.
  public boolean rememberCamera() {
    return framing.remember(mode);
  }

  /// Calls `listener`, on the event thread, with each camera the pane takes, from the user or from
  /// [#frameCamera].
  public void onCameraChange(Consumer<Camera> listener) {
    navigation.onCameraChange(listener);
  }

  /// Records the site's Reset pose, preserving any camera the user restored or moved.
  public boolean frameCamera(Camera suggestion) {
    return framing.offer(suggestion);
  }

  /// Includes the loaded ground in the first design frame without taking a moved camera.
  ///
  /// @param outlinesComing whether the design has elements whose outlines are on their way, so the
  ///   first frame waits for them
  public void frameCamera(Camera suggestion, double groundHeight, boolean outlinesComing) {
    frameCamera(suggestion, groundHeight, outlinesComing, null);
  }

  /// As [#frameCamera(Camera, double, boolean)], and with no design to frame, the first view fits
  /// `ground` in the part of the pane that shows the scene.
  ///
  /// @param ground the site's area at its ground, or null when there is none to fit
  public void frameCamera(
      Camera suggestion,
      double groundHeight,
      boolean outlinesComing,
      SliceSource.@Nullable Extent ground) {
    // A closed pane has stopped its deadline and must not start another.
    if (closed) return;
    if (!framing.worldArrived(
        suggestion,
        groundHeight,
        outlinesComing,
        ground,
        outlines.authoredFramingExtent(),
        framingView())) finishFrameWait();
    refreshEmptyState();
  }

  private void outlineDeadlinePassed() {
    framing.finishWaitingForOutlines(outlines.authoredFramingExtent(), framingView());
    finishFrameWait();
    refreshEmptyState();
  }

  /// How long the first frame waits for the design's outlines, for tests.
  void heldFrameDeadline(int millis) {
    framing.outlineDeadline(millis);
  }

  /// Whether the first frame's wait for the design's outlines has a deadline running, for tests.
  boolean heldFrameDeadlinePending() {
    return framing.outlineDeadlineRunning();
  }

  // The framing stops the deadline whenever the wait ends, so only the opening is left to settle.
  private void finishFrameWait() {
    if (framing.waitingForOutlines()) return;
    openingPreview.outlinesSettled();
  }

  /// Keeps a Reset pending if terrain is still being checked for the new home pose.
  public void awaitingCameraHome() {
    framing.awaitingHome();
  }

  /// Records a provisional Reset pose while automatic placement waits for fresh design elements. An
  /// explicit Reset need not wait for that compile to finish.
  public void frameCameraHome(Camera suggestion) {
    frameCameraHome(suggestion, null);
  }

  /// As [#frameCameraHome(Camera)], fitted as the first frame is: to `ground` for a site with no
  /// design, or else to the design and its ground, in the part of the pane that shows the scene.
  /// For a site with no design, keep the fitted ground as the reset pose after later updates.
  ///
  /// @param ground the site's area at its ground, or null when the site has a design
  public void frameCameraHome(Camera suggestion, SliceSource.@Nullable Extent ground) {
    var authored = ground == null ? outlines.authoredFramingExtent() : null;
    framing.offerHome(suggestion, ground, authored, framingView());
  }

  /// Sets the camera by code, not by a choice of place: an opening or whole-design fit, a restore,
  /// an extension's camera. The camera is the builder's from now on, but Top and Side do not open
  /// on it. A move whose purpose is a particular place goes through [#goToPlace].
  public void moveTo(Camera next) {
    navigation.moveTo(next);
  }

  /// Moves the camera because the builder asked to see a particular place: Show in view, going to a
  /// finding or a changed element. Top and Side open on this place at their next switch.
  public void goToPlace(Camera next) {
    navigation.goToPlace(next);
  }

  private void place(Camera next) {
    navigation.place(next);
  }

  // The view's own reaction to a placed camera, after the pose, the opening and the pointer have it
  // and before the camera listeners hear of it.
  private void cameraPlaced() {
    syncNavigationStyle();
    refreshOutOfView();
    extensionOverlays.invalidate();
    annotationCanvas.cameraOrLayoutChanged();
    showReadout();
    push();
    if (openingPreview.guarded()) refreshEmptyState();
  }

  /// Says in the empty state why there is nothing to draw and what to do about it. A graphics
  /// failure keeps its own text.
  public void showEmpty(String title, String reason) {
    if (!cards.emptyText(title, reason)) return;
    refreshEmptyState();
    cards.clearEmptyAction();
  }

  /// Shows the command that supplies the missing scene input.
  public void showEmpty(String title, String reason, String action, Runnable callback) {
    showEmpty(title, reason, action, null, callback);
  }

  public void showEmpty(
      String title, String reason, String action, @Nullable String actionId, Runnable callback) {
    if (cards.failed()) return;
    showEmpty(title, reason);
    cards.emptyAction(action, actionId, callback);
    syncOpeningActions();
  }

  public void noWorldSnapshot(String reason, Runnable fetch) {
    showEmpty("No world snapshot yet", reason, "Fetch world…", "server.fetch-world", fetch);
    cards.emptyIcon("snapshot");
  }

  /// A preview input can be missing even while the declaration outlines hide the empty state.
  public void outlineSetupNotice(@Nullable String message) {
    if (Objects.equals(outlineSetupNotice.getText(), message)) return;
    outlineSetupNotice.setText(message);
    outlineSetupNotice.setToolTipText(message);
    refreshOutlineSetupNotice();
  }

  private void refreshOutlineSetupNotice() {
    outlineSetupNotice.setVisible(
        outlineSetupNotice.getText() != null
            && !rendering.failed()
            && outlines.visible()
            && !extensionOverlays.hasShadedCells());
    if (layers3d != null) sceneTools.setVisible(outlineSetupNotice.isVisible());
  }

  /// Keeps the loading state over early frames until the scene supplies its first world tiles.
  public void waitingForScene(boolean waiting) {
    openingPreview.waitingForWorld(waiting, hasShownMesh());
    refreshEmptyState();
  }

  /// Reports an opening stage supplied by the caller. The camera may still be held for outlines.
  public void siteOpening(@Nullable String site, boolean drawing, int completed, int total) {
    if (openingPreview.siteOpening(site, drawing, completed, total, hasShownMesh())) {
      push();
      publishSelectionVisibility();
    }
    showReadout();
    refreshEmptyState();
  }

  /// Ends the preparation surface when the source has no more work for it. A subsequent draw still
  /// needs camera authority, so an empty, interrupted or failed opening cannot expose the unplaced
  /// startup camera.
  public void finishSceneOpening() {
    framing.cancelWait();
    if (openingPreview.finish()) {
      showReadout();
      refreshEmptyState();
    }
  }

  /// Releases any outline wait when loading stops. An already computed terrain home can show the
  /// part that arrived.
  public void interruptSceneOpening() {
    framing.openingInterrupted(outlines.authoredFramingExtent(), framingView());
    finishSceneOpening();
  }

  /// With no usable terrain, actual design meshes can establish the first scene on their own.
  public void frameResidentDesign() {
    if (openingPreview.needsPlacement())
      framing.frameResidentDesign(source.designMeshes(), framingView());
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

  public void editSaveNotice(
      @Nullable String message, @Nullable BooleanSupplier stillCurrent, @Nullable Runnable retry) {
    previewNotices.editSave(message, stillCurrent, retry);
  }

  public void clearObsoleteEditRetry() {
    if (previewNotices.editRetryObsolete()) editSaveProgress(EditSaveProgress.DONE);
  }

  public @Nullable String editRetryUnavailable() {
    return previewNotices.currentEditRetry() == null ? "There’s no preview edit to retry." : null;
  }

  public void retryEdit() {
    var retry = previewNotices.currentEditRetry();
    if (retry == null) return;
    editSaveProgress(EditSaveProgress.DONE);
    retry.run();
  }

  /// A retry is not onboarding: keep the recovery command visible until the notice clears.
  public void noticeAction(@Nullable String text, @Nullable String label, Runnable callback) {
    noticeAction(text, label, null, callback);
  }

  public void noticeAction(
      @Nullable String text, @Nullable String label, @Nullable String actionId, Runnable callback) {
    noticeAction(text, label, actionId, callback, null);
  }

  public void noticeAction(
      @Nullable String text,
      @Nullable String label,
      @Nullable String actionId,
      Runnable callback,
      @Nullable String details) {
    previewNotices.banner(text, label, actionId, callback, details);
    syncReadoutVisibility();
    revalidate();
    repaint();
  }

  public void clearNoticeAction(String actionId) {
    if (previewNotices.bannerRuns(actionId)) noticeAction(null, null, null, () -> {});
  }

  public @Nullable String overlayRetryUnavailable() {
    return previewNotices.canRetryOverlay(noticeContext())
        ? null
        : "No extension overlay needs to be retried.";
  }

  public void retryOverlay() {
    previewNotices.retryOverlay(noticeContext());
  }

  /// Shows a short line after the camera's numbers, such as a failed request, or clears it for an
  /// empty text.
  public void notice(@Nullable String text) {
    if (notes.notice(text)) refreshNoticeSlot();
    showReadout();
  }

  /// Shows news about a gesture that just ended, such as a drag the file's change cancelled, in the
  /// readout row ahead of the grip's line and of quieter notices, for as long as a finished event
  /// stays in the status bar, then clears it. Otherwise the grip's line covers it while the grip
  /// keeps focus.
  public void leadingNotice(String text) {
    notes.lead(text);
    showReadout();
    refreshNoticeSlot();
  }

  private void leadingNoticeEnded() {
    refreshNoticeSlot();
    showReadout();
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

  /// Whether Top has its first cut. Studio picks one when the design's cells first arrive, which
  /// replaces a cut a test set before then.
  public boolean topCutChosenForTest() {
    return slices.rememberSlice(SchematicView.Mode.PLAN) != null;
  }

  /// What the readout row shows now, the grip's line or the notes, for tests.
  public String shownReadoutForTest() {
    return readout.shown();
  }

  /// Says on the readout what is true of the design layer, or clears it for null.
  public void designNote(@Nullable String text) {
    notes.design(text);
    showReadout();
  }

  /// Says on the readout what the last pick found, or clears it for null.
  public void pickNote(@Nullable String text) {
    notes.pick(text);
    showReadout();
  }

  /// Switches the "Plan changes" layer off, as the view's menu does. The bar leaves with it, so the
  /// view takes the keyboard.
  private void closeComparison() {
    if (actions != null) MenuBars.dispatch(actions, "scene.toggle-plan");
    requestFocusInWindow();
  }

  /// How the view looks at the open plan.
  public PlanChangesView planChanges() {
    return planChanges;
  }

  /// What the before and after commands act on: the review while one shows, or else the open plan.
  public PlanChangesView comparedChanges() {
    var review = comparison;
    return review == null ? planChanges : review.changes();
  }

  private void frameChange(SliceSource.Extent bounds) {
    navigation.frameChange(bounds);
  }

  private void planLookChanged() {
    // The pointer may be over a block the other side does not have.
    pointer.sceneInputsChanged();
    showReadout();
    canvas.revalidate();
    push();
  }

  /// Says on the readout what the plan and finding layers show, or clears it for null.
  public void layerNote(@Nullable String text) {
    notes.layer(text);
    showReadout();
  }

  /// Offers a click on a compatible 3D frame to `claim` before declaration and design selection.
  public void onPickClaim(Predicate<Ray> claim) {
    onPickClaim(claim, () -> false);
  }

  /// A layer that builds independently can defer mesh-backed clicks until its new markers are
  /// ready. A miss during that handoff could otherwise select a cell behind a retained marker.
  public void onPickClaim(Predicate<Ray> claim, BooleanSupplier building) {
    picks.onPickClaim(claim, building);
  }

  /// Routes completed 3D canvas clicks to the armed annotation command ahead of marker and
  /// declaration picks. The ray is present only when the current frame and its pick layers can
  /// answer it. Otherwise the command can offer coordinates without querying a cell.
  public void onAnnotationLocationClick(BooleanSupplier armed, Consumer<Optional<Ray>> click) {
    picks.onAnnotationLocationClick(armed, click);
  }

  /// Offers the clicked ray to the live design, after marker claims. A near miss can retain the
  /// selected element without preventing a real cell of another element from being picked.
  public void onScenePick(BiConsumer<Ray, Boolean> pick) {
    picks.onScenePick(pick);
  }

  /// The current source address of a declaration selected in the preview. Lines are zero-based.
  public record DeclarationPick(Path file, String name, int line) {}

  public void onDeclarationPick(Consumer<DeclarationPick> pick) {
    picks.onDeclarationPick(pick);
  }

  /// Turns around the target by steps of ten degrees. Positive yaw swings the camera toward
  /// positive x, and positive pitch raises it.
  public void orbitSteps(double yaw, double pitch) {
    navigation.orbitSteps(yaw, pitch);
    cameraControlUsed();
  }

  /// Slides the view by steps of a tenth of its height, right and up.
  public void panSteps(double right, double up) {
    navigation.panSteps(right, up);
  }

  /// Moves toward the target for a factor above 1 and away for one below.
  @Override
  public void zoom(double factor) {
    navigation.zoom(factor);
    cameraControlUsed();
  }

  /// Zooms toward what is under a spot of the view, which stays under it. Toward a cell found under
  /// the resting pointer the camera stops short of its face, so it never goes into the ground; with
  /// none it zooms toward the spot at the target's depth.
  @Override
  public void zoomAt(double factor, int x, int y) {
    navigation.zoomAt(factor, x, y);
    cameraControlUsed();
  }

  /// One step closer.
  public void zoomIn() {
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) slices.view().zoomIn();
    else zoom(ViewPose.ZOOM_STEP);
  }

  /// One step farther.
  public void zoomOut() {
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) slices.view().zoomOut();
    else zoom(1 / ViewPose.ZOOM_STEP);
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
    var fitted =
        framing.fitWithCurrentFootprints(
            outlines.authoredFramingExtent(), outlines.groundedFramingExtent(), framingView());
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
    navigation.flySteps(forward, right, up);
  }

  /// Whether the camera is walking: turning about its eye, not orbiting a target. Streaming that
  /// wants whole geometry near the eye asks this with [#walkingEye].
  public boolean isWalking() {
    return pose.walking();
  }

  /// The walking camera's eye as x, y and z in blocks, or null while the camera orbits.
  public double @Nullable [] walkingEye() {
    return pose.walkingEye();
  }

  /// Why walking cannot start now, or null when it can.
  public @Nullable String walkUnavailable() {
    if (mode != ViewMode.SCENE) return "Switch to the 3D view to walk.";
    if (comparison != null) return "Walking is not available while comparing a review.";
    return null;
  }

  /// Why Walk inside selection cannot run now, or null when it can.
  public @Nullable String walkInsideUnavailable() {
    if (walkUnavailable() != null) return walkUnavailable();
    return selection.bounds() == null ? "Select an element to walk inside it." : null;
  }

  /// Starts walking when orbiting, and leaves walking when walking.
  public void toggleWalk() {
    if (pose.walking()) leaveWalk();
    else walkFromHere();
  }

  /// Walks with the eye above the cell under the pointer, or at the camera's target when the
  /// pointer is on none. Already walking, it stays where it is unless the pointer is on a cell. The
  /// cell is the solid one, since a cell seen through the ground has the ground over it.
  public void walkFromHere() {
    if (walkUnavailable() != null) return;
    var pointed = pointer.shown();
    var cell = pointed == null ? null : pointed.solid();
    if (cell != null) {
      navigation.walkFromCell(cell.x(), cell.y(), cell.z());
    } else if (pose.walking()) {
      var eye = Objects.requireNonNull(pose.walkingEye());
      long footY = Math.round(eye[1] - Camera.EYE_HEIGHT) - 1;
      navigation.walkFromCell((long) Math.floor(eye[0]), footY, (long) Math.floor(eye[2]));
    } else {
      var target = pose.camera();
      navigation.walkFromCell(
          (long) Math.floor(target.x()),
          (long) Math.floor(target.y()),
          (long) Math.floor(target.z()));
    }
    announceWalk();
  }

  /// Walks from inside the selected element's bounds.
  public void walkInsideSelection() {
    if (walkInsideUnavailable() != null) return;
    // Walking inside needs a selection with bounds, which the levels only widen.
    walkInside(Objects.requireNonNull(selection.withLevels(selection.bounds())));
  }

  void walkInside(SliceSource.Extent box) {
    navigation.walkInside(box);
    announceWalk();
  }

  /// Returns to the orbit camera from before walking.
  public void leaveWalk() {
    if (!pose.walking()) return;
    navigation.leaveWalk();
    status.accept("Back in the orbit view.");
  }

  private void announceWalk() {
    status.accept("Walking. " + ViewControls.walkHint());
  }

  // The mode bar's Walk item: it shows the item as the move left it, which is unchanged when
  // walking could not start.
  private void chooseWalk(boolean on) {
    if (on) walkFromHere();
    else leaveWalk();
    syncNavigationStyle(true);
  }

  // The mode bar and the hint follow the navigation style, whichever move changed it. A camera
  // move that keeps the style leaves them alone, since this runs for every drag event.
  private void syncNavigationStyle() {
    syncNavigationStyle(false);
  }

  private void syncNavigationStyle(boolean force) {
    if (header == null || !force && walkStyleShown == pose.walking()) return;
    walkStyleShown = pose.walking();
    header.walking(pose.walking());
    hints.walking(pose.walking());
    syncCameraHint();
  }

  /// Looks at a place, keeping the height for two numbers. Navigation backs out of a cell-scale
  /// view and looks down at the destination so the camera does not land inside its terrain.
  public void goTo(Coordinates place) {
    navigation.goTo(place);
    status.accept(
        String.format(
            Locale.ROOT,
            "Looking at X %.1f, Y %.1f, Z %.1f.",
            pose.camera().x(),
            pose.camera().y(),
            pose.camera().z()));
  }

  /// Returns to the site's framed pose, including a frame that is still loading.
  public void resetCamera() {
    // A recorded sample's home is first fitted to the pane as it is now, so Reset and Fit to site
    // return to one pose that shows its subject whole.
    if (mode == ViewMode.SCENE && comparison == null)
      framing.refitRecordedHome(framingView(), outlines.authoredFramingExtent());
    navigation.resetCamera();
  }

  /// Hides everything above a block level, or shows everything again for null. This is the old
  /// single cutaway: the region open on x and z, from just above `level` upward.
  public void cutAbove(@Nullable Integer level) {
    cutRegion(level == null ? null : CutRegion.above(level));
  }

  /// Leaves out the cells of a region, or shows everything again for null.
  public void cutRegion(@Nullable CutRegion region) {
    if (!Objects.equals(region, pose.cut())) {
      if (mode == ViewMode.SCENE) elementPicker.clearTarget();
      pointer.sceneInputsChanged();
    }
    pose.cutRegion(region);
    outlines.cutRegion(region);
    framing.groundedExtentChanged(outlines::groundedFramingExtent);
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

  /// Moves the active face of the cut by blocks, up or toward higher coordinates for a positive
  /// step. With no cut yet it starts a cutaway from the camera's height. A step that would leave no
  /// cells clears the cut.
  public void stepCut(int blocks) {
    cutRegion(pose.cutSteppedBy(blocks));
  }

  /// Cuts over the selected element's footprint, from its top layer up, so a builder can open one
  /// structure without cutting its neighbours. Does nothing with no selection to cut to.
  public void cutToSelection() {
    var bounds = selection.bounds();
    if (bounds == null || mode != ViewMode.SCENE) return;
    cutRegion(
        CutRegion.over(bounds.minX(), bounds.maxX(), bounds.maxY(), bounds.minZ(), bounds.maxZ()));
  }

  /// Cuts away the side of the site nearest the camera, from the plane through the point it looks
  /// at, which gives a section seen from there.
  public void cutSection() {
    cutRegion(pose.sectionSeenFromHere());
  }

  /// Asks for a place to look at and lets the builder correct invalid input in the field.
  public void promptGoTo() {
    Messages.askValidated(
        this,
        "Go to coordinates",
        "Coordinates",
        pose.lastGoToCoordinates(),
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
          pose.rememberGoTo(text.strip());
          return null;
        });
  }

  /// Asks for a block level, with a separate action to remove the cut.
  public void promptCut() {
    var active = cutRegion();
    var reset = Buttons.secondary(Actions.get("camera.cut-clear").name());
    reset.putClientProperty("studio.actionId", "camera.cut-clear");
    reset.setVisible(active != null);
    reset.addActionListener(event -> cutAbove(null));
    Messages.askValidated(
        this,
        "3D cutaway height",
        "Highest visible level",
        pose.lastCutHeight(),
        "Enter a whole block height, for example 64.",
        "Set cutaway height",
        text -> {
          int level;
          try {
            level = Integer.parseInt(text.strip());
          } catch (NumberFormatException e) {
            return "Enter a whole number of blocks.";
          }
          var region = CutRegion.above(level);
          if (region == null) return "Enter a lower block height.";
          cutRegion(region);
          return null;
        },
        reset);
  }

  // ---- modes ----

  /// The current preview mode.
  public ViewMode mode() {
    return mode;
  }

  public void restoreSlices(SiteState.@Nullable Slice top, SiteState.@Nullable Slice side) {
    slices.restoreSlices(top, side);
  }

  public SiteState.@Nullable Slice rememberSlice(SchematicView.Mode plane) {
    return slices.rememberSlice(plane);
  }

  /// Each mode keeps the view the builder left when switching away from it.
  public void setMode(ViewMode next) {
    if (next == ViewMode.PROFILE && actions != null && !actions.demo() && !hasExtensionProfiles()) {
      next = ViewMode.SCENE;
    }
    if (next == mode) return;
    StudioDiagnostics.interaction(StudioDiagnostics.Interaction.VIEW_SWITCH);
    if (mode == ViewMode.SCENE && getWidth() > 0) framing.leftMeasurableScene();
    var from = mode;
    mode = next;
    if (next != ViewMode.PLAN && next != ViewMode.ELEVATION) slices.cancelPendingPlace();
    pointer.modeChanged(next);
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    boolean focusInView =
        owner == this || (owner != null && SwingUtilities.isDescendingFrom(owner, center));
    switch (next) {
      case SCENE -> show(SCENE_CARD);
      case PLAN, ELEVATION -> {
        var shape = next == ViewMode.PLAN ? SchematicView.Mode.PLAN : SchematicView.Mode.ELEVATION;
        slices.enter(shape);
        show(SLICES_CARD);
        navigation.carryPlaceIntoSlice(from);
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
    StudioDiagnostics.interaction(StudioDiagnostics.Interaction.VIEW_SWITCH);
    mode = next;
    pointer.modeChanged(next);
    modeChanged();
  }

  private void modeChanged() {
    // The profile chart has nothing to draw on, and the palette would cover its legend, its height
    // axis and its first markers.
    layers.paletteShown(mode != ViewMode.PROFILE);
    elementPicker.clearTarget();
    outlines.clearHits();
    syncProfileTab();
    header.show(mode);
    planChanges.sceneShown(mode == ViewMode.SCENE);
    framing.frameDesignIfPending(outlines::authoredFramingExtent, framingView());
    refreshOutOfView();
    syncTerrain();
    refreshPreviewProgress();
    refreshEmptyState();
    syncBadge();
    refreshPlanStateBar();
    showReadout();
    annotationCanvas.viewChanged();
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

  /// Whether the Top or Side view shows the terrain for its present layer or section.
  boolean worldSliceSettled() {
    return terrain.settled();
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
    if (!pending) {
      presentLatestFrame();
      push();
    }
  }

  private void syncBadge() {
    updateBadge.setVisible(
        updating
            && !design.engineStarting()
            && !openingShown()
            && (mode == ViewMode.SCENE || mode == ViewMode.PLAN || mode == ViewMode.ELEVATION));
  }

  /// Calls `listener`, on the event thread, after the mode changes.
  public void onModeChange(Runnable listener) {
    modeListeners.add(listener);
  }

  private void show(String card) {
    ((CardLayout) center.getLayout()).show(center, card);
  }

  /// An initial snapshot can be opened by command without adding a fifth mode at startup.
  private void syncProfileTab() {
    header.profileTab(
        !profile.showsEmpty() && mode == ViewMode.PROFILE
            || profileFeeds.hasPublishedExtensionContent());
  }

  private void chooseMode(ViewMode next) {
    if (actions == null) setMode(next);
    else MenuBars.dispatch(actions, next.actionId());
  }

  /// Leaves a single shared options menu when the mode tabs are the only dock header.
  public void dockOptions(@Nullable Consumer<JPopupMenu> populate) {
    header.dockOptions(populate);
  }

  private JPanel sceneControls() {
    var show = Buttons.secondary("Show", Buttons.Height.COMPACT);
    show.setIcon(Icons.get("inspect", StudioTheme.px("icon-sm"), "text-secondary"));
    layersButton(show);
    var fit = Buttons.quiet(Icons.get("go-to"), "Reset camera", Buttons.Height.COMPACT);
    fit.setFocusable(true);
    fit.addActionListener(event -> {
      if (actions == null) resetCamera();
      else MenuBars.dispatch(actions, "camera.reset");
    });
    return Ui.row(StudioTheme.px("space-4"), show, fit);
  }

  private JButton layersButton(JButton show) {
    show.setFocusable(true);
    show.setToolTipText("Choose which layers to show");
    show.addActionListener(event -> {
      if (actions != null) sceneVisibilityMenu().show(show, 0, show.getHeight());
    });
    return show;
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
    var archive = new JMenuItem(Actions.get(id).name());
    var reason = attached().unavailableReason(id);
    archive.setEnabled(reason == null);
    archive.setToolTipText(reason);
    archive.putClientProperty("studio.actionId", id);
    archive.addActionListener(event -> MenuBars.dispatch(attached(), id));
    menu.add(archive);
    return menu;
  }

  private void addSceneLayer(JPopupMenu menu, String label, String id) {
    var item = new JCheckBoxMenuItem(label, attached().isActionSelected(id));
    var reason = attached().unavailableReason(id);
    item.setEnabled(reason == null);
    item.setToolTipText(reason);
    item.putClientProperty("studio.actionId", id);
    item.addActionListener(choice -> MenuBars.dispatch(attached(), id));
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
    return header.tabs();
  }

  /// The mode row is also the pane header when the preview is docked alone.
  public JComponent paneHeader() {
    return header;
  }

  // ---- see-through ----

  // The radius of the sphere the frame dims, or zero when nearby terrain is not the see-through.
  private float seeThroughRadius() {
    return seeThrough.showing().shown().nearby() ? SEE_THROUGH_RADIUS : 0f;
  }

  /// Where along `ray` see-through dims the world now, by the distance in lengths of the ray's
  /// direction. Ground dimmed there hides nothing, so whoever answers the pointer reads a design
  /// cell that shows behind it. Call on the event thread. The answer holds what it needs, so a
  /// worker can ask it.
  public DoublePredicate dimmedAlong(Ray ray) {
    return GlScene.SeeThrough.of(pose.camera(), seeThroughRadius(), seeThrough.showing().boxes())
        .dimmed(ray);
  }

  /// Whether see-through shows anything: the terrain near the camera's target, or an element.
  public boolean isSeeThrough() {
    return seeThrough.showing().shown().on();
  }

  /// Draws the terrain within [#SEE_THROUGH_RADIUS] blocks of the camera's target translucent, so
  /// tunnels and buried design cells show, or turns off whatever see-through shows. Turning it on
  /// returns to the 3D mode, since it has no meaning in the others.
  public void setSeeThrough(boolean on) {
    if (on) setMode(ViewMode.SCENE);
    changeSeeThrough(() -> {
      if (on) seeThrough.state().chooseNearby();
      else seeThrough.state().turnOff(seeThrough.showing().shown());
    });
  }

  /// Reads the elements that see-through names from `server`.
  public void useElements(LanguageServer server) {
    seeThrough.use(server);
  }

  /// Reads the element seen through to again, after the design changed.
  public void elementsChanged() {
    changeSeeThrough(() -> {});
  }

  /// Turns see-through to the selected element on, or off when it is already what see-through shows
  /// or what the user chose. Does nothing while [#seeThroughSelectionUnavailable] has a reason.
  public void seeThroughSelection() {
    if (seeThroughSelectionUnavailable() != null) return;
    var name = selection.elementName();
    if (seesThroughToSelection()) {
      changeSeeThrough(() -> seeThrough.state().turnOff(seeThrough.showing().shown()));
      return;
    }
    setMode(ViewMode.SCENE);
    // With no element selected the command is unavailable.
    var chosen = Objects.requireNonNull(name);
    changeSeeThrough(() -> seeThrough.state().chooseElement(chosen));
  }

  /// Whether the selected element is the one see-through shows or the user chose.
  public boolean seesThroughToSelection() {
    var name = selection.elementName();
    return name != null
        && (name.equals(seeThrough.showing().shown().element())
            || name.equals(seeThrough.state().chosenElement()));
  }

  /// Why see-through cannot be turned on or off for the selection, or null when it can.
  public @Nullable String seeThroughSelectionUnavailable() {
    if (seesThroughToSelection()) return null;
    var name = selection.elementName();
    if (name == null) return "Select an element to see through to it.";
    return seeThrough.mayHaveCells(name) ? null : name + " has no cells to see through to.";
  }

  /// Holds a module's request to see through to `element` until the returned registration is
  /// closed.
  ///
  /// @param extension the module's id, which the notice names
  public Registration requestSeeThrough(String element, String extension) {
    var held = new Registration[1];
    changeSeeThrough(() -> held[0] = seeThrough.state().request(element, extension));
    return () -> changeSeeThrough(held[0]::close);
  }

  /// Whether the user chose to see through nearby terrain, which is saved with the view.
  public boolean nearbySeeThroughChosen() {
    return seeThrough.state().chosenNearby();
  }

  /// The element the user chose to see through to, or null, which is saved with the view.
  public @Nullable String seeThroughElementChosen() {
    return seeThrough.state().chosenElement();
  }

  /// Puts back a saved choice without ending the requests modules have made.
  public void restoreSeeThrough(boolean nearby, @Nullable String element) {
    if (nearby || element != null) setMode(ViewMode.SCENE);
    changeSeeThrough(() -> seeThrough.state().restore(nearby, element));
  }

  // Every change of what see-through shows, from the user, a module or the design, comes through
  // here, so the frame, the notice and the saved choice follow one answer.
  private void changeSeeThrough(Runnable change) {
    var state = seeThrough.state();
    boolean nearby = state.chosenNearby();
    var element = state.chosenElement();
    change.run();
    // A module closes its requests after the preview has, when both go with the site.
    if (closed) return;
    boolean redrawn = seeThrough.refresh();
    var showing = seeThrough.showing();
    // The menu item checks itself on a click, whether or not anything changed.
    header.seeThrough(showing.shown().nearby());
    boolean chosen =
        nearby != state.chosenNearby() || !Objects.equals(element, state.chosenElement());
    if (redrawn) {
      if (mode == ViewMode.SCENE) elementPicker.clearTarget();
      pointer.sceneInputsChanged();
      pose.seeThrough(showing.shown().on());
      showReadout();
      push();
      publishSelectionVisibility();
    }
    if (redrawn || chosen) for (var listener : optionListeners) listener.run();
  }

  // ---- stored renders and slices ----
  /// The selected plan's render card. The workspace supplies its site, plan and Render callback.
  public RenderPanel renders() {
    return renders;
  }

  /// Draws Top and Side from `cells`, or from none for null. Their cells are read one layer or
  /// section at a time, and the view reads them again whenever the source says they changed.
  public void useSlices(@Nullable SliceSource cells) {
    if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) elementPicker.clearTarget();
    pointer.sliceSourceChanged();
    slices.useSource(cells);
  }

  /// Draws the cells an element lost to a later one in Top and Side, by the element that lost them.
  ///
  /// @param truncated whether more lost cells exist than `taken` holds, which the slice says
  public void useTakenCells(Map<String, List<LanguageServer.Run>> taken, boolean truncated) {
    var runs = new ArrayList<CellRun>();
    taken.forEach((element, list) -> {
      for (var run : list) {
        if (run.takenBy() == null) continue;
        runs.add(
            new CellRun(
                run.x(),
                run.y(),
                run.z(),
                run.length(),
                CellRun.Kind.TAKEN,
                List.of(element),
                run.block()));
      }
    });
    slices.useTaken(runs, truncated);
  }

  /// Updates the declarations and cell notices from the current editor check, independently of the
  /// presence of world tiles.
  public void refreshDesign(LanguageServer lsp, Path site, List<Path> files) {
    if (closed) return;
    var check = design.read(lsp, site, files);
    slices.engineStartingSlowly(check.startingSlowly());
    selection.checkedCells(check.elements());
    designCheck(check.state(), check.hasFindings(), !check.bound());
  }

  void designCheck(LanguageServer.State state, boolean findings, boolean stale) {
    // A starting engine hides the camera's numbers until the scene is placed.
    boolean poseChanged = design.checked(state, stale);
    updateFindingAction();
    slices.designCheck(state, findings, stale, design.blockingFile());
    refreshEmptyState();
    if (poseChanged) showReadout();
  }

  public void onBlockingFinding(Consumer<LanguageServer.Diagnostic> open) {
    design.onOpenFinding(open);
    updateFindingAction();
  }

  private void updateFindingAction() {
    if (design.canOpenFinding())
      slices.onFindingAction(this::openBlockingFinding, "scene.open-blocking-finding");
    else if (actions != null)
      slices.onFindingAction(() -> MenuBars.dispatch(attached(), "view.findings"), "view.findings");
  }

  public @Nullable String blockingFindingUnavailable() {
    return design.canOpenFinding()
            && mode != ViewMode.PROFILE
            && mode != ViewMode.RENDER
            && !slices.isPlanShowing()
        ? null
        : "No finding is blocking the design preview.";
  }

  public void openBlockingFinding() {
    if (blockingFindingUnavailable() == null) design.openFinding();
  }

  /// The engine checked the design and found no element. The first one to appear after this is
  /// framed once, unless the builder has placed the camera.
  void designHasNoElements() {
    framing.noDesignElements(outlines.authoredFramingExtent(), framingView());
    finishFrameWait();
    refreshEmptyState();
  }

  void useOutlines(List<OutlineLayer.Declaration> declarations) {
    outlines.use(declarations);
    framing.outlinesPublished(
        outlines.authoredFramingExtent(),
        outlines.groundedFramingExtent(),
        !declarations.isEmpty(),
        framingView());
    finishFrameWait();
    refreshSelectionBounds();
  }

  /// The cells the design's outlines span, or null while there are none.
  public SliceSource.@Nullable Extent outlinesExtent() {
    return outlines.extent();
  }

  public boolean outlinesShown() {
    return outlines.shown();
  }

  public void toggleOutlines() {
    outlines.toggle();
    framing.groundedExtentChanged(outlines::groundedFramingExtent);
    outlinesChanged();
  }

  private void outlinesChanged() {
    slices.outlinesChanged();
    refreshEmptyState();
    refreshOutOfView();
  }

  public void siteBounds(@Nullable Span bounds) {
    selection.siteBounds(bounds);
    outlines.siteBounds(bounds);
    framing.groundedExtentChanged(outlines::groundedFramingExtent);
    refreshSelectionBounds();
    repaint();
  }

  /// Whether the selected element has no solve of its own, and the elements whose solve sets its
  /// cells, as the engine's references name them.
  public void solvingElements(boolean withoutOwnSolve, List<String> owners) {
    selectedWithoutOwnSolve = withoutOwnSolve;
    slices.selectedHasOwnSolve(!withoutOwnSolve);
    previewNotices.solveOwners(owners);
  }

  /// Takes what the workspace knows of the design's standing, which the preview's sentences are
  /// made from, and says it again to the slices and the scene.
  public void designFacts(DesignState.Facts base) {
    if (Objects.equals(designBase, base)) return;
    designBase = base;
    refreshOutOfView();
    slices.designFacts(base);
    refreshSceneCaption();
    refreshNoticeSlot();
    if (designChanged != null) designChanged.run();
  }

  private @Nullable Runnable designChanged;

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
        !selectedWithoutOwnSolve);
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
            || cells == SceneSource.DesignCells.CURRENT && design.olderBinding();
    boolean oldShapes = design.olderBinding() && outlines.visible();
    boolean older = !rendering.failed() && !cards.emptyShowing() && (oldCells || oldShapes);
    var caption =
        older
            ? OlderPreviewNotice.Caption.describing(
                oldCells, oldShapes, design.engineStarting(), designState())
            : null;
    checkedBar.present(caption, checkedFindingLink());
  }

  private int previewContentWidth() {
    var insets = getInsets();
    return getWidth() - insets.left - insets.right;
  }

  private OlderPreviewNotice.@Nullable FindingLink checkedFindingLink() {
    // While the engine starts there is no finding behind the drawing, only the wait.
    if (design.engineStarting() || actions == null) return null;
    return blockingFindingUnavailable() == null
        ? OlderPreviewNotice.FindingLink.BLOCKING
        : OlderPreviewNotice.FindingLink.ALL;
  }

  private void showCheckedFinding() {
    switch (checkedFindingLink()) {
      case BLOCKING -> openBlockingFinding();
      case ALL -> MenuBars.dispatch(attached(), "view.findings");
      case null -> {}
    }
  }

  /// Applies the shared caption to the label used by Top and Side.
  static void olderCaption(
      JLabel caption, boolean cells, boolean shapes, boolean starting, DesignState state) {
    var copy = OlderPreviewNotice.Caption.describing(cells, shapes, starting, state);
    caption.setText(copy.text());
    caption.setToolTipText(copy.help());
  }

  /// Draws a selected plan's cells in Top and Side in place of the design's.
  public void showPlanCells(List<PlanCells.Cell> cells) {
    pointer.sliceSourceChanged();
    slices.showPlan(cells);
    syncBadge();
    refreshNoticeSlot();
  }

  /// Takes Top and Side to a plan that has too many cells to be listed for them.
  public void showUnlistedPlanCells(boolean changes) {
    pointer.sliceSourceChanged();
    slices.showUnlistedPlan(changes);
    syncBadge();
    refreshNoticeSlot();
  }

  /// Goes back to the design's cells in Top and Side.
  public void clearPlanCells() {
    if (slices.isPlanShowing()) pointer.sliceSourceChanged();
    slices.clearPlan();
    syncBadge();
    refreshNoticeSlot();
    showPlanState("", "", SliceNotice.DETAILS);
  }

  /// A single scan line. The complete source, caveat and refusal remain available by keyboard.
  public void showPlanState(String summary, String detail, SliceNotice remedy) {
    planBar.show(summary, detail, remedy);
  }

  private void refreshPlanStateBar() {
    planBar.refresh();
  }

  private PlanCells.@Nullable Cell shownPlanCell() {
    return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION
        ? slices.view().selectedPlanCell()
        : null;
  }

  public @Nullable String planCellDetailsUnavailable() {
    return shownPlanCell() == null ? "Select a planned cell in Top or Side first." : null;
  }

  public void showPlanCellDetails() {
    var cell = shownPlanCell();
    if (cell == null) return;
    previewNotices.showDetails(
        "Planned cell details",
        SchematicView.planCellDescription(cell),
        SchematicView.planCellDetails(cell),
        "");
  }

  /// Marks an element chosen elsewhere in Top and Side, or none for null. It is not reported back
  /// to [#onElementPick].
  public void selectElement(@Nullable String element) {
    selectElement(element, null);
  }

  public void selectElement(@Nullable String element, LanguageServer.@Nullable Box bounds) {
    selectElement(element, null, bounds);
  }

  public void selectElement(
      @Nullable String element, @Nullable Path file, LanguageServer.@Nullable Box bounds) {
    elementPicker.clearTarget();
    selection.select(element, file, bounds);
    slices.select(element);
    outlines.select(element, file);
    profileFeeds.select(element);
    refreshSelectionBounds();
    // The review's view stands in for the scene while it shows, and it is there to look at what
    // changed, so a selection there is brought into view.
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
    pointer.sceneCells(ray ->
        canPickSceneCells()
            ? Optional.of(
                planChanges
                    .pick(ray, pointer.across(), cutRegion(), source.meshes(), dimmedAlong(ray))
                    .orElseGet(() -> atRay.apply(ray)))
            : Optional.empty());
    retireScenePointer();
  }

  /// Reads the element at a pixel of the 3D view as the pointer reads it, a buried design cell
  /// behind dimmed ground included. The answer arrives on the event thread, with null for none.
  void elementAt(int x, int y, Consumer<@Nullable String> answer) {
    requirePickEdt();
    pointer.read(
        new PreviewPointer.Pixel(x, y),
        found -> answer.accept(found.map(Pointed::element).orElse(null)));
  }

  /// The cell the pointer was last over in 3D, Top or Side, which Copy position copies.
  public Optional<org.assemblyengine.studio.serve.Point> pointedCell() {
    return Optional.ofNullable(pointer.lastPointed()).filter(Pointed::exact).map(Pointed::cell);
  }

  /// A position as a design file writes one, such as `[14, 70, 99]`.
  public static String positionText(org.assemblyengine.studio.serve.Point cell) {
    return "[" + cell.x() + ", " + cell.y() + ", " + cell.z() + "]";
  }

  private void trackScenePointer(MouseEvent event) {
    boolean expired =
        switch (event.getID()) {
          case MouseEvent.MOUSE_MOVED ->
              pointer.moved(new PreviewPointer.Pixel(event.getX(), event.getY()));
          case MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_EXITED -> pointer.leftScene();
          default -> false;
        };
    if (expired) showReadout();
  }

  /// Ends the pointer's rest at once and finds the cell before returning, so a test does not wait
  /// on the clock or the worker.
  public void restPointerForTest() {
    pointer.restNow();
  }

  /// Retires positions from a replaced scene source or changed layers. Call on the event thread as
  /// part of the change so an old worker result cannot update the view.
  public void pointerSceneChanged() {
    requirePickEdt();
    if (closed) return;
    retireSceneFrame();
    retireScenePointer();
    publishSelectionVisibility();
  }

  private void retireScenePointer() {
    if (handles != null) handles.cancelPathDrag();
    groundPaths.refresh();
    elementPicker.clearTarget();
    pointer.sceneInputsChanged();
    showReadout();
  }

  private void pointerGeometryChanged() {
    if (closed) return;
    var target = elementPicker.target();
    if (target != null && target.cell() != null) elementPicker.clearTarget();
    pointer.viewportChanged();
    showReadout();
  }

  /// What the readout adds to the coordinates. The world's cell has nothing to add: its block is
  /// the engine's to say, and `ae serve` has no request for it yet.
  private String pointedNote() {
    var pointed = pointer.shown();
    if (pointed == null) return "";
    if (pointed.change() != null) return pointed.change();
    if (!pointed.exact()) return "Height shows on nearer ground";
    return pointed.element() == null ? "" : "Design cell of " + pointed.element();
  }

  /// Supplies the names of the elements whose blocks the 3D scene draws, asked for as it paints.
  public void drawnElements(Supplier<Set<String>> names) {
    outlines.drawnElements(names);
  }

  /// Supplies the design names and the cell under a 3D ray for temporary reference picking.
  public void elementPickSource(
      Supplier<List<String>> names, Function<Ray, Optional<DesignLayer.Picked>> atRay) {
    requirePickEdt();
    picks.elementSource(names, atRay);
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

  /// Whether a temporary viewport element pick is active.
  public boolean isPickingElement() {
    return elementPicker.isActive();
  }

  /// The release can finish a pick before Swing sends the click that would place a drawing point.
  boolean elementPickOwnsPointer(MouseEvent event) {
    return pointerOwnership.pickOwns(event, isPickingElement());
  }

  private static void requirePickEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Viewport pick mode belongs to the event thread.");
  }

  private List<String> elementPickNames() {
    if (comparison != null) return List.of();
    return mode == ViewMode.PLAN || mode == ViewMode.ELEVATION
        ? sliceView().visible().stream().map(mark -> mark.element()).toList()
        : picks.elementNames();
  }

  private void cancelElementPick() {
    elementPicker.cancel();
  }

  private final class PickPresentation implements ElementPicker.Presentation {
    @Override
    public void showPrompt(String prompt, Predicate<String> accepts) {
      pickBanner.show(prompt);
      slices.hoverFilter(accepts);
      canvas.revalidate();
      canvas.doLayout();
      canvas.repaint();
    }

    @Override
    public void showTarget(ElementPicker.@Nullable Target target) {
      String name = target == null ? null : target.name();
      outlines.hoverElement(name);
      pickBanner.target(name);
      canvas.repaint();
      repaint();
      if (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) sliceView().repaint();
    }

    @Override
    public void dismiss() {
      pickBanner.hide();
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
  public void onElementPick(Consumer<@Nullable String> listener) {
    elementPickListeners.add(listener);
  }

  /// Sets the demo profile source on the event thread. Null removes only the demo lines.
  public void useProfile(ProfileSource source) {
    profileFeeds.useDemo(source);
  }

  /// Registers a source on the event thread, after the demo and earlier contributions. Closing the
  /// registration on the event thread removes its lines and listener. The pane closes all remaining
  /// registrations when it closes.
  public Registration extensionProfile(String id, ProfileSource source) {
    return profileFeeds.add(id, source);
  }

  /// Whether any extension supplies a profile, even if its current snapshot is empty.
  public boolean hasExtensionProfiles() {
    return profileFeeds.hasExtensions();
  }

  /// The profile chart for the panel. It shows what the Profile view shows, from the same sources.
  public JComponent profilePanel() {
    return profilePanel;
  }

  /// Whether anything supplies a profile for this site.
  public boolean hasProfiles() {
    return profileFeeds.hasSources();
  }

  /// Whether the profile chart is on screen, in the panel or as the preview's view.
  public boolean profileShowing() {
    return profilePanel.isShowing() || profile.isShowing();
  }

  /// Why no profile marker can be picked, or null when one can.
  public @Nullable String profileMarkerUnavailableReason() {
    return profile.markerChoices().isEmpty() ? "The profile has no markers to pick." : null;
  }

  /// Lists the profile's markers, to choose one from the keyboard.
  public void chooseProfileMarker() {
    if (profile.markerChoices().isEmpty()) return;
    profile.markerPicker().show(profilePanel.isShowing() ? profilePanel : this);
  }

  /// Runs `listener` after a profile source arrives, goes or changes.
  public void onProfileSources(Runnable listener) {
    profileSourcesChanged = Objects.requireNonNull(listener);
  }

  /// Wraps the camera move that a picked marker makes, so that the workspace can bring the preview
  /// forward first.
  public void onProfileFrame(Consumer<Runnable> move) {
    profileFrameMove = Objects.requireNonNull(move);
  }

  /// Frames in 3D the cells that a marker picked on the profile stands for.
  private void frameProfileCells(Jobs.Box cells, Runnable then) {
    // A pick from the list arrives while the list has the focus, so what counts is where the focus
    // was in this window.
    var window = SwingUtilities.getWindowAncestor(this);
    boolean focused = window != null && window.getMostRecentFocusOwner() == profile;
    var extent =
        new SliceSource.Extent(
            cell(cells.min().x()),
            cell(cells.min().y()),
            cell(cells.min().z()),
            cell(cells.max().x()),
            cell(cells.max().y()),
            cell(cells.max().z()));
    profileFrameMove.accept(() -> {
      setMode(ViewMode.SCENE);
      frameFinding(extent);
      then.run();
    });
    // The chart just gave up its place to the view, so the keyboard goes there with it.
    if (focused) requestFocusInWindow();
  }

  private static int cell(long coordinate) {
    return Math.clamp(coordinate, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  private void refreshProfile() {
    var data = profileFeeds.data();
    boolean waiting = profileFeeds.awaitsSelection();
    profile.show(data, waiting);
    profilePanel.show(data, waiting);
    profileSourcesChanged.run();
    syncProfileTab();
    header.revalidate();
    header.repaint();
    if (mode == ViewMode.PROFILE) showReadout();
  }

  /// The layer or section and the framing of the Top or Side the builder is looking at.
  public record SliceSetting(ViewMode mode, SiteState.Slice slice) {}

  /// The Top or Side now showing, with its cut and framing, or null in any other view or while a
  /// saved plan is showing. Reveal keeps it so that a cut Show in view moved can be put back.
  public @Nullable SliceSetting sliceSetting() {
    if ((mode != ViewMode.PLAN && mode != ViewMode.ELEVATION) || slices.isPlanShowing())
      return null;
    var plane = mode == ViewMode.PLAN ? SchematicView.Mode.PLAN : SchematicView.Mode.ELEVATION;
    return new SliceSetting(mode, slices.view().rememberSlice(plane, true));
  }

  /// Puts back a cut and framing, but only into the view they came from.
  public void restoreSliceSetting(@Nullable SliceSetting setting) {
    if (setting == null || setting.mode() != mode || slices.isPlanShowing()) return;
    boolean top = mode == ViewMode.PLAN;
    slices.restoreSlices(top ? setting.slice() : null, top ? null : setting.slice());
  }

  /// The schematic view that draws Top and Side, for tests of what it shows.
  public SchematicView sliceView() {
    return slices.view();
  }

  /// Opens a bounded finding's conflict cells in Top.
  public SchematicView.RevealResult showConflict(String element, List<LanguageServer.Run> runs) {
    setMode(ViewMode.PLAN);
    return slices.showConflict(element, runs);
  }

  /// Removes the cells of a previously revealed conflict without moving the view.
  public void clearConflict() {
    slices.clearConflict();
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

  /// Registers a module's overlay as a layer the builder can switch off, named from `id`.
  ///
  /// @param guard runs the module's pick callbacks inside the boundary for calls into it
  public Registration moduleOverlay(
      String component,
      int order,
      String id,
      Supplier<Viewport.Overlay> supplier,
      Consumer<Runnable> guard) {
    return extensionOverlays.layer(component, order, id, supplier, guard);
  }

  /// The overlay layers the builder has switched off, to remember for the site.
  public Set<String> hiddenOverlays() {
    return extensionOverlays.hidden();
  }

  public void restoreHiddenOverlays(Set<String> hidden) {
    extensionOverlays.restoreHidden(hidden);
  }

  /// Calls `listener`, on the event thread, after the builder switches an overlay layer.
  public void onOverlaySwitch(Runnable listener) {
    extensionOverlays.onSwitch(listener);
  }

  /// Why there is no overlay layer to show or hide, or null.
  public @Nullable String overlayLayersUnavailableReason() {
    return extensionOverlays.layers().isEmpty() ? "No extension has added an overlay." : null;
  }

  public void chooseOverlayLayers() {
    var menu = overlayControls.layerMenu();
    var size = menu.getPreferredSize();
    menuDisplay.show(
        menu,
        canvas.getX() + Math.max(0, canvas.getWidth() - size.width) / 2,
        canvas.getY() + Math.max(0, canvas.getHeight() - size.height) / 2);
  }

  /// Why there is no overlay item to pick in this view, or null.
  public @Nullable String overlayPickUnavailableReason() {
    return overlayPicks().isEmpty() ? "Nothing in this view can be picked." : null;
  }

  /// Lists what the view draws that can be picked, to choose from the keyboard.
  public void chooseOverlayItem() {
    var drawn = overlayPicks();
    if (!drawn.isEmpty()) OverlayControls.picker(drawn).show(this);
  }

  List<OverlayTargets.Pick> overlayPicks() {
    if (!takesOverlayPicks()) return List.of();
    if (mode == ViewMode.SCENE)
      return openingPreview.drawsLayers(drawingActive) ? extensionOverlays.picks(false) : List.of();
    boolean slice =
        (mode == ViewMode.PLAN || mode == ViewMode.ELEVATION) && !slices.isPlanShowing();
    return slice ? extensionOverlays.picks(true) : List.of();
  }

  private boolean takesOverlayPicks() {
    return !closed
        && comparison == null
        && !isPickingElement()
        && !hasToolSession()
        && !picks.annotationArmed()
        && (annotationCanvas == null || !annotationCanvas.isActive());
  }

  private OverlayTargets.@Nullable Pick sceneOverlayAt(int x, int y) {
    if (mode != ViewMode.SCENE
        || !takesOverlayPicks()
        || !openingPreview.drawsLayers(drawingActive)
        || !editBounds().contains(x, y)
        || overKey(x, y)) return null;
    return extensionOverlays.pickAt(false, x, y);
  }

  private OverlayTargets.@Nullable Pick sliceOverlayAt(MouseEvent event) {
    // The rulers and whatever lies over the foot of the view are not the drawing.
    if (!takesOverlayPicks()
        || slices.isPlanShowing()
        || !sliceView().drawingBounds().contains(event.getPoint())) return null;
    var point = SwingUtilities.convertPoint(sliceView(), event.getPoint(), this);
    if (overKey(point.x, point.y)) return null;
    return extensionOverlays.pickAt(true, event.getX(), event.getY());
  }

  // The key is painted over the overlays, so it hides what is under it.
  private boolean overKey(int x, int y) {
    var key = extensionOverlays.paintedKeyBounds();
    return key != null && key.contains(x, y);
  }

  private void bindOverlayPointer() {
    var scene =
        new MouseAdapter() {
          @Override
          public void mouseMoved(MouseEvent event) {
            overlayControls.hover(View3dPane.this, sceneOverlayAt(event.getX(), event.getY()));
          }

          @Override
          public void mouseExited(MouseEvent event) {
            overlayControls.hover(View3dPane.this, null);
          }
        };
    addMouseListener(scene);
    addMouseMotionListener(scene);
    var slice =
        new MouseAdapter() {
          @Override
          public void mouseMoved(MouseEvent event) {
            overlayControls.hover(sliceView(), sliceOverlayAt(event));
          }

          @Override
          public void mouseExited(MouseEvent event) {
            overlayControls.hover(sliceView(), null);
          }
        };
    sliceView().addMouseListener(slice);
    sliceView().addMouseMotionListener(slice);
    sliceView()
        .overlayClick(event -> {
          var pick = sliceOverlayAt(event);
          if (pick != null) pick.run();
          return pick != null;
        });
  }

  private void overlaysChanged() {
    if (closed) return;
    overlayControls.sync();
    slices.overlaysChanged();
    refreshOutlineSetupNotice();
    repaint();
  }

  private long proposalOverlayRevision;

  /// @param guard runs the pick callbacks of the module that made the preview
  public Registration showProposalOverlay(Viewport.Overlay snapshot, Consumer<Runnable> guard) {
    long revision = ++proposalOverlayRevision;
    var registration = extensionOverlays.register("proposal-preview", snapshot, guard);
    return () -> {
      registration.close();
      // A Before/Proposed switch replaces the registration in the same event.
      SwingUtilities.invokeLater(() -> {
        if (!closed && revision == proposalOverlayRevision) slices.clearProposal();
      });
    };
  }

  /// Outlines what a review's design edits add. Studio draws this itself, so it has no module to
  /// guard and no switch.
  public Registration showProposedBoxes(Viewport.Overlay snapshot) {
    return extensionOverlays.register("proposal-boxes", snapshot);
  }

  /// The boxes a review has up, or null, for tests.
  public Viewport.@Nullable Overlay proposedBoxesForTest() {
    return extensionOverlays.snapshot("proposal-boxes");
  }

  public static final class ProposalSlices {
    private final SliceSource.@Nullable Extent extent;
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

  // The blocks in which the slices draw something of a preview, labels aside.
  static SliceSource.@Nullable Extent proposalExtent(Viewport.Overlay snapshot) {
    long x0 = Long.MAX_VALUE, y0 = Long.MAX_VALUE, z0 = Long.MAX_VALUE;
    long x1 = Long.MIN_VALUE, y1 = Long.MIN_VALUE, z1 = Long.MIN_VALUE;
    for (var part : OverlayMarks.parts(snapshot)) {
      var corners = OverlayMarks.corners(part.primitive());
      if (corners.isEmpty()) continue;
      // A column's blocks are those whose middle it covers, as in the slices.
      boolean middles = part.primitive() instanceof Viewport.ShadedColumn;
      var x = blocks(corners.stream().mapToDouble(Workspace.Point::x), middles);
      var y = blocks(corners.stream().mapToDouble(Workspace.Point::y), middles);
      var z = blocks(corners.stream().mapToDouble(Workspace.Point::z), middles);
      if (x[0] > x[1] || y[0] > y[1] || z[0] > z[1]) continue;
      x0 = Math.min(x0, x[0]);
      y0 = Math.min(y0, y[0]);
      z0 = Math.min(z0, z[0]);
      x1 = Math.max(x1, x[1]);
      y1 = Math.max(y1, y[1]);
      z1 = Math.max(z1, z[1]);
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

  // The first and last block along one axis that show these coordinates.
  private static long[] blocks(DoubleStream coordinates, boolean middles) {
    var range = coordinates.summaryStatistics();
    double low = range.getMin();
    double high = range.getMax();
    if (middles) return new long[] {firstCenter(low), firstCenter(high) - 1};
    return new long[] {
      (long) OverlaySlicePainter.firstBlock(low), (long) OverlaySlicePainter.lastBlock(low, high)
    };
  }

  private static int blockIndex(long value) {
    return Math.clamp(value, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  /// Installs the selected element's level zero handles on this pane.
  void handles(HandleLayer layer) {
    handles = layer;
  }

  void drawing(boolean active) {
    slices.drawing(active);
    if (drawingActive == active) return;
    drawingActive = active;
    syncGripHint(showGripHint());
    refreshNoticeSlot();
    refreshEmptyState();
    // The readout keeps the coordinates' height while a tool draws.
    showReadout();
    canvas.revalidate();
  }

  void prompt(DrawingPrompt prompt, JComponent inset) {
    layers.prompt(prompt, inset);
  }

  void layoutDrawing() {
    syncGripHint(!layers.promptShowing() && showGripHint());
    showReadout();
    canvas.revalidate();
    positionDrawingPrompt();
  }

  void drawingPromptPointer(MouseEvent event, boolean targetsCell) {
    layers.promptPointer(event, targetsCell);
  }

  boolean drawingCanvasContains(Component component, java.awt.Point point) {
    var drawing = component == sliceView() ? sliceView().drawingBounds() : editBounds();
    if (!drawing.contains(point) || drawingPromptContains(component, point)) return false;
    return !layers.insetContains(component, point);
  }

  boolean drawingPromptContains(Component component, java.awt.Point point) {
    return layers.promptContains(component, point);
  }

  private int drawingPromptInset() {
    return layers.promptInset();
  }

  void positionDrawingPrompt() {
    layers.positionPrompt();
  }

  // A slice reserves the height of its notice at the floor of the canvas.
  private int sliceFloorReserve() {
    if (mode != ViewMode.PLAN && mode != ViewMode.ELEVATION) return 0;
    var notice = slices.sliceNotice();
    return notice != null && notice.getParent() == slices ? notice.getPreferredSize().height : 0;
  }

  void drawingInsetVisible(boolean show) {
    if (layers.insetVisible(show)) showReadout();
  }

  void drawingPointer(org.assemblyengine.studio.serve.@Nullable Point point) {
    if (Objects.equals(drawingPointer, point)) return;
    drawingPointer = point;
    showReadout();
  }

  /// The Y of the top solid cell of the loaded world in one column, or null when the 3D view holds
  /// no terrain there.
  public @Nullable Integer surface(long x, long z) {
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

  // For what runs only while hasToolSession holds.
  private ToolLayer session() {
    return Objects.requireNonNull(toolLayer);
  }

  public @Nullable String previewGripUnavailable() {
    return handles == null ? "The preview is still opening." : handles.focusGripsUnavailable();
  }

  public @Nullable String selectedGripUnavailable() {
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

  @Nullable String toolHandleUnavailableReason(String id) {
    return session().unavailableReason(id);
  }

  void runToolHandleAction(String id) {
    session().run(id);
  }

  @Override
  protected void processMouseEvent(MouseEvent event) {
    trackScenePointer(event);
    switch (pointerOwnership.ownerOf(event, isPickingElement(), hasToolSession())) {
      case ELEMENT_PICK -> {
        if (event.getID() == MouseEvent.MOUSE_EXITED && mode == ViewMode.SCENE)
          elementPicker.clearTarget();
        super.processMouseEvent(event);
      }
      case TOOL_SESSION -> {
        if (!session().mouse(event)) super.processMouseEvent(event);
      }
      case SHAPES -> {
        if (mode == ViewMode.SCENE
            && comparison == null
            && annotationCanvas.handleSceneMouse(event)) return;
        if (!shapeMouse(event)) super.processMouseEvent(event);
      }
    }
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    trackScenePointer(event);
    switch (pointerOwnership.ownerOf(event, isPickingElement(), hasToolSession())) {
      case ELEMENT_PICK -> {
        if (mode == ViewMode.SCENE && event.getID() == MouseEvent.MOUSE_MOVED) {
          if (canPickSceneElementAt(event.getX(), event.getY()))
            elementPicker.hoverScene(rayAt(event.getX(), event.getY()));
          else elementPicker.clearTarget();
        }
        super.processMouseMotionEvent(event);
      }
      case TOOL_SESSION -> {
        if (!session().mouse(event)) super.processMouseMotionEvent(event);
        else overlayControls.hover(this, null);
      }
      case SHAPES -> {
        if (mode == ViewMode.SCENE
            && comparison == null
            && annotationCanvas.handleSceneMouse(event)) overlayControls.hover(this, null);
        // What takes the pointer is in front, and its event never reaches the hover listener.
        else if (shapeMouse(event)) overlayControls.hover(this, null);
        else super.processMouseMotionEvent(event);
      }
    }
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
    // The review's view is the whole preview: the selected element's outline, grips and the legend
    // belong to the scene it stands in for.
    if (comparison != null) {
      extensionOverlays.clearChrome((Graphics2D) graphics, getSize(), this::repaint);
      overlayControls.paintSwitches((Graphics2D) graphics);
      return;
    }
    if (mode == ViewMode.SCENE && openingPreview.drawsLayers(drawingActive))
      paintSceneLayers(graphics);
    paintOverlayChrome((Graphics2D) graphics);
  }

  private void paintSceneLayers(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      // These layers paint after Swing's children. Clip them together so no later layer can
      // cover the controls or the prompt, while every layer keeps the same projection.
      var scene = editBounds();
      g.clip(scene);
      clipAwayFrom(g, layers.inset());
      clipAwayFrom(g, layers.annotationBar());
      clipAwayFrom(g, layers.annotationPopover());
      // The hint floats over the scene, so the outline and grips must not cross its text.
      var hint = hints.boundsIn(canvas, this);
      if (hint != null) {
        var clip = new Area(g.getClip());
        clip.subtract(new Area(hint));
        g.setClip(clip);
      }
      extensionOverlays.paint(
          g,
          pose.camera(),
          pose.walking(),
          getWidth(),
          getHeight(),
          scene,
          () -> {
            if (!rendering.failed() && outlines.hasSceneGeometry())
              outlines.paintScene(g, viewProjection(), getWidth(), getHeight(), scene);
          });
      if (hasToolSession()) session().paint(g);
      else if (handles != null) handles.paint(g);
      annotationCanvas.paintScene(g, viewProjection(), getWidth(), getHeight());
      paintSceneMarkers(g);
    } finally {
      g.dispose();
    }
  }

  private void paintSceneMarkers(Graphics2D g) {
    if (drawnStop() != null)
      outlines.paintStop(g, drawnStop(), viewProjection(), getWidth(), getHeight());
    var target = elementPicker.target();
    if (target != null && target.cell() != null) {
      clipAwayFrom(g, pickBanner.bar());
      outlines.paintHoverCell(g, target.cell(), viewProjection(), getWidth(), getHeight());
    }
  }

  private void clipAwayFrom(Graphics2D graphics, @Nullable JComponent control) {
    if (control == null || !control.isVisible()) return;
    var clip = new Area(graphics.getClip());
    clip.subtract(new Area(layers.boundsIn(control, this)));
    graphics.setClip(clip);
  }

  private void paintOverlayChrome(Graphics2D graphics) {
    boolean scene = mode == ViewMode.SCENE;
    boolean slice = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    var desired = new Dimension();
    var key =
        slice && tools != null && sliceView().isVisible()
            ? slices.visibleLegend()
            : List.<Viewport.LegendEntry>of();
    ExtensionOverlayLayer.LegendNote legendNote = null;
    if ((scene || slice)
        && (!key.isEmpty() || (scene || !slices.isPlanShowing()) && extensionOverlays.hasKeys())) {
      desired = paintLegend(graphics, scene, slice, key);
      legendNote = extensionOverlays.legendNote();
    } else extensionOverlays.clearChrome(graphics, getSize(), this::repaint);
    overlayControls.paintSwitches(graphics);
    legendShelf.syncNote(legendNote, this, canvas);
    if (legendShelf.fit(desired)) {
      revalidate();
      repaint();
    }
  }

  java.util.List<Rectangle> obstructionsForTest() {
    return layers.obstructions(this);
  }

  private Dimension paintLegend(
      Graphics2D graphics, boolean scene, boolean slice, List<Viewport.LegendEntry> key) {
    var drawing = scene ? editBounds() : sliceView().drawingBounds();
    var shape = new java.awt.Rectangle(0, 0, -1, -1);
    if (scene ? comparison == null && !rendering.failed() : sliceView().hasOutlineInSlice())
      outlines.includeCurrentBounds(shape);
    if (handles != null && !hasToolSession()) handles.includePaintedBounds(shape);
    if (slice) {
      drawing = SwingUtilities.convertRectangle(sliceView(), drawing, this);
      shape = SwingUtilities.convertRectangle(sliceView(), shape, this);
    }
    var palette = layers.paletteBounds();
    if (palette != null)
      drawing =
          ExtensionOverlayLayer.besideRail(
              drawing, SwingUtilities.convertRectangle(canvas, palette, this));
    var floating = layers.obstructions(this);
    var shelf = new java.awt.Rectangle();
    if (legendShelf.shelf().isVisible() && readoutRow.getParent().isVisible())
      shelf = SwingUtilities.convertRectangle(statusRow, legendShelf.shelf().getBounds(), this);
    return extensionOverlays.paintChrome(
        graphics,
        drawing,
        ExtensionOverlayLayer.keyAvoids(shape, hasToolSession()),
        floating,
        shelf,
        getSize(),
        key,
        tools != null,
        scene || !slices.isPlanShowing(),
        this::repaint);
  }

  // ---- pointer, from CameraMouse ----

  @Override
  public void pan(double dx, double dy) {
    navigation.panByPixels(dx, dy);
  }

  @Override
  public void scrollPan(double dx, double dy) {
    navigation.scrollByPixels(dx, dy);
  }

  @Override
  public void orbit(double yaw, double pitch) {
    navigation.orbit(yaw, pitch);
    cameraControlUsed();
  }

  @Override
  public void focus() {
    requestFocusInWindow();
  }

  /// Handles a completed primary click in pane coordinates. Swing routes around controls before
  /// calling this method. A direct caller must supply a point on the canvas.
  @Override
  public void click(int x, int y) {
    click(x, y, 1);
  }

  @Override
  public void click(int x, int y, int count) {
    if (hasToolSession() && session().click(x, y, count)) return;
    var item = sceneOverlayAt(x, y);
    if (annotationClicked(x, y)) return;
    // A pickable answers the click alone, so the cell behind it stays unselected.
    if (item != null) item.run();
    else picks.click(x, y, pickContext());
  }

  private boolean annotationClicked(int x, int y) {
    return !isPickingElement()
        && !hasToolSession()
        && comparison == null
        && !picks.annotationArmed()
        && annotationCanvas.handleSceneClick(x, y);
  }

  // What the picks need to know of the view's state, read now on the event thread.
  private PickContext pickContext() {
    return new PickContext(
        mode,
        closed,
        comparison != null,
        rendering.failed(),
        openingPreview.picksMeshes(),
        openingPreview.drawsLayers(drawingActive),
        hasShownMesh(),
        viewport.frameMatchesPickInputs(
            rendering, seeThroughRadius(), seeThrough.showing().boxes()),
        hasToolSession());
  }

  public boolean hasSceneDeclarationsToPick() {
    return picks.hasSceneDeclarationsToPick(pickContext());
  }

  /// The existing camera-target command uses the same declaration geometry as a pointer click.
  public boolean pickDeclarationAtTarget() {
    return picks.pickDeclarationAtTarget(pickContext());
  }

  private boolean pickSliceOutline(MouseEvent event) {
    return picks.pickSliceOutline(event, pickContext());
  }

  private boolean canPickSceneElementAt(int x, int y) {
    return picks.canPickSceneElementAt(x, y, pickContext());
  }

  /// Whether mesh-backed input can read the cells in the current view. It needs a published frame
  /// drawn with the same scene, projection and visibility options as the live cell queries.
  public boolean canPickSceneCells() {
    return pickContext().picksCells();
  }

  private Optional<DesignLayer.Picked> pickDrawnElement(Ray ray) {
    return picks.pickDrawnElement(ray, pickContext());
  }

  Ray rayAt(int x, int y) {
    return viewport.rayAt(x, y);
  }

  // ---- render thread hand-off ----

  // Built on the event thread from the viewport as it is now. The render thread gets only this
  // immutable copy, so the two threads share no mutable state.
  RenderThread.Params params() {
    double scale = viewport.renderScale();
    Color background = StudioTheme.color("surface-canvas");
    return new RenderThread.Params(
        pose.camera(),
        pose.cut(),
        (int) Math.round(getWidth() * scale),
        (int) Math.round(getHeight() * scale),
        (float) scale,
        background.getRed() / 255f,
        background.getGreen() / 255f,
        background.getBlue() / 255f,
        seeThroughRadius(),
        MarkStyle.fromTheme(),
        openingPreview.placement(),
        rendering.revision(),
        pose.walking(),
        planChanges.look(),
        seeThrough.showing().boxes());
  }

  private void push() {
    rendering.update(this::params);
  }

  private void retireSceneFrame() {
    rendering.sceneChanged();
  }

  private void presentLatestFrame() {
    // During a compile, leave the most recent drawing in the mailbox for the handoff.
    if (closed || rendering.failed() || updating && hasShownMesh()) return;
    var fresh = rendering.take();
    if (fresh == null) return;
    boolean wasPickable = canPickSceneCells();
    var readback =
        openingPreview.readback(
            fresh.params().placement(),
            fresh.isEmpty(),
            !openingPreview.guarded() || viewport.frameMatchesViewport(fresh.params()));
    if (readback == OpeningPreview.Readback.DISCARD) {
      rendering.discard(fresh);
      return;
    }
    boolean wasShown = hasShownMesh();
    rendering.show(fresh);
    if (readback == OpeningPreview.Readback.FIRST) {
      showReadout();
      pointer.sceneInputsChanged();
      SwingUtilities.invokeLater(this::refreshOutOfView);
    } else {
      updatePickingAfterReadback(wasPickable);
    }
    if (wasShown != hasShownMesh()) refreshEmptyState();
    else repaint();
  }

  private void updatePickingAfterReadback(boolean wasPickable) {
    boolean pickable = canPickSceneCells();
    if (wasPickable == pickable) return;
    if (pickable) pointer.sceneFrameReady();
    else {
      pointer.viewportChanged();
      showReadout();
    }
    publishSelectionVisibility();
  }

  private boolean hasShownMesh() {
    return rendering.hasMesh();
  }

  private void fail(Throwable cause) {
    if (closed) return;
    // The last frame drawn is of a renderer that has stopped, so it must not stay visible behind
    // the empty state or answer a pick.
    var failure = rendering.fail(cause);
    if (mode == ViewMode.SCENE) elementPicker.clearTarget();
    previewNotices.loading().graphicsFailed(failure);
    cards.graphicsFailed();
    refreshPreviewProgress();
    cards.emptyAction(
        "Show Top",
        "scene.mode-plan",
        () -> {
          if (actions != null) MenuBars.dispatch(actions, "scene.mode-plan");
          else setMode(ViewMode.PLAN);
        });
    finishSceneOpening();
    refreshEmptyState();
  }

  private void refreshEmptyState() {
    var presentation =
        openingPreview.presentation(
            hasShownMesh(), outlines.hasSceneGeometry(), drawingActive, updating);
    boolean blank = rendering.failed() || presentation.empty();
    boolean loading = !rendering.failed() && presentation.preparing();
    var card = loading ? SceneCards.Card.OPENING : emptySceneCard();
    boolean offSite = !blank && siteOutOfView && !loading;
    if (offSite) card = SceneCards.Card.OFF_SITE;
    // While the empty state shows, the view cannot tell where anything is, so the notice is read
    // again once it goes: a new element marked meanwhile would otherwise never be named.
    if (cards.show(card, blank || offSite || loading))
      SwingUtilities.invokeLater(this::refreshOutOfView);
    refreshOutlineSetupNotice();
    refreshSceneCaption();
    syncLayerControls(blank);
    syncBadge();
    syncReadoutVisibility();
    syncCameraHint();
    repaint();
  }

  /// The header holds the layer menu when the pane has one, so the row over the canvas then shows
  /// only for the outline setup notice.
  private void syncLayerControls(boolean blank) {
    boolean layered = actions != null && !rendering.failed() && (!blank || outlines.available());
    if (layers3d != null) layers3d.setVisible(layered && mode == ViewMode.SCENE);
    sceneTools.setVisible(layered && (layers3d == null || outlineSetupNotice.isVisible()));
  }

  private boolean openingShown() {
    return mode == ViewMode.SCENE && comparison == null && cards.openingVisible();
  }

  private SceneCards.Card emptySceneCard() {
    return design.engineStartingSlowly() && actions != null && !rendering.failed()
        ? SceneCards.Card.SLOW_ENGINE
        : SceneCards.Card.EMPTY;
  }

  private void openEngineDetails() {
    if (actions != null) MenuBars.dispatch(actions, "engine.details");
  }

  private void syncReadoutVisibility() {
    var context = noticeContext();
    readoutRow
        .getParent()
        .setVisible(
            mode != ViewMode.RENDER
                && (tools == null
                    || !previewNotices.hasNotice()
                    || previewNotices.keepsReadout(context))
                && (!openingPreview.explicitOpening() || !openingShown()));
    previewNotices.syncBanner(context);
    mountPreviewNotice(context);
  }

  private void mountPreviewNotice(PreviewNotices.Context context) {
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    previewNotices.terrainNotice(terrainNotice());
    previewNotices.refresh(context, readoutRow.getParent());
    syncOpeningActions();
    cards.keepLoadingFocus(
        owner, previewNotices.cancelLoadingButton(), previewNotices.retryLoadingButton());
  }

  private void syncOpeningActions() {
    boolean footerHasProgress = previewNotices.showsWorldProgress();
    boolean shown = openingShown();
    cards.syncOpening(
        shown ? openingPreview.caption(footerHasProgress) : null,
        shown && openingPreview.canStop(),
        footerHasProgress);
  }

  private void syncGripHint(boolean eligible) {
    boolean showHint = eligible && !usedGripKeys && !layers.promptShowing();
    if (hints.showGrip(showHint)) {
      canvas.revalidate();
      canvas.repaint();
    }
    syncCameraHint();
  }

  private void showReadout() {
    boolean canEdit = showGripHint();
    boolean leads = notes.leads();
    String grip = canEdit && !leads && handles != null ? handles.focusedReadout() : "";
    if (!grip.isEmpty()) usedGripKeys = true;
    syncGripHint(canEdit);
    readout.grip(grip);
    boolean scenePose = showsScenePose();
    boolean scene = scenePose && !footprintReadout();
    boolean slice = mode == ViewMode.PLAN || mode == ViewMode.ELEVATION;
    readout.coordinates(
        scene,
        scenePose,
        drawingActive,
        scene || slice ? drawingPointer : null,
        drawingPointer == null && scene ? pointer.shown() : null,
        pose.camera());
    syncReadoutVisibility();
    readoutText =
        readout.show(
            grip,
            readoutParts(),
            footprintReadout() ? footprintMessage(footprintStatus) : null,
            leads ? notes.notice() : null);
  }

  private String seeThroughReadout() {
    var shown = seeThrough.showing().shown();
    if (shown.nearby())
      return "Terrain within " + (int) SEE_THROUGH_RADIUS + " blocks is partly transparent.";
    var notice = seeThroughNotice();
    return notice == null ? "" : notice.message();
  }

  private boolean showsScenePose() {
    return mode == ViewMode.SCENE
        && openingPreview.showsPose(design.engineStarting(), drawingActive);
  }

  private String[] readoutParts() {
    // The footprint readout holds only with a status, which has a message.
    if (footprintReadout())
      return new String[] {Objects.requireNonNull(footprintMessage(footprintStatus))};
    String guidance = gripEditingGuidance();
    String pointed = drawingPointer == null ? pointedNote() : "";
    var cut = pose.cut();
    return switch (mode) {
      case SCENE ->
          notes.scene(
              guidance,
              pointed,
              cut != null ? "3D cutaway: " + cut.describe() : "",
              seeThroughReadout());
      case PLAN, ELEVATION -> {
        var cell = shownPlanCell();
        yield notes.slice(
            guidance,
            cell == null ? null : SchematicView.planCellDescription(cell),
            drawingPointer == null ? pointer.sliceCoordinates() : "",
            pointed);
      }
      case RENDER -> notes.render();
      case PROFILE -> notes.profile(profile.summary());
    };
  }

  /// A hidden outline needs its own explanation. For an editable path without a surface, the grip
  /// message also tells the builder where they can still work.
  private @Nullable String footprintMessage(@Nullable String reason) {
    if (reason == null || !outlines.shown()) return reason;
    String guidance = gripEditingGuidance();
    return guidance.isEmpty() ? reason : guidance;
  }

  private boolean footprintReadout() {
    return footprintStatus != null && !notes.leads();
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

  /// The pane's components, then the grips of [AccessibleGrips] after them.
  protected class AccessibleView3dPane extends AccessibleJPanel {
    private final AccessibleGrips grips =
        new AccessibleGrips(View3dPane.this, () -> handles, () -> toolLayer);

    void gripsChanged() {
      grips.changed(this);
    }

    @Override
    public int getAccessibleChildrenCount() {
      return super.getAccessibleChildrenCount() + grips.count();
    }

    @Override
    public @Nullable Accessible getAccessibleChild(int index) {
      int components = super.getAccessibleChildrenCount();
      return index < components ? super.getAccessibleChild(index) : grips.node(index - components);
    }
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    var shown = rendering.shown();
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
