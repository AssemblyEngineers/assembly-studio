package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.ItemEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.JToggleButton;
import javax.swing.UIManager;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The one underlined tab style, for the dock's tabs, the tabs inside a pane and a row of modes.
///
/// A tab row is `header-height` tall, in the small interface font, on the header surface, with the
/// selected tab underlined in the accent and no separators or content frame. A tabbed pane is
/// created here or styled here; a row of modes with no content of its own is a [#strip].
public final class Tabs {
  private Tabs() {}

  private static final Object PANE_FOCUS = new Object();

  /// Marks the whole pane header, independently of its selected tab.
  public static void focusUnderline(JComponent header, boolean focused) {
    header.putClientProperty(PANE_FOCUS, focused);
    if (header instanceof JTabbedPane tabs) {
      int stroke = StudioTheme.px("stroke-focus");
      boolean hidden =
          Boolean.TRUE.equals(
              tabs.getClientProperty(FlatClientProperties.TABBED_PANE_HIDE_TAB_AREA_WITH_ONE_TAB));
      tabs.putClientProperty(
          FlatClientProperties.TABBED_PANE_TAB_HEIGHT,
          hidden ? 0 : StudioTheme.px("header-height") - stroke);
      tabs.putClientProperty(FlatClientProperties.TABBED_PANE_SHOW_CONTENT_SEPARATOR, true);
      tabs.putClientProperty(
          FlatClientProperties.STYLE,
          Map.of(
              "inactiveUnderlineColor", UIManager.getColor("TabbedPane.underlineColor"),
              "contentSeparatorHeight", stroke,
              "contentAreaColor", StudioTheme.color(focused ? "accent" : "transparent")));
    }
    header.repaint();
  }

  /// A header without Swing's tab separator draws its focus mark after its children.
  public static void paintFocusUnderline(JComponent header, Graphics graphics) {
    if (!Boolean.TRUE.equals(header.getClientProperty(PANE_FOCUS))) return;
    int height = UIScale.scale(StudioTheme.px("stroke-focus"));
    graphics.setColor(StudioTheme.color("accent"));
    graphics.fillRect(0, header.getHeight() - height, header.getWidth(), height);
  }

  /// A tabbed pane in the one tab style.
  public static JTabbedPane create() {
    return style(new JTabbedPane());
  }

