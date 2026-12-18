package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Timeout(30)
class ExtensionScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void panesToolbarOverflowAndInspectorUseTheRealRegistries(Theme theme) throws Exception {
    var opened = ExtensionUiFixture.open(temporary, theme);
    var view = opened.view();
    ModuleContext extra =
        ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.inspection"));
    try {
      var toolbar =
          ExtensionUiFixture.edt(() -> {
            var label = new JLabel("Ready to inspect");
            label.setForeground(extra.tokens().color("text-primary"));
            label.setFont(extra.tokens().type("ui-body"));
            extra.action(
                new Contributions.Action(
                    "inspect",
                    "Inspect extension data",
                    "Inspect the selected element.",
                    Optional.of("inspect"),
                    Optional.empty(),
                    Optional::empty,
                    () -> label.setText("Inspection requested")));
            extra.toolbar(
                new Contributions.ToolbarGroup("tools", "Inspection tools", List.of("inspect")));
            var details = Ui.column(StudioTheme.px("space-6"), label);
            for (String text :
                List.of("Cut and fill", "Fitted elements", "Saved solution", "Cut", "Fill")) {
              details.add(Ui.label(text, "text-secondary"));
            }
            var last = Ui.label("Solution complete", "text-secondary");
            last.setName("inspection-complete");
            details.add(last);
            extra.inspector(
                new Contributions.InspectorSection("details", "Inspection status", () -> details));
            return view.workspaceToolbar();
          });
      Component pane =
          ExtensionUiFixture.edt(
              () -> view.extensionPanes().find("extension.fixture.test.status").component());
      assertNotNull(
          ExtensionUiFixture.edt(() -> ExtensionUiFixture.named(pane, "fixture.test.status")));
      ReviewScreenshotTest.shoot("extension-pane", theme, pane, new Dimension(420, 220));
      var inspector = view.elementInspector();
      var size = new Dimension(500, 300);
      ReviewScreenshotTest.shoot("extension-inspector", theme, inspector, size);
      ExtensionUiFixture.edt(() -> {
        var empty = find(inspector, EmptyState.class);
        var action = find(empty, JButton.class);
        var activity = (JLabel) ExtensionUiFixture.named(inspector, "fixture.test.activity");
        var last = (JLabel) ExtensionUiFixture.named(inspector, "inspection-complete");
        var scroll =
            assertInstanceOf(
                JScrollPane.class, SwingUtilities.getAncestorOfClass(JScrollPane.class, activity));
        assertSame(scroll, SwingUtilities.getAncestorOfClass(JScrollPane.class, action));
        assertTrue(scroll.getVerticalScrollBar().isVisible());
        assertEquals("Choose engine…", action.getText());
        assertFullyVisible(action, inspector);
        assertTrue(
            SwingUtilities.convertPoint(activity, 0, 0, action).y > action.getHeight(),
            "The extension follows the full empty state");
        assertTrue(visibleBounds(last, inspector).isEmpty());
        scroll.getVerticalScrollBar().setValue(scroll.getVerticalScrollBar().getMaximum());
        assertFullyVisible(last, inspector);
        return null;
      });
      ReviewScreenshotTest.shoot(
          "extension-toolbar",
          theme,
          toolbar,
          new Dimension(1440, toolbar.getPreferredSize().height));
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void lateModuleToolLeavesAllFourModesVisibleAtDockWidth() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    try {
      ExtensionUiFixture.edt(() -> {
        var preview = view.view3dPane();
        preview.setSize(500, 480);
        layoutTree(preview);
        assertFullModeRow(preview);
        var module = view.extensionSession().loadedModules().getFirst().context();
        try (var tool =
            module.tool(
                new Viewport.Tool(
                    "reshape",
                    "Reshape",
                    "Edit the selected shape.",
                    "area",
                    "reshape",
                    "reshape",
                    java.util.Optional::empty,
                    true))) {
          assertNotNull(tool);
          assertTrue(view.siteActions().has("extension.fixture.test.action.reshape"));
          layoutTree(preview);
          assertFullModeRow(preview);
        }
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void toolRailReflectsActiveToolsAfterWorkspaceAvailabilityChanges() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var active = new AtomicBoolean();
    try {
      ExtensionUiFixture.edt(() -> {
        String id = "extension.fixture.test.action.rail-state-probe";
        view.siteActions().register(SiteActions.SiteAction.of(id, "Rail state probe", () -> {}));
        var toolbar = view.workspaceToolbar();
        toolbar.extensionGroups(
            List.of(
                new WorkspaceToolbar.ExtensionGroup(
                    "fixture.rail-state-probe",
                    "Fixture state probe",
                    List.of(
                        new ExtensionCommand(
                            id,
                            "Rail state probe",
                            "A test command whose active state changes.",
                            "cursor",
                            null,
                            active::get)))));
        var button = findToggle(toolbar.previewTools(), "Rail state probe");
        assertNotNull(button);
        assertFalse(button.isSelected());
        active.set(true);
        view.refreshExtensionAvailability();
        button = findToggle(toolbar.previewTools(), "Rail state probe");
        assertNotNull(button);
        assertTrue(button.isSelected());
        active.set(false);
        view.refreshExtensionAvailability();
        button = findToggle(toolbar.previewTools(), "Rail state probe");
        assertNotNull(button);
        assertFalse(button.isSelected());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static JToggleButton findToggle(Component component, String name) {
    if (component instanceof JToggleButton button
        && name.equals(button.getAccessibleContext().getAccessibleName())) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findToggle(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void assertFullModeRow(JComponent preview) {
    var modes = find(preview, Tabs.Strip.class);
    var tabs = Arrays.stream(modes.getComponents()).map(JToggleButton.class::cast).toList();
    assertEquals(
        List.of("3D", "Top", "Side", "Render"), tabs.stream().map(JToggleButton::getText).toList());
    tabs.forEach(tab -> assertFullyVisible(tab, preview));
  }

  private static void assertFullyVisible(JComponent component, JComponent root) {
    assertTrue(component.getWidth() >= component.getPreferredSize().width);
    assertTrue(component.getHeight() >= component.getPreferredSize().height);
    assertEquals(component.getSize(), visibleBounds(component, root).getSize());
  }

  private static Rectangle visibleBounds(JComponent component, JComponent root) {
    var visible = new Rectangle(component.getSize());
    for (Component child = component; child != root; child = child.getParent()) {
      if (!child.isVisible()) return new Rectangle();
      var parent = child.getParent();
      assertNotNull(parent, "The component must be inside the layout root");
      visible.translate(child.getX(), child.getY());
      visible = visible.intersection(new Rectangle(parent.getSize()));
    }
    return visible;
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layoutTree(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) layoutTree(child);
    }
  }
}
