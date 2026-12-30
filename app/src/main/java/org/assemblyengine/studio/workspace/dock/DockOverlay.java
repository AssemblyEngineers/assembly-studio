package org.assemblyengine.studio.workspace.dock;

import static java.util.Objects.requireNonNull;

import com.formdev.flatlaf.util.UIScale;
import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioLayers;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Borrows pane contents without changing their docking registrations or saved layout.
public final class DockOverlay extends StudioLayers {
  private record Loan(PaneSpec pane, Container home, JPanel placeholder) {
    void restore() {
      if (home instanceof JTabbedPane tabs) {
        int index = tabs.indexOfComponent(placeholder);
        if (index >= 0) {
          tabs.setComponentAt(index, pane.component());
          tabs.setTitleAt(index, pane.title());
          Tabs.namePages(tabs);
        }
      } else {
        home.add(pane.component(), BorderLayout.CENTER);
        pane.component().setVisible(true);
      }
    }
  }

  private final JComponent workspace;
  private final Supplier<DockStripe> stripe;
  private final Consumer<PaneSpec> select;
  private final JPanel drawer = new StudioPanel(new BorderLayout());
  private final List<Loan> loans = new ArrayList<>();
  private final AWTEventListener outside = this::outsidePress;
  private final KeyEventDispatcher escape = this::escape;
  private List<PaneSpec> group = List.of();
  private Consumer<Boolean> beside = on -> {};
  private boolean besideShown;
  private @Nullable JTabbedPane tabs;
  private @Nullable JComponent focusHeader;

  DockOverlay(JComponent workspace, Supplier<DockStripe> stripe, Consumer<PaneSpec> select) {
    this.workspace = workspace;
    this.stripe = stripe;
    this.select = select;
    StudioTheme.bg(drawer, "surface-panel");
    drawer.setBorder(Ui.line(0, 0, 0, px("stroke-hairline")));
    drawer.setName("dockOverlay");
    drawer.setVisible(false);
    add(workspace, DEFAULT_LAYER);
    add(drawer, PALETTE_LAYER);
  }

  public static int px(String token) {
    return UIScale.scale(StudioTheme.px(token));
  }

  @Override
  public Dimension getPreferredSize() {
    return workspace.getPreferredSize();
  }

  @Override
  public void doLayout() {
    workspace.setBounds(0, 0, getWidth(), getHeight());
    drawer.setBounds(0, 0, Math.min(px("dock-overlay-width"), getWidth()), getHeight());
  }

  /// Plan is read beside the preview it describes, so while it is the folded pane the host makes
  /// the preview the whole width beside it and a press in the preview leaves it open.
  static boolean besidePreview(@Nullable PaneSpec pane) {
    return pane != null && pane.id().equals("plan");
  }

  void onBesidePreview(Consumer<Boolean> listener) {
    beside = listener;
  }

  int drawerWidth() {
    return drawer.isVisible() ? drawer.getWidth() : 0;
  }

  private void besideChanged() {
    boolean on = besidePreview(selected());
    if (on == besideShown) return;
    besideShown = on;
    beside.accept(on);
  }

  @Nullable PaneSpec selected() {
    if (group.isEmpty()) return null;
    return tabs == null ? group.getFirst() : group.get(tabs.getSelectedIndex());
  }