  /// Gives a tabbed pane the one tab style, such as the panes a docking library creates itself.
  ///
  /// @return the same pane, for chaining
  public static <T extends JTabbedPane> T style(T tabs) {
    tabs.setTabPlacement(JTabbedPane.TOP);
    tabs.setFont(StudioTheme.font("ui-small"));
    StudioTheme.bg(tabs, "surface-header");
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_TYPE,
        FlatClientProperties.TABBED_PANE_TAB_TYPE_UNDERLINED);
    tabs.putClientProperty(
        FlatClientProperties.STYLE, "inactiveUnderlineColor: $TabbedPane.underlineColor");
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_HEIGHT, StudioTheme.px("header-height"));
    tabs.putClientProperty(FlatClientProperties.TABBED_PANE_SHOW_CONTENT_SEPARATOR, false);
    tabs.putClientProperty("JTabbedPane.showTabSeparators", false);
    tabs.putClientProperty(FlatClientProperties.TABBED_PANE_HAS_FULL_BORDER, false);
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_AREA_INSETS, new Insets(0, 0, 0, 0));
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_INSETS,
        new Insets(0, StudioTheme.px("space-8"), 0, StudioTheme.px("space-8")));
    return tabs;
  }

  /// Hides the tab row of a pane whose one page draws its own header, or shows it again.
  ///
  /// FlatLaf's scroll layout still gives a hidden row the tab height and lays its tab viewport out
  /// at the top left, over the page, where it covers the start of the page's own header. A zero tab
  /// height leaves the hidden row no room at all.
  public static void ownHeader(JTabbedPane tabs, boolean own) {
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_HIDE_TAB_AREA_WITH_ONE_TAB, own ? Boolean.TRUE : null);
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_HEIGHT, own ? 0 : StudioTheme.px("header-height"));
  }

  /// Names the tabs themselves, including when a right-column tab shows only its icon.
  public static void namePages(JTabbedPane tabs) {
    tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
    tabs.getAccessibleContext().setAccessibleName("Workspace panes");
    for (int index = 0; index < tabs.getTabCount(); index++) {
      String title = tabs.getTitleAt(index);
      if (tabs.getToolTipTextAt(index) == null) tabs.setToolTipTextAt(index, title);
      var child = tabs.getAccessibleContext().getAccessibleChild(index);
      if (child != null) child.getAccessibleContext().setAccessibleName(title);
    }
  }

  /// Fits labels and icons first, then keeps the selected label before falling back to icons.
  public static void compactPages(JTabbedPane tabs) {
    if (Boolean.TRUE.equals(tabs.getClientProperty(CompactPages.class))) {
      updateCompactPages(tabs);
      return;
    }
    tabs.putClientProperty(CompactPages.class, true);
    tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
    tabs.putClientProperty(FlatClientProperties.TABBED_PANE_MINIMUM_TAB_WIDTH, 0);
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_INSETS,
        new Insets(0, StudioTheme.px("space-4"), 0, StudioTheme.px("space-4")));
    tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TABS_POPUP_POLICY, "never");
    tabs.putClientProperty(FlatClientProperties.TABBED_PANE_SCROLL_BUTTONS_POLICY, "never");
    tabs.addChangeListener(event -> updateCompactPages(tabs));
    tabs.addComponentListener(new CompactPages());
    updateCompactPages(tabs);
  }

  private static final class CompactPages extends ComponentAdapter {
    @Override
    public void componentResized(ComponentEvent event) {
      updateCompactPages((JTabbedPane) event.getComponent());
    }
  }

  private static void updateCompactPages(JTabbedPane tabs) {
    int required = tabs.getInsets().left + tabs.getInsets().right;
    for (String key :
        List.of(
            FlatClientProperties.TABBED_PANE_LEADING_COMPONENT,
            FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT)) {
      if (tabs.getClientProperty(key) instanceof JComponent component && component.isVisible()) {
        required += component.getPreferredSize().width;
      }
    }
    int fullWidth = required;
    var metrics = tabs.getFontMetrics(tabs.getFont());
    int inset = UIScale.scale(StudioTheme.px("space-4"));
    for (int index = 0; index < tabs.getTabCount(); index++) {
      var icon = tabs.getIconAt(index);
      required += 2 * inset + (icon == null ? 0 : icon.getIconWidth());
      fullWidth += 2 * inset + metrics.stringWidth(tabs.getTitleAt(index));
      if (icon != null) fullWidth += icon.getIconWidth() + inset;
    }
    int selected = tabs.getSelectedIndex();
    int width = tabs.getWidth();
    if (selected >= 0) {
      required += metrics.stringWidth(tabs.getTitleAt(selected)) + inset;
    }
    tabs.putClientProperty(
        FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE,
        width >= fullWidth
            ? null
            : width > 0 && width < required
                ? FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE_ICON_ONLY
                : FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE_COMPACT);
  }

  /// A row of tabs that choose between modes of one view, with nothing under them to switch.
  ///
  /// @param labels the tab texts, in order
  /// @param selected the index selected at first
  /// @param onSelect told the index whenever the builder picks a tab
  public static Strip strip(List<String> labels, int selected, IntConsumer onSelect) {
    return new Strip(labels, selected, onSelect);
  }

  /// A row of underlined tabs. See [Tabs#strip].
  ///
  /// The strip draws the underline itself, so a new selection slides it from the tab it was under
  /// rather than moving it in one jump.
  public static final class Strip extends StudioPanel {
    private final List<JToggleButton> tabs = new ArrayList<>();
    private final IntConsumer onSelect;
    private final Motion.Value slide = new Motion.Value(this, Motion.STANDARD, 1f);
    private @Nullable Rectangle from;
    private @Nullable JToggleButton underlined;
    private boolean quiet;

    private Strip(List<String> labels, int selected, IntConsumer onSelect) {
      super(new FlowLayout(FlowLayout.LEADING, 0, 0));
      this.onSelect = onSelect;
      setOpaque(false);
      var group = new ButtonGroup();
      for (int index = 0; index < labels.size(); index++) {
        int at = index;
        var tab = Buttons.tab(labels.get(index));
        // FlatLaf would draw each tab's own underline in one jump; the strip draws one that moves.
        tab.putClientProperty(FlatClientProperties.TAB_BUTTON_UNDERLINE_HEIGHT, 0);
        tab.setSelected(index == selected);
        if (index == selected) underlined = tab;
        tab.addItemListener(event -> {
          if (event.getStateChange() == ItemEvent.SELECTED) underline(tab);
        });
        tab.addActionListener(event -> {
          if (!quiet) {
            onSelect.accept(at);
          }
        });
        group.add(tab);
        tabs.add(tab);
        add(tab);
      }
    }

    private void underline(JToggleButton tab) {
      // The group has already cleared the old tab, so its place comes from the last drawn state.
      from = underlined == null ? null : sliding(underlined);
      underlined = tab;
      slide.jump(0f);
      slide.animateTo(1f);
      repaint();
    }

    /// Where the underline is drawn now, between the tab it left and the one it is moving to.
    private @Nullable Rectangle underlineBounds() {
      if (underlined == null || !underlined.isSelected()) return null;
      return sliding(underlined);
    }

    private Rectangle sliding(JToggleButton tab) {
      var to = tab.getBounds();
      float progress = slide.get();
      if (from == null || progress >= 1f) return to;
      return new Rectangle(
          Math.round(from.x + (to.x - from.x) * progress),
          to.y,
          Math.round(from.width + (to.width - from.width) * progress),
          to.height);
    }

    @Override
    protected void paintChildren(Graphics graphics) {
      super.paintChildren(graphics);
      var tab = underlined;
      var bounds = underlineBounds();
      if (tab == null || bounds == null || bounds.width <= 0) return;
      int thickness = UIScale.scale(StudioTheme.px("stroke-selection"));
      graphics.setColor(StudioTheme.color(tab.isEnabled() ? "accent" : "border-control"));
      graphics.fillRect(bounds.x, bounds.y + bounds.height - thickness, bounds.width, thickness);
    }

    /// The tab at an index.
    public JToggleButton tab(int index) {
      return tabs.get(index);
    }

    /// The selected index, or -1.
    public int selectedIndex() {
      for (int index = 0; index < tabs.size(); index++) {
        if (tabs.get(index).isSelected()) {
          return index;
        }
      }
      return -1;
    }

    /// Selects a tab without telling the listener, for a view that changed mode on its own.
    public void select(int index) {
      quiet = true;
      try {
        tabs.get(index).setSelected(true);
      } finally {
        quiet = false;
      }
    }
  }
}
