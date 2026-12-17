package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.util.EnumMap;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;

/// The 3D view's single header row: a tab for each mode, a tool's controls at the right and the
/// View options menu, which offers whatever the row has no room for.
///
/// The row is decided whole at each layout. A tool's controls give way first, the last one first,
/// and each control that leaves the row is offered in the menu until it fits again. When the tabs
/// still do not fit, only the current mode's tab stays. The profile tab is in the row only while
/// [#profileTab] says a profile has something to show, so a site with none has four modes.
///
/// Choosing a mode, the see-through setting or the render details only asks: the pane decides and
/// then calls [#show] or [#seeThrough] with what it did.
final class ModeBar extends StudioPanel {
  private static final int PROFILE_TAB = ViewMode.PREVIEW_MODES.indexOf(ViewMode.PROFILE);

  private final Tabs.Strip tabs;
  private final JButton more =
      Buttons.quiet(Icons.get("more"), "View options", Buttons.Height.COMPACT);
  private final JCheckBoxMenuItem seeThrough = new JCheckBoxMenuItem("See through nearby terrain");
  private final JCheckBoxMenuItem renderDetails = new JCheckBoxMenuItem("Render details");
  private final JPopupMenu options = new JPopupMenu();
  private final EnumMap<ViewMode, JRadioButtonMenuItem> modeItems = new EnumMap<>(ViewMode.class);
  private final ButtonGroup modeGroup = new ButtonGroup();
  private final JPopupMenu.Separator divider = new JPopupMenu.Separator();
  private final int gap = StudioTheme.px("space-4");
  private ViewMode mode = ViewMode.SCENE;
  private JComponent controls;
  private Consumer<JPopupMenu> dockOptions;
  // Tool controls from this index on do not fit and are offered in the options menu instead.
  private int overflowFrom = Integer.MAX_VALUE;

  /// @param choose asks for a mode, from its tab or the options menu
  /// @param chooseSeeThrough asks to turn see-through on or off
  /// @param showRenderDetails shows or hides the render card's details
  ModeBar(
      Consumer<ViewMode> choose,
      Consumer<Boolean> chooseSeeThrough,
      Consumer<Boolean> showRenderDetails) {
    super(null);
    tabs =
        Tabs.strip(
            ViewMode.PREVIEW_MODES.stream().map(ViewMode::label).toList(),
            0,
            index -> choose.accept(ViewMode.PREVIEW_MODES.get(index)));
    StudioTheme.bg(this, "surface-header");
    int inset = PaneContent.inset();
    setBorder(Ui.pad(0, inset, 0, inset));
    labelTabs();
    seeThrough.addActionListener(event -> chooseSeeThrough.accept(seeThrough.isSelected()));
    seeThrough
        .getAccessibleContext()
        .setAccessibleDescription("Makes terrain near the camera target partly transparent.");
    renderDetails.addActionListener(event -> showRenderDetails.accept(renderDetails.isSelected()));
    more.setName("previewOptions");
    more.setFocusable(true);
    for (var each : ViewMode.PREVIEW_MODES) {
      var item = new JRadioButtonMenuItem(each.label());
      item.addActionListener(event -> choose.accept(each));
      modeGroup.add(item);
      modeItems.put(each, item);
    }
    more.addActionListener(event -> showOptions());
    tabs.setLayout(null);
    add(tabs);
    add(more);
  }

  private void labelTabs() {
    tabs.getAccessibleContext().setAccessibleName("Preview modes");
    for (int index = 0; index < ViewMode.PREVIEW_MODES.size(); index++) {
      var previewMode = ViewMode.PREVIEW_MODES.get(index);
      var tab = tabs.tab(index);
      if (previewMode == ViewMode.RENDER) tab.setRequestFocusEnabled(false);
      tab.getAccessibleContext().setAccessibleName(previewMode.label());
      tab.setIcon(Icons.get(previewMode.icon(), StudioTheme.px("icon-sm"), "text-secondary"));
      tab.setIconTextGap(StudioTheme.px("space-4"));
      String keys = Actions.get(previewMode.actionId()).keyText();
      tab.setToolTipText(previewMode.description() + (keys.isEmpty() ? "" : " (" + keys + ")"));
    }
  }

  /// The tabs, where a dock can recognize a drag of the pane.
  JComponent tabs() {
    return tabs;
  }

  /// Selects the tab of `next`, or none when it has no tab in the row, and offers see-through only
  /// in the 3D mode.
  void show(ViewMode next) {
    mode = next;
    int selected = ViewMode.PREVIEW_MODES.indexOf(next);
    if (selected >= 0 && showsTab(next)) tabs.select(selected);
    else tabs.tab(0).getModel().getGroup().clearSelection();
    tabs.revalidate();
    seeThrough.setVisible(next == ViewMode.SCENE);
  }

