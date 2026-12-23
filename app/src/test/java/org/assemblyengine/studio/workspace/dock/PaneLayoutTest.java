package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.workspace.DockAreaTest;
import org.junit.jupiter.api.Test;

class PaneLayoutTest {
  private record DeskSplit(
      int center, int window, double savedShare, boolean comparing, int source, int preview) {}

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

  @Test
  void deskSplitsTheMeasuredCenterUsingTheFreshOrSavedShare() {
    var splits =
        List.of(
            new DeskSplit(621, 960, Double.NaN, false, 300, 320),
            new DeskSplit(695, 1280, Double.NaN, false, 374, 320),
            new DeskSplit(915, 1280, Double.NaN, false, 496, 418),
            new DeskSplit(1003, 1670, Double.NaN, false, 512, 490),
            new DeskSplit(1033, 1670, Double.NaN, false, 512, 520),
            new DeskSplit(1600, 1920, Double.NaN, false, 640, 959),
            new DeskSplit(629, 1024, Double.NaN, true, 308, 320),
            new DeskSplit(685, 1110, Double.NaN, true, 363, 321),
            new DeskSplit(915, 1280, .80, true, 594, 320),
            new DeskSplit(915, 1280, .20, false, 300, 614),
            new DeskSplit(1101, 1440, .51, false, 561, 539));
    // Source and preview share the work region, so only a hairline parts them.
    int line = DockOverlay.px("pane-line");
    for (var split : splits) {
      int source =
          PaneLayout.deskEditorWidth(
              split.center(), split.window(), split.savedShare(), split.comparing());
      assertEquals(split.source(), source, split::toString);
      assertEquals(split.preview(), split.center() - line - source, split::toString);
    }
  }

  /// A roomy window with a task pane open can leave a pair too narrow for the preferred editor
  /// beside the roomy preview. The editor keeps its preferred width and the preview takes the
  /// compact floor, where the editor used to shrink to 459 so the preview kept 420.
  @Test
  void aNarrowRoomyPairKeepsThePreferredEditor() {
    int pair = 879;
    assertEquals(496, (int) Math.round(PaneLayout.freshEditorShare(pair, 1280) * pair));
    int line = DockOverlay.px("pane-line");
    int source = PaneLayout.deskEditorWidth(pair + line, 1280, Double.NaN, false);
    assertEquals(496, source);
    assertEquals(383, pair - source);
    // Where both fit, the preview keeps the roomy floor.
    assertEquals(420, 916 - Math.round(PaneLayout.freshEditorShare(916, 1280) * 916));
  }

  @Test
  void editorShareStaysWithinTheSplitAtEveryWidth() {
    int editor = DockOverlay.px("dock-editor-min-width");
    int preview = PaneLayout.minimumPreview(false);
    // The two tokens are equal, so unequal minimums are what tell their proportion from a half.
    assertWithinMinimums(editor, preview);
    assertWithinMinimums(editor, preview + 120);
    int both = editor + preview;
    for (int available : List.of(1, both - 1, both, both + 300)) {
      assertEquals(
          PaneLayout.withinMinimums(.95, available, editor, preview),
          PaneLayout.editorShare(.95, available, false, false),
          "The tokens' minimums in " + available);
    }
    assertEquals(.95, PaneLayout.editorShare(.95, both, true, false), "Stacked has no limits");
  }

  private static void assertWithinMinimums(int editor, int preview) {
    int both = editor + preview;
    int wide = both + 300;
    double proportion = editor / (double) both;
    // Narrower than either minimum, then wide enough for either alone and not for both.
    var upToBoth =
        List.of(
            1,
            Math.min(editor, preview) - 8,
            Math.max(editor, preview),
            (Math.max(editor, preview) + both) / 2,
            both - 1,
            both);
    for (double share : List.of(.05, .5, .95)) {
      for (int available : upToBoth) {
        assertEquals(
            proportion,
            within(share, available, editor, preview),
            1e-9,
            share + " in " + available);
      }
    }
    assertEquals(editor / (double) wide, within(.05, wide, editor, preview), 1e-9);
    assertEquals(.5, within(.5, wide, editor, preview), 1e-9);
    assertEquals(1 - preview / (double) wide, within(.95, wide, editor, preview), 1e-9);
    for (int available : List.of(1, both - 1, both, wide)) {
      assertTrue(
          Double.isNaN(within(Double.NaN, available, editor, preview)),
          "No share chosen in " + available);
    }
    for (int available = 0; available <= 2 * wide; available++) {
      double share = within(.95, available, editor, preview);
      assertTrue(share >= 0 && share <= 1, share + " in " + available);
    }
  }

  private static double within(double share, int available, int editor, int preview) {
    return PaneLayout.withinMinimums(share, available, editor, preview);
  }

  @Test
  void deskPairKeepsBothMinimaAcrossContinuousCenterWidths() {
    int least = 300 + 320 + DockOverlay.px("pane-line");
    assertFalse(PaneLayout.deskPairFits(least - 1));
    for (int window : List.of(960, 1259, 1260, 1669, 1670, 1920)) {
      for (int center = least; center <= window; center++) {
        assertTrue(PaneLayout.deskPairFits(center), "Center width " + center);
        assertDeskMinima(center, window, Double.NaN, false);
        assertDeskMinima(center, window, Double.NaN, true);
        assertDeskMinima(center, window, .05, false);
        assertDeskMinima(center, window, .95, true);
      }
    }
  }

  private static void assertDeskMinima(
      int center, int window, double savedShare, boolean comparing) {
    int editor = PaneLayout.deskEditorWidth(center, window, savedShare, comparing);
    int line = DockOverlay.px("pane-line");
    int preview = center - line - editor;
    // A fresh split keeps the roomy preview floor only where the preferred editor fits beside it.
    int preferred = window >= 1670 ? 512 : 496;
    int previewFloor =
        !comparing && Double.isNaN(savedShare) && window >= 1260 && center >= preferred + 420 + line
            ? 420
            : 320;
    assertTrue(
        editor >= 300 && preview >= previewFloor,
        () ->
            "Source "
                + editor
                + ", preview "
                + preview
                + ", center "
                + center
                + ", window "
                + window);
  }

  /// Task panes share the left slot in rail order. Run and Findings share the drawer. The right
  /// starts empty so a pin or extension can use it.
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
