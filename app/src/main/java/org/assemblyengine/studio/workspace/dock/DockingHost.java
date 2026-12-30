package org.assemblyengine.studio.workspace.dock;

import static java.util.Objects.requireNonNull;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;
import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.DockableTabPreference;
import io.github.andrewauclair.moderndocking.DockingRegion;
import io.github.andrewauclair.moderndocking.api.RootDockingPanelAPI;
import io.github.andrewauclair.moderndocking.app.Docking;
import io.github.andrewauclair.moderndocking.app.RootDockingPanel;
import io.github.andrewauclair.moderndocking.event.DockingEvent;
import io.github.andrewauclair.moderndocking.event.DockingListener;
import io.github.andrewauclair.moderndocking.event.MaximizeListener;
import io.github.andrewauclair.moderndocking.event.NewFloatingFrameListener;
import io.github.andrewauclair.moderndocking.exception.RootDockingPanelNotFoundException;
import io.github.andrewauclair.moderndocking.internal.DockableWrapper;
import io.github.andrewauclair.moderndocking.internal.DockedSplitPanel;
import io.github.andrewauclair.moderndocking.internal.DockedTabbedPanel;
import io.github.andrewauclair.moderndocking.internal.DockingInternal;
import io.github.andrewauclair.moderndocking.internal.DockingPanel;
import io.github.andrewauclair.moderndocking.settings.Settings;
import io.github.andrewauclair.moderndocking.ui.DockingHeaderUI;
import io.github.andrewauclair.moderndocking.ui.DockingSettings;
import io.github.andrewauclair.moderndocking.ui.HeaderController;
import io.github.andrewauclair.moderndocking.ui.HeaderModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DragGestureRecognizer;
import java.awt.dnd.DragSource;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.Border;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import javax.xml.stream.XMLStreamException;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.AppIcon;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.view3d.View3dPane;
import org.jspecify.annotations.Nullable;

/// The ModernDocking host of the default layout, for a window with a display: users can drag panes
/// into other regions, tab them together and float them.
///
/// ModernDocking has one instance per process. Other live workspaces use the split-pane host. Each
/// owner initializes the library against its own window so a saved layout cannot name the root of a
/// window that has already closed.
///
/// A pane that floats gets a window of its own, and that window gets Studio's menu bar and
/// shortcuts, built from the same action context as the main window's. The floating windows close
/// with the main one. Layouts are saved and restored through the library's own layout file, which
/// names panes by their ids.
public final class DockingHost extends StudioPanel implements DockHost {
  private static @Nullable DockingHost owner;
  private static boolean initialized;
  private static final Border NO_BORDER = BorderFactory.createEmptyBorder();
  private static final Object NATIVE_TAB_OPTIONS = new Object();

  // How often, and how many times, focus is asked for after a pane is maximized or restored.
  private static final int REFOCUS_MILLIS = 60;
  private static final int REFOCUS_TRIES = 50;
  // Focus has to stay in the pane this many ticks in a row, so a late recovery by the library
  // cannot move it out again after the timer stops.
  private static final int REFOCUS_STEADY = 3;

  private final PaneRegistry registry;
  private PaneLayout layout;
  private DockStripe stripe;
  private final Runnable unsubscribe;
  private final Runnable unsubscribeTheme;
  private final ActionContext actions;
  private final List<PaneDockable> dockables = new ArrayList<>();
  private final List<JFrame> floatingFrames = new ArrayList<>();
  private final List<String> closed = new ArrayList<>();
  private final NewFloatingFrameListener frameListener = new FrameListener();
  private final DockingListener dockingListener = this::dockingChanged;
  private final MaximizeListener maximizeListener = this::maximizeChanged;
  private final PropertyChangeListener focusListener = event -> noteFocus();
  private @Nullable String lastFocused;
  private @Nullable JComponent focusedHeader;
  private @Nullable Window window;
  private @Nullable JComponent root;
  private @Nullable DockOverlay overlay;
  private @Nullable CollapsedColumn navigationFold;
  private boolean compact;
  private boolean stacked;
  private boolean shapeSelected;

  /// The editor's share a person chose, NaN while nobody has. Where the divider stands is derived
  /// from it for the width at hand and is never written back: only a person's move, restored sizes,
  /// an applied arrangement and a layout reset change it.
  private double editorShare = Double.NaN;

  private final DividerGrip grip = new DividerGrip(this::letGoOfDivider);

  /// Whether the splits inside a moved divider are being placed, which leaves a stepped one alone.
  private boolean placingInside;

  /// Whether a fit of the editor's share waits for the held divider to be released.
  private boolean fitWaiting;

  private int navigationWidth = DockOverlay.px("layout-site-width");
  private int propertiesWidth = DockOverlay.px("dock-properties-width");
  private double bottomShare = PaneLayout.BOTTOM_SHARE;
  private final EnumSet<PaneLayout.Size> chosen = EnumSet.noneOf(PaneLayout.Size.class);
  private int previousWidth = -1;
  private boolean bottomDormant = true;
  private boolean columnChanged = true;
  private static final Object SPLIT_TRACKER = new Object();
  private boolean arranging;
  private boolean placed;
  private boolean released;
  private boolean disposed;
  private boolean unpinned;
  private @Nullable Timer refocusing;
  private long focusRequest;
  private Runnable arrangementChanged = () -> {};
  private Consumer<String> paneClosed = id -> {};
  private Consumer<String> paneOpened = id -> {};
  private boolean namingTabs;

  /// A host that has claimed the process's docking instance, or null when a live window holds it.
  static @Nullable DockingHost tryCreate(PaneRegistry registry, ActionContext actions) {
    if (owner != null && !owner.isStale()) return null;
    if (owner != null) owner.dispose();
    var host = new DockingHost(registry, actions);
    owner = host;
    return host;
  }

  private DockingHost(PaneRegistry registry, ActionContext actions) {
    super(new BorderLayout());
    this.registry = registry;
    this.layout = registry.defaultLayout();
    this.actions = actions;
    StudioTheme.bg(this, "surface-base");
    stripe = new DockStripe(registry, actions, this);
    stripe.setSelected(DockStripe.SHOW_SITE, true);
    add(stripe, BorderLayout.WEST);
    unsubscribeTheme = StudioTheme.onSwitch(this::refreshChrome);
    unsubscribe =
        registry.subscribe(
            new PaneRegistry.Listener() {
              @Override
              public void added(PaneSpec spec) {
                refreshLayout();
                if (usable()) {
                  restoreWindow(window());
                  registerDockable(spec);
                  if (!bottomDormant || spec.region() != PaneRegion.BOTTOM)
                    dockInto(spec, spec.region());
                }
                rebuildStripe();
              }

              @Override
              public void removed(PaneSpec spec) {
                refreshLayout();
                removeDockable(spec);
                rebuildStripe();
              }
            });
  }

  private void refreshLayout() {
    layout = registry.defaultLayout();
    columnChanged = true;
  }

  private void rebuildStripe() {
    remove(stripe);
    stripe = new DockStripe(registry, actions, this);
    var site = registry.find("site");
    boolean leftShowing = !usable() || (site != null && Docking.isDocked(dockable(site)));
    stripe.setSelected(DockStripe.SHOW_SITE, leftShowing);
    add(stripe, BorderLayout.WEST);
    revalidate();
    repaint();
  }

  private void registerDockable(PaneSpec spec) {
    var dockable = new PaneDockable(spec, () -> unpinned);
    dockables.add(dockable);
    Docking.registerDockable(dockable);
    var wrapper = DockingInternal.get(Docking.getSingleInstance()).getWrapper(dockable);
    if (!(wrapper.getHeaderUI() instanceof PaneHeader header)) return;
    if (spec.component() instanceof View3dPane preview) {
      preview.dockOptions(header::appendOptions);
      // The library owns the drag itself; the preview supplies the space beside its mode tabs.
      dockable.headerDrag =
          DragSource.getDefaultDragSource()
              .createDefaultDragGestureRecognizer(
                  preview.headerDragArea(),
                  DnDConstants.ACTION_MOVE,
                  wrapper.getFloatListener()::startDrag);
    } else if (spec.component() instanceof PaneChrome chrome) {
      var options = Buttons.quiet(Icons.get("more"), "Pane options", Buttons.Height.COMPACT);
      options.setFocusable(true);
      styleHeaderButton(options, "Pane options");
      options.addActionListener(event -> header.displaySettingsMenu(options));
      chrome.paneOptions(options);
    }
  }

  /// A maximized window holds its old layout, including temporarily undocked panes. Restore it
  /// before changing its panes so that restoration cannot resurrect a removed registration.
  private void restoreWindow(Window target) {
    if (!Docking.getSingleInstance().getDockingState().maximizeRestoreLayout.containsKey(target)) {
      return;
    }
    for (var pane : dockables) {
      if (Docking.isDocked(pane) && SwingUtilities.getWindowAncestor(pane) == target) {
        Docking.minimize(pane);
        return;
      }
    }
  }

