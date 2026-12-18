package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockActionsTest {
  @TempDir Path directory;

  /// An in-memory host that keeps the state the real one keeps, so the actions can be driven
  /// without a display.
  private static final class FakeDock implements DockHost {
    final PaneRegistry registry;
    final Map<String, PaneRegion> where = new LinkedHashMap<>();
    final Set<String> floating = new HashSet<>();
    final List<String> closed = new ArrayList<>();
    final List<String> focusLog = new ArrayList<>();
    String focused;
    String maximized;
    PaneLayout.Sizes sizes = PaneLayout.Sizes.defaults();

    public PaneLayout.Sizes sizes() {
      return sizes;
    }

    public void sizes(PaneLayout.Sizes sizes) {
      this.sizes = sizes;
    }

    FakeDock(PaneRegistry registry) {
      this.registry = registry;
      resetLayout();
    }

    @Override
    public JComponent component() {
      return new JPanel();
    }

    @Override
    public boolean toggleBottom() {
      return false;
    }

    @Override
    public boolean bottomExpanded() {
      return false;
    }

    @Override
    public void revealPreview() {}

    @Override
    public void resetLayout() {
      where.clear();
      floating.clear();
      closed.clear();
      maximized = null;
      for (var spec : registry.panes()) where.put(spec.id(), spec.region());
    }

    @Override
    public void toggleLeft() {}

    @Override
    public String selectedTaskPane() {
      return focused;
    }

    @Override
    public void showPane(String id) {
      where.putIfAbsent(id, registry.find(id).region());
      closed.remove(id);
    }

    @Override
    public void dispose() {}

    @Override
    public String arrangeUnavailable() {
      return null;
    }

    @Override
    public String focusedPane() {
      return focused;
    }

    @Override
    public void focusPane(String id) {
      showPane(id);
      focused = id;
      focusLog.add(id);
    }

    @Override
    public boolean isOpen(String id) {
      return where.containsKey(id);
    }

    @Override
    public boolean isFloating(String id) {
      return floating.contains(id);
    }

    @Override
    public String maximizedPane() {
      return maximized;
    }

    @Override
    public List<String> closedPanes() {
      return List.copyOf(closed);
    }

    @Override
    public void movePane(String id, PaneRegion region) {
      floating.remove(id);
      where.put(id, region);
    }

    @Override
    public void floatPane(String id) {
      floating.add(id);
    }

    @Override
    public void dockPane(String id) {
      floating.remove(id);
      where.put(id, registry.find(id).region());
    }

    @Override
    public void closePane(String id) {
      where.remove(id);
      floating.remove(id);
      closed.addFirst(id);
    }

    @Override
    public void maximizePane(String id) {
      maximized = id;
    }

    @Override
    public void restorePane(String id) {
      maximized = null;
    }

    @Override
    public LayoutStore.Layout captureLayout() {
      String text =
          where.entrySet().stream()
              .map(entry ->
                  entry.getKey()
                      + "="
                      + entry.getValue()
                      + (floating.contains(entry.getKey()) ? "!" : ""))
              .collect(Collectors.joining("\n"));
      return new LayoutStore.Layout(
          ("<app-layout>\n" + text + "\n</app-layout>").getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void applyLayout(LayoutStore.Layout layout) throws IOException {
      where.clear();
      floating.clear();
      var lines =
          new String(layout.input().readAllBytes(), StandardCharsets.UTF_8).lines().toList();
      for (var line : lines.subList(1, lines.size() - 1)) {
        var parts = line.split("=");
        boolean floats = parts[1].endsWith("!");
        where.put(
            parts[0],
            PaneRegion.valueOf(floats ? parts[1].substring(0, parts[1].length() - 1) : parts[1]));
        if (floats) floating.add(parts[0]);
      }
    }
  }

  private static PaneRegistry registry(int extraPanes) {
    var registry = new PaneRegistry();
    registry.register(pane("site", "Site", PaneRegion.LEFT, 0, true, true));
    registry.register(pane("view3d", "3D view", PaneRegion.CENTER, 0, true, true));
    registry.register(pane("editor", "Editor", PaneRegion.CENTER, 1, false, false));
    registry.register(pane("findings", "Findings", PaneRegion.BOTTOM, 0, true, true));
    registry.register(pane("run", "Run", PaneRegion.BOTTOM, 1, true, true));
    registry.register(pane("inspector", "Inspector", PaneRegion.RIGHT, 0, true, true));
    registry.register(pane("agent", "Agent", PaneRegion.RIGHT, 1, true, true));
    for (int i = 0; i < extraPanes; i++) {
      registry.register(pane("extra-" + i, "Extra " + i, PaneRegion.RIGHT, 2 + i, true, true));
    }
    return registry;
  }

  private static PaneSpec pane(
      String id, String title, PaneRegion region, int order, boolean closable, boolean floatable) {
    return new PaneSpec(id, title, "tree", region, order, closable, floatable, null, new JPanel());
  }

  private record Fixture(
      SiteActions layer,
      FakeDock dock,
      LayoutStore store,
      List<String> status,
      BlockingQueue<String> outcomes) {
    String reason(String id) {
      return layer.unavailableReason(id);
    }

    void run(String id) {
      assertNull(reason(id), id + " should be available");
      layer.run(id);
    }
  }

  private Fixture fixture(int extraPanes) throws Exception {
    var registry = registry(extraPanes);
    var dock = new FakeDock(registry);
    var layer = new SiteActions();
    var status = new ArrayList<String>();
    var outcomes = new LinkedBlockingQueue<String>();
    var store =
        LayoutStore.forSite(
            new StudioPreferences(directory.resolve("preferences.properties")),
            directory.resolve("site"),
            "Site");
    SwingUtilities.invokeAndWait(() ->
        DockActions.register(
            layer,
            registry,
            dock,
            store,
            message -> {
              status.add(message);
              outcomes.add(message);
            },
            () -> {}));
    return new Fixture(layer, dock, store, status, outcomes);
  }

  private static void onEventThread(ThrowingRunnable body) throws Exception {
    var failure = new Throwable[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        body.run();
      } catch (Throwable t) {
        failure[0] = t;
      }
    });
    if (failure[0] instanceof Exception e) throw e;
    if (failure[0] instanceof Error e) throw e;
  }

  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  @Test
  void focusLabelsUseSentenceCase() throws Exception {
    var actions = fixture(0).layer().actions();
    var names = actions.stream().collect(Collectors.toMap(StudioAction::id, StudioAction::name));
    assertEquals("Go to editor", names.get("pane.focus.editor"));
    assertEquals("Go to inspector", names.get("pane.focus.inspector"));
    assertEquals("Go to 3D view", names.get("pane.focus.view3d"));
    assertEquals("Go to site", names.get("pane.focus.site"));
  }

  @Test
  void everyActionHasAKeyOnBothPlatformsWithoutCollision() throws Exception {
    // Registration itself rejects a collision, so reaching the assertions means there is none.
    var fixture = fixture(5);
    var ids = fixture.layer().actions().stream().map(StudioAction::id).toList();
    for (var pane : List.of("site", "view3d", "editor", "findings", "run", "inspector", "agent")) {
      assertTrue(ids.contains(DockActions.focusId(pane)), pane);
    }
    for (var region : PaneRegion.values()) assertTrue(ids.contains(DockActions.moveId(region)));
    for (var id :
        List.of(
            DockActions.FOCUS_NEXT,
            DockActions.FOCUS_PREVIOUS,
            DockActions.FLOAT,
            DockActions.DOCK,
            DockActions.CLOSE,
            DockActions.REOPEN,
            DockActions.MAXIMIZE,
            DockActions.RESTORE,
            DockActions.SAVE_LAYOUT,
            DockActions.RESTORE_LAYOUT)) {
      assertTrue(ids.contains(id), id);
    }
    var mac = new ArrayList<String>();
    var other = new ArrayList<String>();
    for (var action : fixture.layer().actions()) {
      if (action.mac() != null) mac.add(action.mac());
      if (action.other() != null) other.add(action.other());
      assertEquals(StudioAction.WorldEffect.NONE, action.worldEffect());
      assertNull(action.command());
    }
    assertEquals(mac.size(), Set.copyOf(mac).size());
    assertEquals(other.size(), Set.copyOf(other).size());
    // A pane past the ninth has no digit but is still a palette command.
    var tenth =
        fixture.layer().actions().stream()
            .filter(a -> a.id().equals("pane.focus.extra-4"))
            .findFirst();
    assertTrue(tenth.isPresent());
    assertNull(tenth.get().mac());
    // Only the nine-pane limit leaves a pane without keys; everything else is reachable.
    assertTrue(
        fixture.layer().actions().stream()
            .filter(a -> !a.id().startsWith("pane.focus.extra-"))
            .allMatch(a -> a.mac() != null && a.other() != null));
  }

  @Test
  void focusActionsFocusAndCycleThroughOpenPanes() throws Exception {
    var fixture = fixture(0);
    onEventThread(() -> {
      fixture.run(DockActions.focusId("findings"));
      assertEquals("findings", fixture.dock().focused);
      fixture.run(DockActions.FOCUS_NEXT);
      assertEquals("run", fixture.dock().focused);
      fixture.run(DockActions.FOCUS_PREVIOUS);
      fixture.run(DockActions.FOCUS_PREVIOUS);
      assertEquals("editor", fixture.dock().focused);
      // Wraps past the first pane to the last.
      fixture.run(DockActions.focusId("site"));
      fixture.run(DockActions.FOCUS_PREVIOUS);
      assertEquals("agent", fixture.dock().focused);
      fixture.run(DockActions.FOCUS_NEXT);
      assertEquals("site", fixture.dock().focused);
      // A closed pane is skipped by cycling and reopened by an explicit focus.
      fixture.run(DockActions.focusId("run"));
      fixture.run(DockActions.CLOSE);
      fixture.run(DockActions.focusId("findings"));
      fixture.run(DockActions.FOCUS_NEXT);
      assertEquals("inspector", fixture.dock().focused);
      fixture.run(DockActions.focusId("run"));
      assertTrue(fixture.dock().isOpen("run"));
    });
  }

  @Test
  void actionsOnTheFocusedPaneNeedOne() throws Exception {
    var fixture = fixture(0);
    onEventThread(() -> {
      for (var id :
          List.of(
              DockActions.FLOAT,
              DockActions.CLOSE,
              DockActions.MAXIMIZE,
              DockActions.moveId(PaneRegion.LEFT))) {
        assertEquals("Focus a pane first.", fixture.reason(id), id);
      }
      assertEquals("No closed panes to open.", fixture.reason(DockActions.REOPEN));
      assertEquals("No pane is maximized.", fixture.reason(DockActions.RESTORE));
    });
  }

  @Test
  void pinnedPanesRefuseToCloseFloatAndMoveButMayMaximize() throws Exception {
    var fixture = fixture(0);
    onEventThread(() -> {
      fixture.dock().focused = "editor";
      assertEquals("The Editor pane cannot be closed.", fixture.reason(DockActions.CLOSE));
      assertEquals("The Editor pane cannot be floated.", fixture.reason(DockActions.FLOAT));
      for (var region : PaneRegion.values()) {
        assertEquals(
            "The Editor pane cannot be moved.", fixture.reason(DockActions.moveId(region)));
      }
      assertNull(fixture.reason(DockActions.MAXIMIZE));
      // The layer's own gate also keeps a refused action from running.
      fixture.layer().run(DockActions.CLOSE);
      assertTrue(fixture.dock().isOpen("editor"));
    });
  }

  @Test
  void floatDockCloseReopenAndMaximizeActOnTheFocusedPane() throws Exception {
    var fixture = fixture(0);
    onEventThread(() -> {
      fixture.dock().focused = "agent";
      assertNotNull(fixture.reason(DockActions.DOCK));
      fixture.run(DockActions.FLOAT);
      assertTrue(fixture.dock().isFloating("agent"));
      assertNotNull(fixture.reason(DockActions.FLOAT));
      assertNotNull(fixture.reason(DockActions.MAXIMIZE));
      fixture.run(DockActions.moveId(PaneRegion.LEFT));
      assertEquals(PaneRegion.LEFT, fixture.dock().where.get("agent"));
      assertFalse(fixture.dock().isFloating("agent"));
      fixture.run(DockActions.FLOAT);
      fixture.run(DockActions.DOCK);
      assertEquals(PaneRegion.RIGHT, fixture.dock().where.get("agent"));

      fixture.run(DockActions.CLOSE);
      assertFalse(fixture.dock().isOpen("agent"));
      fixture.run(DockActions.REOPEN);
      assertTrue(fixture.dock().isOpen("agent"));
      assertEquals("No closed panes to open.", fixture.reason(DockActions.REOPEN));

      fixture.dock().focused = "findings";
      fixture.run(DockActions.MAXIMIZE);
      assertEquals("findings", fixture.dock().maximizedPane());
      assertEquals("Restore the maximized pane first.", fixture.reason(DockActions.MAXIMIZE));
      fixture.run(DockActions.RESTORE);
      assertNull(fixture.dock().maximizedPane());
    });
  }

  @Test
  void layoutSaveRestoreAndResetRoundTrip() throws Exception {
    var fixture = fixture(0);
    onEventThread(() -> {
      fixture.dock().focused = "inspector";
      fixture.run(DockActions.moveId(PaneRegion.BOTTOM));
      fixture.dock().focused = "agent";
      fixture.run(DockActions.FLOAT);
      fixture.run(DockActions.SAVE_LAYOUT);
    });
    assertEquals("Saved the layout of this site.", fixture.outcomes().poll(5, TimeUnit.SECONDS));
    assertTrue(fixture.store().exists());
    onEventThread(() -> {
      fixture.dock().resetLayout();
      assertEquals(PaneRegion.RIGHT, fixture.dock().where.get("inspector"));
      assertFalse(fixture.dock().isFloating("agent"));

      fixture.run(DockActions.RESTORE_LAYOUT);
    });
    assertEquals("Reading this site’s saved layout…", fixture.outcomes().poll(5, TimeUnit.SECONDS));
    assertEquals("Restored the saved layout.", fixture.outcomes().poll(5, TimeUnit.SECONDS));
    onEventThread(() -> {
      assertEquals(PaneRegion.BOTTOM, fixture.dock().where.get("inspector"));
      assertTrue(fixture.dock().isFloating("agent"));
      assertEquals("Restored the saved layout.", fixture.status().getLast());
    });
  }

  @Test
  void aLayoutIsKeptInTheConfigurationFolderPerSite() throws Exception {
    var prefs = new StudioPreferences(directory.resolve("config/preferences.properties"));
    var one = LayoutStore.forSite(prefs, directory.resolve("a/site"), "Site");
    var two = LayoutStore.forSite(prefs, directory.resolve("b/site"), "Site");
    assertTrue(
        one.file().startsWith(directory.resolve("config/layouts").resolve(LayoutStore.GENERATION)));
    assertFalse(one.file().equals(two.file()));
    assertEquals(
        one.file(), LayoutStore.forSite(prefs, directory.resolve("a/site"), "Site").file());
    assertFalse(one.exists());
    assertNull(LayoutStore.forSite(null, directory.resolve("a/site"), "Site").file());
  }

  @Test
  void oldLayoutsAreNotOfferedAndPerSiteAssetKeysStayUnchanged() throws Exception {
    var prefs = new StudioPreferences(directory.resolve("config/preferences.properties"));
    var root = directory.resolve("site");
    var stem = LayoutStore.stem(root, "Site");
    var old = prefs.directory().resolve("layouts/v2").resolve(stem + ".xml");
    Files.createDirectories(old.getParent());
    Files.writeString(old, "old layout");
    var store = LayoutStore.forSite(prefs, root, "Site");
    assertEquals(stem + ".xml", store.file().getFileName().toString());
    assertFalse(store.exists());
    assertFalse(new LayoutStore(old).exists());
    assertFalse(LayoutStore.currentGeneration(old));
    assertTrue(LayoutStore.currentGeneration(store.file()));
    var archives = AssetArchiveStore.forSite(prefs, root, "Site");
    assertEquals(
        prefs.directory().resolve("asset-archives").resolve(stem + ".txt"), archives.file());
    var chosen = directory.resolve("existing-assets.zip");
    archives.save(chosen);
    assertEquals(Optional.of(chosen.toAbsolutePath().normalize()), archives.read());
    var fixture = fixture(0);
    var legacy =
        fixture
            .store()
            .file()
            .getParent()
            .getParent()
            .resolve(fixture.store().file().getFileName());
    Files.createDirectories(legacy.getParent());
    Files.writeString(legacy, "old layout");
    assertFalse(fixture.store().exists());
    assertTrue(Files.exists(old));
  }

  @Test
  void anOlderGenerationKeepsItsFilesAndLendsOnlyTheLeftWidthAndDrawerHeight() throws Exception {
    var prefs = new StudioPreferences(directory.resolve("config/preferences.properties"));
    var root = directory.resolve("site");
    var stem = LayoutStore.stem(root, "Site");
    var oldFolder = prefs.directory().resolve("layouts/v5");
    Files.createDirectories(oldFolder);
    var oldLayout = oldFolder.resolve(stem + ".xml");
    var oldSizes = oldFolder.resolve(stem + ".xml.sizes");
    Files.writeString(oldLayout, "<app-layout/>");
    Files.writeString(oldSizes, "312 420 0.61 0.4");
    var store = LayoutStore.forSite(prefs, root, "Site");
    assertFalse(store.exists(), "the v5 arrangement is not offered");
    var sizes = store.readSizes();
    assertEquals(312, sizes.left());
    assertEquals(PaneLayout.Sizes.defaults().right(), sizes.right());
    assertTrue(Double.isNaN(sizes.editor()), "the fresh fit sets the editor again");
    assertEquals(0.4, sizes.bottom());
    store.saveSizes(new PaneLayout.Sizes(250, 340, 0.5, 0.25)).get();
    assertEquals(new PaneLayout.Sizes(250, 340, 0.5, 0.25), store.readSizes());
    assertEquals("<app-layout/>", Files.readString(oldLayout), "the older files stay as they were");
    assertEquals("312 420 0.61 0.4", Files.readString(oldSizes));
  }

  @Test
  void oneBadSavedSizeFallsBackAloneAndThePinChoiceIsKept() throws Exception {
    var prefs = new StudioPreferences(directory.resolve("config/preferences.properties"));
    var store = LayoutStore.forSite(prefs, directory.resolve("site"), "Site");
    Files.createDirectories(store.file().getParent());
    Files.writeString(
        store.file().resolveSibling(store.file().getFileName() + ".sizes"), "280 -3 0.55 7");
    var sizes = store.readSizes();
    var defaults = PaneLayout.Sizes.defaults();
    assertEquals(280, sizes.left());
    assertEquals(defaults.right(), sizes.right());
    assertEquals(0.55, sizes.editor());
    assertEquals(defaults.bottom(), sizes.bottom());

    assertNull(store.readInspectorPin());
    store.saveInspectorPin(false).get();
    assertEquals(Boolean.FALSE, store.readInspectorPin());
    store.saveInspectorPin(true).get();
    assertEquals(Boolean.TRUE, store.readInspectorPin());
  }

  @Test
  void layoutProblemHidesExactErrorAndRunsItsNamedRecovery() throws Exception {
    for (var theme : Theme.values()) {
      var recovery = new AtomicBoolean();
      var result = new AtomicReference<DialogScaffold>();
      onEventThread(() -> {
        StudioTheme.install(theme);
        result.set(
            DockActions.layoutProblem(
                "Studio couldn’t save the layout for this site.",
                new IOException("/private/site/layout.xml: permission denied"),
                DockActions.SAVE_LAYOUT,
                "Retry",
                () -> recovery.set(true)));
        var details =
            (JToggleButton) ExtensionUiFixture.named(result.get(), "layoutFailureDetails");
        var disclosure = (Disclosure) details.getParent();
        assertFalse(disclosure.content().isVisible());
        details.doClick(0);
        assertTrue(disclosure.content().isVisible());
        var exact = (JTextArea) ExtensionUiFixture.named(disclosure, "layoutFailureDetailsOutput");
        assertTrue(exact.getText().contains("/private/site/layout.xml: permission denied"));
        details.doClick(0);
      });
      var panel = result.get();
      ReviewScreenshotTest.shoot("layout-save-problem", theme, panel, new Dimension(400, 140));
      onEventThread(() -> {
        var retry = panel.defaultButton();
        assertEquals(DockActions.SAVE_LAYOUT, retry.getClientProperty("studio.actionId"));
        retry.doClick(0);
        assertTrue(recovery.get());
      });
    }
  }

  @Test
  void aWindowWithNoConfigurationFolderCannotSaveALayout() throws Exception {
    var registry = registry(0);
    var dock = new FakeDock(registry);
    var layer = new SiteActions();
    SwingUtilities.invokeAndWait(
        () -> DockActions.register(layer, registry, dock, LayoutStore.NONE, text -> {}, () -> {}));
    assertEquals(
        "No folder is available for saving layouts.",
        layer.unavailableReason(DockActions.SAVE_LAYOUT));
    assertNotNull(layer.unavailableReason(DockActions.RESTORE_LAYOUT));
  }

  @Test
  void aHostThatCannotArrangePanesSaysWhy() throws Exception {
    var registry = registry(0);
    var area =
        new DockHost() {
          public JComponent component() {
            return new JPanel();
          }

          public PaneLayout.Sizes sizes() {
            return PaneLayout.Sizes.defaults();
          }

          public void sizes(PaneLayout.Sizes sizes) {}

          public boolean toggleBottom() {
            return false;
          }

          public boolean bottomExpanded() {
            return false;
          }

          public void revealPreview() {}

          public void resetLayout() {}

          public void toggleLeft() {}

          public void showPane(String id) {}

          public String selectedTaskPane() {
            return "";
          }

          public void dispose() {}
        };
    var layer = new SiteActions();
    SwingUtilities.invokeAndWait(
        () -> DockActions.register(layer, registry, area, LayoutStore.NONE, text -> {}, () -> {}));
    var reason = area.arrangeUnavailable();
    assertNotNull(reason);
    for (var id :
        List.of(
            DockActions.FLOAT,
            DockActions.DOCK,
            DockActions.CLOSE,
            DockActions.REOPEN,
            DockActions.MAXIMIZE,
            DockActions.RESTORE,
            DockActions.SAVE_LAYOUT,
            DockActions.RESTORE_LAYOUT,
            DockActions.moveId(PaneRegion.LEFT))) {
      assertEquals(reason, layer.unavailableReason(id), id);
    }
    // Focus and cycling need no display.
    assertNull(layer.unavailableReason(DockActions.focusId("site")));
    assertNull(layer.unavailableReason(DockActions.FOCUS_NEXT));
  }
}