  void seeThrough(boolean on) {
    seeThrough.setSelected(on);
  }

  /// Puts the profile tab in the row or takes it out.
  void profileTab(boolean show) {
    var tab = tabs.tab(PROFILE_TAB);
    boolean mounted = tab.getParent() == tabs;
    if (show && !mounted) {
      tabs.add(tab);
      if (mode == ViewMode.PROFILE) tabs.select(PROFILE_TAB);
    } else if (!show && mounted) {
      if (tab.isSelected()) tab.getModel().getGroup().clearSelection();
      tabs.remove(tab);
    }
  }

  /// Puts a tool's controls at the right of the row, in place of any earlier ones.
  void controls(JComponent next) {
    if (controls != null) remove(controls);
    controls = next;
    add(next);
    revalidate();
    repaint();
  }

  /// Adds the dock's own options to the end of the menu.
  void dockOptions(Consumer<JPopupMenu> populate) {
    dockOptions = populate;
  }

  private boolean showsTab(ViewMode candidate) {
    return candidate != ViewMode.PROFILE || tabs.tab(PROFILE_TAB).getParent() == tabs;
  }

  // The menu is filled afresh each time, as the mode, the profile tab and the room in the row
  // change.
  private void showOptions() {
    modeGroup.clearSelection();
    options.removeAll();
    modeItems.forEach((choice, item) -> {
      if (showsTab(choice)) options.add(item);
    });
    options.add(divider);
    options.add(seeThrough);
    var selected = modeItems.get(mode);
    if (selected != null) selected.setSelected(true);
    divider.setVisible(seeThrough.isVisible());
    if (mode == ViewMode.RENDER) {
      options.addSeparator();
      options.add(renderDetails);
    }
    if (controls != null && overflowFrom < controlParts()) {
      options.addSeparator();
      if (controls.getComponentCount() == 0) addOverflowControls(options, controls);
      for (int i = overflowFrom; i < controls.getComponentCount(); i++)
        addOverflowControls(options, controls.getComponent(i));
    }
    if (dockOptions != null) {
      options.addSeparator();
      dockOptions.accept(options);
    }
    options.show(more, 0, more.getHeight());
  }

  private static void addOverflowControls(JPopupMenu menu, Component component) {
    if (component instanceof AbstractButton button) {
      var item = new JMenuItem(button.getText(), button.getIcon());
      item.setEnabled(button.isEnabled());
      item.setToolTipText(button.getToolTipText());
      item.addActionListener(event -> button.doClick());
      menu.add(item);
    } else if (component instanceof Container container) {
      for (var child : container.getComponents())
        if (child.isVisible()) addOverflowControls(menu, child);
    }
  }

  @Override
  protected void paintChildren(Graphics graphics) {
    super.paintChildren(graphics);
    Tabs.paintFocusUnderline(this, graphics);
  }

  /// The controls move to the options menu one child at a time; a single control moves whole.
  private int controlParts() {
    return Math.max(1, controls.getComponentCount());
  }

  // The width the controls' flow layout gives its first `count` children, which keeps the tool
  // menu in the header after later controls no longer fit.
  private int controlsWidth(int count) {
    if (controls.getComponentCount() == 0) return controls.getPreferredSize().width;
    int hgap = controls.getLayout() instanceof FlowLayout flow ? flow.getHgap() : 0;
    var insets = controls.getInsets();
    int width = insets.left + insets.right + 2 * hgap;
    for (int i = 0; i < count; i++)
      width += controls.getComponent(i).getPreferredSize().width + (i > 0 ? hgap : 0);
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
        tabsWidth += tabs.tab(i).getPreferredSize().width;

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
    if (controls != null) tabsSpace -= layoutControls(tabsWidth, tabsSpace, optionsX);

    tabs.setBounds(left, 0, tabsSpace, getHeight());
    boolean showAll = tabsWidth <= tabsSpace;
    int x = 0;
    for (int i = 0; i < count; i++) {
      var tab = tabs.tab(i);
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

  // Shows as many of the controls as fit beside the tabs, and returns the width they take.
  private int layoutControls(int tabsWidth, int tabsSpace, int optionsX) {
    int shown = controlParts();
    while (shown > 0 && tabsWidth + controlsWidth(shown) > tabsSpace) shown--;
    overflowFrom = shown;
    for (int i = 0; i < controls.getComponentCount(); i++)
      controls.getComponent(i).setVisible(i < shown);
    controls.setVisible(shown > 0);
    if (shown == 0) return 0;
    int width = controlsWidth(shown);
    int height = controls.getPreferredSize().height;
    controls.setBounds(optionsX - width, (getHeight() - height) / 2, width, height);
    return width;
  }
}
