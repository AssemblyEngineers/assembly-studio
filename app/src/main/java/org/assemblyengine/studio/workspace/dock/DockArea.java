package org.assemblyengine.studio.workspace.dock;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Splitter;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.jspecify.annotations.Nullable;

/// The display-free host uses the same groups and preview anchor as the native docking tree.
public final class DockArea extends StudioPanel implements DockHost {
  private final PaneRegistry registry;
  private final ActionContext actions;
  private final Runnable unsubscribe;
  private final JPanel navigation = slot();
  private final JPanel editor = slot();
  private final JPanel tools = slot();
  private final JPanel bottom = slot();
  private final JPanel preview = slot();
  private final Splitter previewSplit = split(JSplitPane.HORIZONTAL_SPLIT, editor, preview, 0.5);
  private final Splitter center = split(JSplitPane.VERTICAL_SPLIT, previewSplit, bottom, 1);
  private final Splitter inner = split(JSplitPane.HORIZONTAL_SPLIT, center, tools, 1);
  private final Splitter outer = split(JSplitPane.HORIZONTAL_SPLIT, navigation, inner, 0);
  private final DockOverlay overlay;
  private DockStripe stripe;
  private PaneLayout layout;
  private boolean compact;
  private boolean stacked;
  private boolean previewOpen = true;
  private boolean resizing;
  private boolean shapeSelected;
  private double editorShare = Double.NaN;
  private double bottomShare = PaneLayout.BOTTOM_SHARE;
  private boolean navigationOpen = true;
  private boolean expanded;
  private int navigationWidth = DockOverlay.px("layout-site-width");
  private boolean navigationSized;
  private int rightWidth = DockOverlay.px("dock-properties-width");
  private long sizeRevision;
  private final EnumSet<PaneLayout.Size> chosen = EnumSet.noneOf(PaneLayout.Size.class);
  private int lastWidth = -1;
  private int lastHeight = -1;
  private int lastColumns;
  private final DividerGrip grip = new DividerGrip(() -> {});

  public DockArea(PaneRegistry registry, ActionContext actions) {
    super(new BorderLayout());
    this.registry = registry;
    this.actions = actions;
    layout = registry.defaultLayout();
    StudioTheme.bg(this, "surface-base");
    initializeSlots();
    watchDivider(previewSplit, PaneLayout.Size.EDITOR, this::readEditorShare);
    watchDivider(outer, PaneLayout.Size.LEFT, this::readNavigationWidth);
    watchDivider(inner, PaneLayout.Size.RIGHT, this::readRightWidth);
    watchDivider(center, PaneLayout.Size.BOTTOM, this::readBottomShare);
    stripe = new DockStripe(registry, actions, this);
    stripe.setSelected(DockStripe.SHOW_SITE, true);
    add(stripe, BorderLayout.WEST);
    overlay = new DockOverlay(outer, () -> stripe, this::select);
    add(overlay, BorderLayout.CENTER);
    unsubscribe =
        registry.subscribe(
            new PaneRegistry.Listener() {
              @Override
              public void added(PaneSpec spec) {
                rebuild(spec);
              }

              @Override
              public void removed(PaneSpec spec) {
                rebuild(spec);
              }
            });
  }

  private void initializeSlots() {
    populateNavigation();
    populate(editor, layout.center());
    populate(tools, layout.right());
    populate(bottom, layout.bottom());
    if (layout.preview() != null) populate(preview, List.of(layout.preview()));
    bottom.setVisible(false);
    tools.setVisible(!layout.right().isEmpty());
    tools.setMinimumSize(new Dimension(DockOverlay.px("dock-properties-min-width"), 0));
    editor.setMinimumSize(new Dimension(DockOverlay.px("dock-editor-min-width"), 0));
    preview.setMinimumSize(new Dimension(0, 0));
  }

