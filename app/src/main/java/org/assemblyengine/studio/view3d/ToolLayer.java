package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.MeasurementModel;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.tools.ToolSession;
import org.jspecify.annotations.Nullable;

/// Worker overlays use cell coordinates; the independently editable handle points use thousandths.
public final class ToolLayer {
  /// Why drawing waits while a module's solve is held for the design check: nothing runs yet.
  public static final String SOLVE_WAITS = "Waiting for the design check before the solve starts.";

  /// The same while what is held is a survey.
  public static final String SURVEY_WAITS =
      "Waiting for the design check before the survey starts.";

  /// The active tool's own worker job, which Cancel tool job stops.
  private static final String TOOL_JOB_RUNNING = "A tool job is running.";

  private final View3dPane pane;
  private final ToolSession session;
  private int focused;
  private int hovered = -1;
  private int dragging = -1;
  private int pressX;
  private int pressY;
  private @Nullable Point original;
  private @Nullable Point start;
  private boolean pointerOwned;
  private boolean moved;
  private BooleanSupplier externalJobs = () -> false;
  private BooleanSupplier externalJobWaits = () -> false;
  private BooleanSupplier externalSurveyWaits = () -> false;
  private Supplier<@Nullable String> externalJobName = () -> null;
  private final Path2D.Double overlayPath = new Path2D.Double();
  private final double[] segment = new double[8];
  private @Nullable BasicStroke overlayStroke;
  private final DrawingPrompt prompt = new DrawingPrompt();
  private final DrawingMeasurements.HeightInset heightInset;
  private final MeasurementModel measurement;
  private final StationGesture stations;
  private final StationMarks sceneMarks = new StationMarks();
  private final StationMarks sliceMarks = new StationMarks();
  // The pick editor takes the view's clicks and keys while it is open.
  private boolean pickOpen;
  // Whether the last click that reached the drawing or the line set a station.
  private boolean clickedStation;
  private Runnable changeHeight;
  private ToolSession.@Nullable HostDraft appendDraft;
  private boolean appendClosed;
  private @Nullable GroundPaths groundPaths;
  private ToolSession.@Nullable HostDraft pathDraft;
  private GroundPaths.@Nullable Column retainedColumn;
  private GroundPaths.@Nullable Column draftColumn;
  private OptionalLong draftPathHeight = OptionalLong.empty();
  private Function<String, @Nullable String> drawingRefusal = this::drawingReason;
  private Consumer<String> drawingCommand = this::runDrawingCommand;
  private Consumer<String> refused = reason -> {};
  private Supplier<List<TileMesh>> terrain = List::of;
  private Supplier<ToolSession.@Nullable Notice> externalNotice = () -> null;
  private @Nullable Point hover;
  private int pointerX, pointerY, heightStartY;
  private long heightStart;
  private boolean trackingHeight;
  private boolean measurementPointer;
  // Whether the last paint put the measurement chip beside the pointer, for tests.
  private boolean pointerMeasurementPainted;
  private boolean footprintLevelPress;
  private @Nullable Point sampledCorner;
  private @Nullable Point sampledOpposite;
  private @Nullable Point terrainLevel;
  private final BasicStroke ghostStroke =
      new BasicStroke(
          StudioTheme.px("stroke-selection"),
          BasicStroke.CAP_BUTT,
          BasicStroke.JOIN_ROUND,
          1,
          new float[] {StudioTheme.px("space-4"), StudioTheme.px("space-4")},
          0);
  private final BasicStroke draftStroke = new BasicStroke(StudioTheme.px("stroke-selection"));

