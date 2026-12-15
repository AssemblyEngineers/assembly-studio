package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSeparator;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.AbstractBorder;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.DesignState.Cells;
import org.assemblyengine.studio.lsp.DesignState.Engine;
import org.assemblyengine.studio.lsp.DesignState.OutlinePreview;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.lsp.LanguageServer.State;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.schematic.SchematicView.Mark;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Top and Side in the preview: a [SchematicView] fed one slice at a time from a [SliceSource],
/// with the layer and section sliders above it.
///
/// The schematic's drawing, zoom, selection, picking and keys are reused whole. What is new is
/// where its cells come from. The schematic reads every run of the site through `ae/elementCells`,
/// so it has to refuse a site past a few thousand runs. This asks the source for the one layer Top
/// shows (and the layer below it) or the one section Side shows, so what is copied into the view is
/// bounded by [#RUN_LIMIT] however large the design is. A slice over the limit shows its first runs
/// and says so; nothing is dropped without a word.
///
/// The slice is read again when the layer, the section, the mode or the source's cells change. A
/// change of cells is throttled, since tiles arrive in bursts. A selected plan's cells replace the
/// design's, as they replace the schematic's, until the plan is cleared. Everything runs on the
/// event thread.
final class SlicePane extends StudioPanel {
  /// The most runs of one slice drawn. A layer of a large site can hold more than a screen shows
  /// usefully, and each run costs the view a mark on every paint and every pointer move.
  static final int RUN_LIMIT = 50_000;

  // How long a burst of arriving cells waits before the slice is read again.
  private static final int THROTTLE_MILLIS = 80;

  private static final String VIEW = "view";
  private static final String EMPTY = "empty";

  // What a slice was read for, so a change that asks for the same slice reads nothing.
  private record Key(Mode mode, int at, boolean below) {}

  private final SchematicView view = new SchematicView();
  private final JSlider slider = new JSlider();
  private final JLabel axis = Ui.small("Layer Y", "text-secondary");
  private final JLabel value = Ui.small("", "text-secondary");
  private final JCheckBox world = new JCheckBox("World", true);
  private final JCheckBox outlinesBox = new JCheckBox("Outlines", true);
  private final JCheckBox below = new JCheckBox("Layer below");
  private final Map<Role, JCheckBox> roleBoxes = new EnumMap<>(Role.class);
  private final Popover filters;
  private final javax.swing.JButton chooseArchive =
      Buttons.quiet(
          org.assemblyengine.studio.actions.Actions.get("scene.choose-assets").name(),
          Buttons.Height.COMPACT);
  private Consumer<String> requestFilter = this::runFilter;
  private Runnable toggleOutlines;
  private boolean worldShown = true;
  private String findingElement;
  private List<Run> findingRuns = List.of();
  private SliceSource.Extent findingExtent;
  private final JLabel emptyTitle = Ui.title("No cells to show yet");
  private final JLabel emptyText = Ui.small("", "text-secondary");
  private final javax.swing.JButton emptyAction =
      Buttons.secondary(Actions.get("engine.settings").name(), Buttons.Height.COMPACT);
  private Runnable fix;
  private Runnable newDesignFile;
  private Runnable openFinding;
  private String findingActionId = "view.findings";
  private String findingFile;
  private Runnable emptyStep;
  private final JPanel cards = new StudioPanel(new CardLayout());
  private final JPanel emptyCards = new StudioPanel(new CardLayout());
  private Runnable engineDetails;
  private boolean engineStartingSlowly;
  private final Timer throttle;
  private final Consumer<String> note;
  private final Consumer<Mode> modeChanged;
  private Consumer<String> hoverElement = name -> {};
  private final JLabel legendText = Ui.small("Solid: writes · Hatched: clears", "text-secondary");
  private final PaneContent legend;
  private Runnable noticeChanged;
  private final javax.swing.JButton nearestLayer =
      Buttons.secondary("Show nearest design layer", Buttons.Height.COMPACT);
  private Consumer<String> requestNearest =
      id -> {
        if (id.equals("view.nearest-changed-layer")) showNearestChangedLayer();
        else showNearestLayer();
      };
  private Integer nearestDesignLayer;
  private final JPanel recoveryActions = Ui.row(StudioTheme.px("space-4"), nearestLayer);
  private final JLabel emptyLayerText = Ui.small("", "text-secondary");
  private DesignState.Facts designBase;
  private boolean selectedHasOwnSolve = true;
  // Until the workspace says none is, the sentence speaks as it does for a selected element.
  private boolean elementSelected = true;

  private final JLabel olderCells = View3dPane.olderCellsCaption();
  private final JLabel noCells = Ui.title("No cells to show yet");
  private final JLabel noCellsReason = Ui.small("", "text-secondary");
  private final javax.swing.JButton findingAction =
      Buttons.secondary("Open finding", Buttons.Height.COMPACT);
  private final JPanel noCellsNotice =
      Ui.column(StudioTheme.px("space-4"), noCells, noCellsReason, findingAction);
  private OutlineLayer outlines;
  private Consumer<java.awt.Graphics2D> grips;
  private SliceSource.Extent selectedBounds;
  private SliceSource.Extent selectionFrame;
  private boolean selectedOutline;
  private OutlineSelection selectedGeometry;
  // The views the builder already holds a frame in. A view is framed once, on its first arrival or
  // when the builder asks (Fit, Show in view); nothing after that, not a selection, a layer, a
  // pick, a solve or an overlay, moves it.
  private final java.util.EnumSet<Mode> framedModes = java.util.EnumSet.noneOf(Mode.class);
  // The views the builder has switched to. The pane reads its slice before it is ever shown, so a
  // frame made then is not one the builder has seen; the first switch frames the view again.
  private final java.util.EnumSet<Mode> arrived = java.util.EnumSet.noneOf(Mode.class);
  private ExtensionOverlayLayer overlays;
  private SliceSource.Extent proposalExtent;
  private SolveSliceChanges proposalChanges;
  private org.assemblyengine.studio.serve.Span stop;
  private org.assemblyengine.studio.serve.Span stopSetting;

  void paintHandles(Consumer<java.awt.Graphics2D> painter) {
    grips = painter;
  }

  void selectionBounds(ViewSelection.SliceFrame frame) {
    selectedBounds = frame.bounds();
    selectionFrame = frame.context();
    footprintSelected = frame.footprint();
    selectedOutline = frame.outline();
    selectedGeometry = frame.geometry();
    refresh(true);
    view.repaint();
  }

  private boolean footprintSelected;

  private State engineState;
  private boolean findings;
  private boolean olderBinding;
  private boolean sliceHasCells;
  private int sliceRoles;
  private int shownRoles;
  private final java.util.NavigableMap<Integer, Integer> planLayers = new java.util.TreeMap<>();
  private final java.util.NavigableMap<Integer, Integer> planSections = new java.util.TreeMap<>();
  private SliceSource source;
  private Key last;
  private boolean planShowing;
  private boolean syncing;
  // True while several changes are made together, so they read the slice once at the end.
  private boolean batching;
  private boolean closed;
  private boolean showingEmpty;
  private final java.util.EnumSet<Mode> initializedCuts = java.util.EnumSet.noneOf(Mode.class);
  private boolean updating;
  private String emptyReason = "";

  /// @param note says what is true of the slice, such as that it is cut short, or "" for nothing
  /// @param modeChanged told when the view itself switches between Top and Side, as its key does
  SlicePane(Consumer<String> note, Consumer<Mode> modeChanged) {
    super(new BorderLayout());
    this.note = note;
    this.modeChanged = modeChanged;
    StudioTheme.bg(this, "surface-canvas");
    installFocusRing();
    bindCutControls();
    filters = new Popover(filterChoices());
    mountCutControls();
    mountSliceCards();
    legend = buildLegend();
    add(legend, BorderLayout.SOUTH);
    view.onViewChange(this::viewChanged);
    throttle = new Timer(THROTTLE_MILLIS, e -> refresh(true));
    throttle.setRepeats(false);
    syncControls();
  }