  private void populateNavigation() {
    populate(navigation, layout.left());
    // The pane in front can need the column wider.
    if (navigation.getComponentCount() != 0
        && navigation.getComponent(0) instanceof JTabbedPane tabs)
      tabs.addChangeListener(event -> revalidate());
  }

  private void watchDivider(Splitter split, PaneLayout.Size size, Supplier<Runnable> read) {
    // Mouse and keyboard moves both change the location. Ignore the writes made during layout, and
    // those of a keyboard resize, which records its moves when the builder keeps them.
    split.addPropertyChangeListener(
        JSplitPane.DIVIDER_LOCATION_PROPERTY,
        ignored -> {
          if (resizing || split.layingOut()) return;
          if (grip.holds(split)) split.putClientProperty(PaneResize.PENDING, null);
          if (split.getClientProperty(PaneResize.PENDING) == null) {
            var before = sizes();
            read.get().run();
            if (!sizes().equals(before)) choose(size);
          }
          placeInside(split);
        });
    split.putClientProperty(
        PaneResize.READ,
        (Supplier<Runnable>)
            () -> {
              var record = read.get();
              return () -> {
                choose(size);
                record.run();
              };
            });
    // The listener above records a drag as it goes, so only one brought back needs anything.
    grip.watch(split, new DividerGrip.Drag(this::snapshot, () -> {}, () -> {}));
  }

  @Override
  public Runnable snapshot() {
    var marked = Set.copyOf(chosen);
    var sizes = sizes();
    return () -> {
      chosen.retainAll(marked);
      navigationWidth = sizes.left();
      rightWidth = sizes.right();
      editorShare = sizes.editor();
      bottomShare = sizes.bottom();
    };
  }

  @Override
  public void whenDividersFree(Runnable action) {
    grip.whenFree(action);
  }

  private void choose(PaneLayout.Size size) {
    sizeRevision++;
    chosen.add(size);
  }

  /// A divider changes the room of the splits inside it, such as the editor and preview beside the
  /// Site pane. They are placed again from their chosen sizes, except those a keyboard resize has
  /// stepped.
  private void placeInside(Splitter moved) {
    if (moved == previewSplit) return;
    resizing = true;
    try {
      moved.doLayout();
      if (moved == outer) {
        if (stepped(inner)) inner.doLayout();
        else placeRightColumn();
      }
      center.doLayout();
      if (stepped(previewSplit)) previewSplit.doLayout();
      else layoutPreviewDivider();
    } finally {
      resizing = false;
    }
  }

  private static boolean stepped(Splitter split) {
    return split.getClientProperty(PaneResize.PENDING) != null;
  }

  private Runnable readEditorShare() {
    if (!previewOpen) return () -> {};
    double share =
        DividerSizing.leadingShare(previewSplit.getDividerLocation(), splitExtent(), editorShare);
    // A stepped pair keeps its share while the room beside it changes.
    if (share > 0) previewSplit.setResizeWeight(share);
    return () -> editorShare = share;
  }

  private Runnable readNavigationWidth() {
    int divider = outer.getDividerLocation();
    if (!navigation.isVisible() || divider <= 0) return () -> {};
    return () -> navigationWidth = divider;
  }

  private Runnable readRightWidth() {
    int divider = inner.getDividerLocation();
    if (!tools.isVisible() || expanded || divider <= 0) return () -> {};
    int width =
        Math.max(
            DockOverlay.px("dock-properties-min-width"),
            inner.getWidth() - inner.getDividerSize() - divider);
    return () -> rightWidth = width;
  }

  private Runnable readBottomShare() {
    if (!bottom.isVisible() || expanded) return () -> {};
    double share =
        DividerSizing.trailingShare(
            center.getDividerLocation(), center.getHeight() - center.getDividerSize(), bottomShare);
    return () -> bottomShare = share;
  }

  /// The least width the pane in front of the task slot needs, whether or not the slot shows.
  private int navigationMinimum() {
    for (var spec : layout.left()) {
      var parent = spec.component().getParent();
      if (parent == navigation
          || parent instanceof JTabbedPane tabs && tabs.getSelectedComponent() == spec.component())
        return PaneLayout.taskMinimum(spec.id());
    }
    return 0;
  }