  void show(List<PaneSpec> panes, PaneSpec pane) {
    if (group.equals(panes)) {
      if (tabs != null) tabs.setSelectedIndex(group.indexOf(pane));
      return;
    }
    dismiss();
    group = panes;
    boolean site = group.stream().anyMatch(p -> p.id().equals("site"));
    var hide = Buttons.quiet(Icons.get("close"), "Hide pane", Buttons.Height.COMPACT);
    hide.addActionListener(e -> dismissToRail());
    if (group.size() > 1) {
      tabs = Tabs.create();
      tabs.putClientProperty(
          com.formdev.flatlaf.FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT, hide);
      drawer.add(tabs, BorderLayout.CENTER);
      focusHeader = tabs;
      Tabs.focusUnderline(tabs, false);
    } else {
      focusHeader = Ui.toolHeader(pane.title(), hide);
      drawer.add(focusHeader, BorderLayout.NORTH);
    }
    for (var spec : panes) {
      var content = spec.component();
      var home = content.getParent();
      var vacant = new StudioPanel();
      loans.add(new Loan(spec, home, vacant));
      if (home instanceof JTabbedPane dockTabs)
        dockTabs.setComponentAt(dockTabs.indexOfComponent(content), vacant);
      if (tabs != null)
        tabs.addTab(
            spec.title(),
            spec.region() == PaneRegion.CENTER ? null : Icons.get(spec.tabIcon()),
            content,
            spec.tabTooltip());
      else {
        drawer.add(content, BorderLayout.CENTER);
        content.setVisible(true);
      }
    }
    if (tabs != null) {
      tabs.setSelectedIndex(group.indexOf(pane));
      tabs.addChangeListener(event -> besideChanged());
      Tabs.namePages(tabs);
      // The folded task slot has the same six panes as the docked one, so it fits them the same
      // way: the selected label, with icons for the rest when they do not all fit.
      if (pane.region() != PaneRegion.CENTER) Tabs.compactPages(tabs);
    }
    stripe.get().setSelected(DockStripe.SHOW_SITE, site);
    drawer.getAccessibleContext().setAccessibleName(site ? "Site" : "Tool panes");
    drawer.setVisible(true);
    doLayout();
    drawer.revalidate();
    repaint();
    Toolkit.getDefaultToolkit().addAWTEventListener(outside, AWTEvent.MOUSE_EVENT_MASK);
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(escape);
    besideChanged();
  }

  void titleChanged(PaneSpec spec) {
    if (tabs != null && group.contains(spec)) {
      tabs.setTitleAt(group.indexOf(spec), spec.title());
      Tabs.namePages(tabs);
    }
  }

  @Nullable String paneOf(@Nullable Component component) {
    if (component == null || !SwingUtilities.isDescendingFrom(component, drawer)) return null;
    var selected = selected();
    return selected == null ? null : selected.id();
  }

  @Nullable JComponent focusHeader() {
    return focusHeader;
  }

  private void outsidePress(AWTEvent event) {
    if (!(event instanceof MouseEvent press) || press.getID() != MouseEvent.MOUSE_PRESSED) return;
    var source = press.getComponent();
    if (SwingUtilities.getWindowAncestor(source) != SwingUtilities.getWindowAncestor(this)
        || SwingUtilities.isDescendingFrom(source, drawer)
        || SwingUtilities.isDescendingFrom(source, stripe.get())
        || SwingUtilities.getAncestorOfClass(JPopupMenu.class, source) != null
        || besideShown) return;
    dismiss();
  }

  // A focused tree or editor handles Escape before Swing considers ancestor or window bindings.
  public boolean escape(KeyEvent event) {
    if (group.isEmpty()
        || event.getID() != KeyEvent.KEY_PRESSED
        || event.getKeyCode() != KeyEvent.VK_ESCAPE
        || SwingUtilities.getWindowAncestor(event.getComponent())
            != SwingUtilities.getWindowAncestor(this)
        || MenuSelectionManager.defaultManager().getSelectedPath().length != 0) return false;
    dismissToRail();
    return true;
  }

  private void dismissToRail() {
    var pane = selected();
    dismiss();
    if (pane != null
        && (pane.region() != PaneRegion.LEFT || !stripe.get().focus(pane.viewAction())))
      DockHost.focusIn(workspace);
  }

  void dismiss() {
    if (group.isEmpty()) return;
    // The group has panes here, so one of them is selected.
    var selected = requireNonNull(selected());
    group = List.of();
    Toolkit.getDefaultToolkit().removeAWTEventListener(outside);
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(escape);
    drawer.setVisible(false);
    drawer.removeAll();
    for (var loan : loans) loan.restore();
    loans.clear();
    tabs = null;
    focusHeader = null;
    besideChanged();
    stripe.get().setSelected(DockStripe.SHOW_SITE, false);
    select.accept(selected);
    repaint();
  }
}
