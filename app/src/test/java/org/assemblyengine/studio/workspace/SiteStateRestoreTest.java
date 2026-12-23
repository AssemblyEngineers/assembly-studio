package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A real workspace window on a temporary site: what it shows when it closes is what the next
/// window on the site shows when it opens.
class SiteStateRestoreTest {
  @TempDir Path temp;

  private Path root;
  private StudioPreferences preferences;

  private void prepare() throws Exception {
    root = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    Files.createDirectories(root.resolve("plots"));
    Files.writeString(root.resolve("plots/yard.ae"), "yard = {}\n\nline three\nline four\n");
    Files.writeString(root.resolve("plots/east.ae"), "east = {}\nsecond line here\n");
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // A declined site is not asked about the Engine, which a window with no display could not show.
    preferences.setSiteTrust(root, false);
  }

  private WorkspaceView open(StudioPreferences with) throws Exception {
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = WorkspaceView.of(DemoSite.openLocal(root)).preferences(with).build();
      view[0].view3dPane().setSize(800, 520);
    });
    // The restore runs once the window is built.
    flush();
    return view[0];
  }

  private static void flush() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private static void until(Condition condition) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!condition.holds()) {
      flush();
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(5);
    }
  }

  private static <T> T onEventThread(java.util.function.Supplier<T> task) throws Exception {
    var result = new Object[1];
    SwingUtilities.invokeAndWait(() -> result[0] = task.get());
    @SuppressWarnings("unchecked")
    var typed = (T) result[0];
    return typed;
  }

  private static List<String> files(WorkspaceView view) throws Exception {
    return onEventThread(() ->
        view.editorPanel().places().open().stream()
            .map(SiteState.OpenTab::file)
            .collect(Collectors.toList()));
  }

  private static void openFile(WorkspaceView view, String file, int line, int column)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of(file), line, column));
    until(() -> files(view).contains(file));
  }

  private SiteState saved() {
    return SiteStateStore.open(preferences.siteStatesDirectory(), root).load();
  }

  private void close(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);
  }

  @Test
  void openingASavedFileAtANewPlaceSupersedesThePendingTabRestore() throws Exception {
    prepare();
    var prior =
        new SiteState.Tabs(
            List.of(
                new SiteState.OpenTab("plots/yard.ae", 1, 1),
                new SiteState.OpenTab("plots/east.ae", 2, 4)),
            "plots/east.ae");
    SiteStateStore.open(preferences.siteStatesDirectory(), root)
        .queueSave(SiteState.empty().withTabs(prior))
        .get(5, TimeUnit.SECONDS);

    var current =
        onEventThread(() -> {
          StudioTheme.install(Theme.DARK);
          var view =
              WorkspaceView.of(DemoSite.openLocal(root))
                  .changeTheme(theme -> {})
                  .preferences(preferences)
                  .build();
          assertTrue(view.editorPanel().restoring());
          view.editorPanel().open(Path.of("plots/yard.ae"), 3, 2);
          return view;
        });
    try {
      until(() -> onEventThread(() -> !current.editorPanel().opening()));
      assertEquals(List.of("plots/yard.ae"), files(current));
      assertEquals(3, (int) onEventThread(() -> current.editorPanel().caretLine()));
      assertEquals(2, (int) onEventThread(() -> current.editorPanel().caretColumn()));
    } finally {
      close(current);
    }
    var reopened = open(preferences);
    try {
      until(() -> !reopened.editorPanel().restoring() && files(reopened).size() == 1);
      assertEquals(List.of("plots/yard.ae"), files(reopened));
      assertEquals(3, (int) onEventThread(() -> reopened.editorPanel().caretLine()));
    } finally {
      close(reopened);
    }
  }

  @Test
  void closingAfterAnUnsuccessfulTabReadKeepsTheLastCompleteTabList() throws Exception {
    prepare();
    var external = Files.writeString(temp.resolve("outside.ae"), "outside = {}\n");
    Files.createSymbolicLink(root.resolve("unreadable.ae"), external);
    var prior =
        new SiteState.Tabs(
            List.of(
                new SiteState.OpenTab("plots/yard.ae", 1, 1),
                new SiteState.OpenTab("unreadable.ae", 1, 1)),
            "unreadable.ae");
    SiteStateStore.open(preferences.siteStatesDirectory(), root)
        .save(SiteState.empty().withTabs(prior));
    var view = open(preferences);
    try {
      until(() ->
          onEventThread(() -> !view.editorPanel().restoring() && !view.editorPanel().opening()));
      assertEquals(List.of("plots/yard.ae"), files(view));
    } finally {
      close(view);
    }
    assertEquals(prior, saved().tabs());
  }

  @Test
  void cameraLayersAndTabsComeBackWhenTheSiteReopens() throws Exception {
    prepare();
    var camera = new Camera(120.5, 70, -33.25, 2.0, 0.5, 48);
    var first = open(preferences);
    try {
      until(() -> files(first).equals(List.of("site.ae")));
      openFile(first, "plots/yard.ae", 3, 2);
      openFile(first, "plots/east.ae", 2, 4);
      SwingUtilities.invokeAndWait(() -> {
        var pane = first.view3dPane();
        pane.moveTo(camera);
        pane.setSeeThrough(true);
        pane.cutAbove(12);
        pane.setMode(ViewMode.PLAN);
        first.run("scene.toggle-plan");
        first.run("scene.toggle-findings");
        first.localScene().showLayers(false, true);
        first.editorPanel().selectPath(Path.of("plots/yard.ae"));
        first.editorPanel().caret(3, 2);
      });
    } finally {
      close(first);
    }

    var state = saved();
    assertEquals(
        List.of("site.ae", "plots/yard.ae", "plots/east.ae"),
        state.tabs().open().stream().map(SiteState.OpenTab::file).toList());
    assertEquals("plots/yard.ae", state.tabs().active());
    assertEquals(new SiteState.Layers(false, true, false, false, true), state.layers());
    assertEquals("PLAN", state.view().mode());
    assertTrue(state.view().seeThrough());
    assertEquals(12, state.view().cutHeight());
    assertEquals(SiteState.View.FRAMING_GENERATION, state.view().framingGeneration());

    var second = open(preferences);
    try {
      until(() -> !second.editorPanel().restoring() && files(second).size() == 3);
      assertEquals(List.of("site.ae", "plots/yard.ae", "plots/east.ae"), files(second));
      assertEquals(state.tabs(), onEventThread(() -> second.editorPanel().places()));
      assertEquals(
          Path.of("plots/yard.ae"), onEventThread(() -> second.editorPanel().currentFile()));
      assertEquals(3, (int) onEventThread(() -> second.editorPanel().caretLine()));
      SwingUtilities.invokeAndWait(() -> {
        var pane = second.view3dPane();
        assertEquals(camera, pane.camera());
        assertTrue(pane.cameraMoved());
        assertTrue(pane.isSeeThrough());
        assertEquals(CutRegion.above(12), pane.cutRegion());
        assertEquals(ViewMode.PLAN, pane.mode());
        assertFalse(second.sceneLayers().plan().isVisible());
        assertFalse(second.sceneLayers().findings().isVisible());
        assertTrue(second.sceneLayers().review().isVisible());
        assertFalse(second.localScene().worldShown());
        assertTrue(second.localScene().designShown());
      });
    } finally {
      close(second);
    }
  }

  @Test
  void theElementSeenThroughToIsSavedAndAModulesRequestIsNot() throws Exception {
    prepare();
    var first = open(preferences);
    try {
      until(() -> files(first).equals(List.of("site.ae")));
      SwingUtilities.invokeAndWait(() -> {
        first.view3dPane().requestSeeThrough("adit", "earthworks");
        first.view3dPane().restoreSeeThrough(false, "tunnel");
      });
    } finally {
      close(first);
    }
    assertEquals("tunnel", saved().view().seeThroughElement());
    assertFalse(saved().view().seeThrough());

    var second = open(preferences);
    try {
      SwingUtilities.invokeAndWait(
          () -> assertEquals("tunnel", second.view3dPane().seeThroughElementChosen()));
    } finally {
      close(second);
    }
  }

  @Test
  void aChangeIsSavedAfterAPauseWithoutClosingTheWindow() throws Exception {
    prepare();
    var view = open(preferences);
    try {
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(1, 2, 3, 1.0, 0.25, 20)));
      until(() ->
          saved().view() != null
              && saved().view().camera() != null
              && saved().view().camera().x() == 1);
    } finally {
      close(view);
    }
  }

  @Test
  void aCameraTheUserNeverMovedIsNotPinned() throws Exception {
    prepare();
    var first = open(preferences);
    close(first);
    assertNull(saved().view().camera());
    assertNull(saved().view().framingGeneration());
    var second = open(preferences);
    try {
      assertFalse(onEventThread(() -> second.view3dPane().cameraMoved()));
    } finally {
      close(second);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\"framingGeneration\": 1,"})
  void anOldAutomaticCameraIsReplacedOnceWithoutLosingTheOtherViewOptions(String generation)
      throws Exception {
    prepare();
    var store = SiteStateStore.open(preferences.siteStatesDirectory(), root);
    Files.createDirectories(store.directory());
    Files.writeString(
        store.file(),
        """
        {"format": 1, "view": {
          %s
          "camera": {"x": 800.9, "y": 68, "z": 800.4, "yaw": 1, "pitch": 0.5, "distance": 19},
          "mode": "PLAN", "seeThrough": true, "cutHeight": 72},
         "layers": {"world": false}}
        """
            .formatted(generation));
    var framed = new Camera(820, 75, 830, 2, 0.6, 200);
    var first = open(preferences);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var pane = first.view3dPane();
        assertEquals(Camera.initial(), pane.camera());
        assertFalse(pane.cameraMoved());
        assertEquals(ViewMode.PLAN, pane.mode());
        pane.setMode(ViewMode.SCENE);
        assertTrue(pane.frameCamera(framed));
        pane.setMode(ViewMode.PLAN);
        assertEquals(ViewMode.PLAN, pane.mode());
        assertTrue(pane.isSeeThrough());
        assertEquals(CutRegion.above(72), pane.cutRegion());
        assertFalse(first.localScene().worldShown());
      });
      until(() ->
          saved().view() != null
              && Integer.valueOf(SiteState.View.FRAMING_GENERATION)
                  .equals(saved().view().framingGeneration()));
      assertEquals(new SiteState.Camera(820, 75, 830, 2, 0.6, 200), saved().view().camera());
    } finally {
      close(first);
    }
    var second = open(preferences);
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(framed, second.view3dPane().camera());
        assertTrue(second.view3dPane().cameraMoved());
        assertFalse(second.view3dPane().frameCamera(new Camera(900, 80, 950, 1, 0.5, 300)));
        assertEquals(framed, second.view3dPane().camera());
      });
    } finally {
      close(second);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void resetActionReturnsAFrameEvenWhenTheRememberedCameraWasRestoredFirst(boolean resetBeforeFrame)
      throws Exception {
    prepare();
    var remembered = new SiteState.Camera(800.9, 68, 800.4, 1, 0.5, 19);
    SiteStateStore.open(preferences.siteStatesDirectory(), root)
        .save(
            SiteState.empty()
                .withView(
                    new SiteState.View(
                        remembered,
                        SiteState.View.FRAMING_GENERATION,
                        "SCENE",
                        false,
                        null,
                        null,
                        null,
                        null)));
    var framed = new Camera(820, 75, 830, 2, 0.6, 200);
    var view = open(preferences);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var pane = view.view3dPane();
        assertEquals(new Camera(800.9, 68, 800.4, 1, 0.5, 19), pane.camera());
        assertTrue(pane.cameraMoved());
        assertNull(view.unavailableReason("camera.reset"));
        if (resetBeforeFrame) view.run("camera.reset");
        assertEquals(resetBeforeFrame, pane.frameCamera(framed));
        if (!resetBeforeFrame) view.run("camera.reset");
        assertEquals(framed, pane.camera());
        assertFalse(pane.cameraMoved());
      });
    } finally {
      close(view);
    }
    assertEquals(new SiteState.Camera(820, 75, 830, 2, 0.6, 200), saved().view().camera());
    assertEquals(SiteState.View.FRAMING_GENERATION, saved().view().framingGeneration());
  }

  @Test
  void aFileDeletedSinceIsNotOpenedAndNothingAsksAboutIt() throws Exception {
    prepare();
    var store = SiteStateStore.open(preferences.siteStatesDirectory(), root);
    store.save(
        SiteState.empty()
            .withTabs(
                new SiteState.Tabs(
                    List.of(
                        new SiteState.OpenTab("plots/gone.ae", 1, 1),
                        new SiteState.OpenTab("plots/yard.ae", 4, 3)),
                    "plots/yard.ae")));
    var view = open(preferences);
    try {
      until(() -> !view.editorPanel().restoring() && files(view).size() == 1);
      assertEquals(List.of("plots/yard.ae"), files(view));
      // The default file is not opened over a remembered window's files.
      assertFalse(files(view).contains("site.ae"));
      assertEquals(4, (int) onEventThread(() -> view.editorPanel().caretLine()));
    } finally {
      close(view);
    }
  }

  @Test
  void aSiteWithNothingSavedOpensItsDefaultFile() throws Exception {
    prepare();
    var view = open(preferences);
    try {
      until(() -> files(view).equals(List.of("site.ae")));
    } finally {
      close(view);
    }
  }

  @Test
  void aSiteWithMalformedStateStillOpens() throws Exception {
    prepare();
    var store = SiteStateStore.open(preferences.siteStatesDirectory(), root);
    Files.createDirectories(store.directory());
    Files.writeString(store.file(), "{ not json");
    var view = open(preferences);
    try {
      until(() -> files(view).equals(List.of("site.ae")));
    } finally {
      close(view);
    }
    assertEquals(
        "{ not json", Files.readString(store.directory().resolve("state.json.unreadable")));
  }

  @Test
  void aDemoWindowAndAWindowWithoutPreferencesRememberNothing() throws Exception {
    prepare();
    var demo = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      demo[0] =
          WorkspaceView.of(DemoSite.open(Path.of("..", "demo", "sites", "neotrains-east")))
              .preferences(preferences)
              .build();
    });
    flush();
    SwingUtilities.invokeAndWait(
        () -> demo[0].view3dPane().moveTo(new Camera(5, 5, 5, 1, 0.3, 30)));
    close(demo[0]);
    var bare = open(null);
    SwingUtilities.invokeAndWait(() -> bare.view3dPane().moveTo(new Camera(5, 5, 5, 1, 0.3, 30)));
    close(bare);
    assertFalse(Files.exists(preferences.siteStatesDirectory()));
  }

  @Test
  void nothingIsWrittenOutsideTheConfigurationFolder() throws Exception {
    prepare();
    var before = outsideConfiguration();
    var view = open(preferences);
    try {
      openFile(view, "plots/yard.ae", 2, 1);
      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(new Camera(9, 9, 9, 1, 0.3, 30)));
    } finally {
      close(view);
    }
    assertEquals(before, outsideConfiguration());
    assertTrue(
        Files.isRegularFile(SiteStateStore.open(preferences.siteStatesDirectory(), root).file()));
  }

  /// Every file under the temporary folder that is not in the configuration folder, site included.
  private Map<String, String> outsideConfiguration() throws IOException {
    var all = new java.util.TreeMap<>(listing(temp));
    all.keySet().removeIf(path -> path.startsWith("config/"));
    return all;
  }

  private static Map<String, String> listing(Path directory) throws IOException {
    try (Stream<Path> all = Files.walk(directory)) {
      return all.filter(Files::isRegularFile)
          .collect(
              Collectors.toMap(
                  path -> directory.relativize(path).toString(),
                  path -> {
                    try {
                      return Files.readString(path);
                    } catch (IOException e) {
                      throw new IllegalStateException(e);
                    }
                  }));
    }
  }
}