  /// The task slot's width: the one chosen, or more while the pane in front needs it.
  private int navigationShown() {
    return Math.max(navigationWidth, navigationMinimum());
  }

  private void placeNavigation() {
    // A column widened for the pane in front is not a choice of that width.
    boolean within = resizing;
    resizing = true;
    try {
      outer.setDividerLocation(navigationShown());
    } finally {
      resizing = within;
    }
  }

  private static JPanel slot() {
    return new StudioPanel(new BorderLayout());
  }

  private static Splitter split(int direction, JComponent first, JComponent second, double weight) {
    return new Splitter(direction, first, second, weight);
  }

  private void rebuildStripe() {
    remove(stripe);
    stripe = new DockStripe(registry, actions, this);
    stripe.setSelected(DockStripe.SHOW_SITE, navigation.isVisible());
    add(stripe, BorderLayout.WEST);
    revalidate();
    repaint();
  }

  private void rebuild(PaneSpec spec) {
    overlay.dismiss();
    layout = registry.defaultLayout();
    var group =
        switch (spec.region()) {
          case LEFT -> navigation;
          case CENTER -> editor;
          case RIGHT -> tools;
          case BOTTOM -> bottom;
        };
    if (group == navigation) populateNavigation();
    else populate(group, layout.in(spec.region()));
    if (spec.region() == PaneRegion.RIGHT) tools.setVisible(!layout.right().isEmpty());
    rebuildStripe();
  }

  private static void populate(JPanel slot, List<PaneSpec> specs) {
    Component selected = null;
    if (slot.getComponentCount() != 0) {
      var old = slot.getComponent(0);
      if (old instanceof JTabbedPane tabs) {
        selected = tabs.getSelectedComponent();
        tabs.removeAll();
      } else selected = old;
    }
    slot.removeAll();
    if (specs.size() == 1 && specs.getFirst().region() != PaneRegion.RIGHT) {
      var pane = specs.getFirst();
      pane.component().getAccessibleContext().setAccessibleName(pane.title());
      pane.component().setVisible(true);
      slot.add(pane.component(), BorderLayout.CENTER);
    } else {
      var tabs = Tabs.create();
      for (var pane : specs) {
        pane.component().getAccessibleContext().setAccessibleName(pane.title());
        if (pane.component() instanceof ToolWindow window) window.hideTitle();
        tabs.addTab(
            pane.title(),
            pane.region() == PaneRegion.RIGHT || pane.region() == PaneRegion.LEFT
                ? Icons.get(pane.tabIcon())
                : null,
            pane.component(),
            pane.tabTooltip());
      }
      if (selected != null && tabs.indexOfComponent(selected) >= 0)
        tabs.setSelectedComponent(selected);
      Tabs.namePages(tabs);
      // The task slot holds six panes in a Site's width, so like the right column it keeps the
      // selected label and shows the others as icons when they do not all fit.
      if (!specs.isEmpty()
          && (specs.getFirst().region() == PaneRegion.RIGHT
              || specs.getFirst().region() == PaneRegion.LEFT)) Tabs.compactPages(tabs);
      slot.add(tabs, BorderLayout.CENTER);
    }
    slot.revalidate();
    slot.repaint();
  }

  @Override
  public JComponent component() {
    return this;
  }

  @Override
  public void dispose() {
    overlay.dismiss();
    unsubscribe.run();
  }

  @Override
  public void selectedShape(boolean selected) {
    if (shapeSelected == selected) return;
    shapeSelected = selected;
    lastWidth = -1;
    revalidate();
  }