  private void removeDockable(PaneSpec spec) {
    if (!usable()) return;
    var pane = dockable(spec);
    overlay().dismiss();
    var held = Docking.getSingleInstance().getDockingState().maximizeRestoreLayout;
    for (var entry : List.copyOf(held.entrySet())) {
      var saved = entry.getValue();
      if (saved.getRootNode().findNode(spec.id()) != null
          || saved.getWestAutoHideToolbarIDs().contains(spec.id())
          || saved.getEastAutoHideToolbarIDs().contains(spec.id())
          || saved.getSouthAutoHideToolbarIDs().contains(spec.id())) {
        restoreWindow(entry.getKey());
      }
    }
    var previousWindow = SwingUtilities.getWindowAncestor(pane);
    if (refocusing != null) {
      refocusing.stop();
      refocusing = null;
    }
    // Deregistration undocks even pinned panes and closes only an emptied floating frame.
    Docking.deregisterDockable(pane);
    dockables.remove(pane);
    pane.clearHeader();
    pane.remove(spec.component());
    closed.remove(spec.id());
    if (spec.id().equals(lastFocused)) lastFocused = null;
    if (previousWindow instanceof JFrame frame && floatingFrames.contains(frame)) {
      if (frame.isDisplayable()) frame.setTitle(paneTitles(frame));
      else floatingFrames.remove(frame);
    }
    arrangementChanged.run();
  }

  /// Whether the window this host joined has been closed, which is when its successor may take the
  /// docking instance before the old window's close event has been delivered.
  private boolean isStale() {
    return disposed || (window != null && !window.isDisplayable());
  }

  @Override
  public JComponent component() {
    return this;
  }

  @Override
  public void addNotify() {
    super.addNotify();
    if (window == null && !disposed) {
      var ancestor = SwingUtilities.getWindowAncestor(this);
      if (ancestor != null) attach(ancestor);
    }
  }

  // The window, the dock's root and the overlay are set as the dock is attached, and none is
  // cleared afterwards. Callers run only once the dock is on screen.
  private Window window() {
    return requireNonNull(window, "The dock is not attached to a window");
  }

  private JComponent root() {
    return requireNonNull(root, "The dock is not attached to a window");
  }

  private DockOverlay overlay() {
    return requireNonNull(overlay, "The dock is not attached to a window");
  }

  private void attach(Window ancestor) {
    window = ancestor;
    if (initialized) Docking.uninitialize();
    Docking.initialize(ancestor);
    initialized = true;
    Settings.useExistingDragThreshold(true);
    Docking.getSingleInstance().getAppState().setAutoPersist(false);
    style();
    // Top-always mode makes the tab strip the header even for a single pane. DisplayPanel then
    // omits its separate title row, rather than leaving a hidden row in each selected page.
    Settings.setDefaultTabPreference(DockableTabPreference.TOP_ALWAYS);
    Settings.setActiveHighlighterEnabled(false);
    DockingInternal.createHeaderUI = PaneHeader::new;
    DockedTabbedPanel.setSettingsIcon(Icons.get("more", StudioTheme.px("icon-sm"), "text-muted"));
    for (var spec : registry.panes()) {
      registerDockable(spec);
    }
    // The root panel registers itself with the docking instance on construction.
    root = new RootDockingPanel(ancestor);
    overlay =
        new DockOverlay(
            root,
            () -> stripe,
            spec -> {
              if (usable() && registry.find(spec.id()) == spec && isOpen(spec.id()))
                Docking.display(dockable(spec));
            });
    overlay.onBesidePreview(this::besidePreview);
    add(overlay, BorderLayout.CENTER);
    dockDefaults();
    Docking.addNewFloatingFrameListener(frameListener);
    Docking.addDockingListener(dockingListener);
    Docking.addMaximizeListener(maximizeListener);
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addPropertyChangeListener("permanentFocusOwner", focusListener);
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addPropertyChangeListener("focusOwner", focusListener);
  }

  /// Gives a floating window Studio's menu bar and shortcuts, which the library's frame has none
  /// of. The library may announce a frame through either overload, so a frame is decorated once.
  private final class FrameListener implements NewFloatingFrameListener {
    @Override
    public void newFrameCreated(JFrame frame, RootDockingPanelAPI rootPanel) {
      decorate(frame);
    }

    @Override
    public void newFrameCreated(JFrame frame, RootDockingPanelAPI rootPanel, Dockable dockable) {
      decorate(frame);
    }
  }

  /// The titles of the panes docked in a floating window, in registry order.
  private String paneTitles(JFrame frame) {
    var titles = new ArrayList<String>();
    for (var dockable : dockables) {
      if (Docking.isDocked(dockable) && SwingUtilities.getWindowAncestor(dockable) == frame) {
        titles.add(dockable.spec.title());
      }
    }
    return String.join(", ", titles);
  }