  public ToolLayer(View3dPane pane, ToolSession session) {
    this.pane = pane;
    this.session = session;
    measurement = new MeasurementModel(session, this::measurementChanged);
    stations = new StationGesture(session, this::allows, this::stationsChanged);
    prompt.stations(stations);
    session.footprintGroundAt((a, b) -> topSolid(groundAtFootprintCenter(a, b)));
    changeHeight = session::changeHeight;
    heightInset = new DrawingMeasurements.HeightInset(session, this::focusCanvas);
    heightInset.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseReleased(MouseEvent event) {
            pane.positionDrawingPrompt();
          }
        });
    prompt.onChangeHeight(() -> changeHeight.run());
    prompt.commands(id -> drawingRefusal.apply(id), id -> drawingCommand.accept(id));
    prompt.onMeasurementEdit(measurement::typedText);
    bindMeasurementKeys(pane);
    bindMeasurementField();
    pane.toolLayer(this);
    pane.prompt(prompt, heightInset);
    var slice = pane.sliceView();
    bindCanvasDrawing(slice);
    bindFinishKey(slice);
    session.onChange(() -> sessionChanged(slice));
    pane.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent event) {
            heightInset.endDrag();
            cancelDrag();
          }
        });
  }

  private void bindCanvasDrawing(SchematicView top) {
    bindMeasurementKeys(top);
    top.placement(
        e -> !pane.elementPickOwnsPointer(e) && sliceMouse(top, e), g -> paintSlice(g, top));
    top.toolClick(e -> sliceClick(top, e));
    pane.onModeChange(() -> {
      trackingHeight = false;
      heightInset.endDrag();
      if (pathDraft != null || session.previewsSequence()) clearDrawingPointer();
      refreshPrompt();
    });
    top.onViewChange(() -> {
      if (session.heightStep()) refreshPrompt();
      else pane.positionDrawingPrompt();
    });
    top.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent event) {
            heightInset.endDrag();
          }
        });
  }

  private void bindFinishKey(SchematicView top) {
    var finishKey = Actions.get("tools.commit").keyStroke();
    if (finishKey != null) pane.getInputMap(JComponent.WHEN_FOCUSED).put(finishKey, "tools.commit");
    pane.getActionMap()
        .put(
            "tools.commit",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                prompt.finish();
              }
            });
    if (finishKey != null) {
      top.getInputMap(JComponent.WHEN_FOCUSED).put(finishKey, "tools.commit");
      top.getActionMap().put("tools.commit", pane.getActionMap().get("tools.commit"));
    }
  }

  private void sessionChanged(SchematicView top) {
    if (focused >= session.handles().size()) {
      focused = Math.max(0, session.handles().size() - 1);
      dragging = -1;
      moved = false;
    }
    if (session.session() == null) dragging = -1;
    if (appendDraft != session.hostDraft()) appendDraft = null;
    updatePathDraft();
    stations.sync();
    if (!session.adjustableHeight()) trackingHeight = false;
    if (session.previewsSequence() && !Objects.equals(hover, session.tentativePoint())) {
      hover = session.tentativePoint();
      measurementPointer = hover != null;
      pane.drawingPointer(hover);
    }
    if (!takesPoints() || session.drawing().isEmpty() && session.busy()) {
      sampledCorner = sampledOpposite = terrainLevel = null;
      hover = null;
      measurementPointer = false;
      pane.drawingPointer(null);
    }
    seedDrawingPointer(top);
    refreshPrompt();
    pane.drawing(takesPoints());
    top.repaint();
    pane.refreshHandleTraversal();
    pane.repaint();
  }

  private void updatePathDraft() {
    var draft = session.hostDraft();
    var path =
        draft != null
                && draft.placement() instanceof ToolClient.Sequence
                && draft.footprint() != null
            ? draft
            : null;
    if (path != pathDraft) {
      pathDraft = path;
      retainedColumn = path == null ? null : GroundPaths.Column.center(path.ghost());
      clearDrawingPointer();
    }
    trackDraftColumn();
  }

  private void trackDraftColumn() {
    var column = draftCenter();
    if (Objects.equals(draftColumn, column)) return;
    draftColumn = column;
    paths().trackDraft(column);
    groundPathsChanged();
  }

  private GroundPaths.@Nullable Column draftCenter() {
    if (pathDraft == null) return null;
    var placed = session.drawing();
    if (placed.isEmpty()) return retainedColumn;
    if (appendDraft == null) return GroundPaths.Column.center(placed);
    var combined = new ArrayList<>(pathDraft.ghost());
    combined.addAll(placed);
    return GroundPaths.Column.center(combined);
  }

  /// The pane hands these over as it takes the layer, before anything draws a path.
  private GroundPaths paths() {
    return Objects.requireNonNull(groundPaths);
  }

  void groundPaths(GroundPaths paths) {
    groundPaths = paths;
  }

  void groundPathsChanged() {
    var height = paths().height(draftColumn);
    if (draftPathHeight.equals(height)) return;
    draftPathHeight = height;
    clearDrawingPointer();
  }

  /// A newly armed tool needs a snap point even when the pointer has not moved.
  private void seedDrawingPointer(SchematicView top) {
    if (!takesPoints() || hover != null || !session.drawing().isEmpty() || session.busy()) return;
    boolean slice = pane.mode() == ViewMode.PLAN || pane.mode() == ViewMode.ELEVATION;
    var component = slice ? top : pane;
    var mouse = component.isShowing() ? component.getMousePosition() : null;
    if (mouse == null || !pane.drawingCanvasContains(component, mouse)) return;
    pointerX = mouse.x;
    pointerY = mouse.y;
    hover =
        pickingLevel()
            ? levelCell(pointerX, pointerY, slice)
            : placementCell(pointerX, pointerY, slice);
    pane.drawingPointer(hover);
    session.previewPoint(hover);
  }

  private void bindMeasurementKeys(JComponent component) {
    var input = component.getInputMap(JComponent.WHEN_FOCUSED);
    var actions = component.getActionMap();
    for (char character : "0123456789-".toCharArray()) {
      String id = "measurement.type." + (int) character;
      input.put(KeyStroke.getKeyStroke(character), id);
      actions.put(
          id,
          new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
              measurement.type(character);
            }
          });
    }
    bindMeasurementKey(
        component,
        "ENTER",
        "measurement.accept",
        () -> {
          if (!acceptMeasurement()) prompt.finish();
        });
    bindMeasurementKey(
        component,
        "TAB",
        "measurement.next",
        () -> {
          if (!measurement.state().visible() || !acceptMeasurement()) component.transferFocus();
        });
    bindMeasurementKey(
        component,
        "BACK_SPACE",
        "measurement.back",
        () -> {
          if (!measurement.backspace()) drawingCommand.accept("tools.draw-remove");
        });
    bindMeasurementKey(
        component,
        "ESCAPE",
        "measurement.cancel",
        () -> {
          if (!measurement.escape()) drawingCommand.accept("tools.cancel");
        });
    bindMeasurementKey(component, "LEFT", "measurement.left", () -> measurement.adjust(-1, 0));
    bindMeasurementKey(component, "RIGHT", "measurement.right", () -> measurement.adjust(1, 0));
    bindMeasurementKey(component, "UP", "measurement.up", () -> measurement.adjust(0, -1));
    bindMeasurementKey(component, "DOWN", "measurement.down", () -> measurement.adjust(0, 1));
  }

  private void bindMeasurementKey(JComponent component, String key, String id, Runnable action) {
    var input = component.getInputMap(JComponent.WHEN_FOCUSED);
    var stroke = KeyStroke.getKeyStroke(key);
    var previous = input.get(stroke);
    var fallback = previous == null ? null : component.getActionMap().get(previous);
    input.put(stroke, id);
    component
        .getActionMap()
        .put(
            id,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                boolean drawingAction =
                    switch (id) {
                      case "measurement.accept" -> measurement.active();
                      case "measurement.back", "measurement.cancel" ->
                          measurement.state().visible() || session.needsDrawing();
                      default -> measurement.state().visible();
                    };
                if (drawingAction || fallback == null) action.run();
                else fallback.actionPerformed(event);
              }
            });
  }

  private void bindMeasurementField() {
    var input = prompt.measurementField().input();
    bindMeasurementKey(input, "ENTER", "measurement.accept", this::acceptMeasurement);
    bindMeasurementKey(
        input,
        "TAB",
        "measurement.next",
        () -> {
          if (acceptMeasurement()) input.requestFocusInWindow();
          else input.transferFocus();
        });
    bindMeasurementKey(
        input,
        "ESCAPE",
        "measurement.cancel",
        () -> {
          if (!measurement.escape()) drawingCommand.accept("tools.cancel");
        });
    bindMeasurementKey(
        input,
        "BACK_SPACE",
        "measurement.back",
        () -> {
          if (input.getText().isEmpty()) measurement.backspace();
          else {
            int start = input.getSelectionStart(), end = input.getSelectionEnd();
            if (start == end && start > 0) start--;
            if (end > start) {
              input.select(start, end);
              input.replaceSelection("");
            }
          }
        });
    bindMeasurementKey(input, "UP", "measurement.up", () -> measurement.adjust(0, -1));
    bindMeasurementKey(input, "DOWN", "measurement.down", () -> measurement.adjust(0, 1));
  }

  private void measurementChanged() {
    drawingInputChanged();
  }

  public boolean typeMeasurement(char character) {
    return measurement.type(character);
  }

  public boolean measurementTyping() {
    return measurement.state().typing();
  }

  public String measurementDisplayValue() {
    return measurement.state().displayValue();
  }

  public boolean acceptMeasurement() {
    return measurement.accept(() -> drawingCommand.accept("tools.commit"));
  }

  public @Nullable String measurementFinishRefusal() {
    return measurement.finishRefusal();
  }

  public boolean escapeMeasurement() {
    return measurement.escape();
  }

  public void changeHeightAction(Runnable action) {
    changeHeight = action;
  }

  /// Where a refused click or key says why. A workspace gives its status line.
  public void refusals(Consumer<String> say) {
    refused = Objects.requireNonNull(say);
  }

  /// The one question every way of choosing or finishing a span asks, clicks and keys alike.
  private boolean allows(String command) {
    var reason = drawingRefusal.apply(command);
    if (reason != null) refused.accept(reason);
    return reason == null;
  }

  public void drawingCommands(Function<String, @Nullable String> refusal, Consumer<String> run) {
    drawingRefusal = refusal;
    drawingCommand = run;
  }

  public void notices(Supplier<ToolSession.@Nullable Notice> provider) {
    externalNotice = provider;
    drawingInputChanged();
  }

  public void finishDrawing() {
    prompt.finish();
  }

  public String drawingGuide() {
    return prompt.guidance();
  }

  public @Nullable String finishLabel() {
    return prompt.finishLabel();
  }

  public void drawingInputChanged() {
    prompt.externalNotice(externalNotice.get());
    prompt.measurement(measurement.state(), session.busy());
    prompt.update(session, appendDraft != null, pane.mode() == ViewMode.ELEVATION);
    pane.layoutDrawing();
  }

  public void appendPoints(boolean closed) {
    appendDraft = session.hostDraft();
    appendClosed = closed;
    trackDraftColumn();
    drawingInputChanged();
    pane.repaint();
    pane.sliceView().repaint();
  }

  private @Nullable String drawingReason(String id) {
    if (externalJobs.getAsBoolean()) return externalJobReason();
    return switch (id) {
      case "tools.commit" -> finishRefusal();
      case "tools.pick" -> session.unavailableReason("pick");
      case "tools.station-set" -> stations.setRefusal();
      case "tools.draw-remove" -> session.backReason();
      case "tools.cancel" -> session.unavailableReason("cancel");
      case "tools.retry-drawing" -> session.canRetry() ? null : "No drawing to retry.";
      case "tools.dismiss-notice" ->
          session.canDismissError() || session.hasRedrawHeightOffer()
              ? null
              : "No notice to dismiss.";
      case "tools.cancel-job" -> session.unavailableReason("cancel-job");
      default -> "This action is only available from the workspace.";
    };
  }

  private @Nullable String finishRefusal() {
    String reason = measurement.finishRefusal();
    return reason != null ? reason : session.finishRefusal();
  }

  private void runDrawingCommand(String id) {
    if (drawingReason(id) != null) return;
    switch (id) {
      case "tools.commit" -> session.commit();
      case "tools.draw-remove" -> session.removeCell();
      case "tools.cancel" -> session.cancel();
      case "tools.retry-drawing" -> session.retry();
      case "tools.dismiss-notice" -> {
        if (session.hasRedrawHeightOffer()) session.cancel();
        else session.dismissError();
      }
      case "tools.cancel-job" -> session.cancelJob();
      default -> throw new IllegalArgumentException(id);
    }
    focusCanvas();
  }

  private void focusCanvas() {
    if (pane.mode() == ViewMode.PLAN || pane.mode() == ViewMode.ELEVATION)
      pane.sliceView().requestFocusInWindow();
    else pane.focus();
  }

  public void nudgeBoxEdge(boolean bottom, int delta) {
    trackingHeight = false;
    session.nudgeBoxEdge(bottom, delta);
  }

  private void refreshPrompt() {
    measurement.refresh(hover);
    boolean top = pane.mode() == ViewMode.PLAN;
    boolean showInset = session.heightStep() && (top || session.heightOnly());
    pane.drawingInsetVisible(showInset);
    if (showInset) {
      var points = session.drawing();
      sampleGround(points.getFirst(), points.getLast());
      heightInset.update(terrainLevel);
      pane.drawingPointer(null);
    } else {
      heightInset.endDrag();
    }
    if (!session.footprintLevelStep()) footprintLevelPress = false;
    drawingInputChanged();
  }

  public void coordinateField(JComponent field) {
    prompt.coordinates(field);
    pane.layoutDrawing();
  }

  public void pickEditor(@Nullable JComponent editor) {
    pickOpen = editor != null;
    if (pickOpen) stations.interrupt();
    prompt.picking(editor);
    drawingInputChanged();
    showWhoTakesClicks();
  }

  /// Whether a click or a typed point adds to the drawing. An open pick editor and the station
  /// steps take the view while they last.
  private boolean takesPoints() {
    return session.placement() != null && !pickOpen && !stations.running();
  }

  // The pick editor and the station steps also start and end without a change of the session.
  private void showWhoTakesClicks() {
    if (!takesPoints() && hover != null) clearDrawingPointer();
    pane.drawing(takesPoints());
  }

  public void title(String title) {
    prompt.title(title);
  }

  public void resultLabel(@Nullable String label) {
    prompt.workerResult(label);
  }

  public void drawingGuidance(String guidance) {
    prompt.workerGuidance(guidance);
  }

  public void terrain(Supplier<List<TileMesh>> visibleMeshes) {
    terrain = visibleMeshes;
    terrainChanged();
  }

  public void terrainChanged() {
    session.refreshFootprintGround();
  }

  public void siteBounds(@Nullable Span bounds) {
    session.siteBounds(bounds);
  }

  public boolean redrawingShape() {
    var draft = session.hostDraft();
    return draft != null
        && !draft.ghost().isEmpty()
        && (pathDraft == null || pane.mode() != ViewMode.ELEVATION);
  }

  public void externalJobs(BooleanSupplier running) {
    externalJobs = running;
  }

  /// What the module job that blocks drawing is doing, such as "Solving grade", or null.
  public void externalJobName(Supplier<@Nullable String> name) {
    externalJobName = Objects.requireNonNull(name);
  }

  /// Module jobs are solves, so drawing says so in the words the Inspector uses for the same job,
  /// and names the element when Studio knows it.
  public static String externalJobRunning(@Nullable String activeJob) {
    return activeJob == null ? "A solve is running." : activeJob + "…";
  }

  private String externalJobReason() {
    if (!externalJobWaits.getAsBoolean()) return externalJobRunning(externalJobName.get());
    return externalSurveyWaits.getAsBoolean() ? SURVEY_WAITS : SOLVE_WAITS;
  }

  /// A module job held before it starts. Drawing still waits for it, and says why.
  ///
  /// @param survey whether what is held is a survey
  public void externalJobWaits(BooleanSupplier waiting, BooleanSupplier survey) {
    externalJobWaits = waiting;
    externalSurveyWaits = survey;
  }

  boolean active() {
    return session.tool() != null
        || session.hostDraft() != null
        || session.busy()
        || session.job() != null
        || externalJobs.getAsBoolean();
  }

  public ToolClient.@Nullable HandlePoint selected() {
    return focused < session.handles().size() ? session.handles().get(focused) : null;
  }

  int accessibleHandleCount() {
    return active() && pane.mode() == ViewMode.SCENE && session.placement() == null
        ? session.handles().size()
        : 0;
  }

  int accessibleHandleIndex(int ordinal) {
    return ordinal >= 0 && ordinal < accessibleHandleCount() ? ordinal : -1;
  }

  String accessibleHandleName(int index) {
    var handle = session.handles().get(index);
    return handle.handle() + " " + (handle.index() + 1);
  }

  String accessibleHandleValue(int index) {
    var point = session.handles().get(index).position();
    return "X "
        + coordinate(point.x() / 1000.0)
        + ", Y "
        + coordinate(point.y() / 1000.0)
        + ", Z "
        + coordinate(point.z() / 1000.0);
  }

  @Nullable String accessibleHandleUnavailableReason(int index) {
    if (accessibleHandleIndex(index) < 0) return "This handle is not visible in the current view.";
    if (session.jobPending()) return TOOL_JOB_RUNNING;
    if (externalJobs.getAsBoolean()) return externalJobReason();
    if (session.busy()) return "Wait for the tool operation to finish.";
    if (dragging >= 0 && dragging != index) return "Finish or cancel the current drag first.";
    return null;
  }

  boolean accessibleHandleFocused(int index) {
    return focused == index && pane.isFocusOwner();
  }

  void focusAccessibleHandle(int index) {
    if (accessibleHandleIndex(index) < 0) return;
    focused = index;
    pane.requestFocusInWindow();
    pane.handleReadoutChanged();
    pane.repaint();
  }

  String accessibleHandleDescription(int index) {
    String unavailable = accessibleHandleUnavailableReason(index);
    return unavailable == null
        ? "Use the arrow keys to move this tool grip. Tab moves between grips."
        : unavailable;
  }

  public @Nullable String unavailableReason(String id) {
    if (!active()) return "Start a tool first.";
    if (session.jobPending()) return TOOL_JOB_RUNNING;
    if (externalJobs.getAsBoolean()) return externalJobReason();
    if (pane.mode() != ViewMode.SCENE || !pane.isFocusOwner()) return "Focus a tool grip in 3D.";
    if (session.busy()) return "Wait for the tool operation to finish.";
    if (dragging >= 0 && !id.equals("handles.cancel"))
      return "Finish or cancel the current drag first.";
    if (id.equals("handles.cancel")) return null;
    return selected() == null ? "This tool has no points yet. Add a point with coordinates." : null;
  }

  public void run(String id) {
    if (unavailableReason(id) != null) return;
    switch (id) {
      case "handles.next" -> traverse(1);
      case "handles.previous" -> traverse(-1);
      case "handles.left" -> nudge(-1, 0, 0);
      case "handles.right" -> nudge(1, 0, 0);
      case "handles.forward" -> nudge(0, 0, -1);
      case "handles.back" -> nudge(0, 0, 1);
      case "handles.up" -> nudge(0, 1, 0);
      case "handles.down" -> nudge(0, -1, 0);
      case "handles.cancel" -> {
        if (dragging >= 0) cancelDrag();
        else session.cancel();
      }
      default -> throw new IllegalArgumentException(id);
    }
    pane.handleReadoutChanged();
    pane.repaint();
  }

  private void cancelDrag() {
    var point = dragging < 0 ? null : selected();
    dragging = -1;
    moved = false;
    // A drag took the position it started from.
    if (point != null)
      session.move(point.handle(), point.index(), Objects.requireNonNull(original));
  }

  private void traverse(int step) {
    int next = focused + step;
    if (next < 0 || next >= session.handles().size()) {
      if (step < 0) pane.transferFocusBackward();
      else pane.transferFocus();
    } else focused = next;
  }

  private void nudge(int x, int y, int z) {
    // The handle actions are refused without a selected point, and only a tool has points.
    var point = Objects.requireNonNull(selected());
    var spec =
        Objects.requireNonNull(session.tool()).handles().stream()
            .filter(h -> h.name().equals(point.handle()))
            .findFirst()
            .orElseThrow();
    var old = point.position();
    try {
      session.move(
          point.handle(),
          point.index(),
          new Point(
              Math.addExact(old.x(), Math.multiplyExact(x, spec.snap())),
              Math.addExact(old.y(), Math.multiplyExact(y, spec.snap())),
              Math.addExact(old.z(), Math.multiplyExact(z, spec.snap()))));
    } catch (ArithmeticException failure) {
      session.drawingError(
          "The point didn’t move. Its new position is outside the coordinate range.",
          "tools.coordinates");
    }
  }

  private boolean pickingLevel() {
    return session.footprintLevelStep()
        || session.hostDraft() != null && session.hostDraft().pickLevel();
  }

  boolean drawingYEntry() {
    return pickingLevel() || session.adjustableHeight();
  }

  private boolean placementMouse(MouseEvent e, boolean top) {
    if (!acceptsPlacementInput(e)) return false;
    int type = e.getID();
    if (pickingLevel()) return levelMouse(e, top);
    if (type == MouseEvent.MOUSE_EXITED) {
      clearDrawingPointer();
      e.getComponent().repaint();
      return false;
    }
    if (!overDrawingCanvas(e)) return false;
    // The second click of a double click whose first set the last station is not a point. The
    // steps have ended by then, so [#repeated] no longer holds it back.
    if (type == MouseEvent.MOUSE_PRESSED && e.getClickCount() == 1) clickedStation = false;
    else if (clickedStation && e.getClickCount() > 1) return true;
    boolean redraw = session.redrawingBox();
    if (type == MouseEvent.MOUSE_RELEASED || type == MouseEvent.MOUSE_CLICKED && !redraw)
      return SwingUtilities.isLeftMouseButton(e);
    if (!tracksPlacement(type)) return false;
    return updateDrawingFromPointer(e, top, redraw, type);
  }

  private boolean updateDrawingFromPointer(MouseEvent e, boolean top, boolean redraw, int type) {
    boolean press = type == MouseEvent.MOUSE_PRESSED;
    boolean click = type == MouseEvent.MOUSE_CLICKED;
    if ((press || click) && !SwingUtilities.isLeftMouseButton(e)) return false;
    boolean place = redraw ? click : press;
    trackPlacementPointer(e);
    var points = session.drawing();
    if (press) e.getComponent().requestFocusInWindow();
    if (heightUsesInset(top)) return true;
    if (session.adjustableHeight()) adjustDrawingHeight(points, top, place);
    else trackDrawingCell(points, top, place);
    if (session.previewsSequence()) {
      if (place || points.size() >= Objects.requireNonNull(session.placement()).max()) hover = null;
      session.previewPoint(hover);
    }
    refreshPlacementPointer(e);
    return true;
  }

  private boolean acceptsPlacementInput(MouseEvent event) {
    return takesPoints() && !session.busy() && !externalJobs.getAsBoolean() && !event.isAltDown();
  }

  private boolean overDrawingCanvas(MouseEvent event) {
    return pane.drawingCanvasContains(event.getComponent(), event.getPoint());
  }

  private void clearDrawingPointer() {
    hover = null;
    session.previewPoint(null);
    measurementPointer = false;
    prompt.pointerLevel(null);
    pane.drawingPointer(null);
    measurement.refresh(null);
    prompt.throughPointer(null);
  }

  void viewportResized() {
    if (session.placement() == null) return;
    // The old pixel no longer identifies the same ray or slice cell. Keep the accepted points
    // and any typed value, and let the next pointer event establish a fresh preview.
    trackingHeight = false;
    if (hover != null || measurementPointer) clearDrawingPointer();
  }

  private static boolean tracksPlacement(int type) {
    return switch (type) {
      case MouseEvent.MOUSE_PRESSED,
          MouseEvent.MOUSE_CLICKED,
          MouseEvent.MOUSE_MOVED,
          MouseEvent.MOUSE_DRAGGED ->
          true;
      default -> false;
    };
  }

  private void trackPlacementPointer(MouseEvent event) {
    pointerX = event.getX();
    pointerY = event.getY();
    measurementPointer = true;
  }

  boolean pointerMeasurementPainted() {
    return pointerMeasurementPainted;
  }

  private boolean heightUsesInset(boolean slice) {
    return session.heightStep() && (session.heightOnly() || slice && pane.mode() == ViewMode.PLAN);
  }

  private void adjustDrawingHeight(List<Point> points, boolean top, boolean place) {
    var b = points.getLast();
    if (!trackingHeight) {
      heightStart = b.y();
      heightStartY = pointerY;
      trackingHeight = true;
    }
    double pixelsPerBlock = StudioTheme.px("space-4");
    if (top && pane.mode() == ViewMode.ELEVATION) {
      var low = pane.sliceView().placementPixel(b.x(), b.y(), b.z());
      var high = pane.sliceView().placementPixel(b.x(), b.y() + 1, b.z());
      pixelsPerBlock = Math.max(1, Math.abs(high[1] - low[1]));
    } else if (!top) {
      var low = screen(b.x(), points.getFirst().y(), b.z());
      var high = screen(b.x(), points.getFirst().y() + 1.0, b.z());
      if (low != null && high != null) pixelsPerBlock = Math.max(1, Math.abs(high[1] - low[1]));
    }
    session.setHeight(
        Math.round(heightStart + (heightStartY - (double) pointerY) / pixelsPerBlock), place);
    hover = points.getLast();
    if (place && measurement.state().dimension() == MeasurementModel.Dimension.LENGTH)
      measurement.pointerPlaced();
  }

  private void trackDrawingCell(List<Point> points, boolean top, boolean place) {
    hover = placementCell(pointerX, pointerY, top);
    if (hover != null && session.redrawingBox()) hover = redrawPick(hover);
    if (place && pathDraft != null) {
      placePathPoint();
      return;
    }
    if (hover == null || !place) return;
    if (session.placement() instanceof ToolClient.Box && points.size() == 1) {
      session.oppositeCorner(hover);
      measurement.pointerPlaced();
      if (session.adjustableHeight() && pane.mode() != ViewMode.PLAN) {
        heightStart = points.getLast().y();
        heightStartY = pointerY;
        trackingHeight = true;
      }
    } else if (closesSequence(points, top)) {
      drawingCommand.accept("tools.commit");
    } else if (points.size() < Objects.requireNonNull(session.placement()).max()) {
      // Only a drawing that takes points gets this far.
      session.addCell(hover);
    }
  }

  private void placePathPoint() {
    if (hover != null) {
      session.addCell(hover);
      return;
    }
    session.drawingError(
        pane.mode() == ViewMode.ELEVATION
            ? "Use Top or 3D to click a point, or type its coordinates."
            : draftColumn != null
                ? "No saved ground is loaded at the path’s centre. Use Top or type coordinates."
                : "Pick saved ground, switch to Top, or type the point’s coordinates.");
  }

  private boolean closesSequence(List<Point> points, boolean top) {
    return session.placement() instanceof ToolClient.Sequence seq
        && session.tool() != null
        && seq.closed()
        && points.size() >= seq.min()
        && nearFirst(points.getFirst(), top);
  }

  private void refreshPlacementPointer(MouseEvent event) {
    measurement.refresh(hover);
    if (session.placement() != null && !heightUsesInset(true)) pane.drawingPointer(hover);
    pane.drawingPromptPointer(event, hover != null);
    event.getComponent().repaint();
  }

  private ToolSession.HostDraft redrawnDraft() {
    // A box is redrawn only over a host's draft.
    return Objects.requireNonNull(session.hostDraft());
  }

  private Point redrawPick(Point pick) {
    var old = redrawnDraft().ghost();
    var corner = session.drawing().isEmpty() ? old.getFirst() : old.getLast();
    // Side can edit the visible X extent without collapsing depth onto the section plane.
    return new Point(
        pick.x(), corner.y(), pane.mode() == ViewMode.ELEVATION ? corner.z() : pick.z());
  }

  private boolean levelMouse(MouseEvent event, boolean slice) {
    int type = event.getID();
    if (type == MouseEvent.MOUSE_EXITED) {
      clearDrawingPointer();
      event.getComponent().repaint();
      return false;
    }
    if (!overDrawingCanvas(event)) return false;
    if (type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_RELEASED) {
      if (!SwingUtilities.isLeftMouseButton(event)) return false;
      if (type == MouseEvent.MOUSE_PRESSED) {
        footprintLevelPress = session.footprintLevelStep();
        event.getComponent().requestFocusInWindow();
      }
      return true;
    }
    if (type != MouseEvent.MOUSE_MOVED && type != MouseEvent.MOUSE_CLICKED) return false;
    if (type == MouseEvent.MOUSE_CLICKED && !SwingUtilities.isLeftMouseButton(event)) return false;
    trackPlacementPointer(event);
    var at = levelCell(pointerX, pointerY, slice);
    if (!Objects.equals(hover, at)) {
      hover = at;
      prompt.pointerLevel(at == null ? null : at.y());
      pane.drawingPointer(at);
      event.getComponent().repaint();
    }
    if (type == MouseEvent.MOUSE_CLICKED) placeLevel(at);
    measurement.refresh(hover);
    pane.drawingPromptPointer(event, hover != null);
    return true;
  }

  /// The click that advances a footprint to its level step cannot also choose the level.
  private void placeLevel(@Nullable Point at) {
    if (!session.footprintLevelStep() || footprintLevelPress) {
      if (at != null) session.addCell(at);
      else if (pane.mode() != ViewMode.ELEVATION)
        session.drawingError("Only loaded ground can be picked.");
    }
    footprintLevelPress = false;
  }

  private @Nullable Point levelCell(int x, int y, boolean slice) {
    if (slice) return pane.sliceView().levelCell(x, y, this::solidColumn);
    var ray = pane.rayAt(x, y);
    var cell = pane.slicePane().pickLevel(ray, pane.cutRegion());
    var ground = ground(ray);
    if (cell == null) return topSolid(ground);
    if (ground == null) return cell.cell();
    double groundDistance = (ground.y() - ray.origin()[1]) / ray.direction()[1];
    return cell.distance() <= groundDistance ? cell.cell() : topSolid(ground);
  }

  private boolean nearFirst(Point first, boolean top) {
    var at =
        top
            ? pane.sliceView().placementPixel(first.x(), first.y(), first.z())
            : screen(first.x(), first.y(), first.z());
    return at != null
        && Math.hypot(at[0] - pointerX, at[1] - pointerY) <= StudioTheme.px("space-8");
  }

  private @Nullable Point placementCell(int x, int yPixel, boolean slice) {
    if (pathDraft != null) return pathCell(x, yPixel, slice);
    if (slice) return pane.sliceView().placementCell(x, yPixel);
    if (session.redrawingBox()) {
      long y =
          session.drawingFootprint() ? session.footprintY() : redrawnDraft().ghost().getFirst().y();
      return cellAtHeight(x, yPixel, y);
    }
    if (appendDraft != null && !appendDraft.ghost().isEmpty() && session.drawing().isEmpty()) {
      long y = appendDraft.ghost().getLast().y();
      return cellAtHeight(x, yPixel, y);
    }
    var firstGround = firstPlacementGround(x, yPixel);
    if (firstGround != null) return firstGround;
    long y =
        session.drawing().isEmpty()
            ? Math.round(pane.camera().y())
            : session.drawing().getLast().y();
    return cellAtHeight(x, yPixel, y);
  }

  private @Nullable Point pathCell(int x, int y, boolean slice) {
    if (slice) return pane.mode() == ViewMode.PLAN ? pane.sliceView().placementCell(x, y) : null;
    var plane = paths().height(draftColumn);
    var hit = plane.isPresent() ? cellAtHeight(x, y, plane.getAsLong()) : initialPathCell(x, y);
    // Both pointer views author at Top's layer. The 3D hit only supplies X and Z.
    return hit == null ? null : new Point(hit.x(), pane.sliceView().layerY(), hit.z());
  }

  private @Nullable Point initialPathCell(int x, int y) {
    if (draftColumn != null) return null;
    return ground(
        pane.rayAt(x, y),
        pane.cutRegion(),
        terrain.get().stream().filter(mesh -> mesh.detail() == TilePlan.WHOLE).toList());
  }

  private @Nullable Point cellAtHeight(int x, int yPixel, long y) {
    var at = horizontal(x, yPixel, y);
    return at == null ? null : new Point(Math.round(at[0]), y, Math.round(at[1]));
  }

  private @Nullable Point firstPlacementGround(int x, int y) {
    return session.drawing().isEmpty() ? ground(pane.rayAt(x, y)) : null;
  }

  // Snap the first click to the nearest visible upward terrain face. Use only resident world
  // meshes and reject entire tiles before reading vertices; never fetch terrain on pointer move.
  private @Nullable Point ground(Ray ray) {
    return ground(ray, pane.cutRegion(), terrain.get());
  }

  static @Nullable Point ground(Ray ray, @Nullable CutRegion cut, List<TileMesh> meshes) {
    return GroundFaces.pick(ray, cut, meshes);
  }

  @FunctionalInterface
  private interface Projection {
    double @Nullable [] pixel(long x, long y, long z);
  }

  private void paintDrawing(Graphics2D g, Projection projection) {
    if (session.placement() == null) return;
    if (pathDraft != null) {
      paintHorizontalPath(g, projection);
      return;
    }
    boolean footprint = session.drawingFootprint();
    long footprintY = footprint ? session.footprintY() : 0;
    paintDraftGhost(g, projection, session.hostDraft(), footprint, footprintY);
    paintPlacedPoints(g, projection, footprint, footprintY);
  }

  private void paintHorizontalPath(Graphics2D g, Projection projection) {
    // An append shares one plane with its prefix. A redraw keeps the previous outline as a
    // reference.
    var plane = paths().height(draftColumn);
    var ghostHeight = appendDraft == null ? paths().height(retainedColumn) : plane;
    var ghost = pathProjection(projection, ghostHeight);
    if (ghost != null) paintDraftGhost(g, ghost, pathDraft, false, 0);
    var placed = pathProjection(projection, plane);
    if (placed != null) paintPlacedPoints(g, placed, false, 0);
  }

  private void paintPlacedPoints(
      Graphics2D g, Projection projection, boolean footprint, long footprintY) {
    var points = session.drawing();
    pointerMeasurementPainted = false;
    g.setColor(StudioTheme.color("cad-snap"));
    g.setStroke(draftStroke);
    Point firstPoint = points.isEmpty() ? null : points.getFirst();
    Point end = points.size() == 2 ? points.getLast() : hover;
    boolean box = session.placement() instanceof ToolClient.Box;
    if (box && firstPoint != null && end != null)
      drawBox(g, projection, firstPoint, end, footprint, footprintY);
    int radius = StudioTheme.px("space-4");
    var previous = paintDraftPoints(g, projection, points, footprint, footprintY, radius);
    // The elevation inset already gives measurements for Top and explicit height edits.
    if (heightUsesInset(true)) return;
    boolean elevation =
        box
            && firstPoint != null
            && end != null
            && paintBoxMeasurements(g, projection, firstPoint, end, footprint, footprintY);
    // The elevation names the height beside the pointer, where the pointer's own chip would cover
    // it. The prompt's Height field keeps what is typed and why it was refused.
    if (!elevation) paintMeasurement(g);
    paintPlacementPointer(g, projection, points, previous, box, radius);
  }

  private @Nullable Projection pathProjection(Projection projection, OptionalLong height) {
    return switch (pane.mode()) {
      case PLAN -> projection;
      case SCENE -> {
        if (height.isPresent()) {
          long y = height.getAsLong();
          yield (x, ignored, z) -> projection.pixel(x, y, z);
        }
        yield draftColumn == null ? projection : null;
      }
      default -> null;
    };
  }

  private void paintDraftGhost(
      Graphics2D g,
      Projection projection,
      ToolSession.@Nullable HostDraft draft,
      boolean footprint,
      long footprintY) {
    if (draft != null && !draft.ghost().isEmpty()) {
      // The prefix remains a reference while the appended segment is drafted in the active ink.
      g.setColor(StudioTheme.color("cad-dimension"));
      g.setStroke(ghostStroke);
      if (session.placement() instanceof ToolClient.Box) {
        drawBox(
            g,
            projection,
            draft.ghost().getFirst(),
            draft.ghost().getLast(),
            footprint,
            footprintY);
      } else {
        double @Nullable [] last = null;
        for (var p : draft.ghost()) {
          var pixel = projection.pixel(p.x(), p.y(), p.z());
          segment(g, last, pixel);
          if (pixel != null) {
            int radius = StudioTheme.px("space-2");
            g.drawOval((int) pixel[0] - radius, (int) pixel[1] - radius, 2 * radius, 2 * radius);
          }
          last = pixel;
        }
      }
    }
  }

  /// Paints the active path and returns its last projected point for the hover segment.
  private double @Nullable [] paintDraftPoints(
      Graphics2D g,
      Projection projection,
      List<Point> points,
      boolean footprint,
      long footprintY,
      int radius) {
    Point prefix =
        appendDraft != null && !appendDraft.ghost().isEmpty()
            ? appendDraft.ghost().getLast()
            : null;
    double @Nullable [] first = null;
    double @Nullable [] previous =
        prefix == null ? null : projection.pixel(prefix.x(), prefix.y(), prefix.z());
    for (var p : points) {
      var current = projection.pixel(p.x(), footprint ? footprintY : p.y(), p.z());
      if (session.placement() instanceof ToolClient.Sequence) segment(g, previous, current);
      if (p == points.getFirst()) first = current;
      if (current != null)
        g.draw(
            new Ellipse2D.Double(current[0] - radius, current[1] - radius, 2 * radius, 2 * radius));
      previous = current;
    }
    paintDraftClosure(g, projection, points, previous, first, prefix);
    return previous;
  }

  private void paintDraftClosure(
      Graphics2D g,
      Projection projection,
      List<Point> points,
      double @Nullable [] previous,
      double @Nullable [] first,
      @Nullable Point prefix) {
    if (session.placement() instanceof ToolClient.Sequence seq
        && (appendDraft == null ? seq.closed() : appendClosed)) {
      if (appendDraft != null && prefix != null && !points.isEmpty()) {
        var start = appendDraft.ghost().getFirst();
        segment(g, previous, projection.pixel(start.x(), start.y(), start.z()));
      } else if (points.size() > 2) {
        segment(g, previous, first);
      }
    }
  }

  /// Paints the box's size and, in the height step, its elevation, and says whether the elevation
  /// was painted.
  private boolean paintBoxMeasurements(
      Graphics2D g,
      Projection projection,
      Point firstPoint,
      Point end,
      boolean footprint,
      long footprintY) {
    var a =
        projection.pixel(firstPoint.x(), footprint ? footprintY : firstPoint.y(), firstPoint.z());
    var b = projection.pixel(end.x(), footprint ? footprintY : end.y(), end.z());
    if (a == null || b == null) return false;
    var anchor = DrawingMeasurements.size(g, firstPoint, end, a, b, footprint);
    if (!session.heightStep()) return false;
    sampleGround(firstPoint, end);
    DrawingMeasurements.elevation(
        g,
        anchor,
        hover == null ? (int) b[0] : pointerX,
        hover == null ? (int) b[1] : pointerY,
        firstPoint,
        end,
        terrainLevel,
        session.groundCorner());
    return true;
  }

  private void paintPlacementPointer(
      Graphics2D g,
      Projection projection,
      List<Point> points,
      double @Nullable [] previous,
      boolean box,
      int radius) {
    if (hover == null) return;
    g.setColor(StudioTheme.color("cad-snap"));
    if (session.placement() instanceof ToolClient.Sequence
        && points.size() < session.placement().max())
      segment(g, previous, projection.pixel(hover.x(), hover.y(), hover.z()));
    g.drawLine(pointerX - radius, pointerY, pointerX + radius, pointerY);
    g.drawLine(pointerX, pointerY - radius, pointerX, pointerY + radius);
    if (points.isEmpty()) {
      String y = pathDraft == null ? "  Y " + hover.y() : "";
      paintPointerChip(g, "X " + hover.x() + y + "  Z " + hover.z());
    } else if (!box) {
      paintPointerChip(g, segmentMeasurement(points, hover));
    }
  }

  private String segmentMeasurement(List<Point> points, Point at) {
    var last = points.getLast();
    double length =
        Math.hypot(
            Math.hypot((double) at.x() - last.x(), (double) at.z() - last.z()),
            pathDraft == null ? (double) at.y() - last.y() : 0);
    return String.format(
        Locale.ROOT,
        "%.1f blocks · %d %s",
        length,
        points.size(),
        points.size() == 1 ? "point" : "points");
  }

  private void paintPointerChip(Graphics2D g, String measurement) {
    g.setFont(StudioTheme.font("numeric"));
    var metrics = g.getFontMetrics();
    int pad = StudioTheme.px("space-4");
    int width = metrics.stringWidth(measurement) + 2 * pad;
    var clip = g.getClipBounds();
    int x = pointerX + 2 * pad, y = pointerY + 2 * pad;
    if (clip != null) {
      x = Math.max(clip.x, Math.min(x, clip.x + clip.width - width));
      y = Math.max(clip.y, Math.min(y, clip.y + clip.height - metrics.getHeight() - 2 * pad));
    }
    int chipRadius = StudioTheme.px("radius-sm");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(x, y, width, metrics.getHeight() + 2 * pad, chipRadius, chipRadius);
    g.setColor(StudioTheme.color("border-subtle"));
    g.drawRoundRect(x, y, width, metrics.getHeight() + 2 * pad, chipRadius, chipRadius);
    g.setColor(StudioTheme.color("cad-dimension"));
    g.drawString(measurement, x + pad, y + pad + metrics.getAscent());
  }

  private void paintMeasurement(Graphics2D g) {
    var state = measurement.state();
    if (!state.visible() || !measurementPointer) return;
    pointerMeasurementPainted = true;

    var labelFont = StudioTheme.font("ui-caption");
    var valueFont = StudioTheme.font("numeric");
    var unitFont = StudioTheme.font("ui-small");
    var labelMetrics = g.getFontMetrics(labelFont);
    var valueMetrics = g.getFontMetrics(valueFont);
    var unitMetrics = g.getFontMetrics(unitFont);
    int pad = StudioTheme.px("space-8");
    int gap = StudioTheme.px("space-4");
    String label = state.label();
    String value = state.displayValue();
    String unit = state.unit();
    int contentHeight =
        Math.max(
            labelMetrics.getHeight(), Math.max(valueMetrics.getHeight(), unitMetrics.getHeight()));
    int width =
        2 * pad
            + labelMetrics.stringWidth(label)
            + gap
            + valueMetrics.stringWidth(value)
            + gap
            + unitMetrics.stringWidth(unit);
    int height = Math.max(StudioTheme.px("control-height-compact"), contentHeight + 2 * pad);
    var clip = g.getClipBounds();
    if (clip == null) clip = new Rectangle(0, 0, pane.getWidth(), pane.getHeight());
    width = Math.min(width, clip.width);
    height = Math.min(height, clip.height);
    int x =
        Math.max(
            clip.x, Math.min(pointerX + StudioTheme.px("space-8"), clip.x + clip.width - width));
    int y =
        Math.max(
            clip.y, Math.min(pointerY + StudioTheme.px("space-8"), clip.y + clip.height - height));
    int radius = StudioTheme.px("radius-sm");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(x, y, width, height, radius, radius);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(
        state.error() != null
            ? StudioTheme.color("danger-text")
            : state.typing()
                ? StudioTheme.color("focus-ring")
                : StudioTheme.color("border-control"));
    g.drawRoundRect(x, y, width, height, radius, radius);

    int baseline = y + (height - contentHeight) / 2;
    var oldClip = g.getClip();
    g.clip(new Rectangle(x + pad, y, Math.max(0, width - 2 * pad), height));
    g.setFont(labelFont);
    baseline += labelMetrics.getAscent();
    g.setColor(StudioTheme.color("text-muted"));
    int textX = x + pad;
    g.drawString(label, textX, baseline);
    textX += labelMetrics.stringWidth(label) + gap;
    g.setFont(valueFont);
    g.setColor(StudioTheme.color("text-primary"));
    g.drawString(value, textX, baseline);
    if (state.typing()) {
      int caret = textX + valueMetrics.stringWidth(value);
      g.setColor(
          state.error() == null
              ? StudioTheme.color("focus-ring")
              : StudioTheme.color("danger-text"));
      g.drawLine(
          caret, baseline - valueMetrics.getAscent(), caret, baseline + valueMetrics.getDescent());
    }
    textX += valueMetrics.stringWidth(value) + gap;
    g.setFont(unitFont);
    g.setColor(StudioTheme.color("text-muted"));
    g.drawString(unit, textX, baseline);
    g.setClip(oldClip);
  }

  private void sampleGround(Point a, Point b) {
    if (sampledCorner != null
        && a.x() == sampledCorner.x()
        && a.z() == sampledCorner.z()
        && sampledOpposite != null
        && sampledOpposite.x() == b.x()
        && sampledOpposite.z() == b.z()) return;
    sampledCorner = a;
    sampledOpposite = b;
    terrainLevel = groundAtFootprintCenter(a, b);
  }

  private @Nullable Point groundAtFootprintCenter(Point a, Point b) {
    return groundColumn(
        (long) Math.floor(a.x() * .5 + b.x() * .5), (long) Math.floor(a.z() * .5 + b.z() * .5));
  }

  /// A level is the Y of the top solid cell, which is what the solver reads. A terrain face lies on
  /// the plane above that cell, so a level taken from the ground is one block lower than the face.
  private static @Nullable Point topSolid(@Nullable Point face) {
    return face == null ? null : new Point(face.x(), face.y() - 1, face.z());
  }

  /// The Y of the top solid cell the resident terrain holds in a column, or null while none is.
  @Nullable Integer surface(long column, long row) {
    var top = solidColumn(column, row);
    return top == null ? null : (int) top.y();
  }

  private @Nullable Point solidColumn(long column, long row) {
    return topSolid(groundColumn(column, row));
  }

  /// The resident terrain's surface in one column, as the face's plane, or null while no terrain is
  /// held there.
  private @Nullable Point groundColumn(long column, long row) {
    double x = column + .5;
    double z = row + .5;
    int highest = Integer.MIN_VALUE;
    var meshes = terrain.get();
    for (var mesh : meshes) highest = Math.max(highest, mesh.bounds().maxY());
    return highest == Integer.MIN_VALUE
        ? null
        : ground(
            new Ray(new double[] {x, highest + 2.0, z}, new double[] {0, -1, 0}), null, meshes);
  }

  private static void drawBox(
      Graphics2D g, Projection projection, Point a, Point b, boolean footprint, long y) {
    if (!footprint) {
      boxEdges(g, projection, a, b);
      return;
    }
    var start = projection.pixel(a.x(), y, a.z());
    var x = projection.pixel(b.x(), y, a.z());
    var end = projection.pixel(b.x(), y, b.z());
    var z = projection.pixel(a.x(), y, b.z());
    segment(g, start, x);
    segment(g, x, end);
    segment(g, end, z);
    segment(g, z, start);
  }

  private static void boxEdges(Graphics2D g, Projection projection, Point a, Point b) {
    double[] @Nullable [] corners = new double[8][];
    for (int i = 0; i < corners.length; i++) corners[i] = corner(projection, a, b, i);
    for (int i = 0; i < corners.length; i++)
      for (int axis = 1; axis <= 4; axis *= 2)
        if ((i & axis) == 0) segment(g, corners[i], corners[i | axis]);
  }

  private static double @Nullable [] corner(Projection p, Point a, Point b, int i) {
    return p.pixel(
        (i & 1) == 0 ? a.x() : b.x(), (i & 2) == 0 ? a.y() : b.y(), (i & 4) == 0 ? a.z() : b.z());
  }

  private static void segment(Graphics2D g, double @Nullable [] a, double @Nullable [] b) {
    if (a != null && b != null) g.draw(new Line2D.Double(a[0], a[1], b[0], b[1]));
  }

  boolean mouse(MouseEvent event) {
    // An owned gesture keeps its release even if the session changes while the pointer is down.
    if (pointerOwned && updateOwnedHandleGesture(event)) return true;
    if (!active() || pane.mode() != ViewMode.SCENE) {
      showHoveredHandle(-1);
      return false;
    }
    if (takesPoints()) return placementMouse(event, false);
    if (event.getID() == MouseEvent.MOUSE_EXITED) {
      showHoveredHandle(-1);
      if (answersClicks()) stations.pointAt(OptionalLong.empty());
      return false;
    }
    if (event.getID() == MouseEvent.MOUSE_MOVED) {
      int handle = hit(event.getX(), event.getY());
      showHoveredHandle(handle);
      if (answersClicks() && stations.pointing())
        // A handle under the pointer is in front of the line.
        stations.pointAt(
            handle >= 0
                ? OptionalLong.empty()
                : stationAt(event.getX(), event.getY(), sceneView()));
      return false;
    }
    return event.getID() == MouseEvent.MOUSE_PRESSED
        && SwingUtilities.isLeftMouseButton(event)
        && !event.isAltDown()
        && pressHandle(event);
  }

  // The pick editor and an element pick for a setting own the pointer while they are open.
  private boolean answersClicks() {
    return !pickOpen && !pane.isPickingElement() && !session.needsDrawing();
  }

  /// Takes a click in the 3D view that sets a station or picks the tool's element, before it
  /// selects anything. A click away from the line selects as usual.
  ///
  /// @param count how many clicks this one makes with those just before it
  boolean click(int x, int y, int count) {
    if (pane.mode() != ViewMode.SCENE || !answersClicks()) return false;
    if (repeated(count)) return true;
    if (stations.pointing()) return setStation(stationAt(x, y, sceneView()));
    if (stations.phase() != StationGesture.Phase.ELEMENT) return false;
    pane.elementAt(x, y, stations.elementClick());
    return true;
  }

  // Only the first click of a double click counts while the steps run, so that it cannot pick an
  // element and set a station, or be both ends of a span.
  private boolean repeated(int count) {
    return count > 1 && stations.running();
  }

  // Hovering only watches, so the view still reads the cell under the pointer and pans.
  private boolean sliceMouse(SchematicView top, MouseEvent e) {
    if (pane.mode() != ViewMode.PLAN && pane.mode() != ViewMode.ELEVATION) return false;
    if (answersClicks() && stations.pointing()) {
      if (e.getID() == MouseEvent.MOUSE_MOVED)
        stations.pointAt(stationAt(e.getX(), e.getY(), top::shapePixel));
      else if (e.getID() == MouseEvent.MOUSE_EXITED) stations.pointAt(OptionalLong.empty());
    }
    return placementMouse(e, true);
  }

  private boolean sliceClick(SchematicView top, MouseEvent e) {
    if (!answersClicks()) return false;
    if (repeated(e.getClickCount())) return true;
    if (stations.pointing()) return setStation(stationAt(e.getX(), e.getY(), top::shapePixel));
    if (stations.phase() != StationGesture.Phase.ELEMENT) return false;
    var name = top.elementAt(e.getX(), e.getY());
    if (name != null) stations.choose(name);
    return true;
  }

  private boolean setStation(OptionalLong station) {
    if (station.isEmpty()) return false;
    clickedStation = true;
    stations.pointAt(station);
    stations.set();
    return true;
  }

  private OptionalLong stationAt(int x, int y, StationMarks.View view) {
    return stations
        .line()
        .map(line -> StationMarks.nearest(line, view, x, y, StudioTheme.px("cad-handle-hit")))
        .orElseGet(OptionalLong::empty);
  }

  private StationMarks.View sceneView() {
    var matrix = pane.viewProjection();
    return (x, y, z) -> screen(matrix, x, y, z);
  }

  private void paintSlice(Graphics2D g, SchematicView top) {
    var marks = session.sequenceMarks();
    if (!marks.isEmpty()) paintOverlay(g, null, top::placementPixel, marks);
    paintDrawing(g, top::placementPixel);
    if (!pickOpen)
      sliceMarks.paint(
          g, stations, top::shapePixel, StationMarks.affine(top::shapePixel), top.drawingBounds());
  }

  private void stationsChanged() {
    showWhoTakesClicks();
    drawingInputChanged();
    pane.repaint();
    pane.sliceView().repaint();
  }

  /// The station pointing of the active tool, which keys and actions drive too.
  public StationGesture stations() {
    return stations;
  }

  private boolean updateOwnedHandleGesture(MouseEvent event) {
    if (event.getID() == MouseEvent.MOUSE_RELEASED) {
      pointerOwned = false;
      if (dragging >= 0 && moved) session.commit();
      hovered = dragging;
      dragging = -1;
      pane.handleReadoutChanged();
      pane.repaint();
      return true;
    }
    if (event.getID() == MouseEvent.MOUSE_DRAGGED) {
      if (dragging >= 0) drag(event);
      pane.handleReadoutChanged();
      return true;
    }
    return false;
  }

  private void showHoveredHandle(int handle) {
    if (handle == hovered) return;
    hovered = handle;
    pane.repaint();
  }

  private boolean pressHandle(MouseEvent event) {
    int hit = hit(event.getX(), event.getY());
    if (hit < 0) return false;
    pane.requestFocusInWindow();
    focused = hit;
    hovered = hit;
    pointerOwned = true;
    if (!session.busy() && !externalJobs.getAsBoolean()) {
      dragging = hit;
      // The handle just hit is the focused one.
      original = Objects.requireNonNull(selected()).position();
      start = original;
      pressX = event.getX();
      pressY = event.getY();
      moved = false;
    }
    pane.handleReadoutChanged();
    pane.repaint();
    return true;
  }

  private void drag(MouseEvent event) {
    // A drag holds one point of a tool, from where the press found it.
    var point = Objects.requireNonNull(selected());
    var from = Objects.requireNonNull(start);
    var spec =
        Objects.requireNonNull(session.tool()).handles().stream()
            .filter(h -> h.name().equals(point.handle()))
            .findFirst()
            .orElseThrow();
    double x = from.x() / 1000.0, y = from.y() / 1000.0, z = from.z() / 1000.0;
    try {
      Point candidate;
      if (event.isShiftDown() || spec.axes().equals(List.of(ToolClient.Axis.Y))) {
        var a = screen(x, y, z);
        var b = screen(x, y + 1, z);
        if (a == null || b == null || Math.abs(b[1] - a[1]) < 0.001) return;
        candidate =
            new Point(
                from.x(),
                Math.addExact(
                    from.y(), TypedHandles.snap((event.getY() - pressY) * 1000.0 / (b[1] - a[1]))),
                from.z());
      } else {
        var a = horizontal(pressX, pressY, y);
        var b = horizontal(event.getX(), event.getY(), y);
        if (a == null || b == null) return;
        candidate =
            new Point(
                Math.addExact(from.x(), TypedHandles.snap((b[0] - a[0]) * 1000)),
                from.y(),
                Math.addExact(from.z(), TypedHandles.snap((b[1] - a[1]) * 1000)));
      }
      session.move(point.handle(), point.index(), candidate);
      moved = !Objects.requireNonNull(selected()).position().equals(original);
      pane.repaint();
    } catch (ArithmeticException | IllegalArgumentException failure) {
      cancelDrag();
      session.drawingError(
          "The drag ended. The new position is outside the coordinate range.", "tools.coordinates");
    }
  }

  private int hit(int x, int y) {
    int found = -1;
    double nearest = StudioTheme.px("cad-handle-hit") / 2.0;
    for (int index = 0; index < session.handles().size(); index++) {
      var p = session.handles().get(index).position();
      var pixel = screen(p.x() / 1000.0, p.y() / 1000.0, p.z() / 1000.0);
      if (pixel == null) continue;
      double distance = Math.hypot(x - pixel[0], y - pixel[1]);
      if (distance <= nearest) {
        if (index == focused) return index;
        found = index;
        nearest = distance;
      }
    }
    return found;
  }

  private double @Nullable [] horizontal(int x, int y, double height) {
    var ray = pane.rayAt(x, y);
    if (Math.abs(ray.direction()[1]) < 0.000001) return null;
    double t = (height - ray.origin()[1]) / ray.direction()[1];
    return t <= 0
        ? null
        : new double[] {
          ray.origin()[0] + t * ray.direction()[0], ray.origin()[2] + t * ray.direction()[2]
        };
  }

  private double @Nullable [] screen(double x, double y, double z) {
    return screen(pane.viewProjection(), x, y, z);
  }

  private double @Nullable [] screen(float[] m, double x, double y, double z) {
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    if (w <= 0) return null;
    double depth = (m[2] * x + m[6] * y + m[10] * z + m[14]) / w;
    if (depth < -1 || depth > 1) return null;
    return new double[] {
      ((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * pane.getWidth() / 2,
      (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * pane.getHeight() / 2
    };
  }

  void paint(Graphics2D graphics) {
    if (!active() || pane.mode() != ViewMode.SCENE) return;
    var g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    var matrix = pane.viewProjection();
    paintOverlay(g, matrix, null, session.overlay());
    paintOverlay(g, matrix, null, session.sequenceMarks());
    paintDrawing(g, (x, y, z) -> screen(matrix, x, y, z));
    if (!pickOpen)
      sceneMarks.paint(
          g,
          stations,
          (x, y, z) -> screen(matrix, x, y, z),
          List.of(FloatBuffer.wrap(matrix.clone()), pane.getWidth(), pane.getHeight()),
          pane.editBounds());
    paintToolHandles(g, matrix);
    g.dispose();
  }

  private void paintToolHandles(Graphics2D g, float[] matrix) {
    String previousHandle = null;
    double[] previous = null;
    int radius = StudioTheme.px("cad-handle") / 2;
    int focusWidth = StudioTheme.px("stroke-focus");
    boolean unavailable = session.busy() || session.jobPending() || externalJobs.getAsBoolean();
    for (int index = 0; index < session.handles().size(); index++) {
      var handle = session.handles().get(index);
      var p = handle.position();
      var point = screen(matrix, p.x() / 1000.0, p.y() / 1000.0, p.z() / 1000.0);
      var last = handle.handle().equals(previousHandle) ? previous : null;
      previousHandle = handle.handle();
      previous = point;
      if (point == null) continue;
      if (last != null) {
        g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
        g.setColor(StudioTheme.color("cad-selection"));
        g.draw(new Line2D.Double(last[0], last[1], point[0], point[1]));
      }
      paintToolHandle(g, handle, point, index, radius, focusWidth, unavailable);
    }
  }

  private void paintToolHandle(
      Graphics2D g,
      ToolClient.HandlePoint handle,
      double[] point,
      int index,
      int radius,
      int focusWidth,
      boolean unavailable) {
    // A worker drawing error belongs to the session, so every visible worker grip shows it.
    var paint =
        new GripPaint(
            index == focused && pane.isFocusOwner(),
            GripPaint.Pointer.at(index, hovered, dragging),
            unavailable,
            session.drawingError() != null);
    var marker = new Ellipse2D.Double(point[0] - radius, point[1] - radius, radius * 2, radius * 2);
    g.setColor(StudioTheme.color(paint.fillToken()));
    g.fill(marker);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(StudioTheme.color(paint.toolOutlineToken()));
    g.draw(marker);
    if (paint.focused()) {
      g.setStroke(new BasicStroke(focusWidth));
      g.setColor(StudioTheme.color("focus-ring"));
      int reach = radius + 2 * focusWidth;
      g.drawOval((int) point[0] - reach, (int) point[1] - reach, reach * 2, reach * 2);
    }
    if (paint.showsReadout()) {
      var p = handle.position();
      String value =
          "X "
              + coordinate(p.x() / 1000.0)
              + ", Y "
              + coordinate(p.y() / 1000.0)
              + ", Z "
              + coordinate(p.z() / 1000.0);
      paint.paintReadout(
          g,
          handle.handle() + " " + (handle.index() + 1) + "  " + value,
          point[0],
          point[1],
          pane.editBounds());
    }
  }

  private static String coordinate(double value) {
    return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
  }

  private void paintOverlay(
      Graphics2D g,
      float @Nullable [] matrix,
      @Nullable Projection slice,
      List<ToolClient.OverlayMark> marks) {
    int width = StudioTheme.px("stroke-selection");
    if (overlayStroke == null || overlayStroke.getLineWidth() != width)
      overlayStroke = new BasicStroke(width);
    g.setStroke(overlayStroke);
    for (var mark : marks) {
      g.setColor(
          StudioTheme.color(
              switch (mark.style()) {
                case GUIDE -> "cad-dimension";
                case PROPOSED -> "cad-selection";
                case WARNING -> "cad-snap";
              }));
      overlayPath.reset();
      switch (mark) {
        case ToolClient.OverlayLine line -> overlayPoints(matrix, slice, line.points(), false);
        case ToolClient.OverlayOutline outline ->
            overlayPoints(matrix, slice, outline.points(), outline.closed());
        case ToolClient.OverlayColumn column ->
            overlaySegment(
                matrix,
                slice,
                column.x(),
                column.fromY(),
                column.z(),
                column.x(),
                column.toY(),
                column.z());
      }
      g.draw(overlayPath);
    }
  }

  private void overlayPoints(
      float @Nullable [] matrix, @Nullable Projection slice, List<Point> points, boolean closed) {
    for (int i = 1; i < points.size(); i++) {
      var from = points.get(i - 1);
      var to = points.get(i);
      overlaySegment(matrix, slice, from.x(), from.y(), from.z(), to.x(), to.y(), to.z());
    }
    if (closed) {
      var from = points.getLast();
      var to = points.getFirst();
      overlaySegment(matrix, slice, from.x(), from.y(), from.z(), to.x(), to.y(), to.z());
    }
  }

  private void overlaySegment(
      float @Nullable [] matrix,
      @Nullable Projection slice,
      long x,
      long y,
      long z,
      long toX,
      long toY,
      long toZ) {
    if (slice != null) {
      sliceSegment(slice.pixel(x, y, z), slice.pixel(toX, toY, toZ));
      return;
    }
    projectSegment(Objects.requireNonNull(matrix), x, y, z, toX, toY, toZ);
  }

  // Convert before multiplication. A float matrix times a long cell otherwise rounds the cell
  // to float precision, collapsing adjacent points far from the origin.
  private void projectSegment(
      float[] matrix, double x, double y, double z, double toX, double toY, double toZ) {
    for (int row = 0; row < 4; row++) {
      segment[row] = matrix[row] * x + matrix[row + 4] * y + matrix[row + 8] * z + matrix[row + 12];
      segment[row + 4] =
          matrix[row] * toX + matrix[row + 4] * toY + matrix[row + 8] * toZ + matrix[row + 12];
    }
    // Clip before the perspective divide so a segment crossing a depth plane remains visible.
    for (int plane = 0; plane < 2; plane++) {
      double from = segment[3] + (plane == 0 ? segment[2] : -segment[2]);
      double to = segment[7] + (plane == 0 ? segment[6] : -segment[6]);
      if (from < 0 && to < 0) return;
      if (from < 0 || to < 0) {
        double fraction = from / (from - to);
        int outside = from < 0 ? 0 : 4;
        for (int axis = 0; axis < 4; axis++)
          segment[outside + axis] = segment[axis] + fraction * (segment[4 + axis] - segment[axis]);
      }
    }
    if (segment[3] <= 0 || segment[7] <= 0) return;
    overlayPath.moveTo(
        (segment[0] / segment[3] + 1) * pane.getWidth() / 2,
        (1 - segment[1] / segment[3]) * pane.getHeight() / 2);
    overlayPath.lineTo(
        (segment[4] / segment[7] + 1) * pane.getWidth() / 2,
        (1 - segment[5] / segment[7]) * pane.getHeight() / 2);
  }

  private void sliceSegment(double @Nullable [] from, double @Nullable [] to) {
    if (from == null || to == null) return;
    overlayPath.moveTo(from[0], from[1]);
    overlayPath.lineTo(to[0], to[1]);
  }
}