  private void updateShape() {
    int right = tools.isVisible() ? rightWidth : 0;
    navigation.setMinimumSize(
        new Dimension(
            Math.max(DockOverlay.px("dock-navigation-min-width"), navigationMinimum()), 0));
    boolean nextCompact = PaneLayout.compact(getWidth(), navigationShown(), right, shapeSelected);
    boolean nextStacked = PaneLayout.stacked(getWidth(), right, shapeSelected);
    if (nextCompact != compact) {
      overlay.dismiss();
      compact = nextCompact;
      navigation.setVisible(!compact && navigationOpen);
      stripe.setSelected(DockStripe.SHOW_SITE, navigation.isVisible());
    }
    if (nextStacked != stacked) {
      stacked = nextStacked;
      previewSplit.setOrientation(
          stacked ? JSplitPane.VERTICAL_SPLIT : JSplitPane.HORIZONTAL_SPLIT);
      editor.setMinimumSize(
          new Dimension(stacked ? 0 : DockOverlay.px("dock-editor-min-width"), 0));
    }
    preview.setMinimumSize(
        new Dimension(stacked || !previewOpen ? 0 : PaneLayout.minimumPreview(shapeSelected), 0));
  }

  private @Nullable PaneSpec selectedTool() {
    for (var spec : layout.right()) {
      if (spec.component().getParent() instanceof JTabbedPane tabs
          && tabs.getSelectedComponent() == spec.component()) return spec;
    }
    return layout.right().isEmpty() ? null : layout.right().getFirst();
  }

  @Override
  public @Nullable String selectedTaskPane() {
    // A folded task slot shows its pane in the overlay, so the overlay's pane is the task.
    var pane = overlay.selected();
    if (pane != null && layout.left().contains(pane)) return pane.id();
    if (compact || !navigation.isVisible()) return null;
    for (var spec : layout.left()) {
      if (spec.component().getParent() instanceof JTabbedPane tabs
          && tabs.getSelectedComponent() == spec.component()) return spec.id();
    }
    return null;
  }

  private int splitExtent() {
    return (stacked ? previewSplit.getHeight() : previewSplit.getWidth())
        - previewSplit.getDividerSize();
  }

  @Override
  public void doLayout() {
    if (overlay == null) return;
    boolean sizeChanged = lastWidth != getWidth() || lastHeight != getHeight();
    resizing = true;
    try {
      sizeNavigationOnFirstLayout();
      updateShape();
      super.doLayout();
      overlay.doLayout();
      // A column that comes back has no width until the dividers are placed.
      int columns = columns();
      if (!sizeChanged && columns == lastColumns) return;
      layoutDividers();
      lastWidth = getWidth();
      lastHeight = getHeight();
      lastColumns = columns;
    } finally {
      resizing = false;
    }
  }

  /// What decides where the dividers go besides the window's size: the columns that show, whether
  /// the pair is stacked, which the right column's width decides, and how wide the pane in front
  /// needs the task slot.
  private int columns() {
    int shown =
        (navigation.isVisible() ? 1 : 0)
            | (tools.isVisible() ? 2 : 0)
            | (preview.isVisible() ? 4 : 0)
            | (stacked ? 8 : 0);
    return navigationMinimum() * 16 + shown;
  }

  private void sizeNavigationOnFirstLayout() {
    if (navigationSized || getWidth() <= 0) return;
    navigationWidth = PaneLayout.defaultNavigationWidth(getWidth());
    navigationSized = true;
  }

  private void layoutDividers() {
    // Lay out each parent before using the extent it gives to the next split.
    outer.doLayout();
    if (navigation.isVisible()) outer.setDividerLocation(navigationShown());
    outer.doLayout();
    placeRightColumn();
    center.doLayout();
    if (lastHeight < 0 && bottom.isVisible() && !expanded) openBottom();
    layoutPreviewDivider();
  }

  private void placeRightColumn() {
    inner.doLayout();
    if (tools.isVisible())
      inner.setDividerLocation(Math.max(0, inner.getWidth() - inner.getDividerSize() - rightWidth));
    inner.doLayout();
  }