  private void installFocusRing() {
    view.setBorder(
        new AbstractBorder() {
          @Override
          public Insets getBorderInsets(Component component) {
            return new Insets(0, 0, 0, 0);
          }

          @Override
          public void paintBorder(
              Component component, Graphics graphics, int x, int y, int w, int h) {
            if (!component.isFocusOwner()) return;
            int stroke = com.formdev.flatlaf.util.UIScale.scale(StudioTheme.px("stroke-focus"));
            graphics.setColor(StudioTheme.color("focus-ring"));
            graphics.fillRect(x, y, w, stroke);
            graphics.fillRect(x, y + h - stroke, w, stroke);
            graphics.fillRect(x, y, stroke, h);
            graphics.fillRect(x + w - stroke, y, stroke, h);
          }
        });
    view.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            view.repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            view.repaint();
          }
        });
  }

  private void bindCutControls() {
    value.setFont(StudioTheme.font("numeric"));
    slider.setOpaque(false);
    axis.setLabelFor(slider);
    for (var role : Role.values()) {
      if (!defaultShown(role)) view.setShown(role, false);
    }
    slider.addChangeListener(event -> {
      if (syncing) return;
      if (view.mode() == Mode.PLAN) view.setLayerY(slider.getValue());
      else view.setSectionZ(slider.getValue());
    });
  }

  private JComponent filterChoices() {
    var choices = Ui.column(StudioTheme.px("space-2"), Ui.title("Show"));
    int inset = StudioTheme.px("space-12");
    choices.setBorder(Ui.pad(inset, inset, inset, inset));
    world.setName("previewWorld");
    bindFilter(world, "slice.toggle-world");
    addFilter(choices, world);
    outlinesBox.setName("previewOutlines");
    bindFilter(outlinesBox, "scene.toggle-outlines");
    outlinesBox.setVisible(false);
    addFilter(choices, outlinesBox);
    view.onRoleActionName(this::roleActionName);
    for (var role : Role.values()) {
      if (role == Role.CONFLICT) addFilter(choices, new JSeparator());
      String label = roleName(role);
      var box = new JCheckBox(label, true);
      box.setName("previewRole." + role.label());
      box.putClientProperty("html.disable", true);
      box.getAccessibleContext().setAccessibleName("Show " + roleActionName(role));
      bindFilter(box, "slice.toggle-" + role.label());
      roleBoxes.put(role, box);
      addFilter(choices, box);
    }
    bindFilter(below, "slice.toggle-below");
    addFilter(choices, below);
    var reset = Buttons.quiet("Reset filters", Buttons.Height.COMPACT);
    reset.setName("previewResetFilters");
    bindFilter(reset, "slice.reset-filters");
    addFilter(choices, reset);
    chooseArchive.setVisible(false);
    bindFilter(chooseArchive, "scene.choose-assets");
    addFilter(choices, chooseArchive);
    return choices;
  }

  private void mountCutControls() {
    var show = Buttons.secondary("Layers", Buttons.Height.COMPACT);
    show.setIcon(Icons.get("inspect", StudioTheme.px("icon-sm"), "text-secondary"));
    show.setToolTipText("Choose which layers to show");
    show.getAccessibleContext().setAccessibleName("Show or hide slice layers");
    show.addActionListener(event -> filters.showAt(show, world));
    var controls = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    controls.setOpaque(false);
    controls.add(axis, BorderLayout.WEST);
    controls.add(slider, BorderLayout.CENTER);
    var sliceActions = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    sliceActions.setOpaque(false);
    sliceActions.add(value, BorderLayout.WEST);
    sliceActions.add(show, BorderLayout.EAST);
    controls.add(sliceActions, BorderLayout.EAST);
    add(StudioTheme.bg(PaneContent.bar(controls), "surface-header"), BorderLayout.NORTH);
  }

  private void mountSliceCards() {
    emptyAction.addActionListener(event -> {
      if (emptyStep != null) emptyStep.run();
    });
    emptyAction.setVisible(false);
    var empty = new EmptyState("axes", emptyTitle, emptyText, emptyAction);
    cards.add(view, VIEW);
    emptyCards.setOpaque(false);
    emptyCards.add(PaneContent.fill(empty), "no-cells");
    emptyCards.add(
        PaneContent.fill(View3dPane.slowEngineLink(() -> engineDetails.run())), "slow-engine");
    cards.add(emptyCards, EMPTY);
    add(cards, BorderLayout.CENTER);
  }

  private PaneContent buildLegend() {
    recoveryActions.setVisible(false);
    nearestLayer.putClientProperty("studio.actionId", "view.nearest-design-layer");
    nearestLayer.addActionListener(event -> {
      String id = (String) nearestLayer.getClientProperty("studio.actionId");
      if (id.startsWith("slice.")) requestFilter.accept(id);
      else requestNearest.accept(id);
    });
    noCellsNotice.setVisible(false);
    findingAction.addActionListener(event -> {
      if (openFinding != null) openFinding.run();
    });
    var footer = new StudioPanel(new java.awt.GridBagLayout());
    footer.setOpaque(false);
    var row = new java.awt.GridBagConstraints();
    row.gridx = 0;
    row.weightx = 1;
    row.anchor = java.awt.GridBagConstraints.LINE_START;
    for (var entry :
        List.of(olderCells, noCellsNotice, legendText, emptyLayerText, recoveryActions)) {
      row.gridy++;
      if (entry == recoveryActions) row.insets.top = StudioTheme.px("space-4");
      footer.add(entry, row);
    }
    var legend = PaneContent.bar(footer);
    legend.setBorder(
        Ui.pad(
            StudioTheme.px("space-6"),
            PaneContent.inset(),
            StudioTheme.px("space-6"),
            PaneContent.inset()));
    return legend;
  }

  void consolidateNotice(Runnable changed) {
    remove(legend);
    noticeChanged = changed;
    updateCellNotice();
  }

  JComponent sliceNotice() {
    return legend.isVisible() ? legend : null;
  }

  JComponent sliceRecoveryNotice() {
    return recoveryActions.isVisible() || !sliceHasCells && emptyLayerText.isVisible()
        ? sliceNotice()
        : null;
  }

  List<org.assemblyengine.studio.api.Viewport.LegendEntry> visibleLegend() {
    int drawn = view.paintedRoles();
    if (drawn == 0) return List.of();
    var entries = new java.util.ArrayList<org.assemblyengine.studio.api.Viewport.LegendEntry>();
    for (var role : Role.values()) {
      if ((drawn & (1 << role.ordinal())) == 0) continue;
      String token =
          switch (role) {
            case WRITE -> "cad-plan-write";
            case CLEAR -> "cad-plan-clear";
            case ADOPT -> "cad-plan-adopt";
            case HELD -> "cad-plan-held";
            case CONFLICT -> "cad-conflict";
          };
      entries.add(new org.assemblyengine.studio.api.Viewport.LegendEntry(roleName(role), token));
    }
    return entries;
  }

  void onFilterAction(Consumer<String> run, boolean canChooseArchive) {
    chooseArchive.setVisible(canChooseArchive);
    requestFilter = run;
  }

  private void bindFilter(javax.swing.AbstractButton button, String id) {
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> requestFilter.accept(id));
  }

  void runFilter(String id) {
    switch (id) {
      case "scene.toggle-outlines" -> toggleOutlines.run();
      case "slice.toggle-world" -> setWorldShown(!worldShown);
      case "slice.toggle-below" -> view.setLayerBelow(!view.layerBelow());
      case "slice.toggle-write" -> toggleRole(Role.WRITE);
      case "slice.toggle-clear" -> toggleRole(Role.CLEAR);
      case "slice.toggle-adopt" -> toggleRole(Role.ADOPT);
      case "slice.toggle-held" -> toggleRole(Role.HELD);
      case "slice.toggle-conflict" -> toggleRole(Role.CONFLICT);
      case "slice.reset-filters" -> resetFilters();
      default -> throw new IllegalArgumentException("Unknown slice filter: " + id);
    }
  }

  private void setWorldShown(boolean shown) {
    worldShown = shown;
    world.setSelected(shown);
    view.setWorldShown(shown);
  }

  private void toggleRole(Role role) {
    view.setShown(role, !view.isShown(role));
  }

  private static boolean defaultShown(Role role) {
    return role != Role.ADOPT && role != Role.HELD;
  }

  private void resetFilters() {
    batching = true;
    try {
      setWorldShown(true);
      if (outlines != null && !outlines.shown()) toggleOutlines.run();
      if (!view.layerBelow()) view.setLayerBelow(true);
      for (var role : Role.values()) {
        if (view.isShown(role) != defaultShown(role)) view.setShown(role, defaultShown(role));
      }
    } finally {
      batching = false;
    }
    viewChanged();
  }

  private static void addFilter(JPanel choices, JComponent option) {
    option.setAlignmentX(LEFT_ALIGNMENT);
    if (option instanceof JCheckBox) option.setFont(StudioTheme.font("ui-small"));
    choices.add(option);
  }

  Popover visibilityOptions() {
    return filters;
  }

  void onEmptyAction(Runnable action) {
    fix = action;
    updateCellNotice();
  }

  /// Takes the step New design file runs, which the empty view offers beside the sentence that asks
  /// for a first element.
  void onNewDesignFile(Runnable action) {
    newDesignFile = action;
    updateCellNotice();
  }

  void onEngineDetails(Runnable run) {
    engineDetails = run;
    showEngineWait();
  }

  void engineStartingSlowly(boolean slow) {
    engineStartingSlowly = slow;
    showEngineWait();
  }

  private void showEngineWait() {
    ((CardLayout) emptyCards.getLayout())
        .show(
            emptyCards, engineStartingSlowly && engineDetails != null ? "slow-engine" : "no-cells");
  }

  void onFindingAction(Runnable action, String actionId) {
    openFinding = action;
    findingActionId = actionId;
    updateCellNotice();
  }

  void outlines(OutlineLayer layer, Runnable toggle) {
    outlines = layer;
    outlinesBox.setVisible(true);
    toggleOutlines = toggle;
    view.outlinePainter((g, transform) -> {
      boolean top = view.mode() == Mode.PLAN;
      if (overlays != null)
        overlays.paintSlice(
            g, transform, view.mode(), top ? view.layerY() : view.sectionZ(), view.drawingBounds());
      if (view.hasOutlineInSlice())
        outlines.paintSlice(
            g,
            transform,
            top ? SliceSource.Plane.LAYER : SliceSource.Plane.SECTION,
            top ? view.layerY() : view.sectionZ(),
            view.drawingBounds());
      if (stop != null)
        outlines.paintStop(
            g,
            stop,
            transform,
            top ? SliceSource.Plane.LAYER : SliceSource.Plane.SECTION,
            top ? view.layerY() : view.sectionZ());
      if (grips != null) grips.accept(g);
    });
  }

  void outlinesChanged() {
    outlinesBox.setSelected(outlines.shown());
    refresh(true);
    view.repaint();
  }

  void overlays(ExtensionOverlayLayer layer) {
    overlays = layer;
  }

  void overlaysChanged() {
    updateCellNotice();
    view.repaint();
  }

  void revealProposal(SliceSource.Extent extent, SolveSliceChanges changes) {
    proposalExtent = extent;
    proposalChanges = changes;
    refresh(true);
    overlaysChanged();
  }

  static SliceSource.Extent stopExtent(org.assemblyengine.studio.serve.Span span) {
    var min = span.min();
    var max = span.max();
    return new SliceSource.Extent(
        Math.clamp(min.x(), Integer.MIN_VALUE, Integer.MAX_VALUE),
        Math.clamp(min.y(), Integer.MIN_VALUE, Integer.MAX_VALUE),
        Math.clamp(min.z(), Integer.MIN_VALUE, Integer.MAX_VALUE),
        Math.clamp(max.x(), Integer.MIN_VALUE, Integer.MAX_VALUE),
        Math.clamp(max.y(), Integer.MIN_VALUE, Integer.MAX_VALUE),
        Math.clamp(max.z(), Integer.MIN_VALUE, Integer.MAX_VALUE));
  }

  /// What a stop and the setting it names fill together, so one framing shows both.
  static SliceSource.Extent stopFrame(
      org.assemblyengine.studio.serve.Span stop, org.assemblyengine.studio.serve.Span setting) {
    var frame = stopExtent(stop);
    return setting == null ? frame : union(frame, stopExtent(setting));
  }

  void showStop(
      org.assemblyengine.studio.serve.Span span,
      org.assemblyengine.studio.serve.Span setting,
      boolean frameHere) {
    stop = span;
    stopSetting = span == null ? null : setting;
    if (span != null && frameHere) {
      var extent = stopExtent(span);
      var named = setting == null ? extent : stopExtent(setting);
      var mode = view.mode();
      if (mode == Mode.PLAN) {
        int y = Math.clamp(midpoint(extent.minY(), extent.maxY()), named.minY(), named.maxY());
        enter(mode, y, view.sectionZ());
      } else {
        int z = Math.clamp(midpoint(extent.minZ(), extent.maxZ()), named.minZ(), named.maxZ());
        enter(mode, view.layerY(), z);
      }
      view.fitBounds(box(stopFrame(span, setting)));
      framedModes.add(mode);
    } else {
      refresh(true);
    }
    view.repaint();
  }

  void clearProposal() {
    if (proposalChanges == null) return;
    proposalChanges = null;
    proposalExtent = null;
    refresh(true);
    updateCellNotice();
  }

  void designCheck(State state, boolean hasFindings, boolean cellsOlder) {
    designCheck(state, hasFindings, cellsOlder, null);
  }

  void designCheck(State state, boolean hasFindings, boolean cellsOlder, String file) {
    engineState = state;
    findings = hasFindings;
    findingFile = file;
    olderBinding = cellsOlder;
    updateCellNotice();
  }

  void onNearestLayer(Consumer<String> action) {
    requestNearest = action;
  }

  boolean hasNearestLayer() {
    return recoveryActions.isVisible()
        && "view.nearest-design-layer".equals(nearestLayer.getClientProperty("studio.actionId"));
  }

  JComponent reviewNotice() {
    return proposalChanges == null || planShowing ? null : sliceNotice();
  }

  private int currentCut() {
    return view.mode() == Mode.PLAN ? view.layerY() : view.sectionZ();
  }

  private String coordinate(int at) {
    return (view.mode() == Mode.PLAN ? "Y " : "Z ") + at;
  }

  private Integer nearestChangedCut() {
    if (planShowing) {
      var cuts = planCuts();
      int at = currentCut();
      var lower = cuts.floorKey(at);
      var higher = cuts.ceilingKey(at);
      if (lower == null) return higher;
      if (higher == null) return lower;
      return (long) at - lower <= (long) higher - at ? lower : higher;
    }
    return proposalChanges == null ? null : proposalChanges.nearest(view.mode(), currentCut());
  }

  boolean hasNearestChangedLayer() {
    var nearest = nearestChangedCut();
    return nearest != null && nearest != currentCut();
  }

  void showNearestChangedLayer() {
    var nearest = nearestChangedCut();
    if (nearest != null && nearest != currentCut()) showCut(nearest);
  }

  DesignLayer.Surface pickLevel(Ray ray, Integer cutLevel) {
    return source instanceof DesignLayer design ? design.pickLevel(ray, cutLevel) : null;
  }

  void showNearestLayer() {
    if (!hasNearestLayer() || planShowing) return;
    var at = jumpLayer();
    if (at != null) showCut(at);
  }

  private void showCut(int at) {
    if (view.mode() == Mode.PLAN) enter(Mode.PLAN, at, view.sectionZ());
    else enter(Mode.ELEVATION, view.layerY(), at);
  }

  /// The pixel rectangle the selection covers in this slice, or null when there is no selection.
  private java.awt.Rectangle selectionPixels(SliceSource.Extent bounds) {
    if (bounds == null) return null;
    double[] a, b;
    if (view.mode() == Mode.PLAN) {
      a = view.shapePixel(bounds.minX(), view.layerY(), bounds.minZ());
      b = view.shapePixel((double) bounds.maxX() + 1, view.layerY(), (double) bounds.maxZ() + 1);
    } else {
      double top = horizontalSelection() ? bounds.maxY() : bounds.maxY() + 1.0;
      a = view.shapePixel(bounds.minX(), top, 0);
      b = view.shapePixel((double) bounds.maxX() + 1, bounds.minY(), 0);
    }
    int x = (int) Math.floor(Math.min(a[0], b[0])), y = (int) Math.floor(Math.min(a[1], b[1]));
    int width = (int) Math.ceil(Math.abs(a[0] - b[0])),
        height = (int) Math.ceil(Math.abs(a[1] - b[1]));
    return new java.awt.Rectangle(x, y, Math.max(1, width), Math.max(1, height));
  }

  /// Whether the selection is entirely outside the frame the builder holds, which the view never
  /// moves for them.
  boolean selectionOutOfView() {
    if (!canFrameSelection() || (showingEmpty && !horizontalSelection())) return false;
    if (selectionCut() != null) return true;
    if (showingEmpty || view.getWidth() <= 0 || view.getHeight() <= 0) return false;
    var pixels = selectionPixels(selectionInSlice(currentCut()));
    return pixels != null && !pixels.intersects(view.drawingBounds());
  }

  private boolean horizontalSelection() {
    return selectedGeometry != null && selectedGeometry.horizontal();
  }

  private SliceSource.Extent selectionInSlice(int at) {
    if (!horizontalSelection()) return selectedBounds;
    var plane = view.mode() == Mode.PLAN ? SliceSource.Plane.LAYER : SliceSource.Plane.SECTION;
    return selectedGeometry.slice(plane, at);
  }

  private SliceSource.Extent selectionContext(int at) {
    if (!horizontalSelection()) return selectionFrame != null ? selectionFrame : selectedBounds;
    var bounds = selectionInSlice(at);
    return bounds != null ? ViewSelection.withContext(bounds) : null;
  }

  private Integer selectionCut() {
    int at = currentCut();
    if (horizontalSelection()) {
      int target = view.mode() == Mode.PLAN ? at : selectedGeometry.nearestSection(at);
      return target == at ? null : target;
    }
    if (selectedBounds == null) return null;
    int target =
        view.mode() == Mode.PLAN
            ? footprintSelected ? at : Math.clamp(at, selectedBounds.minY(), selectedBounds.maxY())
            : Math.clamp(at, selectedBounds.minZ(), selectedBounds.maxZ());
    return target == at ? null : target;
  }

  String selectionOutsideSlice(String name) {
    var target = selectionCut();
    return target == null
        ? null
        : name
            + " is outside "
            + coordinate(currentCut())
            + ". Show it at "
            + coordinate(target)
            + ".";
  }

  /// Show in view: puts the selection's slice in the view and frames it, as the builder asked.
  void showSelection() {
    if (!canFrameSelection()) return;
    var target = selectionCut();
    var frame = selectionContext(target != null ? target : currentCut());
    if (frame == null) return;
    if (target != null) showCut(target);
    view.fitBounds(box(frame));
    framedModes.add(view.mode());
  }

  boolean selectionUsesOutlineOnly() {
    return horizontalSelection() || selectedOutline && source == null;
  }

  boolean selectionHiddenByOutlines() {
    return !planShowing && selectionUsesOutlineOnly() && !outlines.shown();
  }

  private boolean canFrameSelection() {
    // A different cut cannot reveal an outline that the builder has turned off.
    if (closed || planShowing || selectionHiddenByOutlines()) return false;
    if (!horizontalSelection()) return selectedBounds != null;
    return view.mode() == Mode.PLAN || selectedGeometry.bounds() != null;
  }

  void fit() {
    if (planShowing) {
      view.fit();
      return;
    }
    framedModes.remove(view.mode());
    refresh(true, true);
  }

  /// The schematic view inside, for tests and for the pane's focus.
  SchematicView view() {
    return view;
  }

  /// Takes the cells from `next`, or none for null, and reads the slice again. The old source's
  /// changes are no longer heard.
  void useSource(SliceSource next) {
    source = next;
    findingElement = null;
    findingRuns = List.of();
    findingExtent = null;
    last = null;
    if (next != null)
      next.onChange(() -> {
        // The source keeps its listeners for as long as it lives, so a replaced one is ignored.
        SwingUtilities.invokeLater(() -> {
          if (source == next) cellsChanged();
        });
      });
    refresh(true);
  }

  private void cellsChanged() {
    if (closed || throttle.isRunning()) return;
    findingElement = null;
    findingRuns = List.of();
    findingExtent = null;
    throttle.start();
  }

  /// Installs explicit cuts, for navigation or a temporary preview.
  void enter(Mode mode, int layerY, int sectionZ) {
    initializedCuts.add(Mode.PLAN);
    initializedCuts.add(Mode.ELEVATION);
    batching = true;
    try {
      if (view.mode() != mode) view.setMode(mode);
      if (view.layerY() != layerY) view.setLayerY(layerY);
      if (view.sectionZ() != sectionZ) view.setSectionZ(sectionZ);
    } finally {
      batching = false;
    }
    if (planShowing) updateCellNotice();
    else refresh(true);
  }

  /// Returns to this view's cut and frame, independent of the other views.
  void enter(Mode mode) {
    if (!planShowing && arrived.add(mode)) {
      framedModes.remove(mode);
      view.forgetFrame(mode);
    }
    batching = true;
    try {
      if (view.mode() != mode) view.setMode(mode);
    } finally {
      batching = false;
    }
    if (planShowing) updateCellNotice();
    else refresh(true);
  }

  SiteState.Slice rememberSlice(Mode mode) {
    return initializedCuts.contains(mode)
        ? view.rememberSlice(mode, arrived.contains(mode) && framedModes.contains(mode))
        : null;
  }

  void restoreSlices(SiteState.Slice top, SiteState.Slice side) {
    if (top == null && side == null) return;
    batching = true;
    try {
      restoreSlice(Mode.PLAN, top);
      restoreSlice(Mode.ELEVATION, side);
    } finally {
      batching = false;
    }
    refresh(true);
  }

  private void restoreSlice(Mode mode, SiteState.Slice saved) {
    if (saved == null) return;
    initializedCuts.add(mode);
    if (mode == Mode.PLAN) view.setLayerY(saved.at());
    else view.setSectionZ(saved.at());
    if (saved.frame() != null) {
      view.restoreSliceFrame(mode, saved.frame());
      arrived.add(mode);
      framedModes.add(mode);
    }
  }

  void updating(boolean pending) {
    if (updating == pending) return;
    updating = pending;
    if (!pending) refresh(true);
  }

  /// Shows a historical plan's cells in place of the design's, as the schematic does.
  void showPlan(List<PlanCells.Cell> cells) {
    planShowing = true;
    findingElement = null;
    findingRuns = List.of();
    findingExtent = null;
    last = null;
    planLayers.clear();
    planSections.clear();
    for (var cell : cells) {
      var role =
          switch (cell.kind()) {
            case WRITE -> Role.WRITE;
            case CLEAR -> Role.CLEAR;
            case CONFIRM -> Role.ADOPT;
            case CONFLICT -> Role.CONFLICT;
          };
      int bit = 1 << role.ordinal();
      planLayers.merge(cell.y(), bit, (a, b) -> a | b);
      planSections.merge(cell.z(), bit, (a, b) -> a | b);
    }
    view.setPlanCells(cells);
    outlinesBox.setEnabled(false);
    outlinesBox.setToolTipText("Outlines are available when viewing the design.");
    show(VIEW);
    showFitCells(null);
    updateCellNotice();
    note.accept(
        cells.isEmpty()
            ? "No cells to show for the selected plan."
            : "Showing the selected plan's cells. Use the left and right arrow keys to select a"
                + " cell.");
  }

  /// Goes back to the design's cells.
  void clearPlan() {
    if (!planShowing) return;
    view.restoreDesignFrame();
    planShowing = false;
    planLayers.clear();
    planSections.clear();
    outlinesBox.setEnabled(true);
    outlinesBox.setToolTipText(null);
    view.select(null);
    refresh(true);
  }

  boolean isPlanShowing() {
    return planShowing;
  }

  /// Reveals already bounded conflict evidence without replacing the design source.
  SchematicView.RevealResult showConflict(String element, List<Run> runs) {
    if (planShowing || closed) return SchematicView.RevealResult.UNAVAILABLE;
    if (runs.isEmpty()) return SchematicView.RevealResult.NOT_FOUND;
    findingElement = element;
    findingRuns = List.copyOf(runs);
    findingExtent = extentOf(findingRuns);
    enter(Mode.PLAN, runs.getFirst().y(), runs.getFirst().z());
    return view.showConflict(element);
  }

  private static SliceSource.Extent extentOf(List<Run> runs) {
    int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
    for (var run : runs) {
      minX = Math.min(minX, run.x());
      minY = Math.min(minY, run.y());
      minZ = Math.min(minZ, run.z());
      maxX = Math.max(maxX, run.lastX());
      maxY = Math.max(maxY, run.y());
      maxZ = Math.max(maxZ, run.z());
    }
    return new SliceSource.Extent(minX, minY, minZ, maxX, maxY, maxZ);
  }

  /// Selects an element from elsewhere without telling the listener, as the editor's caret does.
  void select(String element) {
    if (planShowing) return;
    if (!java.util.Objects.equals(element, view.selected())) view.select(element);
    // A solve's cells are drawn for the selected element, so with none the sentence says so.
    if (elementSelected == (element != null)) return;
    elementSelected = element != null;
    updateCellNotice();
  }

  void onElementPick(Consumer<String> listener) {
    view.onSelect(name -> {
      if (!planShowing) listener.accept(name);
    });
  }

  OutlineLayer.Identity pickDeclaration(
      int x, int y, Predicate<OutlineLayer.Identity> addressable) {
    if (planShowing || !view.hasOutlineInSlice() || !view.drawingBounds().contains(x, y))
      return null;
    // The schematic offers this fallback on a miss or on a hit of the current element. In
    // either case a drawn cell still owns its pixel.
    var point = view.placementCell(x, y);
    if (point == null
        || view.visible().stream()
            .map(Mark::run)
            .anyMatch(run ->
                run.y() == point.y()
                    && run.z() == point.z()
                    && run.x() <= point.x()
                    && point.x() <= run.lastX())) return null;
    boolean top = view.mode() == Mode.PLAN;
    double cell = view.cellSize();
    var origin = view.shapePixel(0, 0, 0);
    var affine = new AffineTransform(cell, 0, 0, top ? cell : -cell, origin[0], origin[1]);
    return outlines.pickSlice(
        x,
        y,
        affine,
        top ? SliceSource.Plane.LAYER : SliceSource.Plane.SECTION,
        top ? view.layerY() : view.sectionZ(),
        view.drawingBounds(),
        addressable);
  }

  void onPlanCell(Consumer<PlanCells.Cell> listener) {
    view.onPlanSelect(listener);
  }

  /// Reports the cell under the pointer as the readout's text and as a cell, both empty when the
  /// pointer is over none.
  void onPointer(java.util.function.BiConsumer<String, View3dPane.Pointed> listener) {
    view.onPointer(pointer -> {
      if (pointer == null) {
        listener.accept("", null);
        hoverElement.accept(null);
      } else {
        listener.accept(
            "X " + pointer.x() + "  Y " + pointer.y() + "  Z " + pointer.z(),
            new View3dPane.Pointed(
                new org.assemblyengine.studio.serve.Point(pointer.x(), pointer.y(), pointer.z()),
                pointer.mark() == null ? null : pointer.mark().element()));
        hoverElement.accept(pointer.mark() == null ? null : pointer.mark().element());
      }
    });
  }

  void onElementHover(Consumer<String> listener) {
    hoverElement = listener;
  }

  void hoverFilter(java.util.function.Predicate<String> accepted) {
    view.hoverFilter(accepted);
  }

  private java.util.Map<org.assemblyengine.studio.api.Viewport.CellRole, String> roleNames =
      java.util.Map.of();

  void roleNames(java.util.Map<org.assemblyengine.studio.api.Viewport.CellRole, String> names) {
    if (roleNames.equals(names)) return;
    roleNames = names;
    roleBoxes.forEach((role, box) -> {
      String label = roleName(role);
      box.setText(label);
      box.getAccessibleContext().setAccessibleName("Show " + roleActionName(role));
    });
    updateCellNotice();
    repaint();
  }

  private String roleName(Role role) {
    return roleNames.getOrDefault(cellRole(role), role.displayName());
  }

  private String roleActionName(Role role) {
    var contributed = roleNames.get(cellRole(role));
    return contributed == null ? role.displayName().toLowerCase(Locale.ROOT) : contributed;
  }

  private static org.assemblyengine.studio.api.Viewport.CellRole cellRole(Role role) {
    return switch (role) {
      case WRITE -> org.assemblyengine.studio.api.Viewport.CellRole.WRITES;
      case CLEAR -> org.assemblyengine.studio.api.Viewport.CellRole.CLEARS;
      case ADOPT -> org.assemblyengine.studio.api.Viewport.CellRole.ADOPTED;
      case HELD -> org.assemblyengine.studio.api.Viewport.CellRole.HELD;
      case CONFLICT -> org.assemblyengine.studio.api.Viewport.CellRole.CONFLICTS;
    };
  }

  /// A run in a sentence: the element, what it does, where, how many cells and the block.
  static String describe(Mark mark) {
    return describe(mark, mark.role().label());
  }

  private static String describe(Mark mark, String roleName) {
    var run = mark.run();
    var block = run.block() == null ? "kept as found" : run.block();
    return mark.element()
        + " · "
        + roleName
        + " · X "
        + run.x()
        + (run.length() > 1 ? ".." + run.lastX() : "")
        + "  Y "
        + run.y()
        + "  Z "
        + run.z()
        + " · "
        + run.length()
        + (run.length() == 1 ? " cell" : " cells")
        + " · "
        + block;
  }

  void focusView() {
    view.requestFocusInWindow();
  }

  void close() {
    closed = true;
    throttle.stop();
    filters.dismiss();
    source = null;
  }

  // ---- reading the slice ----

  private void viewChanged() {
    syncControls();
    if (batching || closed) return;
    modeChanged.accept(view.mode());
    int previous = shownRoles;
    shownRoles = visibleRoles();
    if (planShowing) updateCellNotice();
    else {
      refresh(false);
      if (shownRoles != previous) updateCellNotice();
    }
  }

  /// Reads the slice the view now asks for and hands it to the view. A forced read happens even
  /// when the view asks for the slice it already holds, as when the source's cells changed.
  private void refresh(boolean force) {
    refresh(force, false);
  }

  private void refresh(boolean force, boolean fitDesign) {
    if (closed || batching || planShowing) return;
    throttle.stop();
    var sourceExtent = source == null ? null : source.extent().orElse(null);
    var designExtent = designExtent(sourceExtent);
    var extent = union(designExtent, proposalExtent);
    if (extent == null) {
      clearMissingSlice();
      return;
    }
    initializeCuts(designExtent, sourceExtent);
    int y = view.layerY();
    int z = view.sectionZ();
    boolean plan = view.mode() == Mode.PLAN;
    boolean withBelow = plan && view.layerBelow();
    var plane = plan ? SliceSource.Plane.LAYER : SliceSource.Plane.SECTION;
    var key = new Key(view.mode(), plan ? y : z, withBelow);
    boolean keepFrame = framedModes.contains(key.mode());
    if (canReuseSlice(force, keepFrame, key)) return;
    last = key;

    var slice =
        source == null
            ? new SliceSource.Slice(List.of(), false)
            : source.slice(plane, key.at(), RUN_LIMIT);
    var cells = sliceCells(slice, plan, withBelow, y, z);
    installSlice(extent, plane, key, cells, keepFrame, fitDesign);
    syncControls();
    show(VIEW);
    showFitCells(recoveryCut(sourceExtent, plane, key));
    updateCellNotice();
    note.accept(
        slice.truncated()
            ? String.format(
                Locale.ROOT,
                "This %s holds more than %,d runs. Showing the first %,d.",
                plan ? "layer" : "section",
                RUN_LIMIT,
                RUN_LIMIT)
            : "");
  }

  private SliceSource.Extent designExtent(SliceSource.Extent sourceExtent) {
    var outlineExtent = outlines == null ? null : outlines.extent();
    if (outlines != null && view.mode() == Mode.PLAN)
      outlineExtent = union(outlineExtent, outlines.horizontalExtent(view.layerY()));
    return union(
        union(union(union(sourceExtent, findingExtent), outlineExtent), selectedBounds),
        stop == null ? null : stopFrame(stop, stopSetting));
  }

  private boolean canReuseSlice(boolean force, boolean keepFrame, Key key) {
    // Keep a framed slice stable while its replacement is being checked.
    return (!force || updating && keepFrame) && key.equals(last);
  }

  private void clearMissingSlice() {
    if (source != null && last != null && (updating || source.loading())) return;
    sliceHasCells = false;
    sliceRoles = 0;
    last = null;
    batching = true;
    try {
      view.setSlice(new Box(0, 0, 0, 0, 0, 0), Map.of(), null, framedModes.contains(view.mode()));
    } finally {
      batching = false;
    }
    syncControls();
    show(EMPTY);
    showFitCells(null);
    updateCellNotice();
    note.accept("");
  }

  private void initializeCuts(SliceSource.Extent designExtent, SliceSource.Extent sourceExtent) {
    if (initializedCuts.size() < 2 && designExtent != null) {
      batching = true;
      try {
        if (initializedCuts.add(Mode.PLAN))
          view.setLayerY(initialLayer(designExtent, sourceExtent));
        if (initializedCuts.add(Mode.ELEVATION))
          view.setSectionZ(
              nearest(
                  SliceSource.Plane.SECTION,
                  midpoint(designExtent.minZ(), designExtent.maxZ()),
                  sourceExtent));
      } finally {
        batching = false;
      }
    }
  }

  private int initialLayer(SliceSource.Extent designExtent, SliceSource.Extent sourceExtent) {
    // A footprint can be drawn on every layer. Its full drawing range would center Top
    // halfway up the site, so use the same work heights as the first 3D frame.
    var work = outlines != null && outlines.visible() ? outlines.framingExtent() : null;
    if (work == null
        && sourceExtent != null
        && outlines != null
        && outlines.shown()
        && outlines.hasHorizontalPaths())
      return source.nearest(
          SliceSource.Plane.LAYER, midpoint(sourceExtent.minY(), sourceExtent.maxY()));
    var extent = work == null ? designExtent : union(work, sourceExtent);
    return nearest(SliceSource.Plane.LAYER, midpoint(extent.minY(), extent.maxY()), sourceExtent);
  }

  private Map<String, List<Run>> sliceCells(
      SliceSource.Slice slice, boolean plan, boolean withBelow, int y, int z) {
    var cells = new LinkedHashMap<String, List<Run>>();
    add(cells, slice.runs(), true);
    if (withBelow && source != null && y > Integer.MIN_VALUE)
      add(cells, source.slice(SliceSource.Plane.LAYER, y - 1, RUN_LIMIT).runs(), false);
    sliceHasCells = !slice.runs().isEmpty();
    sliceRoles = 0;
    for (var run : slice.runs()) sliceRoles |= 1 << Role.valueOf(run.kind().name()).ordinal();
    for (var run : findingRuns) {
      if (plan ? run.y() == y : run.z() == z)
        cells.computeIfAbsent(findingElement, name -> new ArrayList<>()).add(run);
    }
    return cells;
  }

  private void installSlice(
      SliceSource.Extent extent,
      SliceSource.Plane plane,
      Key key,
      Map<String, List<Run>> cells,
      boolean keepFrame,
      boolean fitDesign) {
    var outlineSlice = outlines == null ? null : outlines.sliceExtent(plane, key.at());
    batching = true;
    try {
      view.setSlice(box(extent), cells, outlineSlice == null ? null : box(outlineSlice), keepFrame);
      if (!keepFrame) fitSlice(key, fitDesign);
    } finally {
      batching = false;
    }
    framedModes.add(key.mode());
  }

  private void fitSlice(Key key, boolean fitDesign) {
    if (proposalExtent != null) {
      view.fitBounds(box(proposalExtent));
      return;
    }
    var frame =
        arrived.contains(key.mode())
                && !fitDesign
                && (!horizontalSelection() || !selectionHiddenByOutlines())
            ? selectionContext(key.at())
            : null;
    if (frame != null) view.fitBounds(box(frame));
    else view.fit();
  }

  private Integer recoveryCut(SliceSource.Extent sourceExtent, SliceSource.Plane plane, Key key) {
    // Keep the world slice visible even if there are no design cells at this coordinate.
    Integer recovery = null;
    if (!sliceHasCells && sourceExtent != null && !source.loading()) {
      int nearest = source.nearest(plane, key.at());
      if (nearest != key.at()) recovery = nearest;
    }
    return recovery;
  }

  private int nearest(SliceSource.Plane plane, int at, SliceSource.Extent sourceExtent) {
    if (outlines == null || !outlines.visible())
      return sourceExtent == null ? at : source.nearest(plane, at);
    int outline = outlines.nearest(plane, at);
    if (sourceExtent == null) return outline;
    int cell = source.nearest(plane, at);
    return Math.abs((long) outline - at) <= Math.abs((long) cell - at) ? outline : cell;
  }

  static SliceSource.Extent union(SliceSource.Extent first, SliceSource.Extent second) {
    if (first == null) return second;
    if (second == null) return first;
    return new SliceSource.Extent(
        Math.min(first.minX(), second.minX()),
        Math.min(first.minY(), second.minY()),
        Math.min(first.minZ(), second.minZ()),
        Math.max(first.maxX(), second.maxX()),
        Math.max(first.maxY(), second.maxY()),
        Math.max(first.maxZ(), second.maxZ()));
  }

  private static Box box(SliceSource.Extent extent) {
    return new Box(
        extent.minX(), extent.minY(), extent.minZ(), extent.maxX(), extent.maxY(), extent.maxZ());
  }

  private void updateProposalNotice() {
    var nearest = nearestChangedCut();
    boolean same = nearest == null || nearest != currentCut();
    boolean offer = same && nearest != null;
    olderCells.setVisible(false);
    noCellsNotice.setVisible(false);
    legendText.setVisible(false);
    view.setDimmed(false);
    emptyLayerText.setText(
        view.mode() == Mode.PLAN ? "No change on this layer." : "No change in this section.");
    emptyLayerText.setVisible(same);
    nearestLayer.setText("Show nearest changed layer");
    nearestLayer.setToolTipText(offer ? "Jump to " + coordinate(nearest) : null);
    nearestLayer.getAccessibleContext().setAccessibleDescription(nearestLayer.getToolTipText());
    nearestLayer.putClientProperty("studio.actionId", "view.nearest-changed-layer");
    nearestLayer.setVisible(offer);
    recoveryActions.setVisible(offer);
    legend.setVisible(same);
    if (noticeChanged != null) noticeChanged.run();
  }

  private void updateCellNotice() {
    if (proposalChanges != null && !planShowing) {
      updateProposalNotice();
      return;
    }
    nearestLayer.setText("Show nearest design layer");
    nearestLayer.setToolTipText(null);
    nearestLayer.getAccessibleContext().setAccessibleDescription(null);
    nearestLayer.putClientProperty("studio.actionId", "view.nearest-design-layer");
    if (planShowing) {
      updatePlanNotice();
      return;
    }
    boolean stopped = engineStopped();
    boolean hasDesignCells = source != null && source.extent().isPresent();
    var state =
        new DesignState(
            designFacts(
                stopped ? Engine.OFF : updating ? Engine.CHECKING : Engine.READY,
                cellsInView(sliceHasCells, hasDesignCells)),
            selectedHasOwnSolve,
            elementSelected);
    boolean findingWithoutCells = findingWithoutCells(stopped, hasDesignCells);
    var older = updateOlderCells(state);
    boolean overlayShows = overlaySuppliesSlice(findingWithoutCells);
    view.setDimmed(older.cells() && !updating);
    boolean explain = !planShowing && !showingEmpty && !overlayShows && findingWithoutCells;
    noCellsNotice.setVisible(explain);
    boolean showRecovery = jumpLayer() != null && !stopped && !planShowing && !drawing;
    nearestLayer.setVisible(jumpLayer() != null);
    var layer = updateLayerNotice(state, stopped, findingWithoutCells, older.cells(), showRecovery);
    // Publish the notice row before replacing the empty card's action and message.
    updateLegendVisibility(older, explain, overlayShows, layer.recovery());
    updateEmptyCard(state, stopped, findingWithoutCells, explain, layer.sentence());
  }

  private boolean engineStopped() {
    return engineState == null
        ? source == null
        : engineState == State.STOPPED || engineState == State.UNAVAILABLE;
  }

  private boolean findingWithoutCells(boolean stopped, boolean hasDesignCells) {
    return !stopped
        && !updating
        && !drawing
        && findings
        && !sliceHasCells
        && !hasDesignCells
        && (source == null || !source.loading());
  }

  private record OlderSlice(boolean cells, boolean outlines) {}

  private OlderSlice updateOlderCells(DesignState state) {
    boolean showOlder =
        !planShowing
            && sliceHasCells
            && source != null
            && (olderBinding || source.holdsOlderCells());
    boolean olderShapes = !planShowing && olderBinding && view.hasOutlineInSlice();
    View3dPane.olderCaption(
        olderCells, showOlder, olderShapes, engineState == State.RELOADING, state);
    olderCells.setVisible(showOlder || olderShapes);
    return new OlderSlice(showOlder, olderShapes);
  }

  private boolean overlaySuppliesSlice(boolean findingWithoutCells) {
    return !planShowing
        && !sliceHasCells
        && (proposalExtent != null || findingWithoutCells || jumpLayer() != null)
        && overlays != null
        && overlays.hasSliceContent(
            view.mode(), view.mode() == Mode.PLAN ? view.layerY() : view.sectionZ());
  }

  private record LayerNotice(Optional<String> sentence, boolean recovery) {}

  private LayerNotice updateLayerNotice(
      DesignState state,
      boolean stopped,
      boolean findingWithoutCells,
      boolean showOlder,
      boolean showRecovery) {
    var sentence = state.preview(outlinePreview());
    var hiddenRole = hiddenRole(sliceRoles);
    boolean filtered = hiddenRole != null && !stopped && !drawing && !updating && !findings;
    if (filtered) {
      sentence =
          Optional.of(
              "The cell filters hide the design cells at " + coordinate(currentCut()) + ".");
      offerRole(hiddenRole);
      showRecovery = true;
    }
    sentence = describeEmptyCut(state, sentence);
    boolean showEmptyLayer = showEmptyLayer(stopped, findingWithoutCells, showOlder);
    emptyLayerText.setText(sentence.orElse(""));
    emptyLayerText.setVisible(
        (filtered || showEmptyLayer) && sentence.isPresent() && !showingEmpty);
    recoveryActions.setVisible(showRecovery);
    return new LayerNotice(sentence, showRecovery);
  }

  private OutlinePreview outlinePreview() {
    if (source != null || outlines == null || !outlines.available()) return OutlinePreview.NONE;
    if (!outlines.shown()) return OutlinePreview.HIDDEN;
    return view.hasOutlineInSlice() ? OutlinePreview.HERE : OutlinePreview.ELSEWHERE;
  }

  private Optional<String> describeEmptyCut(DesignState state, Optional<String> sentence) {
    if (sentence.isPresent()
        && state.facts().cells() == Cells.ELSEWHERE
        && state.standing() != DesignState.Standing.BROKEN_SOURCE) {
      String cut = view.mode() == Mode.PLAN ? "Y " + view.layerY() : "Z " + view.sectionZ();
      String hint =
          state.standing().wantsSolve()
              ? selectedHasOwnSolve ? " in the last solve. Solve to update." : " in the last solve."
              : state.standing() == DesignState.Standing.STOPPED
                  ? " in the last solve. The latest attempt stopped."
                  : ".";
      sentence = Optional.of("No design cells at " + cut + hint);
    }
    return sentence;
  }

  private boolean showEmptyLayer(boolean stopped, boolean findingWithoutCells, boolean showOlder) {
    return !stopped
        && !planShowing
        && !findingWithoutCells
        && !drawing
        && !updating
        && (source == null || !source.loading())
        // Cells drawn from before the last change already carry their own caption.
        && !(sliceHasCells && showOlder);
  }

  private void updateLegendVisibility(
      OlderSlice older, boolean explain, boolean overlayShows, boolean showRecovery) {
    boolean showLegend =
        noticeChanged == null
            && !drawing
            && (planShowing || sliceHasCells && !showingEmpty && !explain && !overlayShows);
    legendText.setVisible(showLegend);
    legend.setVisible(
        older.cells()
            || older.outlines()
            || explain
            || showLegend
            || showRecovery
            || emptyLayerText.isVisible());
    if (noticeChanged != null) noticeChanged.run();
  }

  private void updateEmptyCard(
      DesignState state,
      boolean stopped,
      boolean findingWithoutCells,
      boolean explain,
      Optional<String> sentence) {
    var findingLabel =
        "scene.open-blocking-finding".equals(findingActionId) ? "Open finding" : "All findings";
    bindEmptyAction(state, stopped, findingWithoutCells, findingLabel);
    findingAction.setText(findingLabel);
    findingAction.putClientProperty("studio.actionId", findingActionId);
    findingAction.setVisible(explain && openFinding != null);
    boolean starting = engineState == State.RELOADING;
    emptyTitle.setText(starting ? "Waiting for the engine" : "No cells to show yet");
    emptyReason = starting ? "" : sentence.orElse("");
    emptyText.setText(emptyReason);
    emptyText.setVisible(!emptyReason.isEmpty());
    if (explain) {
      noCellsReason.setText(emptyReason);
      noCellsReason.setToolTipText(emptyReason);
    }
  }

  private void bindEmptyAction(
      DesignState state, boolean stopped, boolean findingWithoutCells, String findingLabel) {
    // With nothing drawn and no tools to draw with, the next step is a design file to write in.
    boolean firstElement =
        !stopped && !findingWithoutCells && !planShowing && state.wantsFirstElement();
    emptyStep =
        stopped ? fix : findingWithoutCells ? openFinding : firstElement ? newDesignFile : null;
    String stepId =
        stopped ? "engine.settings" : firstElement ? "file.new-design" : findingActionId;
    emptyAction.setText(stopped || firstElement ? Actions.get(stepId).name() : findingLabel);
    emptyAction.putClientProperty("studio.actionId", stepId);
    emptyAction.setVisible(emptyStep != null);
  }

  private java.util.NavigableMap<Integer, Integer> planCuts() {
    return view.mode() == Mode.PLAN ? planLayers : planSections;
  }

  private int visibleRoles() {
    int mask = 0;
    for (var role : Role.values()) if (view.isShown(role)) mask |= 1 << role.ordinal();
    return mask;
  }

  private Role hiddenRole(int roles) {
    if (roles == 0 || (roles & visibleRoles()) != 0) return null;
    return Role.values()[Integer.numberOfTrailingZeros(roles)];
  }

  private void offerRole(Role role) {
    nearestLayer.setText("Show " + roleActionName(role));
    nearestLayer.putClientProperty("studio.actionId", "slice.toggle-" + role.label());
    nearestLayer.setVisible(true);
  }

  private void updatePlanNotice() {
    olderCells.setVisible(false);
    noCellsNotice.setVisible(false);
    view.setDimmed(false);
    int roles = planCuts().getOrDefault(currentCut(), 0);
    var hidden = hiddenRole(roles);
    var nearest = roles == 0 ? nearestChangedCut() : null;
    boolean recovery = nearest != null || hidden != null;
    if (hidden != null) {
      emptyLayerText.setText(
          "The cell filters hide the planned cells at " + coordinate(currentCut()) + ".");
      offerRole(hidden);
    } else if (nearest != null) {
      emptyLayerText.setText(
          "No planned cells at "
              + coordinate(currentCut())
              + ". The nearest are at "
              + coordinate(nearest)
              + ".");
      nearestLayer.setText("Jump to " + coordinate(nearest));
      nearestLayer.putClientProperty("studio.actionId", "view.nearest-changed-layer");
    }
    nearestLayer.setVisible(recovery);
    recoveryActions.setVisible(recovery);
    emptyLayerText.setVisible(recovery);
    legendText.setVisible(!recovery && noticeChanged == null);
    legend.setVisible(recovery || legendText.isVisible());
    if (noticeChanged != null) noticeChanged.run();
  }

  /// Where cells are, whoever draws them: the design's own, or an extension's, such as the ground
  /// of the last solve.
  private Cells cellsInView(boolean sliceHasCells, boolean hasDesignCells) {
    boolean extensionHere =
        overlays != null
            && overlays.hasSliceContent(
                view.mode(), view.mode() == Mode.PLAN ? view.layerY() : view.sectionZ());
    if (sliceHasCells || extensionHere) return Cells.HERE;
    return hasDesignCells || overlays != null && overlays.hasShadedCells()
        ? Cells.ELSEWHERE
        : Cells.NONE;
  }

  /// What the workspace says is true of the design, with what this pane sees for itself: whether
  /// the engine is up, whether a finding blocks the check, whether shapes are drawn.
  private DesignState.Facts designFacts(Engine engine, Cells cells) {
    var base = designBase == null ? DesignState.Facts.empty() : designBase;
    int errors = findings ? Math.max(1, base.errors()) : 0;
    boolean shapes = outlines != null && outlines.available();
    return base.withEngine(engine)
        .withErrors(errors, findingFile)
        .withShapes(shapes ? 1 : 0)
        .withCells(cells);
  }

  /// Uses workspace state to choose which solve and comparison notices belong in the slice.
  void designFacts(DesignState.Facts base) {
    if (java.util.Objects.equals(designBase, base)) return;
    designBase = base;
    updateCellNotice();
  }

  void selectedHasOwnSolve(boolean hasOwnSolve) {
    if (selectedHasOwnSolve == hasOwnSolve) return;
    selectedHasOwnSolve = hasOwnSolve;
    updateCellNotice();
  }

  private static int midpoint(int low, int high) {
    return (int) (low + ((long) high - low) / 2);
  }

  // The layer below is outlined, not drawn, so its conflicts add nothing.
  private static void add(Map<String, List<Run>> into, List<CellRun> runs, boolean conflicts) {
    for (var run : runs) {
      if (run.kind() == CellRun.Kind.CONFLICT && !conflicts) continue;
      into.computeIfAbsent(run.owner(), name -> new ArrayList<>())
          .add(
              new Run(
                  run.y(),
                  run.z(),
                  run.x(),
                  run.length(),
                  SchematicView.Role.valueOf(run.kind().name()).label(),
                  run.block()));
    }
  }

  /// The layer to jump to from one with no cells: the design's nearest, or failing that the nearest
  /// an extension draws cells on, such as the ground of the last solve.
  private Integer jumpLayer() {
    if (nearestDesignLayer != null) return nearestDesignLayer;
    if (overlays == null || sliceHasCells || planShowing) return null;
    var mode = view.mode();
    int at = mode == Mode.PLAN ? view.layerY() : view.sectionZ();
    if (overlays.hasSliceContent(mode, at)) return null;
    var nearest = overlays.nearestShaded(mode, at);
    return nearest == null || nearest == at ? null : nearest;
  }

  private void showFitCells(Integer recovery) {
    nearestDesignLayer = recovery;
    nearestLayer.setVisible(jumpLayer() != null);
  }

  private boolean drawing;

  void drawing(boolean enabled) {
    if (drawing == enabled) return;
    drawing = enabled;
    updateCellNotice();
    if (showingEmpty) show(EMPTY);
  }

  private boolean findingNotice;

  /// Whether the preview's notice row already says a finding in the design is wrong. The empty
  /// state then says nothing of its own about it and shows just the drawing area, so one state is
  /// never told twice.
  void findingNotice(boolean shown) {
    if (findingNotice == shown) return;
    findingNotice = shown;
    if (showingEmpty) show(EMPTY);
  }

  private void show(String card) {
    showingEmpty = card.equals(EMPTY);
    ((CardLayout) cards.getLayout())
        .show(cards, showingEmpty && (drawing || findingNotice) ? VIEW : card);
  }

  /// Whether the empty state shows in place of the cells, for tests.
  boolean showsEmpty() {
    return showingEmpty;
  }

  /// The words of the empty state, for tests.
  String emptyReason() {
    return emptyReason;
  }

  // Brings the controls in line with the view without them calling back into it.
  private void syncControls() {
    syncing = true;
    try {
      boolean top = view.mode() == Mode.PLAN;
      var range = top ? view.yRange() : view.zRange();
      int at = top ? view.layerY() : view.sectionZ();
      axis.setText(top ? "Layer Y" : "Section Z");
      slider.getAccessibleContext().setAccessibleName(axis.getText());
      // The design can shrink away from a cut the builder is still looking at.
      slider.setMinimum(Math.min(range[0], at));
      slider.setMaximum(Math.max(range[1], at));
      slider.setValue(at);
      value.setText(String.valueOf(at));
      below.setSelected(view.layerBelow());
      roleBoxes.forEach((role, box) -> box.setSelected(view.isShown(role)));
      var adopt = roleBoxes.get(Role.ADOPT);
      adopt.setToolTipText(
          planShowing ? "Also shows cells where the plan keeps the existing block." : null);
      view.getAccessibleContext()
          .setAccessibleName((top ? ViewMode.PLAN : ViewMode.ELEVATION).label());
      below.setVisible(top);
    } finally {
      syncing = false;
    }
  }
}