  private void decorate(JFrame frame) {
    if (disposed || released || floatingFrames.contains(frame)) return;
    floatingFrames.add(frame);
    frame.setJMenuBar(MenuBars.build(actions));
    AppIcon.applyTo(frame);
    // The library leaves the title empty, which shows a nameless window in the window list and
    // Mission Control. The pane is docked into the frame after this call, so it is named later.
    SwingUtilities.invokeLater(() -> frame.setTitle(paneTitles(frame)));
    // The layer may outlive this window, so the frame's bindings leave the layer when it closes.
    var unbind =
        KeyBindings.install(
            frame.getRootPane(), JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, actions);
    frame.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            unbind.run();
            floatingFrames.remove(frame);
          }
        });
    // A pane with nothing focusable in it would leave a floating window with no focus owner, and
    // shortcuts are found through the focus owner, so the window puts focus in its own pane.
    frame.addWindowFocusListener(
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            var owner =
                KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
            if (owner != null && SwingUtilities.getWindowAncestor(owner) == frame) return;
            for (var dockable : dockables) {
              if (Docking.isDocked(dockable)
                  && SwingUtilities.getWindowAncestor(dockable) == frame) {
                lastFocused = dockable.spec.id();
                DockHost.focusIn(dockable);
                return;
              }
            }
          }
        });
    frame.revalidate();
  }

  /// Remembers which panes were closed, newest first, so one can be reopened.
  private void dockingChanged(DockingEvent event) {
    columnChanged = true;
    nameTabsLater();
    if (event.isTemporary() || !(event.getDockable() instanceof PaneDockable pane)) return;
    var id = pane.spec.id();
    if (event.getID() == DockingEvent.ID.UNDOCKED) {
      closed.remove(id);
      closed.addFirst(id);
      SwingUtilities.invokeLater(() -> {
        // A pane being moved is docked again by now, and a maximized one sets the others aside.
        if (!disposed && !released && !Docking.isDocked(pane) && maximizedPane() == null)
          paneClosed.accept(id);
      });
    } else if (event.getID() == DockingEvent.ID.DOCKED) {
      closed.remove(id);
      SwingUtilities.invokeLater(() -> {
        if (!disposed && !released) paneOpened.accept(id);
      });
    }
  }

  private void nameTabsLater() {
    if (namingTabs || disposed || released) return;
    namingTabs = true;
    SwingUtilities.invokeLater(() -> {
      namingTabs = false;
      refreshChrome();
    });
  }

  private void nameDockTabs(Component component) {
    if (component instanceof DockedSplitPanel panel) {
      styleSplit(panel);
    } else if (component instanceof DockedTabbedPanel panel) {
      styleTabbedPanel(panel);
    } else if (component instanceof PaneHeader header) {
      header.update();
    }
    if (component instanceof JTabbedPane tabs) updatePaneTabs(tabs);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) nameDockTabs(child);
    }
  }

  private void styleSplit(DockedSplitPanel panel) {
    var split = panel.getSplitPane();
    StudioTheme.bg(panel, "surface-base");
    sizeNavigationSplit(panel);
    StudioTheme.bg(split, "surface-base");
    split.setBorder(NO_BORDER);
    // ModernDocking owns this split, so the divider is as wide as its grip. Splitter draws a
    // hairline.
    split.setDividerSize(grab());
    split.putClientProperty(FlatClientProperties.STYLE, "gripDotCount: 0");
    if (split.getUI() instanceof BasicSplitPaneUI ui && ui.getDivider() != null) {
      ui.getDivider().setBorder(NO_BORDER);
      ui.getDivider().setBackground(StudioTheme.color("surface-base"));
    }
  }

  private static int grab() {
    return UIScale.scale(StudioTheme.px("pane-grab"));
  }

  private void sizeNavigationSplit(DockedSplitPanel panel) {
    var split = panel.getSplitPane();
    if (split.getOrientation() != JSplitPane.HORIZONTAL_SPLIT
        || !(panel.getLeft() instanceof DockedTabbedPanel tabs)
        || tabs.getDockables().stream()
            .noneMatch(wrapper -> wrapper.getDockable().getPersistentID().equals("site"))) return;
    int width = limitNavigation(tabs);
    split.setResizeWeight(0);
    if (!compact && split.getWidth() > width && split.getDividerLocation() < width)
      split.setDividerLocation(width);
  }

  /// Gives the task slot the least width its divider can leave it.
  ///
  /// @return that width
  private int limitNavigation(Component slot) {
    int width = Math.max(DockOverlay.px("dock-navigation-min-width"), navigationMinimum());
    var minimum = slot.getMinimumSize();
    if (slot instanceof JComponent part && minimum.width != width)
      part.setMinimumSize(new Dimension(width, minimum.height));
    return width;
  }

  /// The least width the pane in front of the task slot needs, whether or not the slot is folded,
  /// so that folding it cannot change whether it folds.
  private int navigationMinimum() {
    for (var spec : layout.left()) {
      var group = group(spec);
      if (group != null && spec.id().equals(group.getSelectedTabID()))
        return PaneLayout.taskMinimum(spec.id());
    }
    return 0;
  }

  /// The task slot's width: the one chosen, or more while the pane in front needs it.
  private int navigationShown() {
    return Math.max(navigationWidth, navigationMinimum());
  }

  private static void styleTabbedPanel(DockedTabbedPanel panel) {
    StudioTheme.bg(panel, "surface-panel");
    if (panel.getClientProperty(PaneHeader.class) == StudioTheme.current()) return;
    panel.putClientProperty(PaneHeader.class, StudioTheme.current());
    panel.setBorder(
        StudioTheme.current() == Theme.HIGH_CONTRAST
            ? BorderFactory.createLineBorder(
                StudioTheme.color("border-strong"),
                UIScale.scale(StudioTheme.px("stroke-hairline")))
            : NO_BORDER);
  }

  private void updatePaneTabs(JTabbedPane tabs) {
    if (tabs.getTabCount() == 0) return;
    var first = containedPane(tabs.getComponentAt(0));
    if (first == null) return;
    styleTabs(tabs);
    updateTabStrip(tabs, first.spec);
    watchTabMembership(tabs);
    nameTabPages(tabs);
  }

  private void updateTabStrip(JTabbedPane tabs, PaneSpec first) {
    boolean ownHeader =
        tabs.getTabCount() == 1
            && (first.component() instanceof PaneChrome || first.component() instanceof View3dPane);
    // FlatLaf cannot hide a one-tab strip while its trailing component is present.
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT,
        ownHeader ? null : tabs.getClientProperty(NATIVE_TAB_OPTIONS));
    Tabs.ownHeader(tabs, ownHeader);
    if (!ownHeader) Tabs.focusUnderline(tabs, focusedHeader == tabs);
  }

  private void watchTabMembership(JTabbedPane tabs) {
    // Membership changes can arrive between docking events. Each live group needs one listener.
    if (tabs.getClientProperty(DockingHost.class) == this) return;
    tabs.putClientProperty(DockingHost.class, this);
    tabs.addContainerListener(
        new ContainerAdapter() {
          @Override
          public void componentAdded(ContainerEvent event) {
            nameTabsLater();
          }

          @Override
          public void componentRemoved(ContainerEvent event) {
            nameTabsLater();
          }
        });
    // A click on a drawer tab returns focus to where the person was in that pane. Arrow keys on the
    // strip keep focus there so the next tab stays one key away.
    tabs.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            int index = tabs.indexAtLocation(event.getX(), event.getY());
            if (index < 0 || index != tabs.getSelectedIndex()) return;
            var pane = containedPane(tabs.getComponentAt(index));
            if (pane != null) DrawerFocus.restore(pane.spec.component());
          }
        });
  }

  private void nameTabPages(JTabbedPane tabs) {
    boolean toolTabs = false;
    for (int i = 0; i < tabs.getTabCount(); i++) {
      var page = tabs.getComponentAt(i);
      var pane = containedPane(page);
      if (pane == null) continue;
      tabs.setTitleAt(i, pane.spec.title());
      tabs.setToolTipTextAt(i, pane.spec.tabTooltip());
      tabs.setIconAt(i, pane.getIcon());
      toolTabs |= layout.right().contains(pane.spec) || layout.left().contains(pane.spec);
      if (page instanceof JComponent content) {
        // Close is in Pane options, so inactive icons never spend width on a second action.
        content.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, false);
        content.getAccessibleContext().setAccessibleName(pane.spec.title());
      }
    }
    Tabs.namePages(tabs);
    // The task slot and right column show only the selected label when the labels do not all fit.
    if (toolTabs) Tabs.compactPages(tabs);
  }

  private void refreshChrome() {
    if (!usable()) return;
    updateColumn();
    nameDockTabs(window());
    for (var frame : floatingFrames) nameDockTabs(frame);
    noteFocus();
    revalidate();
    repaint();
  }

  private void styleTabs(JTabbedPane tabs) {
    if (tabs.getClientProperty(DockingHost.class) == this) return;
    Tabs.style(tabs);
    if (tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT)
        instanceof JPanel trailing) {
      tabs.putClientProperty(NATIVE_TAB_OPTIONS, trailing);
      StudioTheme.bg(trailing, "surface-header");
      if (trailing.getComponentCount() > 0 && trailing.getComponent(0) instanceof JButton options) {
        styleHeaderButton(options, "Pane options");
      }
    }
  }

  private static void styleHeaderButton(JButton button, String name) {
    if (Boolean.TRUE.equals(button.getClientProperty(PaneHeader.class))) return;
    button.putClientProperty(PaneHeader.class, true);
    button.setIcon(Icons.get("more", StudioTheme.px("icon-sm"), "text-muted"));
    StudioTheme.bg(button, "surface-header");
    button.setOpaque(false);
    button.setText(null);
    button.setToolTipText(name);
    button.getAccessibleContext().setAccessibleName(name);
    button.putClientProperty(
        FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
    button.setBorder(NO_BORDER);
    button.setPreferredSize(
        new Dimension(
            UIScale.scale(StudioTheme.px("control-height-compact")),
            UIScale.scale(StudioTheme.px("control-height-compact"))));
  }

  private static @Nullable PaneDockable containedPane(Component component) {
    if (component instanceof PaneDockable pane) return pane;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var pane = containedPane(child);
        if (pane != null) return pane;
      }
    }
    return null;
  }

  /// Lets every pane be undocked while the library moves a pane to or from maximized.
  ///
  /// Maximizing undocks every pane, then docks the maximized one into the emptied window, and
  /// restoring does the reverse. The library docks a pane that is not closable straight back as it
  /// leaves, so the editor would stay in the window and the maximized pane would find it not empty
  /// and be left undocked. The event comes before the library moves anything, and the panes are
  /// pinned again once the call that fired it is done.
  private void maximizeChanged(Dockable dockable, boolean maximized) {
    overlay().dismiss();
    unpinned = true;
    long request = ++focusRequest;
    SwingUtilities.invokeLater(() -> unpinned = false);
    // The library records the change after this event, so what depends on it is read afterwards.
    SwingUtilities.invokeLater(() -> {
      if (disposed || released) return;
      if (!maximized) layOutRestoredWindow();
      nameTabsLater();
      arrangementChanged.run();
      if (request == focusRequest
          && dockable instanceof PaneDockable pane
          && dockables.contains(pane)) refocus(pane);
    });
  }

  /// Restoring a layout sizes the window too, and ModernDocking then places the dividers one per
  /// turn of the event queue, with the proportions it reads on the first, and places a split again
  /// when it is first sized. So the window is laid out at that size before the first turn, and the
  /// dividers are placed again behind the last, or a later turn puts back what a maximized window
  /// recorded before it had sizes, or a share that fitted the window before a resize.
  private void layOutRestoredWindow() {
    columnChanged = true;
    window().validate();
    updateColumn();
    int splits = splitsIn(window());
    for (var frame : floatingFrames) splits += splitsIn(frame);
    fitAfterTurns(splits);
  }

  private static int splitsIn(Component component) {
    int splits = component instanceof DockedSplitPanel ? 1 : 0;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) splits += splitsIn(child);
    }
    return splits;
  }

  /// Places the dividers after `turns` turns of the event queue, each queued from the one before,
  /// so the last runs behind work that queues its own next turn as long.
  private void fitAfterTurns(int turns) {
    SwingUtilities.invokeLater(() -> {
      if (turns > 0) fitAfterTurns(turns - 1);
      else fit();
    });
  }

  /// Puts focus back into a pane that was maximized or restored.
  ///
  /// The pane that moved had focus, or the user would not have moved it, and the library takes
  /// every pane out of the window and puts it back. Focus falls to the first focusable thing left,
  /// such as a toolbar button, and does so after the library is done, and a pane that is not
  /// showing yet cannot take it. So focus is asked for on a short timer, until it is in the pane
  /// and stays there, so the next key lands where the user is working.
  private void refocus(PaneDockable pane) {
    var steady = new int[1];
    var tries = new int[1];
    // Only the latest move matters, so an earlier one stops asking.
    if (refocusing != null) refocusing.stop();
    var timer = new Timer(REFOCUS_MILLIS, null);
    refocusing = timer;
    timer.addActionListener(e -> {
      if (!dockables.contains(pane)) {
        timer.stop();
        return;
      }
      var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      boolean inside = owner != null && SwingUtilities.isDescendingFrom(owner, pane);
      // While the library moves panes, the one that moved is briefly undocked; that is a
      // reason to wait for it, not to give up on it.
      boolean placed = Docking.isDocked(pane) && pane.isShowing();
      steady[0] = inside && placed ? steady[0] + 1 : 0;
      if (disposed || released || steady[0] >= REFOCUS_STEADY || ++tries[0] > REFOCUS_TRIES) {
        timer.stop();
      } else if (!inside && placed) {
        DockHost.focusIn(pane);
      }
    });
    timer.start();
  }

  @Override
  public void onArrangementChanged(Runnable listener) {
    arrangementChanged = listener;
  }

  @Override
  public void onPaneClosed(Consumer<String> listener) {
    paneClosed = listener;
  }

  @Override
  public void onPaneOpened(Consumer<String> listener) {
    paneOpened = listener;
  }

  /// Notes the pane that holds focus, so an action chosen from a menu or the palette, which takes
  /// focus for a moment, still knows which pane it is for.
  private void noteFocus() {
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var permanentPane = paneOf(keys.getPermanentFocusOwner());
    if (permanentPane != null) lastFocused = permanentPane.spec.id();

    var focus = keys.getFocusOwner();
    var header = focusHeader(focus, paneOf(focus));
    if (header == focusedHeader) return;
    if (focusedHeader != null) Tabs.focusUnderline(focusedHeader, false);
    focusedHeader = header;
    if (header != null) Tabs.focusUnderline(header, true);
  }

  private @Nullable JComponent focusHeader(@Nullable Component focus, @Nullable PaneDockable pane) {
    if (overlay().paneOf(focus) != null) return overlay().focusHeader();
    if (pane == null) return null;
    var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, pane);
    if (tabs != null
        && !Boolean.TRUE.equals(
            tabs.getClientProperty(FlatClientProperties.TABBED_PANE_HIDE_TAB_AREA_WITH_ONE_TAB)))
      return tabs;
    if (pane.spec.component() instanceof View3dPane preview) return preview.paneHeader();
    if (pane.spec.component() instanceof PaneChrome chrome) return chrome.paneHeader();
    var wrapper = DockingInternal.get(Docking.getSingleInstance()).getWrapper(pane);
    return wrapper != null && wrapper.getHeaderUI() instanceof PaneHeader header ? header : null;
  }

  private @Nullable PaneDockable paneOf(@Nullable Component component) {
    var id = overlay().paneOf(component);
    // The overlay shows only registered panes.
    if (id != null) return dockable(requireNonNull(registry.find(id)));
    for (var c = component; c != null; c = c.getParent()) {
      if (c instanceof PaneDockable pane && dockables.contains(pane)) return pane;
      if (c instanceof JTabbedPane tabs && tabs.getClientProperty(DockingHost.class) == this) {
        var selected = containedPane(tabs.getSelectedComponent());
        if (selected != null && dockables.contains(selected)) return selected;
      }
    }
    return null;
  }

  /// Sets the dividers once the window has a size.
  ///
  /// The library sets a split's proportion when it docks, and a split with no size takes none, and
  /// which side its proportion belongs to depends on how it nested the split. So the dividers are
  /// set here from the layout's shares, by the regions on each side, at the first real size.
  @Override
  public void doLayout() {
    super.doLayout();
    if (overlay != null) overlay.doLayout();
    if (root != null && !placed && !released && root.getWidth() > 0 && root.getHeight() > 0) {
      placed = true;
      placeDividers();
    }
    if (placed && usable()) updateColumn();
  }

  @Override
  public void selectedShape(boolean selected) {
    if (shapeSelected == selected) return;
    shapeSelected = selected;
    columnChanged = true;
    revalidate();
  }

  @Override
  public @Nullable String selectedTaskPane() {
    if (!usable()) return null;
    var drawer = overlay == null ? null : overlay.selected();
    if (drawer != null && layout.left().contains(drawer)) return drawer.id();
    // A folded slot shows nothing until its overlay opens.
    if (navigationFold != null) return null;
    for (var spec : layout.left()) {
      var group = group(spec);
      if (group != null && spec.id().equals(group.getSelectedTabID())) return spec.id();
    }
    return null;
  }

  private @Nullable DockedTabbedPanel group(@Nullable PaneSpec spec) {
    if (spec == null || !inMainWindow(dockable(spec))) return null;
    return (DockedTabbedPanel)
        SwingUtilities.getAncestorOfClass(DockedTabbedPanel.class, dockable(spec));
  }

  private static @Nullable DockedSplitPanel enclosingSplit(@Nullable DockingPanel group) {
    return group == null
        ? null
        : (DockedSplitPanel) SwingUtilities.getAncestorOfClass(DockedSplitPanel.class, group);
  }

  /// Whether a folded Plan pane is in front, which puts the split at its edge rather than at the
  /// editor's share.
  private boolean planCovers;

  /// Narrow windows review a plan with the Plan pane beside a full preview, the editor hidden under
  /// the pane. The split moves without the builder, so it is never saved as their choice.
  private void besidePreview(boolean on) {
    boolean covered = planCovers;
    planCovers = on;
    // The window may have changed width while the pane was in front, so the share is fitted again.
    if (on || covered) setEditorShare(previewPair());
  }

  /// Check the live tree, not the registered region: dragging and floating bypass Studio's actions.
  private @Nullable DockedSplitPanel previewPair() {
    if (layout.preview() == null) return null;
    var preview = group(layout.preview());
    var editor = group(layout.center().getFirst());
    var split = enclosingSplit(preview);
    return split != null
            && editor != null
            && split.getRight() == preview
            && split.getLeft() == editor
        ? split
        : null;
  }

  private void dockPreview() {
    var anchor = dockable(layout.center().getFirst());
    if (!inMainWindow(anchor)) return;
    // Every caller has found that this layout has a preview pane.
    var preview = dockable(requireNonNull(layout.preview()));
    if (Docking.isDocked(preview)) Docking.undock(preview);
    Docking.dock(
        preview, anchor, stacked ? DockingRegion.SOUTH : DockingRegion.EAST, 1 - editorShare());
    setEditorShare(previewPair());
  }

  private double editorShare() {
    return Double.isNaN(editorShare)
        ? PaneLayout.freshEditorShare(
            Math.max(0, getWidth() - DockOverlay.px("stripe-width") - navigationShown()),
            getWidth())
        : editorShare;
  }

  /// Places the pair's divider for the room at hand: beside the Plan pane while that covers the
  /// editor, and otherwise at the editor's share within both minimum widths.
  private void setEditorShare(@Nullable DockedSplitPanel pair) {
    if (pair == null) return;
    var pane = pair.getSplitPane();
    boolean covered = planCovers && !stacked && previewExtent(pane) > 0;
    pane.getLeftComponent()
        .setMinimumSize(
            new Dimension(stacked || covered ? 0 : DockOverlay.px("dock-editor-min-width"), 0));
    pane.getRightComponent()
        .setMinimumSize(new Dimension(stacked ? 0 : PaneLayout.minimumPreview(shapeSelected), 0));
    double share;
    if (covered) share = shareUnderPlan(pane);
    else {
      share =
          DividerSizing.fitEditor(
              editorShare, previewExtent(pane), getWidth(), stacked, shapeSelected);
      pane.setResizeWeight(share);
    }
    pair.setDividerLocation(share);
    pane.setDividerLocation(share);
    trackDivider(
        pane,
        PaneLayout.Size.EDITOR,
        () -> {
          double kept =
              DividerSizing.leadingShare(
                  pane.getDividerLocation(), previewExtent(pane), editorShare);
          // A stepped pair keeps its share while the room beside it changes.
          if (kept > 0) pane.setResizeWeight(kept);
          return () -> editorShare = kept;
        });
  }

  /// The share of the pair the Plan pane hides, so the preview starts at its edge.
  private double shareUnderPlan(JSplitPane pane) {
    int extent = previewExtent(pane);
    int origin = SwingUtilities.convertPoint(pane, 0, 0, overlay).x;
    int hidden = Math.max(0, overlay().drawerWidth() - origin);
    return Math.min(hidden, extent) / (double) extent;
  }

  private int previewExtent(JSplitPane pane) {
    return (stacked ? pane.getHeight() : pane.getWidth()) - pane.getDividerSize();
  }

  /// The right column's width when a pane holds it, which nothing built in does until pinned.
  private int rightColumn() {
    return layout.right().isEmpty() ? 0 : propertiesWidth;
  }

  private boolean compactColumn() {
    return PaneLayout.compact(getWidth(), navigationShown(), rightColumn(), shapeSelected);
  }

  private boolean stackedColumn() {
    return PaneLayout.stacked(getWidth(), rightColumn(), shapeSelected);
  }

  private void updateColumn() {
    if (!placed || !usable() || arranging) return;
    if (getWidth() == previousWidth && !columnChanged) {
      if (navigationFold != null) navigationFold.install();
      return;
    }
    arranging = true;
    try {
      updateColumnShape();
      var site = group(registry.find("site"));
      navigationFold = fold(navigationFold, foldableNavigation(site), true);
      placeDividers();
      stripe.setSelected(DockStripe.SHOW_SITE, site != null && navigationFold == null);
      previousWidth = getWidth();
      columnChanged = false;
      fitLater();
    } finally {
      arranging = false;
    }
  }

  private void updateColumnShape() {
    boolean nextCompact = compactColumn();
    boolean nextStacked = stackedColumn();
    if (compact != nextCompact || stacked != nextStacked) overlay().dismiss();
    compact = nextCompact;
    stacked = nextStacked;
    matchPreviewOrientation(previewPair());
  }

  private void matchPreviewOrientation(@Nullable DockedSplitPanel pair) {
    if (pair != null
        && stacked != (pair.getSplitPane().getOrientation() == JSplitPane.VERTICAL_SPLIT))
      dockPreview();
  }

  private @Nullable DockedSplitPanel foldableNavigation(@Nullable DockedTabbedPanel site) {
    if (!compact || site == null) return null;
    var split = enclosingSplit(site);
    if (split == null
        || split.getLeft() != site
        || split.getSplitPane().getOrientation() != JSplitPane.HORIZONTAL_SPLIT) return null;
    // A tab dragged here from another region must remain visible when the default column folds.
    return site.getDockables().stream()
            .allMatch(wrapper ->
                wrapper.getDockable() instanceof PaneDockable pane
                    && pane.spec.region() == PaneRegion.LEFT)
        ? split
        : null;
  }

  private void fitLater() {
    // The new extent settles after layout, and only then does ModernDocking apply the proportion a
    // split was docked or restored with, which no limit has touched. So the dividers are placed
    // again behind it. A move the builder made while this pass was queued is in the sizes it reads.
    SwingUtilities.invokeLater(this::fit);
  }

  private void fit() {
    if (!usable()) return;
    // Placing them now would take a divider out from under the pointer.
    if (grip.held()) {
      fitWaiting = true;
      return;
    }
    placeDividers();
  }

  /// Records the sizes a person gives `pane`'s divider, and places the splits inside it again
  /// whenever it moves.
  ///
  /// @param read reads where the divider stands and returns what records it
  private void trackDivider(JSplitPane pane, PaneLayout.Size size, Supplier<Runnable> read) {
    if (pane.getClientProperty(SPLIT_TRACKER) != null) return;
    pane.putClientProperty(SPLIT_TRACKER, Boolean.TRUE);
    Supplier<Runnable> choice =
        () -> {
          var record = read.get();
          return () -> {
            chosen.add(size);
            record.run();
          };
        };
    pane.putClientProperty(PaneResize.READ, choice);
    pane.putClientProperty(PaneResize.SAVE, (Runnable) () -> choice.get().run());
    grip.watch(
        pane,
        new DividerGrip.Drag(
            this::snapshot,
            // The divider is the builder's from the first drag, so nothing remembered replaces it.
            () -> {
              pane.putClientProperty(PaneResize.PENDING, null);
              choice.get().run();
            },
            () -> {
              pane.putClientProperty(PaneResize.PENDING, null);
              if (pane.getClientProperty(PaneResize.SAVE) instanceof Runnable commit) commit.run();
            }));
    pane.addPropertyChangeListener(
        JSplitPane.DIVIDER_LOCATION_PROPERTY,
        event -> SwingUtilities.invokeLater(() -> placeInside(pane)));
  }

  /// A divider changes the room of the splits inside it, such as the editor and preview beside the
  /// Site pane. They are placed again from their chosen sizes, except those a keyboard resize has
  /// stepped. The one that moved stays where it is, since a keyboard step is not recorded until it
  /// is kept.
  private void placeInside(JSplitPane moved) {
    if (!usable() || !(moved.getParent() instanceof DockedSplitPanel panel)) return;
    if (grip.held() && !grip.holds(moved)) {
      fitWaiting = true;
      return;
    }
    layoutTree(panel);
    placingInside = true;
    try {
      setShares(moved.getLeftComponent());
      setShares(moved.getRightComponent());
    } finally {
      placingInside = false;
    }
    layoutTree(panel);
  }

  @Override
  public Runnable snapshot() {
    var marked = Set.copyOf(chosen);
    var sizes = sizes();
    return () -> {
      chosen.retainAll(marked);
      navigationWidth = sizes.left();
      propertiesWidth = sizes.right();
      editorShare = sizes.editor();
      bottomShare = sizes.bottom();
    };
  }

  private void letGoOfDivider() {
    if (fitWaiting) {
      fitWaiting = false;
      fitLater();
    }
  }

  @Override
  public void whenDividersFree(Runnable action) {
    grip.whenFree(action);
  }

  private @Nullable CollapsedColumn fold(
      @Nullable CollapsedColumn current, @Nullable DockedSplitPanel split, boolean first) {
    if (current != null && (split == null || !current.matches(split.getSplitPane()))) {
      overlay().dismiss();
      current.restore();
      current = null;
    }
    if (current == null && split != null)
      return new CollapsedColumn(
          split.getSplitPane(), first, split.getLastRequestedDividerProportion());
    if (current != null) current.install();
    return current;
  }

  private void placeDividers() {
    layoutTree(root());
    setShares(root());
    layoutTree(root());
  }

  private void setShares(Component component) {
    if (component instanceof DockedSplitPanel panel) placeSplit(panel);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) setShares(child);
    }
  }

  private void placeSplit(DockedSplitPanel panel) {
    var split = panel.getSplitPane();
    if (placingInside && split.getClientProperty(PaneResize.PENDING) != null) return;
    var role =
        SplitRole.of(
            regionsIn(split.getLeftComponent()),
            regionsIn(split.getRightComponent()),
            split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT,
            compact);
    double share =
        switch (role) {
          case NAVIGATION -> navigationShare(split);
          case PROPERTIES -> propertiesShare(split);
          case DRAWER -> drawerShare(split);
          case OTHER -> -1;
        };
    if (panel == previewPair()) setEditorShare(panel);
    if (share > 0) {
      // The panel saves the proportion for the next show or resize, but applies nothing while
      // the window is hidden. Set the Swing divider as well so hidden windows lay out correctly.
      panel.setDividerLocation(share);
      split.setDividerLocation(share);
      layoutTree(panel);
    }
  }

  private double navigationShare(JSplitPane split) {
    int extent = Math.max(1, split.getWidth() - split.getDividerSize());
    limitNavigation(split.getLeftComponent());
    double share = Math.min(0.9, navigationShown() / (double) extent);
    trackDivider(
        split,
        PaneLayout.Size.LEFT,
        () -> {
          int width = split.getDividerLocation();
          return () -> navigationWidth = width;
        });
    return share;
  }

  private double propertiesShare(JSplitPane split) {
    int extent = Math.max(1, split.getWidth() - split.getDividerSize());
    var tools = split.getRightComponent();
    tools.setMinimumSize(new Dimension(DockOverlay.px("dock-properties-min-width"), 0));
    split.setResizeWeight(1);
    double share = Math.max(0.1, 1 - propertiesWidth / (double) extent);
    trackDivider(
        split,
        PaneLayout.Size.RIGHT,
        // From the divider, since the column's own width waits for a layout.
        () -> {
          int width =
              Math.max(
                  tools.getMinimumSize().width,
                  split.getWidth() - split.getDividerSize() - split.getDividerLocation());
          return () -> propertiesWidth = width;
        });
    return share;
  }

  private double drawerShare(JSplitPane split) {
    double share = 1 - bottomShare;
    trackDivider(
        split,
        PaneLayout.Size.BOTTOM,
        () -> {
          double kept =
              DividerSizing.trailingShare(
                  split.getDividerLocation(),
                  split.getHeight() - split.getDividerSize(),
                  bottomShare);
          return () -> bottomShare = kept;
        });
    return share;
  }

  private enum SplitRole {
    NAVIGATION,
    PROPERTIES,
    DRAWER,
    OTHER;

    /// Infer the role from the live children so user redocking can leave a custom split alone.
    static SplitRole of(
        EnumSet<PaneRegion> first,
        EnumSet<PaneRegion> second,
        boolean horizontal,
        boolean compact) {
      if (!compact && only(first, PaneRegion.LEFT)) return NAVIGATION;
      if (horizontal && only(second, PaneRegion.RIGHT)) return PROPERTIES;
      if (only(first, PaneRegion.CENTER) && only(second, PaneRegion.BOTTOM)) return DRAWER;
      return OTHER;
    }

    private static boolean only(EnumSet<PaneRegion> regions, PaneRegion region) {
      return regions.size() == 1 && regions.contains(region);
    }
  }

  private static EnumSet<PaneRegion> regionsIn(Component component) {
    var regions = EnumSet.noneOf(PaneRegion.class);
    if (component instanceof PaneDockable dockable) regions.add(dockable.spec.region());
    if (component instanceof Container container) {
      for (var child : container.getComponents()) regions.addAll(regionsIn(child));
    }
    return regions;
  }

  private static void layoutTree(Component component) {
    // Divider placement needs the docking tree's dimensions, not a layout of the pane contents.
    if (component instanceof PaneDockable) return;
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layoutTree(child);
    }
  }

  /// Takes the panes out of wherever the user put them and docks them in the default layout.
  private void redockDefaults() {
    editorShare = Double.NaN;
    navigationWidth = PaneLayout.defaultNavigationWidth(getWidth());
    propertiesWidth = DockOverlay.px("dock-properties-width");
    bottomShare = PaneLayout.BOTTOM_SHARE;
    restoreMaximized();
    overlay().dismiss();
    for (var dockable : dockables) {
      if (!Docking.isDocked(dockable)) continue;
      try {
        Docking.undock(dockable);
      } catch (RootDockingPanelNotFoundException e) {
        // A pane that cannot be closed is docked into the main window as it leaves. In a later
        // window that is the first one, which is gone, but the pane is out of its region by then.
      }
    }
    dockDefaults();
    placeDividers();
  }

  @Override
  public void removeNotify() {
    // The library deregisters the root panel as the window goes away, and fails if panes are still
    // docked in it, so the panes leave first.
    release();
    super.removeNotify();
  }

  /// Points the library's colors at keys Studio's theme already maps.
  private static void style() {
    DockingSettings.setHeaderBackgroundProperty("TableHeader.background");
    DockingSettings.setHeaderForegroundProperty("TableHeader.foreground");
    DockingSettings.setHandleBackgroundProperty("TabbedPane.background");
    DockingSettings.setHandleForegroundProperty("TableHeader.foreground");
    DockingSettings.setHighlighterSelectedBorderProperty("Component.focusColor");
    DockingSettings.setHighlighterNotSelectedBorderProperty("Component.borderColor");
    DockingSettings.setOverlayBackgroundProperty("Studio.dockOverlay");
  }

  /// Docks every pane where the default layout puts it.
  private void dockDefaults() {
    compact = compactColumn();
    stacked = stackedColumn();
    bottomDormant = true;
    var center = dockable(layout.center().getFirst());
    Docking.dock(center, window);
    tabOnto(center, layout.center());
    dockLeft();
    dockRight();
    if (layout.preview() != null) dockPreview();
    columnChanged = true;
    nameTabsLater();
  }

  /// The Site column's share of the dock area when it is docked again.
  private double navigationDockShare() {
    // The share is of the dock area, which is narrower than the host by the stripe. ModernDocking
    // applies it again after the next layout, so measuring it against the host would bring the
    // column back narrower than the width placeDividers gives it.
    int room = root != null && root.getWidth() > 0 ? root.getWidth() - grab() : getWidth();
    int width = navigationShown();
    return width
        / (double) Math.max(PaneLayout.compactWidth(width, rightColumn(), shapeSelected), room);
  }

  private void dockLeft() {
    if (layout.left().isEmpty()) return;
    var left = dockable(layout.left().getFirst());
    Docking.dock(left, window, DockingRegion.WEST, navigationDockShare());
    tabOnto(left, layout.left());
  }

  private void dockRight() {
    if (layout.right().isEmpty()) return;
    var right = dockable(layout.right().getFirst());
    Docking.dock(
        right,
        window,
        DockingRegion.EAST,
        propertiesWidth / (double) Math.max(propertiesWidth * 2, getWidth()));
    tabOnto(right, layout.right());
  }

  private void tabOnto(Dockable first, List<PaneSpec> region) {
    for (var spec : region.subList(1, region.size())) {
      Docking.dock(dockable(spec), first, DockingRegion.CENTER);
    }
    // The tab docked last would otherwise be the one showing.
    if (region.size() > 1) Docking.display(first);
  }

  private PaneDockable dockable(PaneSpec spec) {
    for (var dockable : dockables) {
      if (dockable.spec == spec) return dockable;
    }
    throw new IllegalStateException("Pane " + spec.id() + " is not registered with docking.");
  }

  @Override
  public boolean toggleBottom() {
    if (!usable() || layout.bottom().isEmpty()) return false;
    var findings = dockable(layout.bottom().getFirst());
    var id = findings.spec.id();
    var current = maximizedPane();
    if (id.equals(current)) {
      restorePane(id);
      return false;
    }
    // Only one pane can be maximized per window, and the library ignores a second request.
    if (current != null) restorePane(current);
    if (!Docking.isDocked(findings)) showPane(id);
    Docking.maximize(findings);
    return id.equals(maximizedPane());
  }

  @Override
  public boolean bottomExpanded() {
    return usable()
        && !layout.bottom().isEmpty()
        && layout.bottom().getFirst().id().equals(maximizedPane());
  }

  @Override
  public void revealPreview() {
    if (!usable()) return;
    restoreMaximized();
    showPane("view3d");
  }

  @Override
  public void revealEditor() {
    if (!usable()) return;
    // The editor belongs to the main window. A maximized pane in a floating window can stay there.
    var current = maximized();
    if (current != null && current.window() == window && !"editor".equals(current.id()))
      restorePane(current.id());
    supersedeFocusRestore();
    showPane("editor");
  }

  @Override
  public void resetLayout() {
    if (window == null) return;
    chosen.addAll(EnumSet.allOf(PaneLayout.Size.class));
    redockDefaults();
    stripe.setSelected(DockStripe.SHOW_SITE, true);
  }

  @Override
  public void toggleLeft() {
    if (!usable() || layout.left().isEmpty()) return;
    var first = dockable(layout.left().getFirst());
    if (navigationFold != null) {
      if (overlay().selected() == layout.left().getFirst()) overlay().dismiss();
      else focusPane(layout.left().getFirst().id());
      return;
    }
    if (Docking.isDocked(first)) {
      for (var spec : layout.left()) Docking.undock(dockable(spec));
    } else {
      dockLeft();
    }
    boolean shown = Docking.isDocked(first);
    stripe.setSelected(DockStripe.SHOW_SITE, shown);
    // The editor and preview are fitted to the room beside this column. Fit them again, or the
    // split's own proportional resize brings the editor back narrower than it left.
    columnChanged = true;
    revalidate();
  }

  @Override
  public @Nullable String selectedDrawerPane() {
    if (!usable() || bottomDormant) return null;
    for (var spec : layout.bottom()) {
      var group = group(spec);
      if (group != null && spec.id().equals(group.getSelectedTabID())) return spec.id();
    }
    return null;
  }

  @Override
  public void hideTaskSlot() {
    if (!usable() || layout.left().isEmpty()) return;
    if (navigationFold != null) {
      if (overlay().selected() != null && layout.left().contains(overlay().selected()))
        overlay().dismiss();
    } else if (Docking.isDocked(dockable(layout.left().getFirst()))) toggleLeft();
  }

  @Override
  public void hideDrawer() {
    if (!usable() || bottomDormant) return;
    if (bottomExpanded()) toggleBottom();
    for (var spec : layout.bottom()) if (isOpen(spec.id())) Docking.undock(dockable(spec));
    // Shown again together the next time one of the drawer's tabs is asked for.
    bottomDormant = true;
    columnChanged = true;
    revalidate();
  }

  @Override
  public void paneTitleChanged(String id) {
    var spec = registry.find(id);
    if (spec == null) return;
    if (overlay != null) overlay.titleChanged(spec);
    spec.component().getAccessibleContext().setAccessibleName(spec.title());
    var pane = dockable(spec);
    pane.getAccessibleContext().setAccessibleName(spec.title());
    for (var frame : floatingFrames) {
      if (frame.isDisplayable()) frame.setTitle(paneTitles(frame));
    }
    refreshChrome();
  }

  @Override
  public void showPane(String id) {
    var spec = registry.find(id);
    if (window == null || spec == null) return;
    var dockable = dockable(spec);
    if (bottomDormant && spec.region() == PaneRegion.BOTTOM) {
      bottomDormant = false;
      for (var pane : layout.bottom()) if (!isOpen(pane.id())) dockInto(pane, PaneRegion.BOTTOM);
    }
    if (!Docking.isDocked(dockable)) dockInto(spec, spec.region());
    updateColumn();
    var group = group(spec);
    if (navigationFold != null
        && spec.region() == PaneRegion.LEFT
        && group != null
        && group == group(registry.find("site"))) {
      var navigation =
          group.getDockables().stream().map(w -> ((PaneDockable) w.getDockable()).spec).toList();
      overlay().show(navigation, spec);
      lastFocused = id;
      return;
    }
    overlay().dismiss();
    nameTabsLater();
    Docking.display(dockable);
    if (spec.region() == PaneRegion.LEFT && navigationWidth < PaneLayout.taskMinimum(id))
      placeDividers();
  }

  /// Docks a pane that is in no window into a region of the main window: back beside a pane of that
  /// region that is still docked there, or against the window's edge.
  private void dockInto(PaneSpec spec, PaneRegion region) {
    var dockable = dockable(spec);
    // A pane coming back takes room from the editor and preview, which are fitted to what is left.
    columnChanged = true;
    if (spec == layout.preview() && region == spec.region()) {
      dockPreview();
      if (Docking.isDocked(dockable)) return;
    }
    Dockable sibling = null;
    for (var other : layout.in(region)) {
      if (other != spec && inMainWindow(dockable(other))) sibling = dockable(other);
    }
    if (sibling != null) {
      Docking.dock(dockable, sibling, DockingRegion.CENTER);
      restoreTabOrder(spec, region);
    } else {
      switch (region) {
        case LEFT -> Docking.dock(dockable, window, DockingRegion.WEST, navigationDockShare());
        case RIGHT -> Docking.dock(dockable, window, DockingRegion.EAST);
        case BOTTOM -> {
          var editor = dockable(layout.center().getFirst());
          if (inMainWindow(editor)) {
            // The drawer runs beneath both the editor and the preview. Docked south of the editor
            // alone it would split only the editor's column, so the preview leaves first and docks
            // beside the editor again above the drawer.
            var preview = layout.preview() == null ? null : dockable(layout.preview());
            boolean pair = !stacked && preview != null && inMainWindow(preview);
            if (pair) Docking.undock(preview);
            Docking.dock(dockable, editor, DockingRegion.SOUTH, 1 - PaneLayout.BOTTOM_SHARE);
            if (pair) dockPreview();
            var split = enclosingSplit(group(spec));
            if (split != null) {
              double share = 1 - PaneLayout.BOTTOM_SHARE;
              split.setDividerLocation(share);
              split.getSplitPane().setDividerLocation(share);
            }
          } else Docking.dock(dockable, window, DockingRegion.SOUTH);
        }
        case CENTER -> Docking.dock(dockable, window);
      }
    }
  }

  /// The library adds a pane that is docked into a tab group after every tab there. A pane that was
  /// closed and is shown again belongs where the default order puts it, so the tabs that follow it
  /// by default are taken out and added again after it, in their own order.
  private void restoreTabOrder(PaneSpec spec, PaneRegion region) {
    var group = group(spec);
    var order = layout.in(region);
    int at = order.indexOf(spec);
    if (group == null || at < 0) return;
    var later = new ArrayList<DockableWrapper>();
    for (var wrapper : group.getDockables())
      if (wrapper.getDockable() instanceof PaneDockable other && order.indexOf(other.spec) > at)
        later.add(wrapper);
    later.sort(
        Comparator.comparingInt(
            wrapper -> order.indexOf(((PaneDockable) wrapper.getDockable()).spec)));
    for (var wrapper : later) {
      group.removePanel(wrapper);
      group.addPanel(wrapper);
    }
    group.bringToFront(dockable(spec));
  }

  private boolean inMainWindow(Dockable dockable) {
    return Docking.isDocked(dockable)
        && dockable instanceof Component component
        && SwingUtilities.getWindowAncestor(component) == window;
  }

  private boolean usable() {
    return window != null && !disposed && !released;
  }

  @Override
  public @Nullable String arrangeUnavailable() {
    return usable() ? null : "The workspace window is not open.";
  }

  @Override
  public @Nullable String focusedPane() {
    if (!usable()) return null;
    var pane =
        paneContaining(
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner());
    if (pane != null) return pane;
    var last = lastFocused == null ? null : registry.find(lastFocused);
    return last != null && Docking.isDocked(dockable(last)) ? lastFocused : null;
  }

  @Override
  public @Nullable String paneContaining(@Nullable Component control) {
    var pane = usable() ? paneOf(control) : null;
    return pane == null ? null : pane.spec.id();
  }

  @Override
  public void togglePane(String id) {
    var focus =
        paneOf(KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner());
    if (focus != null && id.equals(focus.spec.id())) {
      if (overlay().selected() == focus.spec) overlay().dismiss();
      else closePane(id);
      focusPane("editor");
    } else focusPane(id);
  }

  @Override
  public PaneLayout.Sizes sizes() {
    return new PaneLayout.Sizes(
        Math.max(1, navigationWidth), Math.max(1, propertiesWidth), editorShare, bottomShare);
  }

  @Override
  public Set<PaneLayout.Size> chosenSizes() {
    return Set.copyOf(chosen);
  }

  @Override
  public void sizes(PaneLayout.Sizes sizes) {
    navigationWidth = sizes.left();
    propertiesWidth = Math.max(sizes.right(), DockOverlay.px("dock-properties-min-width"));
    editorShare = sizes.editor();
    bottomShare = sizes.bottom();
    columnChanged = true;
    updateColumn();
  }

  @Override
  public void focusPane(String id) {
    var spec = registry.find(id);
    if (spec != null && window == null && !disposed) {
      // Site presentation can ask for the preview before ModernDocking attaches its native root.
      long request = ++focusRequest;
      SwingUtilities.invokeLater(() -> {
        if (request == focusRequest && usable()) focusPane(id);
      });
      return;
    }
    if (!usable() || spec == null) return;
    supersedeFocusRestore();
    var dockable = dockable(spec);
    showPane(id);
    if (isFloating(id)) Docking.bringToFront(dockable);
    if (overlay().paneOf(spec.component()) == null && DrawerFocus.restore(spec.component())) return;
    DockHost.focusIn(overlay().paneOf(spec.component()) == null ? dockable : spec.component());
  }

  private void supersedeFocusRestore() {
    // Include restores whose focus timer has been queued but has yet to start.
    focusRequest++;
    if (refocusing != null) refocusing.stop();
  }

  @Override
  public boolean isOpen(String id) {
    var spec = registry.find(id);
    return usable() && spec != null && Docking.isDocked(dockable(spec));
  }

  @Override
  public boolean isFloating(String id) {
    var spec = registry.find(id);
    return usable()
        && spec != null
        && Docking.isDocked(dockable(spec))
        && !inMainWindow(dockable(spec));
  }

  @Override
  public @Nullable String maximizedPane() {
    var maximized = maximized();
    return maximized == null ? null : maximized.id();
  }

  /// A window the library holds a maximized pane for, and the pane's id.
  private record Maximized(Window window, String id) {}

  /// Reads the maximized pane from the window, which is where the library keeps that state. A
  /// pane's own maximized flag is no use for this: it can be set on a pane that is not docked, in a
  /// window that is showing something else. The library holds a window's layout from before the
  /// maximize in the docking instance's own state, not in the static `DockingState`, which has a
  /// separate and always empty copy.
  private @Nullable Maximized maximized() {
    if (!usable()) return null;
    var held = Docking.getSingleInstance().getDockingState().maximizeRestoreLayout;
    var windows = new ArrayList<Window>();
    windows.add(window);
    windows.addAll(floatingFrames);
    for (var each : windows) {
      var layout = held.get(each);
      var id = layout == null ? null : layout.getMaximizedDockable();
      if (id != null && !id.isEmpty() && registry.find(id) != null) {
        return new Maximized(each, id);
      }
    }
    return null;
  }

  /// Gives back whatever pane is maximized, wherever it is.
  private void restoreMaximized() {
    var maximized = maximizedPane();
    if (maximized != null) restorePane(maximized);
  }

  @Override
  public List<String> closedPanes() {
    return usable() ? closed.stream().filter(id -> !isOpen(id)).toList() : List.of();
  }

  @Override
  public void movePane(String id, PaneRegion region) {
    var spec = registry.find(id);
    if (!usable() || spec == null) return;
    var dockable = dockable(spec);
    overlay().dismiss();
    // A pane that stays open is taken out first, so it docks as a new tab or edge, never beside
    // itself.
    if (Docking.isDocked(dockable)) Docking.undock(dockable);
    dockInto(spec, region);
    Docking.display(dockable);
  }

  @Override
  public void floatPane(String id) {
    var spec = registry.find(id);
    if (!usable() || spec == null) return;
    var dockable = dockable(spec);
    overlay().dismiss();
    if (!Docking.isDocked(dockable)) {
      Docking.newWindow(dockable);
      return;
    }
    // Inactive tab pages have no screen location. Their group still occupies the intended bounds.
    var group = group(spec);
    Component anchor =
        dockable.isShowing() ? dockable : group != null && group.isShowing() ? group : window();
    Docking.newWindow(dockable, anchor.getLocationOnScreen(), anchor.getSize());
  }

  @Override
  public void dockPane(String id) {
    var spec = registry.find(id);
    if (!usable() || spec == null) return;
    movePane(id, spec.region());
  }

  @Override
  public void closePane(String id) {
    var spec = registry.find(id);
    if (!usable() || spec == null || !Docking.isDocked(dockable(spec))) return;
    overlay().dismiss();
    Docking.undock(dockable(spec));
    // The room the pane gives up goes to the editor and preview by their fitted share.
    columnChanged = true;
    revalidate();
  }

  @Override
  public void maximizePane(String id) {
    var spec = registry.find(id);
    if (!usable() || spec == null || !Docking.isDocked(dockable(spec))) return;
    Docking.maximize(dockable(spec));
  }

  @Override
  public void restorePane(String id) {
    var spec = registry.find(id);
    var maximized = maximized();
    if (spec == null || maximized == null || !maximized.id().equals(id)) return;
    // The library restores a window through a pane docked in it, and any of them will do.
    var target = dockable(spec);
    if (Docking.isDocked(target)) {
      Docking.minimize(target);
      return;
    }
    for (var other : dockables) {
      if (Docking.isDocked(other)
          && SwingUtilities.getWindowAncestor(other) == maximized.window()) {
        Docking.minimize(other);
        return;
      }
    }
  }

  @Override
  public LayoutStore.Layout captureLayout() throws IOException {
    if (!usable()) throw new IOException(arrangeUnavailable());
    try {
      var docking = Docking.getSingleInstance();
      var arrangement = docking.getDockingState().getApplicationLayout();
      return ArrangedShare.save(docking, arrangement, this.layout, editorShare);
    } catch (XMLStreamException | RuntimeException failure) {
      throw new IOException("Studio couldn’t capture this site’s layout.", failure);
    }
  }

  @Override
  public void applyLayout(LayoutStore.Layout layout) throws IOException {
    if (!usable()) throw new IOException(arrangeUnavailable());
    try {
      var docking = Docking.getSingleInstance();
      var saved =
          docking.getLayoutPersistence().loadApplicationLayoutFromInputStream(layout.input());
      saved = DockingKitPlacements.retainUnambiguousPlacements(saved, docking);
      var arrangedShare = ArrangedShare.toApply(layout, saved, this.layout);
      overlay().dismiss();
      restoreMaximized();
      docking.getDockingState().restoreApplicationLayout(saved);
      bottomDormant = false;
      arrangedShare.ifPresent(share -> {
        editorShare = share;
        chosen.add(PaneLayout.Size.EDITOR);
      });
      layOutRestoredWindow();
      compact = compactColumn();
      var pair = previewPair();
      if (pair != null) {
        stacked = stackedColumn();
        matchPreviewOrientation(pair);
      }
      columnChanged = true;
      updateColumn();
      nameTabsLater();
    } catch (XMLStreamException | RuntimeException failure) {
      throw new IOException("Could not restore the saved layout.", failure);
    }
  }

  @Override
  public void dispose() {
    disposed = true;
    release();
  }

  /// Gives the docking instance back: the panes leave, then their registrations and the root panel.
  private void release() {
    if (overlay != null) overlay.dismiss();
    unsubscribe.run();
    unsubscribeTheme.run();
    if (refocusing != null) {
      refocusing.stop();
      refocusing = null;
    }
    if (owner == this) owner = null;
    if (released || window == null) return;
    released = true;
    // Deregistering takes a pane out of its region itself. Undocking a pane that is not closable
    // first would dock it into the main window, which is the first window of the process and may
    // be gone.
    Docking.removeNewFloatingFrameListener(frameListener);
    Docking.removeDockingListener(dockingListener);
    Docking.removeMaximizeListener(maximizeListener);
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removePropertyChangeListener("permanentFocusOwner", focusListener);
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removePropertyChangeListener("focusOwner", focusListener);
    if (focusedHeader != null) Tabs.focusUnderline(focusedHeader, false);
    focusedHeader = null;
    for (var dockable : dockables) {
      dockable.clearHeader();
      Docking.deregisterDockable(dockable);
    }
    dockables.clear();
    // Floating windows belong to this workspace, so they go with it.
    for (var frame : List.copyOf(floatingFrames)) frame.dispose();
    floatingFrames.clear();
  }

  /// ModernDocking still uses a header UI to open the selected tab's options, even when its title
  /// component is omitted in top-tab mode. Keep those actions without a second title row.
  private static final class PaneHeader extends StudioPanel implements DockingHeaderUI {
    private final HeaderController controller;
    private final HeaderModel model;
    private final JLabel title = new JLabel();
    private Color backgroundOverride;
    private Color foregroundOverride;

    PaneHeader(HeaderController controller, HeaderModel model) {
      super(new BorderLayout());
      this.controller = controller;
      this.model = model;
      StudioTheme.bg(this, "surface-header");
      StudioTheme.fg(title, "text-primary");
      title.setFont(StudioTheme.font("ui-title"));
      title.setIcon(model.icon());
      title.setBorder(
          BorderFactory.createEmptyBorder(
              0, StudioTheme.px("space-8"), 0, StudioTheme.px("space-8")));
      add(title, BorderLayout.CENTER);
      var options =
          Buttons.quiet(
              Icons.get("more", StudioTheme.px("icon-sm"), "text-muted"),
              "Pane options",
              Buttons.Height.COMPACT);
      styleHeaderButton(options, "Pane options");
      options.addActionListener(event -> displaySettingsMenu(options));
      add(options, BorderLayout.EAST);
      setPreferredSize(new Dimension(0, UIScale.scale(StudioTheme.px("header-height"))));
      update();
    }

    @Override
    public void displaySettingsMenu(JButton anchor) {
      var menu = new JPopupMenu();
      appendOptions(menu);
      menu.show(anchor, 0, anchor.getHeight());
    }

    void appendOptions(JPopupMenu menu) {
      int count = menu.getComponentCount();
      model.addMoreOptions(menu);
      if (menu.getComponentCount() > count) menu.addSeparator();
      var autoHide = new JCheckBoxMenuItem("Auto hide", model.isAutoHideEnabled());
      autoHide.setEnabled(model.isAutoHideAllowed());
      autoHide.addActionListener(event -> controller.toggleAutoHide());
      menu.add(autoHide);
      var floating = new JMenuItem("Float pane");
      floating.setEnabled(model.isFloatingAllowed() && !model.isDockableAloneInWindow());
      floating.addActionListener(event -> controller.newWindow());
      menu.add(floating);
      var maximize = new JMenuItem(model.isMaximized() ? "Restore pane" : "Maximize pane");
      maximize.setEnabled(model.isMaximizeAllowed());
      maximize.addActionListener(event -> {
        if (model.isMaximized()) controller.minimize();
        else controller.maximize();
      });
      menu.add(maximize);
      var close = new JMenuItem("Close pane");
      close.setEnabled(model.isCloseAllowed());
      close.addActionListener(event -> controller.close());
      menu.add(close);
    }

    @Override
    protected void paintChildren(Graphics graphics) {
      super.paintChildren(graphics);
      Tabs.paintFocusUnderline(this, graphics);
    }

    @Override
    public void update() {
      setBackground(
          backgroundOverride == null ? StudioTheme.color("surface-header") : backgroundOverride);
      title.setForeground(
          foregroundOverride == null ? StudioTheme.color("text-primary") : foregroundOverride);
      title.setText(model.titleText());
    }

    @Override
    public void setBackgroundOverride(Color color) {
      backgroundOverride = color;
      update();
    }

    @Override
    public void setForegroundOverride(Color color) {
      foregroundOverride = color;
      update();
    }
  }

  /// A registered pane as ModernDocking sees it: its persistent id, tab and flags.
  private static final class PaneDockable extends StudioPanel implements Dockable {
    private final PaneSpec spec;
    private final Icon icon;
    private final BooleanSupplier unpinned;
    private @Nullable DragGestureRecognizer headerDrag;

    PaneDockable(PaneSpec spec, BooleanSupplier unpinned) {
      super(new BorderLayout());
      this.spec = spec;
      this.unpinned = unpinned;
      this.icon = Icons.get(spec.icon());
      getAccessibleContext().setAccessibleName(spec.title());
      spec.component().getAccessibleContext().setAccessibleName(spec.title());
      // A pane with no focusable content still takes focus, so docking actions know where it is.
      setFocusable(true);
      // The library's header carries the title, so the pane's own is dropped.
      if (spec.component() instanceof ToolWindow window) window.hideTitle();
      add(spec.component(), BorderLayout.CENTER);
    }

    void clearHeader() {
      if (headerDrag != null) {
        headerDrag.setComponent(null);
        headerDrag = null;
      }
      if (spec.component() instanceof View3dPane preview) preview.dockOptions(null);
      if (spec.component() instanceof PaneChrome chrome) chrome.paneOptions(null);
    }

    @Override
    public String getPersistentID() {
      return spec.id();
    }

    @Override
    public String getTabText() {
      return spec.title();
    }

    @Override
    public Icon getIcon() {
      return spec.tabIcon().equals(spec.icon()) ? icon : Icons.get(spec.tabIcon());
    }

    @Override
    public boolean isClosable() {
      return spec.closable() || unpinned.getAsBoolean();
    }

    @Override
    public boolean isFloatingAllowed() {
      return spec.floatable();
    }

    @Override
    public boolean isMinMaxAllowed() {
      return true;
    }

    @Override
    public boolean isWrappableInScrollpane() {
      // Panes scroll their own content.
      return false;
    }
  }
}