  private void layoutPreviewDivider() {
    int extent = splitExtent();
    if (!previewOpen || extent <= 0) return;
    double share = DividerSizing.fitEditor(editorShare, extent, getWidth(), stacked, shapeSelected);
    previewSplit.setResizeWeight(share);
    // Once painted, the first layout after a change of size places the divider by Swing's own rule,
    // over a location set before it.
    previewSplit.doLayout();
    previewSplit.setDividerLocation((int) Math.round(share * extent));
    previewSplit.doLayout();
  }

  private void select(PaneSpec spec) {
    if (spec.component().getParent() instanceof JTabbedPane tabs)
      tabs.setSelectedComponent(spec.component());
  }

  @Override
  public void showPane(String id) {
    var spec = registry.find(id);
    if (spec == null) return;
    if (expanded && spec.region() != PaneRegion.BOTTOM) toggleBottom();
    if (compact && spec.region() == PaneRegion.LEFT) {
      overlay.show(layout.left(), spec);
      return;
    }
    overlay.dismiss();
    if (spec == layout.preview()) {
      previewOpen = true;
      preview.setVisible(true);
      lastWidth = -1;
    }
    if (layout.right().contains(spec)) tools.setVisible(true);
    select(spec);
    if (spec.region() == PaneRegion.LEFT && !navigation.isVisible()) toggleLeft();
    if (spec.region() == PaneRegion.LEFT && navigation.isVisible()) placeNavigation();
    if (spec.region() == PaneRegion.BOTTOM && !bottom.isVisible()) openBottom();
    revalidate();
  }

  @Override
  public @Nullable String selectedDrawerPane() {
    if (!bottom.isVisible()) return null;
    for (var spec : layout.bottom()) {
      if (spec.component().getParent() instanceof JTabbedPane tabs
          && tabs.getSelectedComponent() == spec.component()) return spec.id();
      if (spec.component().getParent() == bottom) return spec.id();
    }
    return null;
  }

  @Override
  public void hideTaskSlot() {
    if (overlay.selected() != null && layout.left().contains(overlay.selected())) overlay.dismiss();
    else if (!compact && navigationOpen) toggleLeft();
  }

  @Override
  public void hideDrawer() {
    if (!bottom.isVisible()) return;
    if (expanded) toggleBottom();
    bottom.setVisible(false);
    revalidate();
  }

  private void openBottom() {
    bottom.setVisible(true);
    // Rounding the share to a pixel and back is not a choice of another share.
    boolean within = resizing;
    resizing = true;
    try {
      center.doLayout();
      center.setDividerLocation(1 - bottomShare);
      center.doLayout();
    } finally {
      resizing = within;
    }
    revalidate();
  }

  @Override
  public void paneTitleChanged(String id) {
    var spec = registry.find(id);
    if (spec == null) return;
    overlay.titleChanged(spec);
    spec.component().getAccessibleContext().setAccessibleName(spec.title());
    if (spec.component().getParent() instanceof JTabbedPane tabs) {
      tabs.setTitleAt(tabs.indexOfComponent(spec.component()), spec.title());
      tabs.setToolTipTextAt(tabs.indexOfComponent(spec.component()), spec.tabTooltip());
      Tabs.namePages(tabs);
    }
  }

  @Override
  public @Nullable String focusedPane() {
    var owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    return paneContaining(owner);
  }

  @Override
  public @Nullable String paneContaining(@Nullable Component owner) {
    if (owner != null)
      for (var spec : registry.panes()) {
        if (javax.swing.SwingUtilities.isDescendingFrom(owner, spec.component())) return spec.id();
      }
    return null;
  }

  @Override
  public void focusPane(String id) {
    var spec = registry.find(id);
    if (spec == null) return;
    showPane(id);
    DockHost.focusIn(spec.component());
  }

