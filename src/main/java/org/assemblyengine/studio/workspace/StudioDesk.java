package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;
import static org.assemblyengine.studio.workspace.StudioKit.Command;
import static org.assemblyengine.studio.workspace.StudioKit.bar;
import static org.assemblyengine.studio.workspace.StudioKit.command;
import static org.assemblyengine.studio.workspace.StudioKit.compact;
import static org.assemblyengine.studio.workspace.StudioKit.head;
import static org.assemblyengine.studio.workspace.StudioKit.sidebar;
import static org.assemblyengine.studio.workspace.StudioKit.surface;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.settings.StudioPreferences.SidebarLabels;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.PaneCard;
import org.assemblyengine.studio.ui.Splitter;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.dock.DividerGrip;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.DrawerFocus;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneResize;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.dock.WindowPlacement;
import org.assemblyengine.studio.workspace.dock.WorkspaceFit;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;

public final class StudioDesk extends StudioPanel
    implements DockHost, DeskHooks, PaneRegistry.Listener {
  private static final String RESIZE_DRAWER = "studio.expand-drawer";
  private static final String FOCUS_PREVIEW = "studio.preview";

  /// Select the desktop workspace before the first site is opened.
  public static void install() {
    WorkspaceView.hostFactory = StudioDesk::new;
  }

  private final WorkspaceView owner;
  private SidebarLabels labels;
  private final Runnable stopLabels;
  private final PaneRegistry registry;
  private final Explore explore;
  private final JPanel rail = surface(null, "surface-base");
  private final JScrollPane railScroll = sidebar(rail);
  private final JPanel top = surface(new BorderLayout(), "surface-panel");
  private final Map<String, Command> nav = new LinkedHashMap<>();
  private final Map<String, PanePage> pages = new HashMap<>();
  private final JPanel left = deck(), right = deck();
  // Source, preview and the drawer share the work region, which is one card.
  private final JPanel drawer = plainDeck(), source = plainDeck();
  private final JPanel preview = surface(new BorderLayout(), "surface-panel");
  private final JPanel sceneDeck = plainDeck();
  private final Splitter pair =
      Splitter.region(JSplitPane.HORIZONTAL_SPLIT, source, sceneDeck, 0.4);
  private final Splitter work = Splitter.region(JSplitPane.VERTICAL_SPLIT, pair, drawer, 1).card();
  private final Splitter tools = new Splitter(JSplitPane.HORIZONTAL_SPLIT, work, right, 1);
  private final Splitter body = new Splitter(JSplitPane.HORIZONTAL_SPLIT, left, tools, 0);
  private final Runnable stopPanes, stopActions, stopAvailability, stopSelection;
  private final NoteHandoff handoff;
  private final JLabel cut = Ui.small("", "warning-text");
  private final JPanel warning;
  private final CellEditor cells;
  private boolean expanded, placing, disposed;
  private String active = "site", pinned, output, document = "editor";
  private final Map<String, PaneRegion> moved = new HashMap<>();
  private final Map<String, FloatingPane> floating = new LinkedHashMap<>();
  private final Deque<String> closed = new ArrayDeque<>();
  private final DeskLayouts layouts;
  private final OperationStrip operations;
  private final WorkspaceTextures textures;
  private final Command restore;
  private final Command layoutButton;
  private final Command expandPreview;
  private final Command inspectorButton;
  private final JPanel surfaces;
  private final Command editHere, previewHere;
  private final KeyboardFocusManager keyboard =
      KeyboardFocusManager.getCurrentKeyboardFocusManager();
  private final PropertyChangeListener workFocus = this::rememberWorkFocus;
  private String maximized, lastFocus, lastSurface = "editor";
  private boolean automatic = true, previewOpen = true, previewOnly;
  private VisiblePanes shown;
  private Runnable arranged = () -> {};
  private Inspected beforeInspect;
  private long revision;
  private final DeskChoices choices = new DeskChoices();
  private final DividerGrip grip = new DividerGrip(() -> {});
  private boolean resizing;
  private Runnable afterResize = () -> {};
  private PaneLayout.Sizes saved = PaneLayout.Sizes.defaults();
  // The profile panel comes and goes with the module that supplies it, which loads after the
  // arrangement is restored. Where it was waits here until it is back.
  private Place away;

  /// Where a pane was: its region, whether it was the one in front there and whether it floated.
  ///
  /// @param bounds where its floating window was, or null when that is not known
  private record Place(PaneRegion region, boolean front, boolean floating, Rectangle bounds) {}

  /// The arrangement that returning from a plan or Inspector beside the preview goes back to, and
  /// what had been chosen by then.
  private record Inspected(Map<String, Object> fields, Set<String> chosen) {
    /// The same, for a remembered arrangement that was read in the meantime.
    Inspected over(Map<String, Object> remembered) {
      var merged = DeskChoices.over(remembered, fields, chosen);
      // A reopened site docks what floated, so going back opens no window on its own.
      merged.put("floating", fields.get("floating"));
      // A remembered arrangement with no pin leaves the Inspector where the width put it.
      if (merged.get("pinned") == null && !chosen.contains("pinned"))
        merged.put("pinned", fields.get("pinned"));
      return new Inspected(merged, chosen);
    }

    /// The same, for shared pane sizes that were read in the meantime.
    Inspected sized(PaneLayout.Sizes shared) {
      var read = new LinkedHashMap<>(fields);
      putSizes(read, shared);
      return new Inspected(DeskChoices.over(read, fields, chosen), chosen);
    }
  }

  private static void putSizes(Map<String, Object> fields, PaneLayout.Sizes sizes) {
    fields.put("left", sizes.left());
    fields.put("right", sizes.right());
    if (Double.isNaN(sizes.editor())) fields.remove("editor");
    else fields.put("editor", sizes.editor());
    fields.put("drawer", sizes.bottom());
  }

  StudioDesk(PaneRegistry registry, WorkspaceView owner) {
    this(registry, owner, BackgroundRead.readers());
  }

  StudioDesk(PaneRegistry registry, WorkspaceView owner, Executor layoutReads) {
    super(new BorderLayout());
    // The desk shows through at the window's right edge, where the cards leave a gap.
    StudioTheme.bg(this, "surface-base");
    this.owner = owner;
    this.registry = registry;
    layouts = new DeskLayouts(this, owner.workspaceLayouts(), owner::status, layoutReads);
    operations = new OperationStrip(owner);
    textures = new WorkspaceTextures(owner);
    var prefs = owner.workspacePreferences();
    labels = prefs == null ? new SidebarLabels(false, true) : prefs.sidebarLabels();
    stopLabels =
        prefs == null
            ? () -> {}
            : prefs.onSidebarLabelsChanged(() -> applyLabels(prefs.sidebarLabels()));
    var notes = (AnnotationsPanel) registry.find("annotations").component();
    cells = new CellEditor(owner);
    owner.elementInspector().useCellControls(cells);
    explore = new Explore(owner, this::scheduleRefresh);
    var actions = owner.siteActions();
    actions.register(
        SiteAction.of("studio.layouts", "Choose workspace layout", this::chooseLayout)
            .inMenu("Layout"));
    actions.register(
        SiteAction.of("studio.source", "Focus on source", this::maximizeSource).inMenu("Layout"));
    actions.register(
        SiteAction.of(FOCUS_PREVIEW, "Focus on preview", this::togglePreviewFocus)
            .inMenu("Layout"));
    layoutButton = command(owner, "studio.layouts", "Layout", "chevron-down");
    layoutButton.setHorizontalTextPosition(SwingConstants.LEFT);
    inspectorButton = inspectorToggle(registry.find("inspector"));
    registerArrangementActions(actions, prefs != null);
    expandPreview = compact(owner, FOCUS_PREVIEW, "Expand preview", "expand");
    restore = command(owner, "studio.restore-work", "Restore work", "collapse");
    editHere = command(owner, "view.editor", "Source", "design-file");
    previewHere = command(owner, DockActions.focusId("view3d"), "Preview", "axes");
    surfaces = bar(editHere, previewHere);
    mountToolbar();
    configureToolActions(actions);
    handoff = new NoteHandoff(owner, notes, () -> focusPane("agent"));
    stopSelection = notes.onNoteSelection(this::scheduleRefresh);
    registerExplore();
    warning =
        bar(
            cut,
            Box.createHorizontalGlue(),
            command(owner, "camera.cut-clear", "Show all heights", "close"));
    mountPreviewChrome();
    mountDock();
    stopPanes = registry.subscribe(this);
    stopActions = watchExtensionActions(actions);
    stopAvailability = owner.onAvailabilityChanged(this::scheduleRefresh);
    for (var split : List.of(body, tools, work, pair)) trackDivider(split);
    // The editor's width is fitted to the pair, whose width is in motion while a column glides.
    // Fit it again when the column lands, or the editor keeps a share of the width in between.
    for (var split : List.of(body, tools)) split.whenGlideEnds(this::revalidate);
    rebuildRail();
    sync();
    keyboard.addPropertyChangeListener("permanentFocusOwner", workFocus);
    scheduleRefresh();
  }

  private void registerArrangementActions(SiteActions actions, boolean hasPreferences) {
    for (boolean saving : new boolean[] {true, false}) {
      actions.register(
          SiteAction.of(
                  saving ? "studio.save-arrangement" : "studio.open-arrangement",
                  saving ? "Save named layout…" : "Open named layout…",
                  () -> layouts.choose(saving))
              .inMenu("Layout")
              .availableWhen(
                  () -> hasPreferences ? null : "This window has no preferences folder."));
    }
    actions.register(
        SiteAction.of("studio.inspect", "Inspect beside preview", () -> inspect("inspector"))
            .inMenu("Layout"));
    actions.register(
        SiteAction.of("studio.review-plan", "Review plan beside preview", () -> inspect("plan"))
            .inMenu("Layout"));
    actions.register(
        SiteAction.of("studio.restore-work", "Restore work", this::restoreWork)
            .inMenu("Layout")
            .availableWhen(() -> canRestoreWork() ? null : "The work area is already visible."));
  }

  private void maximizeSource() {
    if (previewOnly) restoreWork();
    focusPane("editor");
    maximizePane("editor");
  }

  private void togglePreviewFocus() {
    if ("view3d".equals(maximized)) restorePane("view3d");
    else {
      showPane("view3d");
      maximizePane("view3d");
    }
  }

  private boolean canRestoreWork() {
    return maximized != null || previewOnly || bottomExpanded();
  }

  private void mountToolbar() {
    surfaces.setVisible(false);
    top.add(surfaces);
    top.add(operations, BorderLayout.SOUTH);
    add(top, BorderLayout.NORTH);
  }

  private void configureToolActions(SiteActions actions) {
    actions.register(
        SiteAction.of(
                RESIZE_DRAWER,
                "Expand or restore drawer",
                () -> {
                  toggleBottom();
                  arranged.run();
                })
            .inMenu("Layout")
            .availableWhen(this::drawerResizeUnavailable));
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke("ESCAPE"), "studio.restore-work");
    getActionMap()
        .put(
            "studio.restore-work",
            new AbstractAction() {
              @Override
              public boolean isEnabled() {
                return canRestoreWork();
              }

              @Override
              public void actionPerformed(ActionEvent event) {
                restoreWork();
              }
            });
    actions.register(
        SiteAction.of(
                "view.workspace-labels",
                "Toggle workspace icon labels",
                () -> saveLabels(new SidebarLabels(!labels.workspace(), labels.preview())))
            .inMenu("Layout"));
    actions.register(
        SiteAction.of(
                "view.preview-labels",
                "Toggle preview tool labels",
                () -> saveLabels(new SidebarLabels(labels.workspace(), !labels.preview())))
            .inMenu("Layout"));
    actions.register(
        SiteAction.of(
                "studio.close-drawer",
                "Close output drawer",
                () -> {
                  hideDrawer();
                  focusPane("editor");
                })
            .inMenu("Layout")
            .availableWhen(() -> output == null ? "The drawer is closed." : null));
    actions.register(
        SiteAction.of("studio.explore", "Explore tools and extensions", () -> togglePane("explore"))
            .withKeys("meta 9", "alt 9")
            .inMenu("View"));
  }

  private String drawerResizeUnavailable() {
    if (shown == null || shown.drawerMode() == DrawerMode.CLOSED)
      return "Open Run or Findings first.";
    if (shown.drawerMode().allowsResize()) return null;
    // Restoring a maximized drawer comes first when it also lacks room to split.
    return maximized != null
        ? "Restore the maximized pane first."
        : "Make the window taller to split the drawer.";
  }

  private void registerExplore() {
    registry.register(
        new PaneSpec(
            "explore",
            "Explore",
            "extension",
            PaneRegion.LEFT,
            6,
            true,
            false,
            "studio.explore",
            explore));
  }

  private void mountPreviewChrome() {
    StudioTheme.bg(warning, "warning-bg");
    var notices = surface(new BorderLayout(), "surface-panel");
    notices.add(warning, BorderLayout.NORTH);
    preview.add(notices, BorderLayout.NORTH);
    var scene = owner.view3dPane();
    if (owner.exploringSample())
      scene.provenance("Recorded preview", "Recorded preview. Source edits don’t update it.");
    else if (owner.demo())
      scene.provenance(
          "Captured terrain",
          "Captured terrain starts at Z -64. North of it, one synthetic tile holds a tower"
              + " and a hill.");
    expandPreview.words(() -> {
      boolean full = "view3d".equals(maximized);
      expandPreview.icon(full ? "collapse" : "expand");
      return new StudioKit.Words("", full ? "Restore workspace" : "Expand preview");
    });
    scene.headerActions(
        compact(owner, "view.show-selection", "Frame selection", "frame"),
        compact(owner, "view.zoom-reset", "Fit to site", "fit"),
        compact(owner, "annotations.add-by-click", "Annotate", "annotation"),
        expandPreview);
    owner.view3dPane().onOptionChange(this::updateCut);
    owner.view3dPane().onModeChange(this::updateCut);
    updateCut();
  }

  private void mountDock() {
    rail.setLayout(new BoxLayout(rail, BoxLayout.Y_AXIS));
    int gutter = px("space-4");
    rail.setBorder(Ui.pad(gutter, gutter, gutter, gutter));
    // The rail shares the base surface with the gaps between cards, so it has no edge of its own.
    railScroll.setBorder(null);
    add(railScroll, BorderLayout.WEST);
    add(body);
    for (var pane : registry.panes()) mount(pane);
  }

  private Runnable watchExtensionActions(SiteActions actions) {
    return actions.subscribe(
        new SiteActions.Listener() {
          public void added(StudioAction action) {
            if (action.id().startsWith("extension.")) scheduleRefresh();
          }

          public void removed(StudioAction action) {
            if (action.id().startsWith("extension.")) scheduleRefresh();
          }
        });
  }

  private void trackDivider(Splitter split) {
    split.addPropertyChangeListener(
        JSplitPane.DIVIDER_LOCATION_PROPERTY,
        event -> {
          int by = dividerEvent(split);
          if (by == MouseEvent.MOUSE_DRAGGED) {
            split.putClientProperty(PaneResize.PENDING, null);
            remember(split);
          }
          // Swing puts a released divider back at the pixel the pointer left it, which after a
          // window resize is another share, so the divider is placed again.
          else if (by == MouseEvent.MOUSE_RELEASED) revalidate();
        });
    split.putClientProperty(Splitter.DEFAULT_LOCATION, (Runnable) () -> resetDivider(split));
    split.putClientProperty(
        PaneResize.READ,
        (Supplier<Runnable>)
            () -> {
              var record = read(split);
              return () -> {
                choices.add(sizeField(split));
                record.run();
              };
            });
    // The listener above records a drag as it goes, so only one brought back needs anything.
    grip.watch(split, new DividerGrip.Drag(this::snapshot, () -> {}, () -> {}));
  }

  private String sizeField(Splitter split) {
    if (split == body) return "left";
    if (split == tools) return "right";
    return split == pair ? "editor" : "drawer";
  }

  /// The id of the pointer event on the split's divider that is moving it, or 0. Swing also moves
  /// dividers during layout and UI installation, and those moves must not replace the proportions
  /// chosen by the builder.
  private int dividerEvent(Splitter split) {
    return !placing
            && split.isShowing()
            && split.getDividerSize() > 0
            && EventQueue.getCurrentEvent() instanceof MouseEvent mouse
            && mouse.getSource() instanceof BasicSplitPaneDivider divider
            && divider.getParent() == split
        ? mouse.getID()
        : 0;
  }

  private void resetDivider(Splitter split) {
    var fresh = PaneLayout.Sizes.defaults();
    saved =
        new PaneLayout.Sizes(
            split == body ? fresh.left() : saved.left(),
            split == tools ? fresh.right() : saved.right(),
            split == pair ? fresh.editor() : saved.editor(),
            split == work ? fresh.bottom() : saved.bottom());
    choices.add(sizeField(split));
    revision++;
    revalidate();
  }

  private static JPanel plainDeck() {
    return surface(new CardLayout(), "surface-panel");
  }

  private static JPanel deck() {
    return StudioTheme.bg(new PaneCard(new CardLayout()), "surface-panel");
  }

  private static void select(JPanel deck, String id) {
    deck.setVisible(id != null);
    if (id != null) ((CardLayout) deck.getLayout()).show(deck, id);
  }

  private JPanel deck(PaneSpec pane) {
    return switch (region(pane)) {
      case LEFT -> left;
      case RIGHT -> right;
      case CENTER -> source;
      case BOTTOM -> drawer;
    };
  }

  private void mount(PaneSpec pane) {
    var content = pane.component();
    if (pane.id().equals("view3d")) {
      preview.add(content);
      pages.put(pane.id(), new PanePage(preview, List.of(), null));
      sceneDeck.add(preview, pane.id());
      return;
    }
    if (content instanceof ToolWindow window) window.hideTitle();
    var page = surface(new BorderLayout(), "surface-panel");
    var dockedControls = new ArrayList<Command>();
    DrawerControls drawerControls = null;
    if (pane.region() != PaneRegion.CENTER) {
      // The rail already says which pane this is with the same icon, so the header is the name.
      var head = head(Ui.title(Html.literal(pane.title())), Box.createHorizontalGlue());
      page.add(head, BorderLayout.NORTH);
      var actions = (JPanel) head.getComponent(0);
      switch (pane.id()) {
        case "run", "findings", WorkspacePanes.PROFILE ->
            drawerControls = mountDrawerControls(pane, actions, dockedControls);
        case "site" -> actions.add(command(owner, "file.new-design", "New file", "design-file"));
        case "inspector" -> {
          actions.add(inspectorFollowButton());
          addDockedControl(actions, dockedControls, inspectorPinButton());
        }
        case "annotations" ->
            actions.add(command(owner, "annotations.add-by-click", "Annotate", "annotation"));
        case "agent" -> actions.add(command(owner, "view.review", "Review", "proposal"));
        case "review" -> actions.add(command(owner, "view.agent", "Agent", "agent"));
        case "plan" -> actions.add(command(owner, "plan.show-history", "History", "receipt"));
        default -> {}
      }
    }
    page.add(content);
    if (pane.id().equals("annotations")) {
      page.add(
          bar(command(owner, "studio.discuss-note", "Discuss with agent", "agent")),
          BorderLayout.SOUTH);
    }
    if (pane.id().equals("agent")) page.add(handoff, BorderLayout.SOUTH);
    if (pane.region() == PaneRegion.RIGHT && pinned == null) pinned = pane.id();
    pages.put(pane.id(), new PanePage(page, List.copyOf(dockedControls), drawerControls));
    deck(pane).add(page, pane.id());
  }

  private DrawerControls mountDrawerControls(
      PaneSpec pane, JPanel toolbar, List<Command> dockedControls) {
    // Run and Findings each offer the other. The profile has its button on the rail only.
    var other =
        pane.id().equals(WorkspacePanes.PROFILE)
            ? null
            : registry.find(pane.id().equals("run") ? "findings" : "run");
    if (other != null)
      addDockedControl(
          toolbar, dockedControls, command(owner, other.viewAction(), other.title(), other.icon()));
    if (pane.component() instanceof RunPane run) {
      var controls = ((BorderLayout) run.body().getLayout()).getLayoutComponent(BorderLayout.NORTH);
      if (controls instanceof JComponent actions) {
        // The header sets the height here. The pane's own inset would squeeze the buttons in it.
        actions.setBorder(null);
        toolbar.add(actions);
      }
    }
    var resize = command(owner, RESIZE_DRAWER, "Expand", "expand");
    var close = command(owner, "studio.close-drawer", "Close", "close");
    close.getAccessibleContext().setAccessibleName("Close output drawer");
    close.describe("Close output drawer");
    // The resize button belongs to the fitted drawer, even when the page stays in the same slot.
    resize.setVisible(false);
    toolbar.add(resize);
    addDockedControl(toolbar, dockedControls, close);
    return new DrawerControls(pane.title(), resize, close);
  }

  private static void addDockedControl(JPanel toolbar, List<Command> docked, Command control) {
    toolbar.add(control);
    docked.add(control);
  }

  /// Pressed while the Inspector follows the selection, the same state the View menu checks. It
  /// shows only while the builder has pinned the Inspector, since pinning is what starts holding.
  private Command inspectorFollowButton() {
    var control = command(owner, "view.inspector-follow", "Follow", "link");
    String name = Actions.get("view.inspector-follow").name();
    control.getAccessibleContext().setAccessibleName(name);
    control.showsSelection();
    control.shownWhen(owner::inspectorPinChosen);
    return control;
  }

  private Command inspectorPinButton() {
    var control = command(owner, "view.pin-inspector", "Pin", "snap");
    control.words(() ->
        owner.inspectorPinOn()
            ? new StudioKit.Words("Unpin", "Unpin Inspector")
            : new StudioKit.Words("Pin", "Pin Inspector on the right"));
    return control;
  }

  /// Reparent the same page to retain its controls, listeners and selection. The drawer and
  /// Inspector placement controls only apply while the page is part of the desk.
  private record PanePage(
      JComponent component, List<Command> dockedControls, DrawerControls drawerControls) {
    void attach(JPanel deck, String id) {
      if (component.getParent() != deck) deck.add(component, id);
      dockedControls.forEach(control -> control.setVisible(true));
    }

    void detachInto(JDialog window) {
      window.add(component);
      dockedControls.forEach(control -> control.setVisible(false));
      // CardLayout hides the outgoing card while removing it. The dialog has no card selector.
      component.setVisible(true);
    }
  }

  private record DrawerControls(String title, Command resize, Command close) {
    void show(DrawerMode mode) {
      boolean canResize = mode.allowsResize();
      boolean remeasure = resize.isVisible() != canResize;
      // Keep focus in the drawer if fitting removes the focused toggle. Renaming it never
      // requires a focus transfer because both manual commands use the same button.
      if (mode != DrawerMode.CLOSED && !canResize && resize.isFocusOwner())
        FocusReturn.request(close);
      resize.setVisible(canResize);
      // Fitting the drawer is what changes this answer, and it reports no other change.
      resize.refresh();
      if (canResize) {
        boolean restoring = mode == DrawerMode.EXPANDED;
        String label = restoring ? "Restore" : "Expand";
        String name = restoring ? "Restore " + title + " to split view" : "Expand " + title;
        remeasure = remeasure || !label.equals(resize.getText());
        resize.setText(label);
        resize.getAccessibleContext().setAccessibleName(name);
        resize.describe(name);
      }
      // Fit can run during layout, before the header's BoxLayout has remeasured the button.
      if (remeasure) resize.getParent().invalidate();
    }
  }

  private void rebuildRail() {
    rail.removeAll();
    nav.clear();
    for (var id : List.of("site", "agent", "annotations", "review", "plan", "explore")) {
      var pane = registry.find(id);
      if (pane != null) navItem(pane);
    }
    for (var pane : registry.panes()) {
      if (pane.region() != PaneRegion.BOTTOM
          && pane.viewAction() != null
          && !nav.containsKey(pane.id())
          && !pane.id().equals("inspector")
          && !pane.id().equals("editor")
          && !pane.id().equals("view3d")) navItem(pane);
    }
    rail.add(Box.createVerticalGlue());
    for (var pane : registry.drawerEntries()) navItem(pane);
    rail.revalidate();
    rail.repaint();
  }

  private void navItem(PaneSpec pane) {
    String title =
        switch (pane.id()) {
          // The short word fits under the rail's icon, where the pane's own title would widen it.
          case "annotations" -> "Notes";
          default -> pane.title();
        };
    if (pane.viewAction() == null) return;
    var item = new Command(owner, pane.viewAction(), title, pane.tabIcon(), true);
    item.onBase();
    if (!labels.workspace()) item.setText("");
    item.describe(pane.tabTooltip());
    item.beforeDispatch(() -> {
      if (isFloating(pane.id())) {
        focusPane(pane.id());
        return true;
      }
      if (pane.id().equals(selectedTaskPane()) || pane.id().equals(selectedDrawerPane())) {
        closePane(pane.id());
        focusPane("editor");
        return true;
      }
      return false;
    });
    nav.put(pane.id(), item);
    if (rail.getComponentCount() > 0) rail.add(Box.createVerticalStrut(px("space-2")));
    rail.add(item);
  }

  @Override
  public void added(PaneSpec pane) {
    mount(pane);
    comeBack(pane);
    rebuildRail();
    sync();
  }

  private void comeBack(PaneSpec pane) {
    var was = away;
    var id = pane.id();
    if (was == null || !id.equals(WorkspacePanes.PROFILE)) return;
    away = null;
    placePage(pane, was.region());
    if (was.floating()) {
      // A module that reloads while the builder works must not take the keyboard from them.
      if (isShowing()) floatPane(id, was.bounds(), false);
      else showPane(id);
    } else if (was.front()) {
      switch (was.region()) {
        case LEFT -> {
          automatic = false;
          active = id;
        }
        case RIGHT -> pinned = id;
        case BOTTOM -> output = id;
        case CENTER -> document = id;
      }
    }
  }

  /// Another pane took or gave up the front of a region, so an absent pane no longer claims it.
  private void forgetFront(PaneRegion region) {
    if (away != null && away.region() == region)
      away = new Place(region, false, away.floating(), away.bounds());
  }

  /// Where a saved arrangement had the profile panel, or null when it had it nowhere to speak of.
  private static Place awayIn(Map<String, Object> fields, boolean reopening) {
    var id = WorkspacePanes.PROFILE;
    var region = PaneRegion.BOTTOM;
    if (fields.get("locations") instanceof Map<?, ?> locations
        && locations.get(id) instanceof String name)
      for (var candidate : PaneRegion.values())
        if (candidate.name().equals(name)) region = candidate;
    boolean front = id.equals(fields.get(slot(region)));
    boolean floating = fields.get("floating") instanceof List<?> list && list.contains(id);
    // A reopened site docks what floated, in front of its region, so no window opens on its own.
    if (floating && reopening) return new Place(region, true, false, null);
    return front || floating || region != PaneRegion.BOTTOM
        ? new Place(region, front, floating, null)
        : null;
  }

  /// The field of a saved arrangement that names the pane in front of a region.
  private static String slot(PaneRegion region) {
    return switch (region) {
      case LEFT -> "active";
      case RIGHT -> "pinned";
      case BOTTOM -> "output";
      case CENTER -> "source";
    };
  }

  @Override
  public void removed(PaneSpec pane) {
    var id = pane.id();
    if (id.equals(WorkspacePanes.PROFILE)) {
      var detached = floating.get(id);
      away =
          new Place(
              region(pane),
              id.equals(active) || id.equals(pinned) || id.equals(output) || id.equals(document),
              detached != null,
              detached == null ? null : detached.window.getBounds());
    }
    unfloat(pane.id());
    moved.remove(pane.id());
    closed.remove(pane.id());
    if (pane.id().equals(maximized)) maximized = null;
    var removed = pages.remove(pane.id());
    if (removed != null) {
      var page = removed.component();
      if (page.getParent() != null) page.getParent().remove(page);
    }
    if (pane.id().equals(active)) active = "site";
    if (pane.id().equals(pinned))
      pinned =
          registry.inRegion(PaneRegion.RIGHT).stream().map(PaneSpec::id).findFirst().orElse(null);
    if (pane.id().equals(output)) {
      output = null;
      expanded = false;
    }
    if (pane.id().equals(document)) document = "editor";
    rebuildRail();
    sync();
  }

  private void updateCut() {
    var scene = owner.view3dPane();
    var region = scene.cutRegion();
    warning.setVisible(region != null && scene.mode() == ViewMode.SCENE);
    if (region == null) return;
    var level = region.aboveLevel();
    cut.setText(
        level.isPresent() ? "Hidden above Y " + level.getAsInt() : "Cutaway: " + region.describe());
  }

  private boolean refreshQueued;

  private void scheduleRefresh() {
    if (refreshQueued || disposed) return;
    refreshQueued = true;
    SwingUtilities.invokeLater(() -> {
      refreshQueued = false;
      if (disposed) return;
      refreshCommandButtons();
      if (isOpen("explore")) explore.refresh();
      if (isOpen("agent")) handoff.refresh();
    });
  }

  /// Asks every command button on the desk and in its floating panes again. A surface adds a button
  /// by placing it, so none can be left out of this.
  private void refreshCommandButtons() {
    StudioKit.refreshCommands(this);
    for (var pane : floating.values()) StudioKit.refreshCommands(pane.window);
  }

  private PaneRegion region(PaneSpec spec) {
    return moved.getOrDefault(spec.id(), spec.region());
  }

  private boolean visibleTask() {
    return active != null && (!automatic || getWidth() <= 0 || getWidth() >= WorkspaceFit.ROOMY);
  }

  private void sync() {
    // A new arrangement changes what the desk's own actions can do, such as closing the drawer,
    // and the site reports no change for it.
    if (applyVisibility(fit().panes())) refreshCommandButtons();
    updateRailSelection();
    revalidate();
    repaint();
    scheduleRefresh();
  }

  private boolean allowed(String id) {
    return id != null && (maximized == null || id.equals(maximized));
  }

  private boolean applyVisibility(VisiblePanes visible) {
    if (visible.equals(shown)) return false;
    String previousDrawer = shown == null ? null : shown.drawer();
    shown = visible;
    var main = visible.surfaces();
    holdLeavingPictures(visible);
    surfaces.setVisible(main.switcher());
    editHere.setSelected(main.switcher() && main.source());
    previewHere.setSelected(main.switcher() && main.preview());
    select(left, visible.task());
    select(right, visible.pinned());
    select(drawer, visible.drawer());
    if (!Objects.equals(previousDrawer, visible.drawer()))
      showDrawerResize(previousDrawer, DrawerMode.CLOSED);
    showDrawerResize(visible.drawer(), visible.drawerMode());
    select(source, main.source() ? visible.document() : null);
    select(sceneDeck, main.preview() ? "view3d" : null);
    pair.setVisible(main.source() || main.preview());
    work.setVisible(pair.isVisible() || drawer.isVisible());
    tools.setVisible(work.isVisible() || right.isVisible());
    showRestore(visible.restoreLabel());
    return true;
  }

  /// Lets each split keep a picture of a pane it is about to lose, taken before the decks inside
  /// that pane are hidden as well, so the pane slides out with its content.
  private void holdLeavingPictures(VisiblePanes visible) {
    var main = visible.surfaces();
    boolean pairShown = main.source() || main.preview();
    boolean workShown = pairShown || visible.drawer() != null;
    boolean toolsShown = workShown || visible.pinned() != null;
    if (!toolsShown) body.holdPicture(tools);
    if (!workShown) tools.holdPicture(work);
    if (!pairShown) work.holdPicture(pair);
  }

  private void showDrawerResize(String id, DrawerMode mode) {
    var page = pages.get(id);
    if (page != null && page.drawerControls() != null) page.drawerControls().show(mode);
  }

  private void updateRailSelection() {
    for (var entry : nav.entrySet()) entry.getValue().setSelected(isOpen(entry.getKey()));
    inspectorButton.setSelected(isOpen("inspector"));
  }

  /// The Inspector's button sits at the toolbar's right end rather than in the rail. The rail
  /// switches the task slot between panes, while this shows or hides one pane that usually has the
  /// right column to itself. A press on an open Inspector hides it wherever it is docked.
  private Command inspectorToggle(PaneSpec pane) {
    var button = command(owner, "view.inspector", "", "inspector");
    button.onBase();
    button.getAccessibleContext().setAccessibleName(pane.title());
    button.describe(pane.tabTooltip());
    button.beforeDispatch(() -> {
      if (isFloating(pane.id()) || !isOpen(pane.id())) return false;
      closePane(pane.id());
      focusPane("editor");
      return true;
    });
    return button;
  }

  private void rememberWorkFocus(PropertyChangeEvent event) {
    // Focus in the visible pair updates the next compact choice without moving the split.
    // Once collapsed, focus transfers caused by a switch must leave that choice intact.
    var main = shown.surfaces();
    if (!main.source() || !main.preview() || !(event.getNewValue() instanceof Component focus))
      return;
    if (SwingUtilities.isDescendingFrom(focus, source)) lastSurface = document;
    else if (SwingUtilities.isDescendingFrom(focus, sceneDeck)) lastSurface = "view3d";
  }

  private WorkSurfaces workSurfaces(int centerWidth, boolean focused) {
    boolean doc = allowed(document) && (!previewOnly || focused || !previewOpen);
    boolean scene = previewOpen && allowed("view3d") && preview.getParent() == sceneDeck;
    boolean compact = getWidth() > 0 && !PaneLayout.deskPairFits(centerWidth);
    return WorkSurfaces.fit(doc, scene, compact, "view3d".equals(lastSurface));
  }

  private record WorkSurfaces(boolean source, boolean preview, boolean switcher) {
    private static final WorkSurfaces NONE = new WorkSurfaces(false, false, false);

    private static WorkSurfaces fit(
        boolean source, boolean preview, boolean compact, boolean preferPreview) {
      if (source && preview && compact)
        return new WorkSurfaces(!preferPreview, preferPreview, true);
      return new WorkSurfaces(source, preview, false);
    }
  }

  private void showRestore(String title) {
    restore.setVisible(title != null);
    if (title != null && !title.equals(restore.getText())) {
      restore.setText(title);
      restore.getAccessibleContext().setAccessibleName(title);
      restore.describe(title);
    }
  }

  /// Runs what a person asked for, and keeps the fields it changed over a remembered arrangement
  /// that is still being read.
  private void choosing(Runnable change) {
    var before = snapshot(false);
    change.run();
    choices.note(before, snapshot(false));
  }

  @Override
  public void showPane(String id) {
    choosing(() -> bringForward(id));
  }

  @Override
  public void refocusPane(String id) {
    choices.ignoring(() -> focusPane(id));
  }

  private void bringForward(String id) {
    var pane = registry.find(id);
    if (pane == null) return;
    revision++;
    closed.remove(id);
    forgetFront(region(pane));
    var detached = floating.get(id);
    if (detached != null) {
      detached.window.toFront();
      return;
    }
    if (!id.equals(maximized)) maximized = null;
    switch (region(pane)) {
      case LEFT -> {
        automatic = false;
        active = id;
      }
      case RIGHT -> pinned = id;
      case BOTTOM -> output = id;
      case CENTER -> {
        expanded = false;
        lastSurface = id;
        if (id.equals("view3d")) previewOpen = true;
        else {
          document = id;
          previewOnly = false;
        }
      }
    }
    if (id.equals("explore")) explore.refresh();
    sync();
  }

  @Override
  public void togglePane(String id) {
    if (isFloating(id) || id.equals(pinned)) {
      focusPane(id);
      return;
    }
    if (id.equals(selectedTaskPane())
        || id.equals(selectedDrawerPane())
        || id.equals("view3d") && id.equals(focusedPane())) {
      closePane(id);
      focusPane("editor");
    } else if (id.equals("plan")) {
      // The pane opens on the plan, whatever was last looked up in its history.
      showPane(id);
      owner.planPane().showSummary();
      DockHost.focusIn(owner.planPane());
    } else focusPane(id);
  }

  private void clearSlot(String id) {
    if (id.equals(maximized)) maximized = null;
    if (id.equals(active)) {
      active = null;
      automatic = false;
    }
    if (id.equals(output)) {
      output = null;
      expanded = false;
    }
    if (id.equals(pinned)) pinned = null;
    if (id.equals(document)) document = "editor";
    if (id.equals("view3d")) {
      previewOpen = false;
      previewOnly = false;
    }
  }

  @Override
  public void closePane(String id) {
    var spec = registry.find(id);
    if (spec == null || !spec.closable()) return;
    choosing(() -> {
      revision++;
      forgetFront(region(spec));
      clearSlot(id);
      unfloat(id);
      closed.remove(id);
      closed.addFirst(id);
      sync();
    });
  }

  @Override
  public void focusPane(String id) {
    var pane = registry.find(id);
    if (pane == null) return;
    showPane(id);
    if (id.equals("editor")
        && (owner.editorPanel().selectedEditor() != null || owner.editorPanel().comparing()))
      owner.editorPanel().focusText();
    else if (id.equals("explore")) explore.focusSearch();
    else if (!DrawerFocus.restore(pane.component())) DockHost.focusIn(pane.component());
  }

  @Override
  public String focusedPane() {
    var pane =
        paneContaining(
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner());
    if (pane != null) return lastFocus = pane;
    return lastFocus != null && isOpen(lastFocus) ? lastFocus : null;
  }

  @Override
  public String paneContaining(Component focus) {
    if (focus != null) {
      var window = SwingUtilities.getWindowAncestor(focus);
      for (var entry : floating.entrySet())
        if (window == entry.getValue().window) return entry.getKey();
      for (var pane : registry.panes()) {
        var page = pages.get(pane.id());
        var surface = page == null ? pane.component() : page.component();
        if (SwingUtilities.isDescendingFrom(focus, surface)) return pane.id();
      }
    }
    return null;
  }

  @Override
  public boolean isOpen(String id) {
    if (isFloating(id)) return true;
    if (!allowed(id)) return false;
    return id.equals(active) && left.isVisible()
        || id.equals(pinned) && right.isVisible()
        || id.equals(output) && drawer.isVisible()
        || id.equals(document) && source.isVisible()
        || id.equals("view3d") && sceneDeck.isVisible();
  }

  @Override
  public String selectedTaskPane() {
    return left.isVisible() ? active : null;
  }

  @Override
  public String selectedDrawerPane() {
    return drawer.isVisible() ? output : null;
  }

  @Override
  public void hideTaskSlot() {
    if (active != null) closePane(active);
  }

  @Override
  public void hideDrawer() {
    if (output != null) closePane(output);
  }

  @Override
  public String arrangeUnavailable() {
    return null;
  }

  @Override
  public boolean isFloating(String id) {
    return floating.containsKey(id);
  }

  @Override
  public List<String> closedPanes() {
    return List.copyOf(closed);
  }

  @Override
  public String maximizedPane() {
    return maximized;
  }

  @Override
  public void onArrangementChanged(Runnable callback) {
    arranged = callback;
  }

  @Override
  public void maximizePane(String id) {
    if (!isOpen(id) || isFloating(id)) return;
    revision++;
    maximized = id;
    // A pane given the whole window stays shown when a remembered arrangement would hide it.
    choices.add(id.equals("view3d") ? "preview" : slot(region(registry.find(id))));
    sync();
  }

  @Override
  public void restorePane(String id) {
    if (id.equals(maximized)) {
      revision++;
      maximized = null;
      sync();
    }
  }

  private void restoreWork() {
    if (maximized != null) restorePane(maximized);
    else if (previewOnly) {
      previewOnly = false;
      if (beforeInspect != null) {
        var back = beforeInspect;
        beforeInspect = null;
        applySnapshot(back.fields(), false);
        // Going back undoes what inspecting chose, so those fields are not chosen either.
        choices.keep(back.chosen());
      }
    } else if (output != null) {
      expanded = false;
      if (shown.drawerMode() == DrawerMode.HEIGHT_LIMITED) hideDrawer();
    }
    sync();
    arranged.run();
  }

  private void inspect(String id) {
    if (!previewOnly) beforeInspect = new Inspected(snapshot(false), choices.fields());
    choosing(() -> placeBesidePreview(id));
    // These make up the view asked for, also where one already stood as it wants it.
    for (var field : List.of("active", "pinned", "output", "preview", "last")) choices.add(field);
  }

  private void placeBesidePreview(String id) {
    if (isFloating(id) || region(registry.find(id)) == PaneRegion.CENTER) dockPane(id);
    if (isFloating("view3d") || region(registry.find("view3d")) != PaneRegion.CENTER)
      dockPane("view3d");
    showPane(id);
    if (id.equals("inspector") && id.equals(pinned)) {
      active = null;
      automatic = false;
    } else if (!id.equals(pinned)) pinned = null;
    output = null;
    expanded = false;
    showPane("view3d");
    previewOnly = true;
    sync();
    DockHost.focusIn(registry.find(id).component());
  }

  private JPanel home(PaneSpec spec) {
    if (spec.id().equals("view3d") && region(spec) == PaneRegion.CENTER) return sceneDeck;
    return deck(spec);
  }

  private void placePage(PaneSpec spec, PaneRegion region) {
    var id = spec.id();
    if (spec.region() == region) moved.remove(id);
    else moved.put(id, region);
    pages.get(id).attach(home(spec), id);
  }

  @Override
  public void movePane(String id, PaneRegion target) {
    var pane = registry.find(id);
    if (pane == null || !pane.closable()) return;
    choosing(() -> {
      clearSlot(id);
      unfloat(id);
      placePage(pane, target);
      focusPane(id);
    });
  }

  private void unfloat(String id) {
    var detached = floating.remove(id);
    if (detached == null) return;
    var spec = registry.find(id);
    if (spec != null) pages.get(id).attach(home(spec), id);
    detached.dispose();
  }

  @Override
  public void floatPane(String id) {
    floatPane(id, null, true);
  }

  /// Moves a pane into its own window, at `bounds` when they are known and a screen still shows
  /// them. The window takes the keyboard only when `focus` is set.
  private void floatPane(String id, Rectangle bounds, boolean focus) {
    var pane = registry.find(id);
    if (pane == null
        || !pane.floatable()
        || !pane.closable()
        || isFloating(id)
        || GraphicsEnvironment.isHeadless()) return;
    choosing(() -> detach(pane, bounds, focus));
  }

  private void detach(PaneSpec pane, Rectangle bounds, boolean focus) {
    var id = pane.id();
    revision++;
    var page = pages.get(id);
    var size = page.component().getSize();
    var detached = new FloatingPane(pane);
    var dialog = detached.window;
    clearSlot(id);
    closed.remove(id);
    floating.put(id, detached);
    page.detachInto(dialog);
    // The screen the bounds were on may be gone.
    var back = WindowPlacement.returned(bounds, WindowPlacement.screens());
    if (back != null) dialog.setBounds(back);
    else {
      dialog.setSize(
          Math.max(px("dock-properties-width"), size.width),
          Math.max(px("layout-preview-min-height"), size.height));
      dialog.setLocationRelativeTo(this);
    }
    sync();
    if (!focus) dialog.setAutoRequestFocus(false);
    dialog.setVisible(true);
    if (focus) DockHost.focusIn(pane.component());
    // Raising the window later, to show the pane, is a request for it.
    else dialog.setAutoRequestFocus(true);
  }

  private final class FloatingPane {
    private final String id;
    private final JDialog window;
    private final Runnable stopKeys;

    FloatingPane(PaneSpec pane) {
      id = pane.id();
      window = DialogScaffold.floatingPane(StudioDesk.this, pane.title(), this::dock);
      // The page can return to the workspace. The shortcuts and their subscription belong to
      // the dialog so docked controls regain the workspace's bindings without a second copy.
      stopKeys =
          KeyBindings.install(
              window.getRootPane(), JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, owner);
      var button = command(owner, DockActions.DOCK, "Dock pane", "snap");
      button.runs(this::dock);
      window.add(bar(button), BorderLayout.SOUTH);
    }

    private void dispose() {
      stopKeys.run();
      window.dispose();
    }

    private void dock() {
      // A dialog's own controls address that pane, even if focus has moved to another window.
      if (floating.get(id) != this) return;
      dockPane(id);
      arranged.run();
    }
  }

  @Override
  public void dockPane(String id) {
    var spec = registry.find(id);
    if (spec != null) movePane(id, spec.region());
  }

  @Override
  public LayoutStore arrangementStore(LayoutStore store) {
    return layouts.file("saved");
  }

  @Override
  public boolean reopenLayout() {
    layouts.reopen();
    return true;
  }

  @Override
  public void paneResizeStarted() {
    revision++;
    resizing = true;
  }

  @Override
  public void paneResizeEnded() {
    resizing = false;
    var next = afterResize;
    afterResize = () -> {};
    whenDividersFree(next);
  }

  @Override
  public void whenDividersFree(Runnable action) {
    if (resizing) afterResize = action;
    // A keyboard resize can start under a held divider, so ask again when the pointer lets go.
    else if (grip.held()) grip.whenFree(() -> whenDividersFree(action));
    else action.run();
  }

  @Override
  public Runnable snapshot() {
    var unchoose = choices.sizeSnapshot();
    var sizes = saved;
    return () -> {
      saved = sizes;
      unchoose.run();
    };
  }

  @Override
  public LayoutStore.Layout captureLayout() {
    return DeskLayouts.encode(snapshot(false));
  }

  @Override
  public void applyLayout(LayoutStore.Layout layout) throws IOException {
    open(DeskLayouts.decode(layout));
  }

  /// Puts an arrangement the person opened in place of the one here.
  void open(Map<String, Object> fields) {
    choices.chooseAll();
    applySnapshot(fields, false);
  }

  DeskChoices choices() {
    return choices;
  }

  /// Fills what the person has not chosen from the arrangement remembered for this site.
  void takeRemembered(Map<String, Object> remembered) {
    var chosen = choices.fields();
    var focused = maximized;
    if (beforeInspect != null) beforeInspect = beforeInspect.over(remembered);
    quietly(() -> {
      place(DeskChoices.over(remembered, snapshot(false), chosen), true, chosen);
      maximized = focused;
      // An absent panel that was remembered floating would take the front when it arrives.
      for (var region : PaneRegion.values()) if (chosen.contains(slot(region))) forgetFront(region);
      sync();
      arranged.run();
    });
  }

  /// Takes the shared pane sizes for each size the person has not given.
  void takeShared(PaneLayout.Sizes shared) {
    var chosen = choices.sizes();
    if (beforeInspect != null) beforeInspect = beforeInspect.sized(shared);
    quietly(() -> sizes(shared.with(chosen, saved)));
  }

  /// Restores what was remembered, which is neither a choice nor a reason to drop what a dialog for
  /// a named layout is reading.
  private void quietly(Runnable restore) {
    long before = revision;
    try {
      choices.ignoring(restore);
    } finally {
      revision = before;
    }
  }

  long revision() {
    return revision;
  }

  Map<String, Object> snapshot(boolean includeView) {
    var fields = new LinkedHashMap<String, Object>();
    fields.put("active", active);
    fields.put("automatic", automatic);
    fields.put("output", output);
    fields.put("pinned", pinned);
    fields.put("source", document);
    fields.put("preview", previewOpen);
    fields.put("last", lastSurface);
    putSizes(fields, saved);
    var locations = new TreeMap<String, String>();
    moved.forEach((id, target) -> locations.put(id, target.name()));
    fields.put("locations", locations);
    fields.put("floating", List.copyOf(floating.keySet()));
    if (includeView) fields.put("scene", owner.layoutView());
    if (away != null) keepAway(fields, locations);
    return fields;
  }

  /// Keeps what was known of an absent pane, so that a window closed before it came back does not
  /// lose its place.
  private void keepAway(Map<String, Object> fields, Map<String, String> locations) {
    var id = WorkspacePanes.PROFILE;
    if (away.region() != PaneRegion.BOTTOM) locations.put(id, away.region().name());
    if (away.front()) fields.put(slot(away.region()), id);
    if (away.floating()) {
      var detached = new ArrayList<>(floating.keySet());
      detached.add(id);
      fields.put("floating", detached);
    }
  }

  private String available(Object value, PaneRegion target, String fallback) {
    if (value instanceof String id) {
      var spec = registry.find(id);
      if (spec != null && region(spec) == target && !id.equals("view3d")) return id;
      if (id.equals("view3d")
          && target != PaneRegion.CENTER
          && spec != null
          && region(spec) == target) return id;
      return fallback;
    }
    return null;
  }

  private static int size(Object value, int fallback) {
    return value instanceof Number n && n.longValue() > 0 && n.longValue() <= 10000
        ? n.intValue()
        : fallback;
  }

  private static double fraction(Object value, double fallback) {
    return value instanceof Number n && n.doubleValue() > 0 && n.doubleValue() < 1
        ? n.doubleValue()
        : fallback;
  }

  void applySnapshot(Map<String, Object> fields, boolean reopening) {
    arrangeByDefault();
    place(fields, reopening, Set.of());
    sync();
    arranged.run();
  }

  /// Sets the desk as `fields` have it, over what is here.
  ///
  /// @param kept the fields the person chose, which a remembered floating pane must not displace
  private void place(Map<String, Object> fields, boolean reopening, Set<String> kept) {
    restoreLocations(fields.get("locations"));
    automatic = Boolean.TRUE.equals(fields.get("automatic"));
    active = available(fields.get("active"), PaneRegion.LEFT, "site");
    // The Inspector may have been in the task slot when a compact window saved this layout.
    // Its pin preference is applied separately, for the width of the window opening now.
    if (!reopening || fields.get("pinned") != null)
      pinned = available(fields.get("pinned"), PaneRegion.RIGHT, pinned);
    output = available(fields.get("output"), PaneRegion.BOTTOM, null);
    document =
        Objects.requireNonNullElse(
            available(fields.get("source"), PaneRegion.CENTER, "editor"), "editor");
    previewOpen = !Boolean.FALSE.equals(fields.get("preview"));
    lastSurface = "view3d".equals(fields.get("last")) ? "view3d" : "editor";
    saved =
        new PaneLayout.Sizes(
            size(fields.get("left"), saved.left()),
            size(fields.get("right"), saved.right()),
            fraction(fields.get("editor"), Double.NaN),
            fraction(fields.get("drawer"), saved.bottom()));
    if (fields.get("scene") instanceof Map<?, ?> scene) owner.applyLayoutView(Json.object(scene));
    if (fields.get("floating") instanceof List<?> detached)
      for (var value : detached)
        if (value instanceof String id && registry.find(id) != null) {
          if (!reopening && isShowing()) floatPane(id);
          else if (!isFloating(id) && !kept.contains(slot(region(registry.find(id))))) showPane(id);
        }
    if (registry.find(WorkspacePanes.PROFILE) == null) away = awayIn(fields, reopening);
  }

  private void restoreLocations(Object value) {
    if (!(value instanceof Map<?, ?> locations)) return;
    // A saved key only places an already registered pane. Old kit hashes cannot identify a file.
    for (var pane : registry.panes()) {
      // A floating pane's page is in its window, which placing it would take it out of.
      if (!pane.closable()
          || isFloating(pane.id())
          || !(locations.get(pane.id()) instanceof String name)) continue;
      try {
        placePage(pane, PaneRegion.valueOf(name));
      } catch (IllegalArgumentException ignored) {
        // A removed region leaves this pane in its default position.
      }
    }
  }

  @Override
  public void operationChanged(OperationFollowThrough.State state) {
    operations.update(state);
  }

  private void chooseLayout() {
    var menu = ContextMenus.popup("Layout");
    var commands = new LinkedHashMap<String, String>();
    commands.put("studio.source", "Source");
    commands.put("studio.inspect", "Inspect");
    commands.put("studio.review-plan", "Review plan");
    commands.put("studio.restore-work", "Return to work");
    commands.put("studio.save-arrangement", "Save named layout…");
    commands.put("studio.open-arrangement", "Open named layout…");
    commands.put("window.reset-layout", "Reset layout");
    for (var entry : commands.entrySet()) {
      if (entry.getKey().equals("studio.save-arrangement")) menu.addSeparator();
      String id = entry.getKey();
      var availability = Availability.of(owner, id);
      if (availability instanceof Availability.Hidden) continue;
      var item = new JMenuItem(entry.getValue());
      String reason = availability.reason();
      item.setEnabled(reason == null);
      item.setToolTipText(reason);
      item.getAccessibleContext().setAccessibleDescription(reason);
      item.addActionListener(event -> MenuBars.dispatch(owner, id));
      menu.add(item);
    }
    if (!layoutButton.isShowing()) return;
    var root = SwingUtilities.getRootPane(layoutButton);
    var button =
        SwingUtilities.convertRectangle(layoutButton.getParent(), layoutButton.getBounds(), root);
    var at =
        layoutMenuOrigin(
            button, menu.getPreferredSize().width, root.getWidth(), StudioTheme.px("pane-gap"));
    menu.show(layoutButton, at.x, at.y);
  }

  /// Where the Layout menu's top left corner goes, in the Layout button's coordinates. The button
  /// sits near the right end of the top bar, so a menu hung from its left edge ran past the window.
  /// The menu hangs from the button's right edge instead and keeps `pane-gap` from each side of the
  /// window, the room the panes keep from its edge.
  ///
  /// @param button the button's bounds in the root pane's coordinates
  static Point layoutMenuOrigin(Rectangle button, int menuWidth, int windowWidth, int margin) {
    int x = button.x + button.width - menuWidth;
    x = Math.min(x, windowWidth - margin - menuWidth);
    x = Math.max(x, margin);
    return new Point(x - button.x, button.height);
  }

  @Override
  public void configureToolbar(WorkspaceToolbar toolbar) {
    toolbar.add(restore, toolbar.getComponentCount() - 2);
    toolbar.add(layoutButton, toolbar.getComponentCount() - 2);
    toolbar.add(inspectorButton, toolbar.getComponentCount() - 2);
    toolbar.previewLabels(labels.preview());
    toolbar.focusCurrentDesign(id ->
        !id.equals(CommandFlow.APPLY) && !id.equals(CommandFlow.RENDER) || owner.hasPlanInputs());
  }

  @Override
  public JComponent previewTools(WorkspaceToolbar toolbar) {
    var strip = sidebar(toolbar.previewTools());
    // The palette floats over the scene, so only its own shape is painted.
    strip.setOpaque(false);
    strip.getViewport().setOpaque(false);
    strip.getVerticalScrollBar().setOpaque(false);
    return strip;
  }

  @Override
  public boolean sidebarSelected(String id) {
    return id.equals("view.workspace-labels") ? labels.workspace() : labels.preview();
  }

  private void saveLabels(SidebarLabels next) {
    applyLabels(next);
    var prefs = owner.workspacePreferences();
    if (prefs != null)
      prefs
          .setSidebarLabels(next)
          .whenCompleteAsync(
              (ignored, error) -> {
                if (!disposed && error != null)
                  owner.status("Studio couldn’t save the sidebar labels.");
              },
              SwingUtilities::invokeLater);
  }

  private void applyLabels(SidebarLabels next) {
    if (disposed || next.equals(labels)) return;
    labels = next;
    for (var button : nav.values())
      button.setText(
          next.workspace() ? Html.literal(button.getAccessibleContext().getAccessibleName()) : "");
    rail.invalidate();
    rail.revalidate();
    owner.workspaceToolbar().previewLabels(next.preview());
    revalidate();
    repaint();
  }

  @Override
  public void toggleLeft() {
    if (selectedTaskPane() == null) showPane("site");
    else hideTaskSlot();
    sync();
  }

  @Override
  public boolean toggleBottom() {
    if (output == null) {
      showPane("run");
      if (bottomExpanded()) return true;
    }
    // The host can give the center its space back even when that requires closing the drawer.
    // The registered resize action is only available where it can keep the drawer open.
    if (shown.drawerMode() == DrawerMode.HEIGHT_LIMITED) {
      hideDrawer();
      return false;
    }
    revision++;
    expanded = !expanded;
    sync();
    return bottomExpanded();
  }

  @Override
  public boolean bottomExpanded() {
    return allowed(output)
        && (expanded || shown != null && shown.drawerMode() == DrawerMode.HEIGHT_LIMITED);
  }

  @Override
  public void revealPreview() {
    showPane("view3d");
  }

  @Override
  public void resetLayout() {
    choices.chooseAll();
    arrangeByDefault();
  }

  private void arrangeByDefault() {
    saved = PaneLayout.Sizes.defaults();
    active = "site";
    output = null;
    expanded = false;
    document = "editor";
    revision++;
    automatic = true;
    maximized = null;
    lastSurface = "editor";
    previewOnly = false;
    beforeInspect = null;
    away = null;
    closed.clear();
    for (var id : List.copyOf(floating.keySet())) unfloat(id);
    for (var pane : registry.panes()) placePage(pane, pane.region());
    pinned = registry.find("inspector").region() == PaneRegion.RIGHT ? "inspector" : null;
    previewOpen = true;
    sync();
  }

  @Override
  public JComponent component() {
    return this;
  }

  @Override
  public void dispose() {
    if (disposed) return;
    disposed = true;
    keyboard.removePropertyChangeListener("permanentFocusOwner", workFocus);
    layouts.close();
    // Retire the browse request before AWT disposes a floating Inspector's owned picker.
    cells.dispose();
    for (var detached : floating.values()) detached.dispose();
    floating.clear();
    stopPanes.run();
    stopActions.run();
    stopAvailability.run();
    stopSelection.run();
    stopLabels.run();
    textures.dispose();
  }

  @Override
  public PaneLayout.Sizes sizes() {
    return saved;
  }

  @Override
  public void sizes(PaneLayout.Sizes sizes) {
    revision++;
    saved = sizes;
    revalidate();
  }

  private void remember(Splitter split) {
    var before = saved;
    read(split).run();
    if (!saved.equals(before)) choices.add(sizeField(split));
  }

  /// Reads where the divider of `split` stands, and returns what records it.
  private Runnable read(Splitter split) {
    int extent =
        (split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
                ? split.getWidth()
                : split.getHeight())
            - split.getDividerSize();
    int value = split.getDividerLocation();
    if (value <= 0 || value >= extent) return () -> {};
    double share = (double) value / extent;
    // A stepped pair keeps its share while the room beside it changes.
    if (split == pair) split.setResizeWeight(share);
    return () -> {
      revision++;
      saved =
          new PaneLayout.Sizes(
              split == body ? value : saved.left(),
              split == tools ? extent - value : saved.right(),
              split == pair ? share : saved.editor(),
              split == work ? 1 - share : saved.bottom());
    };
  }

  @Override
  public void doLayout() {
    var previousDrawerMode = shown == null ? DrawerMode.CLOSED : shown.drawerMode();
    placing = true;
    try {
      // The header and splits must use the same decision about which cards fit.
      var fit = fit();
      if (applyVisibility(fit.panes())) updateRailSelection();
      placeFrame(fit);
      body.place(fit.columns().task());
      int centerWidth = fit.columns().work();
      // While a column glides, the work card takes up the change and the right column keeps the
      // width it settles at.
      tools.place(centerWidth + body.secondLag());
      int height = fit.bodyHeight();
      work.place(
          drawer.isVisible() && pair.isVisible()
              ? height - px("pane-line") - drawerHeight(height)
              : 0);
      var main = fit.panes().surfaces();
      int pairWidth = body.gliding() || tools.gliding() ? pair.getWidth() : centerWidth;
      pair.place(
          main.source() && main.preview()
              ? PaneLayout.deskEditorWidth(
                  pairWidth, getWidth(), saved.editor(), owner.editorPanel().comparing())
              : 0);
    } finally {
      placing = false;
    }
    // A resize can change command availability without a command running.
    if (previousDrawerMode != shown.drawerMode()) arranged.run();
  }

  private enum DrawerMode {
    CLOSED,
    SPLIT,
    EXPANDED,
    HEIGHT_LIMITED,
    MAXIMIZED;

    boolean allowsResize() {
      return this == SPLIT || this == EXPANDED;
    }
  }

  private record VisiblePanes(
      String task,
      String pinned,
      String drawer,
      String document,
      WorkSurfaces surfaces,
      String restoreLabel,
      DrawerMode drawerMode) {}

  private record Columns(int rail, int body, int task, int work) {}

  private record DeskFit(int topHeight, int bodyHeight, Columns columns, VisiblePanes panes) {}

  private DeskFit fit() {
    var insets = getInsets();
    int width = Math.max(0, getWidth() - insets.left - insets.right);
    int height = Math.max(0, getHeight() - insets.top - insets.bottom);
    String task = visibleTask() && allowed(active) ? active : null;
    String pin = allowed(pinned) ? pinned : null;
    String openDrawer = allowed(output) ? output : null;
    boolean focused = maximized != null;
    String restoreLabel = focused ? "Restore pane" : previewOnly ? "Return to editing" : null;
    int operationHeight = operations.isVisible() ? operations.getPreferredSize().height : 0;
    int base = operationHeight;
    var railSize = rail.getPreferredSize();
    var columns = columns(width, railWidth(railSize, width, height - base), task, pin);
    var main = workSurfaces(columns.work(), focused);
    int header = base + (main.switcher() ? surfaces.getPreferredSize().height : 0);
    var drawerMode = drawerMode(openDrawer, height, header);
    if (drawerMode != DrawerMode.CLOSED && drawerMode != DrawerMode.SPLIT) {
      main = WorkSurfaces.NONE;
      if (restoreLabel == null) restoreLabel = "Restore work";
      header = operationHeight;
    }
    int bodyHeight = Math.max(0, height - header);
    // A shorter rail may need a scrollbar. That can only reduce the room for an already
    // compact pair, so adding the switcher cannot reverse the decision to show it.
    int finalRailWidth = railWidth(railSize, width, bodyHeight);
    if (finalRailWidth != columns.rail()) columns = columns(width, finalRailWidth, task, pin);
    return new DeskFit(
        Math.min(height, header),
        bodyHeight,
        columns,
        new VisiblePanes(task, pin, openDrawer, document, main, restoreLabel, drawerMode));
  }

  private DrawerMode drawerMode(String drawer, int height, int splitHeader) {
    if (drawer == null) return DrawerMode.CLOSED;
    // Fit against the split header. A forced full-height drawer must not use its own restore
    // bar to delay the split, or overwrite the user's expansion choice while the split is absent.
    if (height > 0 && WorkspaceFit.drawerCap(height - splitHeader) < px("drawer-min-height"))
      return DrawerMode.HEIGHT_LIMITED;
    if (maximized != null) return DrawerMode.MAXIMIZED;
    return expanded ? DrawerMode.EXPANDED : DrawerMode.SPLIT;
  }

  private int railWidth(Dimension railSize, int width, int height) {
    int scrollbar =
        railSize.height > height ? railScroll.getVerticalScrollBar().getPreferredSize().width : 0;
    var edge = railScroll.getInsets();
    return Math.min(width, railSize.width + scrollbar + edge.left + edge.right);
  }

  private Columns columns(int width, int railWidth, String task, String pin) {
    // The cards keep the gap from the window's right edge that they keep from each other.
    int bodyWidth = Math.max(0, width - railWidth - px("pane-gap"));
    int taskWidth = task == null ? 0 : Math.min(bodyWidth / 2, requestedTaskWidth(task));
    int gap = px("pane-gap");
    int room = task == null ? bodyWidth : Math.max(0, bodyWidth - taskWidth - gap);
    int rightWidth =
        pin == null
            ? 0
            : Math.min(room / 2, Math.max(px("dock-properties-min-width"), saved.right()));
    int center = pin == null ? room : Math.max(0, room - rightWidth - gap);
    return new Columns(railWidth, bodyWidth, taskWidth, center);
  }

  private int requestedTaskWidth(String task) {
    int requested = saved.left();
    if (requested == PaneLayout.Sizes.defaults().left()) {
      requested =
          switch (task) {
            case "plan" -> px("layout-plan-width");
            case "site" -> PaneLayout.defaultNavigationWidth(getWidth());
            default -> px("layout-task-width");
          };
    }
    return Math.max(PaneLayout.taskMinimum(task), requested);
  }

  private void placeFrame(DeskFit fit) {
    var insets = getInsets();
    int x = insets.left;
    int y = insets.top + fit.topHeight();
    var columns = fit.columns();
    top.setBounds(x, insets.top, getWidth() - insets.left - insets.right, fit.topHeight());
    railScroll.setBounds(x, y, columns.rail(), fit.bodyHeight());
    body.setBounds(x + columns.rail(), y, columns.body(), fit.bodyHeight());
  }

  private int drawerHeight(int height) {
    int minimum = px("drawer-min-height");
    int desired =
        saved.bottom() == PaneLayout.BOTTOM_SHARE
            ? WorkspaceFit.drawer(owner.getHeight())
            : (int) Math.round((height - px("pane-line")) * saved.bottom());
    return Math.clamp(desired, minimum, Math.max(minimum, WorkspaceFit.drawerCap(height)));
  }
}
