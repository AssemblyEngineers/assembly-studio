package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.DockArea;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.DockOverlay;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DynamicPaneTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void kitPanesWithoutViewActionsHaveIndependentRailButtons() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      for (var name : List.of("Stone", "Timber")) {
        registry.register(
            new PaneSpec(
                name, name, "folder", PaneRegion.LEFT, 1, true, false, null, new FocusPanel()));
      }
      try (var context = new Context(registry)) {
        var area = new DockArea(registry, context);
        context.host = area;
        try {
          var stone = button(area, "Stone");
          var timber = button(area, "Timber");
          stone.doClick(0);
          assertTrue(stone.isSelected());
          assertFalse(timber.isSelected());
          timber.doClick(0);
          assertFalse(stone.isSelected());
          assertTrue(timber.isSelected());
        } finally {
          area.dispose();
        }
      }
    });
  }

  @ParameterizedTest
  @EnumSource(PaneRegion.class)
  void latePaneMountsCanBeShownAndLeavesNoStripeOrContentBehind(PaneRegion region)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var context = new Context(registry);
      var area = new DockArea(registry, context);
      context.host = area;
      try {
        area.setSize(1400, 900);
        layoutTree(area);
        var spec = extension(region, "one");
        registry.register(spec);
        assertTrue(SwingUtilities.isDescendingFrom(spec.component(), area));
        assertEquals(region != PaneRegion.BOTTOM, area.isOpen(spec.id()));
        assertSame(spec, registry.inRegion(region).getLast());
        assertTrue(registry.viewActions().contains(spec.viewAction()));
        var button = button(area, spec.title());
        // Task panes and drawer tabs both have a rail button.
        if (region == PaneRegion.LEFT || region == PaneRegion.BOTTOM) {
          assertNotNull(button);
          button.doClick();
        } else {
          assertNull(button);
          context.run(spec.viewAction());
        }
        assertEquals(List.of(spec.viewAction()), context.ran);
        assertSame(
            spec.component(), ((JTabbedPane) spec.component().getParent()).getSelectedComponent());
        assertTrue(((FocusPanel) spec.component()).focusRequests > 0);
        DockAreaTest.assertTabNames((JTabbedPane) spec.component().getParent());

        assertTrue(registry.remove(spec.id()));
        assertFalse(registry.remove(spec.id()));
        assertNull(spec.component().getParent());
        assertNull(registry.find(spec.id()));
        assertFalse(area.isOpen(spec.id()));
        assertNull(button(area, spec.title()));
        assertFalse(registry.viewActions().contains(spec.viewAction()));
        assertFalse(
            registry.stripeEntries().stream()
                .anyMatch(entry -> spec.viewAction().equals(entry.viewAction())));
        assertEquals("editor", registry.defaultLayout().center().getFirst().id());
        area.resetLayout();
        layoutTree(area);
        assertTrue(area.toggleBottom());
        area.revealPreview();
        assertFalse(area.bottomExpanded());
        area.toggleLeft();
        area.showPane("site");
        assertTrue(registry.find("site").component().isVisible());
        assertTrue(registry.find("editor").component().getWidth() > 0);
        assertTrue(registry.find("view3d").component().getWidth() > 0);
      } finally {
        area.dispose();
        context.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(PaneRegion.class)
  void rebuildingOneRegionPreservesSelectedPaneUserTextAndWorkspaceDividers(PaneRegion region)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var context = new Context(registry);
      var first = extension(region, "first");
      registry.register(first);
      var area = new DockArea(registry, context);
      context.host = area;
      try {
        area.setSize(1600, 900);
        layoutTree(area);
        area.showPane(first.id());
        var field = ((FocusPanel) first.component()).field;
        field.setText("Unsaved extension input");
        var workspace =
            (DockOverlay) ((BorderLayout) area.getLayout()).getLayoutComponent(BorderLayout.CENTER);
        var outer =
            java.util.Arrays.stream(workspace.getComponents())
                .filter(JSplitPane.class::isInstance)
                .map(JSplitPane.class::cast)
                .findFirst()
                .orElseThrow();
        var inner = (JSplitPane) outer.getRightComponent();
        var center = (JSplitPane) inner.getLeftComponent();
        var preview = assertInstanceOf(JSplitPane.class, center.getTopComponent());
        outer.setDividerLocation(250);
        inner.setDividerLocation(950);
        center.setDividerLocation(540);
        preview.setDividerLocation(390);
        var sizes = area.sizes();
        var second = extension(region, "second");
        registry.register(second);
        assertSame(
            first.component(),
            ((JTabbedPane) first.component().getParent()).getSelectedComponent());
        assertEquals("Unsaved extension input", field.getText());
        assertEquals(250, outer.getDividerLocation());
        assertEquals(950, inner.getDividerLocation());
        assertEquals(540, center.getDividerLocation());
        assertEquals(390, preview.getDividerLocation());
        assertEquals(sizes, area.sizes());
        DockAreaTest.assertTabNames((JTabbedPane) first.component().getParent());
        registry.remove(second.id());
        assertSame(
            first.component(),
            ((JTabbedPane) first.component().getParent()).getSelectedComponent());
        assertEquals("Unsaved extension input", field.getText());
        assertEquals(250, outer.getDividerLocation());
        assertEquals(950, inner.getDividerLocation());
        assertEquals(540, center.getDividerLocation());
        assertEquals(390, preview.getDividerLocation());
        assertEquals(sizes, area.sizes());
        registry.remove(first.id());
      } finally {
        area.dispose();
        context.close();
      }
    });
  }

  @Test
  void stackedPaneRemovalPreservesOtherPanesAndDisposedHostDoesNotMountNewPanes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var context = new Context(registry);
      var area = new DockArea(registry, context);
      context.host = area;
      try {
        var first = extension(PaneRegion.RIGHT, "stacked");
        registry.register(first);
        var preview = registry.find("view3d").component();
        assertTrue(SwingUtilities.isDescendingFrom(first.component(), area));
        registry.remove(first.id());
        assertNull(first.component().getParent());
        assertTrue(SwingUtilities.isDescendingFrom(preview, area));
        area.dispose();
        area.dispose();
        var late = extension(PaneRegion.CENTER, "after-close");
        registry.register(late);
        assertNull(late.component().getParent());
        assertNull(button(area, late.title()));
      } finally {
        area.dispose();
        context.close();
      }
    });
  }

  @Test
  void selectedRightTabCanLeaveWithoutHidingItsRemainingStackSlot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var context = new Context(registry);
      var area = new DockArea(registry, context);
      context.host = area;
      try {
        var extension = extension(PaneRegion.RIGHT, "selected");
        registry.register(extension);
        area.toggleBottom();
        area.showPane(extension.id());
        assertFalse(area.bottomExpanded());
        registry.remove(extension.id());
        assertTrue(registry.find("inspector").component().isVisible());
        area.toggleLeft();
        var hiddenLeft = extension(PaneRegion.LEFT, "hidden");
        registry.register(hiddenLeft);
        assertFalse(hiddenLeft.component().getParent().getParent().isVisible());
        area.showPane(hiddenLeft.id());
        assertTrue(hiddenLeft.component().getParent().getParent().isVisible());
        registry.remove(hiddenLeft.id());
      } finally {
        area.dispose();
        context.close();
      }
    });
  }

  private static PaneSpec extension(PaneRegion region, String suffix) {
    var id = "extension.fixture." + region.name().toLowerCase(java.util.Locale.ROOT) + "." + suffix;
    return new PaneSpec(
        id, "Extension " + suffix, "tree", region, 100, true, true, "view." + id, new FocusPanel());
  }

  private static void layoutTree(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layoutTree(child);
    }
  }

  private static JButton button(Container root, String title) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button
          && title.equals(button.getAccessibleContext().getAccessibleName())) return button;
      if (child instanceof Container container) {
        var match = button(container, title);
        if (match != null) return match;
      }
    }
    return null;
  }

  private static final class FocusPanel extends JPanel {
    private int focusRequests;
    private final JTextField field =
        new JTextField() {
          @Override
          public boolean requestFocusInWindow() {
            focusRequests++;
            return true;
          }
        };

    FocusPanel() {
      super(new BorderLayout());
      add(field, BorderLayout.CENTER);
    }

    @Override
    public boolean requestFocusInWindow() {
      focusRequests++;
      return true;
    }
  }

  private static final class Context implements ActionContext, AutoCloseable {
    private final SiteActions actions = new SiteActions();
    private final Runnable unsubscribe;
    private final List<String> ran = new ArrayList<>();
    private DockHost host;

    Context(PaneRegistry registry) {
      unsubscribe =
          registry.subscribe(
              new PaneRegistry.Listener() {
                @Override
                public void added(PaneSpec spec) {
                  actions.register(
                      SiteActions.SiteAction.of(
                              spec.viewAction(),
                              "View " + spec.title(),
                              () -> {
                                ran.add(spec.viewAction());
                                host.focusPane(spec.id());
                              })
                          .inMenu("View"));
                }

                @Override
                public void removed(PaneSpec spec) {
                  actions.remove(spec.viewAction());
                }
              });
    }

    @Override
    public void run(String id) {
      actions.run(id);
    }

    @Override
    public SiteActions siteActions() {
      return actions;
    }

    @Override
    public void close() {
      unsubscribe.run();
      actions.close();
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public String unavailableReason(String id) {
      return actions.has(id) ? actions.unavailableReason(id) : null;
    }
  }
}
