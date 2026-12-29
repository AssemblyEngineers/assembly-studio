package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import java.awt.Graphics;
import java.util.EnumMap;
import java.util.function.Consumer;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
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
import org.jspecify.annotations.Nullable;

/// The 3D view's single header row: a tab for each mode and the View options menu, which also
/// offers each mode, so a mode whose tab has no room stays reachable.
///
/// The row is decided whole at each layout. When the tabs do not fit, only the current mode's tab
/// stays. The profile tab is in the row only while [#profileTab] says a profile has something to
/// show, so a site with none has four modes.
///
/// Choosing a mode, a see-through setting or the render details only asks: the pane decides and
/// then calls [#show] or [#seeThrough] with what it did. The item for the selection is brought up
/// to date by the pane each time the menu opens.
final class ModeBar extends StudioPanel {
  private static final int PROFILE_TAB = ViewMode.PREVIEW_MODES.indexOf(ViewMode.PROFILE);

  private final Tabs.Strip tabs;
  private final JButton more =
      Buttons.quiet(Icons.get("more"), "View options", Buttons.Height.COMPACT);
  private final JCheckBoxMenuItem seeThrough = new JCheckBoxMenuItem("See through nearby terrain");
  private final JCheckBoxMenuItem toSelection = new JCheckBoxMenuItem("See through to selection");
  private final Selection selection;
  private final JCheckBoxMenuItem renderDetails = new JCheckBoxMenuItem("Render details");
  private final JCheckBoxMenuItem walk = new JCheckBoxMenuItem("Walk");
  // Says which navigation style is on, and shows only while walking, the one that is not the
  // default.
  private final JLabel walkingLabel = new JLabel("Walking");
  private final JPopupMenu options = new JPopupMenu();
  private final EnumMap<ViewMode, JRadioButtonMenuItem> modeItems = new EnumMap<>(ViewMode.class);
  private final ButtonGroup modeGroup = new ButtonGroup();
  private final JPopupMenu.Separator divider = new JPopupMenu.Separator();
  private final int gap = StudioTheme.px("space-4");
  private ViewMode mode = ViewMode.SCENE;
  private @Nullable Consumer<JPopupMenu> dockOptions;
  private @Nullable JComponent actions;

  /// The see-through item for the selected element, which only the pane can answer for.
  ///
  /// @param choose turns it on, off or to the selection
  /// @param sync sets the item's check, availability and reason, as the menu opens
  record Selection(Runnable choose, Consumer<JCheckBoxMenuItem> sync) {}

  /// @param choose asks for a mode, from its tab or the options menu
  /// @param chooseSeeThrough asks to turn see-through on or off
  /// @param selection asks to see through to the selected element
  /// @param showRenderDetails shows or hides the render card's details
  /// @param chooseWalk asks to start or stop walking
  ModeBar(
      Consumer<ViewMode> choose,
      Consumer<Boolean> chooseSeeThrough,
      Selection selection,
      Consumer<Boolean> showRenderDetails,
      Consumer<Boolean> chooseWalk) {
    super(null);
    this.selection = selection;
    tabs =
        Tabs.strip(
            ViewMode.PREVIEW_MODES.stream().map(ViewMode::label).toList(),
            0,
            index -> choose.accept(ViewMode.PREVIEW_MODES.get(index)));
    StudioTheme.bg(this, "surface-header");
    // A tab brings its own padding, so its word starts on the pane's content edge.
    int edge = PaneContent.inset() - StudioTheme.px("space-8");
    setBorder(Ui.pad(0, edge, 0, edge));
    labelTabs();
    seeThrough.addActionListener(event -> chooseSeeThrough.accept(seeThrough.isSelected()));
    seeThrough
        .getAccessibleContext()
        .setAccessibleDescription("Makes terrain near the camera target partly transparent.");
    toSelection.addActionListener(event -> selection.choose().run());
    walk.addActionListener(event -> chooseWalk.accept(walk.isSelected()));
    walk.getAccessibleContext()
        .setAccessibleDescription("Turns the camera about its eye, to look around inside.");
    walkingLabel.setName("previewWalking");
    walkingLabel.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(walkingLabel, "text-primary");
    walkingLabel.setVisible(false);
    add(walkingLabel);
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
    toSelection.setVisible(next == ViewMode.SCENE);
    walk.setVisible(next == ViewMode.SCENE);
    walkingLabel.setVisible(walk.isSelected() && next == ViewMode.SCENE);
    revalidate();
  }

  /// Shows which navigation style is on.
  void walking(boolean on) {
    walk.setSelected(on);
    walkingLabel.setVisible(on && mode == ViewMode.SCENE);
    revalidate();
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

  /// Puts the view's commands at the trailing end, before the options.
  void actions(JComponent strip) {
    if (actions != null) remove(actions);
    actions = strip;
    add(strip);
    revalidate();
  }

  /// Adds the dock's own options to the end of the menu.
  void dockOptions(@Nullable Consumer<JPopupMenu> populate) {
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
    options.add(walk);
    options.add(seeThrough);
    selection.sync().accept(toSelection);
    options.add(toSelection);
    var selected = modeItems.get(mode);
    if (selected != null) selected.setSelected(true);
    divider.setVisible(seeThrough.isVisible() || walk.isVisible());
    if (mode == ViewMode.RENDER) {
      options.addSeparator();
      options.add(renderDetails);
    }
    if (dockOptions != null) {
      options.addSeparator();
      dockOptions.accept(options);
    }
    options.show(more, 0, more.getHeight());
  }

  @Override
  protected void paintChildren(Graphics graphics) {
    super.paintChildren(graphics);
    Tabs.paintFocusUnderline(this, graphics);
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
    if (actions != null) {
      var size = actions.getPreferredSize();
      int x = Math.max(left, optionsX - size.width);
      actions.setBounds(x, (getHeight() - size.height) / 2, optionsX - x, size.height);
      optionsX = x;
    }
    int labelRight = optionsX;
    if (walkingLabel.isVisible()) {
      var labelSize = walkingLabel.getPreferredSize();
      int labelX = Math.max(left, optionsX - gap - labelSize.width);
      walkingLabel.setBounds(
          labelX, (getHeight() - labelSize.height) / 2, optionsX - gap - labelX, labelSize.height);
      labelRight = labelX;
    }
    int tabsSpace = Math.max(0, labelRight - left - gap);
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
}
