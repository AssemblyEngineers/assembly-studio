package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PaneLayoutTest {
  // Run alone, the class would build its tool windows before any theme gives them fonts.
  @org.junit.jupiter.api.BeforeAll
  static void theme() throws Exception {
    javax.swing.SwingUtilities.invokeAndWait(() ->
        org.assemblyengine.studio.theme.StudioTheme.install(
            org.assemblyengine.studio.theme.Theme.DARK));
  }

  @Test
  void previewSharesTheCentreAndLeavesTheRightGroupIntact() {
    var layout = DockAreaTest.registry(new ToolWindow("site", "Site", "tree")).defaultLayout();
    assertEquals("view3d", layout.preview().id());
    assertEquals(java.util.List.of("editor"), ids(layout.center()));
    assertEquals(java.util.List.of("site"), ids(layout.left()));
    assertEquals(java.util.List.of("run"), ids(layout.bottom()));
    assertEquals(
        java.util.List.of("inspector", "review", "agent", "annotations"), ids(layout.right()));
    assertEquals(0.6, PaneLayout.previewShare(true));
    assertEquals(0.6, PaneLayout.previewShare(false));
    int right = DockOverlay.px("dock-properties-width");
    int left = DockOverlay.px("dock-navigation-width");
    int activeMin = PaneLayout.stackWidth(right, true);
    assertEquals(false, PaneLayout.stacked(activeMin, right, true));
    assertEquals(true, PaneLayout.stacked(activeMin - 1, right, true));
    // Selecting an element never changes where the pair stacks, so selection moves no divider.
    assertEquals(
        PaneLayout.stacked(activeMin - 1, right, true),
        PaneLayout.stacked(activeMin - 1, right, false));
    assertEquals(true, PaneLayout.compact(1240, left, right, true));
    assertEquals(false, PaneLayout.compact(1440, left, right, true));
    // With nothing pinned on the right, the task pane stays docked from the roomy breakpoint.
    assertEquals(true, PaneLayout.compact(1259, 284, 0, false));
    assertEquals(false, PaneLayout.compact(1260, 284, 0, false));
  }

  /// The redesign's regions: one task slot on the left in the rail's order, Run and Findings in the
  /// drawer, and nothing on the right until a pin or contribution claims it.
  @Test
  void builtInPanesUseTheTaskSlotAndDrawer() {
    var registry = new PaneRegistry();
    var ids =
        java.util.List.of(
            "site",
            "editor",
            "run",
            "inspector",
            "agent",
            "view3d",
            "review",
            "plan",
            "annotations",
            "findings");
    var panes = new java.util.HashMap<String, javax.swing.JComponent>();
    for (var id : ids) panes.put(id, new javax.swing.JPanel());
    WorkspacePanes.register(
        registry,
        panes.get("site"),
        panes.get("editor"),
        panes.get("run"),
        panes.get("inspector"),
        panes.get("agent"),
        panes.get("view3d"),
        panes.get("review"),
        panes.get("plan"),
        panes.get("annotations"),
        panes.get("findings"));
    var layout = registry.defaultLayout();
    assertEquals(
        java.util.List.of("site", "inspector", "plan", "review", "agent", "annotations"),
        ids(layout.left()));
    assertEquals(java.util.List.of("run", "findings"), ids(layout.bottom()));
    assertTrue(layout.right().isEmpty());
    assertEquals(ids(layout.left()), ids(registry.stripeEntries()));
    assertEquals(java.util.List.of("run", "findings"), ids(registry.drawerEntries()));
  }

  @Test
  void persistedSizesAreScopedBySiteAndOldGenerationsStartAtDefaults(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
    var prefs = new org.assemblyengine.studio.settings.StudioPreferences(root.resolve("prefs"));
    var first = LayoutStore.forSite(prefs, root.resolve("east/site"), "site");
    var second = LayoutStore.forSite(prefs, root.resolve("west/site"), "site");
    var old =
        first.file().getParent().getParent().resolve("v4").resolve(first.file().getFileName());
    java.nio.file.Files.createDirectories(old.getParent());
    java.nio.file.Files.writeString(old, "<app-layout/>");
    java.nio.file.Files.writeString(
        old.resolveSibling(old.getFileName() + ".sizes"), "310 500 0.64 0.28");
    assertEquals(PaneLayout.Sizes.defaults(), first.readSizes());
    var sizes = new PaneLayout.Sizes(263, 384, 0.41, 0.29);
    var saved = first.saveSizes(sizes);
    assertEquals(sizes, LayoutStore.forSite(prefs, root.resolve("east/site"), "site").readSizes());
    saved.get();
    assertEquals(PaneLayout.Sizes.defaults(), second.readSizes());
  }

  @Test
  void onlyPanesUseTheSevenCommandDigits() {
    var ids =
        java.util.List.of(
            "view.site",
            "view.inspector",
            "view.review",
            "view.plan",
            "view.agent",
            "view.annotations",
            "view.3d");
    for (int i = 0; i < ids.size(); i++) {
      var digits = java.awt.event.KeyEvent.VK_1 + i;
      var shortcut = org.assemblyengine.studio.actions.Actions.get(ids.get(i)).keyStroke();
      assertEquals(digits, shortcut.getKeyCode());
      assertEquals(
          java.util.List.of(ids.get(i)),
          org.assemblyengine.studio.actions.Actions.all().stream()
              .filter(a -> shortcut.equals(a.keyStroke()))
              .map(a -> a.id())
              .toList());
    }
    assertEquals(null, org.assemblyengine.studio.actions.Actions.get("go.newest-plan").keyStroke());
    assertEquals(
        null, org.assemblyengine.studio.actions.Actions.get("go.newest-receipt").keyStroke());
  }

  private static java.util.List<String> ids(java.util.List<PaneSpec> panes) {
    return panes.stream().map(PaneSpec::id).toList();
  }
}
