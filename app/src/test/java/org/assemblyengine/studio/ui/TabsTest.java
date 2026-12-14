package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.FlatClientProperties;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TabsTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void everyTabbedPaneGetsTheOneUnderlinedStyle(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var created = Tabs.create();
      var styled = Tabs.style(new JTabbedPane());
      for (var tabs : List.of(created, styled)) {
        tabs.addTab("Plan", new JLabel("a"));
        tabs.addTab("Material", new JLabel("b"));
        assertEquals(StudioTheme.font("ui-small"), tabs.getFont());
        assertEquals(JTabbedPane.TOP, tabs.getTabPlacement());
        assertEquals(
            FlatClientProperties.TABBED_PANE_TAB_TYPE_UNDERLINED,
            tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_TYPE));
        assertEquals(
            StudioTheme.px("header-height"),
            tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_HEIGHT));
        assertEquals(
            false, tabs.getClientProperty(FlatClientProperties.TABBED_PANE_SHOW_CONTENT_SEPARATOR));
        assertEquals(StudioTheme.color("surface-header"), tabs.getBackground());
      }
      assertEquals(
          created.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_INSETS),
          styled.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_INSETS));
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void compactPagesKeepDistinctNamedIconsWhenTheActiveLabelDoesNotFit(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var tabs = Tabs.create();
      tabs.addTab("Inspector", Icons.get("inspect"), new JLabel());
      tabs.addTab("Receipt", Icons.get("receipt"), new JLabel());
      tabs.addTab("Annotations", Icons.get("annotation"), new JLabel());
      tabs.setSelectedIndex(2);
      tabs.setSize(90, 300);
      Tabs.compactPages(tabs);
      Tabs.namePages(tabs);
      assertEquals(
          FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE_ICON_ONLY,
          tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE));
      assertEquals(
          "never", tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TABS_POPUP_POLICY));
      assertEquals("Annotations", tabs.getToolTipTextAt(2));
      assertEquals(
          "Receipt",
          tabs.getAccessibleContext()
              .getAccessibleChild(1)
              .getAccessibleContext()
              .getAccessibleName());
      assertFalse(tabs.getIconAt(1).equals(tabs.getIconAt(2)));
      tabs.setSize(175, 300);
      Tabs.compactPages(tabs);
      assertEquals(
          FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE_COMPACT,
          tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE));
      tabs.setSize(300, 300);
      Tabs.compactPages(tabs);
      tabs.doLayout();
      assertNull(tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE));
      for (int index = 0; index < tabs.getTabCount(); index++) {
        var bounds = tabs.getBoundsAt(index);
        assertTrue(bounds.x >= 0 && bounds.x + bounds.width <= tabs.getWidth());
        assertTrue(bounds.width > tabs.getIconAt(index).getIconWidth());
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aModeStripSelectsOneTabAndTellsTheListenerOnlyForUserPicks(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var picked = new ArrayList<Integer>();
      var strip = Tabs.strip(List.of("3D", "Top", "Side"), 0, picked::add);
      assertEquals(0, strip.selectedIndex());
      strip.tab(2).doClick();
      assertEquals(2, strip.selectedIndex());
      assertEquals(List.of(2), picked);
      strip.select(1);
      assertEquals(1, strip.selectedIndex());
      assertEquals(List.of(2), picked, "a change the view made itself is not a pick");
      assertFalse(strip.tab(0).isSelected());
      assertTrue(strip.tab(1).isSelected());
      var size = strip.getPreferredSize();
      strip.setSize(size);
      Layouts.settle(strip, size.width);
      assertEquals(StudioTheme.px("header-height"), strip.tab(0).getHeight());
      Layouts.paint(strip, "tabs-strip-" + theme.id());
    });
  }

  /// The dock hides the tab row of the preview and the editor, which draw their own headers. In the
  /// scroll layout the docking tabs use, nothing of the hidden row may sit over the page.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aHiddenTabRowLeavesNothingOverThePagesOwnHeader(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var tabs = Tabs.create();
      // As in a docking group, the layout policy is set before the page arrives.
      Tabs.namePages(tabs);
      var page = new javax.swing.JPanel(new java.awt.BorderLayout());
      page.add(new JLabel("3D"), java.awt.BorderLayout.NORTH);
      tabs.addTab("3D view", page);
      Tabs.namePages(tabs);
      Tabs.ownHeader(tabs, true);
      tabs.setSize(500, 400);
      tabs.doLayout();
      assertEquals(new java.awt.Rectangle(0, 0, 500, 400), page.getBounds());
      for (var child : tabs.getComponents()) {
        if (child == page || !child.isVisible()) continue;
        var bounds = child.getBounds();
        assertTrue(
            bounds.isEmpty() || !bounds.intersects(page.getBounds()),
            child.getClass().getName() + " covers the page at " + bounds);
      }

      tabs.addTab("Inspector", new JLabel("b"));
      Tabs.ownHeader(tabs, false);
      tabs.doLayout();
      assertEquals(StudioTheme.px("header-height"), tabs.getBoundsAt(0).height);
      assertEquals(StudioTheme.px("header-height"), page.getY());
    });
  }
}