  @Override
  public void togglePane(String id) {
    var spec = registry.find(id);
    if (spec == null) return;
    if (!id.equals(focusedPane())) {
      focusPane(id);
      return;
    }
    if (overlay.selected() == spec) overlay.dismiss();
    else if (spec.region() == PaneRegion.LEFT) toggleLeft();
    else if (spec == layout.preview()) {
      previewOpen = false;
      preview.setVisible(false);
    } else if (layout.right().contains(spec)) {
      tools.setVisible(false);
    }
    lastWidth = -1;
    revalidate();
    focusPane("editor");
  }

  @Override
  public PaneLayout.Sizes sizes() {
    return new PaneLayout.Sizes(navigationWidth, rightWidth, editorShare, bottomShare);
  }

  @Override
  public Set<PaneLayout.Size> chosenSizes() {
    return Set.copyOf(chosen);
  }

  /// Advances for a divider edit or restored sizes, for tests that have to see neither happen.
  long paneSizeRevision() {
    return sizeRevision;
  }

  @Override
  public void sizes(PaneLayout.Sizes sizes) {
    sizeRevision++;
    navigationSized = true;
    navigationWidth = sizes.left();
    rightWidth = Math.max(sizes.right(), DockOverlay.px("dock-properties-min-width"));
    editorShare = sizes.editor();
    bottomShare = sizes.bottom();
    lastWidth = lastHeight = -1;
    revalidate();
  }

  @Override
  public boolean isOpen(String id) {
    var spec = registry.find(id);
    if (spec == null) return false;
    if (spec == layout.preview()) return previewOpen;
    return switch (spec.region()) {
      case LEFT -> navigation.isVisible() || overlay.selected() == spec;
      case RIGHT -> tools.isVisible();
      case BOTTOM -> bottom.isVisible();
      case CENTER -> true;
    };
  }

  @Override
  public boolean toggleBottom() {
    overlay.dismiss();
    if (!bottom.isVisible()) openBottom();
    expanded = !expanded;
    center.getTopComponent().setVisible(!expanded);
    tools.setVisible(!expanded && !layout.right().isEmpty());
    if (!expanded) {
      // The drawer's divider first. The pair's room depends on it, and a pair placed before it is
      // moved again by Swing's own rule.
      openBottom();
      lastWidth = 0;
      doLayout();
    }
    revalidate();
    return expanded;
  }

  @Override
  public boolean bottomExpanded() {
    return expanded;
  }

  @Override
  public void revealPreview() {
    showPane("view3d");
  }

  @Override
  public void resetLayout() {
    sizeRevision++;
    chosen.addAll(EnumSet.allOf(PaneLayout.Size.class));
    overlay.dismiss();
    expanded = false;
    editorShare = Double.NaN;
    bottomShare = PaneLayout.BOTTOM_SHARE;
    previewOpen = true;
    preview.setVisible(true);
    tools.setVisible(!layout.right().isEmpty());
    navigationOpen = true;
    center.getTopComponent().setVisible(true);
    navigationWidth = PaneLayout.defaultNavigationWidth(getWidth());
    rightWidth = DockOverlay.px("dock-properties-width");
    lastWidth = lastHeight = -1;
    bottom.setVisible(false);
    for (var slot : List.of(navigation, editor, tools, bottom)) {
      if (slot.getComponent(0) instanceof JTabbedPane tabs) tabs.setSelectedIndex(0);
    }
    navigation.setVisible(!compact);
    doLayout();
  }

  @Override
  public void toggleLeft() {
    if (compact) {
      if (overlay.selected() != null && layout.left().contains(overlay.selected()))
        overlay.dismiss();
      else focusPane(layout.left().getFirst().id());
      return;
    }
    navigationOpen = !navigationOpen;
    navigation.setVisible(navigationOpen);
    if (navigationOpen) placeNavigation();
    stripe.setSelected(DockStripe.SHOW_SITE, navigationOpen);
    // The editor and preview are fitted to the room beside this column. Place the dividers again
    // on the next layout, or the split's own resize brings the editor back narrower than it left.
    lastWidth = -1;
    revalidate();
  }
}
